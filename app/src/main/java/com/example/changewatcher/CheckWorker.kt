package com.example.changewatcher

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * CheckWorker.kt
 *
 * Es el "motor" de la app. WorkManager lo ejecuta en segundo plano, de forma periódica
 * (cuando el monitoreo está activado) o una sola vez (botón "Revisar ahora" o al abrir la app).
 *
 * Flujo de cada revisión:
 *  1. Lee los ajustes y decide si debe correr.
 *  2. Descarga la página de avisos y la convierte en texto.
 *  3. Si hay un aviso (la página no dice "No hay aviso meteorológico vigente"), recorta la parte relevante
 *     y busca los departamentos elegidos.
 *  4. Si hay un aviso nuevo (o la revisión es manual), guarda el texto, mencione o no los departamentos elegidos.
 *     Solo notifica si menciona alguno de los elegidos y la app NO está en primer plano
 *     (si está abierta, el usuario ya ve el aviso).
 *  5. Busca la imagen que la página muestra con el aviso y la descarga (si es nueva) para verla en la app.
 *     El aviso guardado y su imagen se borran cuando sale un aviso nuevo o cuando la página ya no tiene aviso.
 *  6. Guarda un mensaje de estado que la pantalla principal muestra al usuario.
 *  7. Aparte, si están activados, guarda el pronóstico por ciudad y el último comentario de «Palabras del
 *     Meteorólogo» (ver ForecastParser.kt). Solo se muestran en la app; no generan notificaciones.
 */
class CheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    /**
     * Ejecuta una revisión completa. Devuelve:
     *  - success: la revisión terminó (haya o no avisos);
     *  - retry: falló una revisión programada, WorkManager la reintenta más tarde;
     *  - failure: falló una revisión manual o al abrir la app, no se reintenta.
     */
    override suspend fun doWork(): Result {
        val prefs = Prefs(applicationContext)
        val cfg = prefs.load()
        // Las revisiones manuales ("Revisar ahora") se hacen aunque el monitoreo esté desactivado
        val manual = inputData.getBoolean(KEY_MANUAL, false)
        // La revisión al abrir la app también corre con el monitoreo desactivado, pero no repite avisos ya guardados
        val refresh = inputData.getBoolean(KEY_REFRESH, false)
        val time = SimpleDateFormat("d MMM, HH:mm", Locale.forLanguageTag("es-PY")).format(Date())

        // Condición para no hacer nada: monitoreo apagado (si no es manual ni al abrir)
        if (!manual && !refresh && !cfg.enabled) return Result.success()

        // 1) Avisos meteorológicos (página de avisos)
        val result = checkAlerts(prefs, cfg, manual, refresh, time)
        // 2) Boletines especiales (solo si el usuario activó la opción). Es independiente: si falla,
        //    no afecta al resultado de los avisos.
        if (cfg.watchBulletins) checkBulletin(prefs, cfg)
        // 3) Pronóstico y palabras del meteorólogo (solo se muestran en la app, no generan notificaciones).
        //    También son independientes: un error aquí no afecta a los avisos.
        if (cfg.showForecast) checkForecast(prefs)
        if (cfg.showComment) checkComment(prefs)
        return result
    }

    /**
     * Revisión de la página de avisos (la lógica original de la app). Devuelve el mismo resultado que
     * antes: success, retry (revisión programada fallida) o failure (revisión manual o al abrir fallida).
     */
    private suspend fun checkAlerts(
        prefs: Prefs,
        cfg: WatchConfig,
        manual: Boolean,
        refresh: Boolean,
        time: String,
    ): Result {
        // Sin departamentos elegidos no se revisan los avisos
        if (cfg.departments.isEmpty()) {
            if (manual) prefs.lastStatus = "Revisión del $time: selecciona al menos un departamento"
            return Result.success()
        }

        return try {
            // La descarga va en el hilo de red (IO) y la conversión de HTML en el hilo de cálculo (Default)
            val body = withContext(Dispatchers.IO) { fetch(PAGE_URL) }
            val fullText = withContext(Dispatchers.Default) { SnapshotStore.htmlToText(body) }

            // ¿La página tiene un aviso activo? Debe aparecer el título "Detalle de Aviso Meteorologico" y
            // no la frase "No hay aviso meteorológico vigente" (sin aviso la página conserva el título,
            // el menú y el pie de página; sin esta comprobación se guardaba toda la página como si fuera un aviso)
            val hasAlert = SnapshotStore.hasMarker(fullText, SAVE_FROM) &&
                    !SnapshotStore.hasMarker(fullText, NO_ALERT_TEXT)
            // Solo se conserva la parte del aviso: desde el título hasta la lista de departamentos
            val section = if (hasAlert) SnapshotStore.extractSection(fullText, SAVE_FROM, SAVE_UNTIL) else ""
            val departmentsText = if (hasAlert) SnapshotStore.departmentsPart(section) else null
            // Departamentos elegidos por el usuario que aparecen en la lista de afectados
            val affected = if (departmentsText != null) {
                Departments.findAffected(departmentsText, cfg.departments)
            } else {
                emptyList()
            }
            val met = affected.isNotEmpty()

            // El aviso se guarda siempre que haya uno nuevo o cambiado (se compara su hash),
            // mencione o no los departamentos elegidos. Las revisiones manuales lo guardan siempre.
            val alertHash = section.hashCode().toString()
            val shouldSave = hasAlert && section.isNotBlank() && (manual || alertHash != prefs.lastAlertHash)
            // Se notifica solo si el aviso menciona departamentos elegidos y todavía no se notificó este aviso
            val shouldNotify = met && (shouldSave || alertHash != prefs.lastNotifiedHash)

            var snapshotName = ""
            var notified = false
            // Con la app en primer plano no se notifica: el usuario ya está viendo el aviso en pantalla
            var suppressed = false
            if (shouldSave) {
                // Se guarda el texto del aviso para poder abrirlo desde la app o desde la notificación
                snapshotName = SnapshotStore.saveText(applicationContext, section)
                prefs.lastSnapshot = snapshotName
                prefs.lastSnapshotUrl = PAGE_URL
                // Aviso nuevo: se borra ya la imagen del aviso anterior, antes de buscar la nueva
                clearSavedImage(prefs)
            }
            // Imagen del aviso: se busca en el HTML y se descarga si el aviso es nuevo, si la imagen cambió
            // o si todavía no está guardada. Si falla, no se pierde el aviso: solo se avisa en el estado.
            // Cuando la página ya no tiene ningún aviso, se borra la imagen guardada.
            var imageNote = ""
            if (!hasAlert) {
                if (prefs.lastImage.isNotEmpty() || prefs.lastImageUrl.isNotEmpty()) clearSavedImage(prefs)
                // Sin aviso vigente: se borra también el texto del último aviso guardado
                clearSavedAlert(prefs)
            } else {
                val imageUrl = withContext(Dispatchers.Default) { SnapshotStore.findImageUrl(body, PAGE_URL) }
                if (imageUrl == null) {
                    // El aviso no trae imagen: se borra la de un aviso anterior para no mostrarla por error
                    if (shouldSave || prefs.lastImageUrl.isNotEmpty()) clearSavedImage(prefs)
                } else {
                    val missing = SnapshotStore.imageFile(applicationContext, prefs.lastImage) == null
                    if (shouldSave || imageUrl != prefs.lastImageUrl || missing) {
                        val saved = runCatching {
                            val bytes = withContext(Dispatchers.IO) { fetchBytes(imageUrl) }
                            SnapshotStore.saveImage(applicationContext, bytes)
                        }.getOrNull()
                        if (saved != null) {
                            prefs.lastImage = saved
                            prefs.lastImageUrl = imageUrl
                            imageNote = " - imagen guardada"
                        } else {
                            clearSavedImage(prefs)
                            imageNote = " - no se pudo descargar la imagen del aviso"
                        }
                    }
                }
            }
            if (shouldNotify) {
                // Se consulta el primer plano justo ahora, porque la descarga pudo tardar
                if (Foreground.isActive) {
                    suppressed = true
                } else {
                    notified = notifyUser(affected)
                }
                prefs.lastNotifiedHash = alertHash
            }
            // Cuando no hay aviso se borran los hashes, así un aviso futuro idéntico volverá a guardarse y notificarse
            prefs.lastAlertHash = if (hasAlert) alertHash else ""
            if (!met) prefs.lastNotifiedHash = ""

            // Mensaje de estado que verá el usuario en la pantalla principal
            var status = when {
                !hasAlert -> "Revisión del $time: no hay ningún aviso en la página"
                !met -> "Revisión del $time: hay un aviso, pero no incluye los departamentos elegidos"
                else -> "Revisión del $time: aviso para " + affected.joinToString(", ") { it.label }
            }
            if (hasAlert && !shouldSave) status += " (sin cambios)"
            if (snapshotName.isNotEmpty()) status += " - aviso guardado"
            status += imageNote
            if (shouldNotify && !suppressed && !notified) {
                status += " - notificación bloqueada: permite las notificaciones de esta app en los ajustes de Android"
            }
            prefs.lastStatus = status
            Result.success()
        } catch (e: Exception) {
            // Error de red u otro problema: se registra en el estado y se decide si reintentar
            prefs.lastStatus = "Revisión del $time falló: ${e.message ?: e.javaClass.simpleName}"
            if (manual || refresh) Result.failure() else Result.retry()
        }
    }

    /**
     * Revisa la página de boletines especiales ([BULLETIN_URL]).
     *
     * Si la página trae un boletín (ver [SnapshotStore.bulletinSection]) y es nuevo o cambió (se compara su hash),
     * lo guarda y notifica, con la app en segundo plano. A diferencia de los avisos, el boletín se notifica
     * aunque no nombre departamentos, porque suele referirse a todo el territorio; si menciona alguno de los
     * elegidos, la notificación lo indica. También descarga la imagen del boletín (el cartel con el mapa y la
     * tabla de sectores) para mostrarla en la app. Si la página ya no trae boletín, se borra el guardado y su imagen.
     * Cualquier error de red se ignora: se reintenta en la próxima revisión.
     */
    private suspend fun checkBulletin(prefs: Prefs, cfg: WatchConfig) {
        runCatching {
            val body = withContext(Dispatchers.IO) { fetch(BULLETIN_URL) }
            val text = withContext(Dispatchers.Default) { SnapshotStore.htmlToText(body) }
            val section = SnapshotStore.bulletinSection(text)
            if (section.isBlank()) {
                clearSavedBulletin(prefs)
                return@runCatching
            }
            val hash = section.hashCode().toString()
            val missing = SnapshotStore.file(applicationContext, prefs.lastBulletin) == null
            val changed = hash != prefs.lastBulletinHash || missing

            if (changed) {
                prefs.lastBulletin = SnapshotStore.saveBulletin(applicationContext, section)
                prefs.lastBulletinHash = hash
                // Boletín nuevo: se borra ya la imagen del anterior, antes de buscar la nueva
                clearSavedBulletinImage(prefs)
            }

            // Imagen del boletín: se busca en el HTML y se descarga si el boletín es nuevo, si la imagen cambió
            // o si todavía no está guardada. Si falla, no se pierde el boletín: solo no se muestra la imagen.
            val imageUrl = withContext(Dispatchers.Default) {
                SnapshotStore.findBulletinMediaUrl(body, BULLETIN_URL)
            }
            if (imageUrl == null) {
                // El boletín no trae imagen: se borra la de uno anterior para no mostrarla por error
                if (prefs.lastBulletinImage.isNotEmpty() || prefs.lastBulletinImageUrl.isNotEmpty()) {
                    clearSavedBulletinImage(prefs)
                }
            } else {
                val imageMissing = SnapshotStore.imageFile(applicationContext, prefs.lastBulletinImage) == null
                if (changed || imageUrl != prefs.lastBulletinImageUrl || imageMissing) {
                    val saved = runCatching {
                        val bytes = withContext(Dispatchers.IO) {
                            val raw = fetchBytes(imageUrl)
                            // Si el cartel está publicado como PDF, se guarda su primera página como imagen
                            if (SnapshotStore.isPdf(raw)) SnapshotStore.renderPdfFirstPage(
                                applicationContext,
                                raw
                            ) else raw
                        }
                        bytes?.let { SnapshotStore.saveImage(applicationContext, it, bulletin = true) }
                    }.getOrNull()
                    if (saved != null) {
                        prefs.lastBulletinImage = saved
                        prefs.lastBulletinImageUrl = imageUrl
                    } else {
                        clearSavedBulletinImage(prefs)
                    }
                }
            }

            // Con la app en primer plano no se notifica: el boletín ya se ve en pantalla
            if (changed && !Foreground.isActive) {
                notifyBulletin(section, Departments.findAffected(section, cfg.departments))
            }
        }
    }

    /**
     * Descarga la página de pronóstico ([FORECAST_URL]), guarda el pronóstico de todas las ciudades que trae
     * y descarga los iconos del clima que todavía no estén en el teléfono. Si la página no se puede leer
     * (error de red o formato desconocido), se conserva el último pronóstico guardado.
     */
    private suspend fun checkForecast(prefs: Prefs) {
        runCatching {
            val body = withContext(Dispatchers.IO) { fetch(FORECAST_URL) }
            val cities = withContext(Dispatchers.Default) { ForecastParser.parseForecast(body) }
            if (cities.isEmpty()) return@runCatching
            prefs.lastForecast = ForecastParser.serialize(cities)
            withContext(Dispatchers.IO) {
                cities.flatMap { c -> c.days.map { it.icon } }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .forEach { ForecastParser.ensureIcon(applicationContext, it) }
            }
        }
    }

    /**
     * Descarga la página «Palabras del Meteorólogo» ([METCOMMENT_URL]) y guarda el comentario más reciente.
     * Si no se puede leer, se conserva el último guardado.
     */
    private suspend fun checkComment(prefs: Prefs) {
        runCatching {
            val body = withContext(Dispatchers.IO) { fetch(METCOMMENT_URL) }
            val comment = withContext(Dispatchers.Default) { ForecastParser.parseLatestComment(body) }
                ?: return@runCatching
            prefs.lastComment = ForecastParser.serialize(comment)
        }
    }

    /** Borra el boletín guardado, su imagen y su huella, para que uno futuro idéntico vuelva a guardarse y notificarse. */
    private fun clearSavedBulletin(prefs: Prefs) {
        if (prefs.lastBulletin.isNotEmpty()) SnapshotStore.clearBulletin(applicationContext)
        prefs.lastBulletin = ""
        prefs.lastBulletinHash = ""
        clearSavedBulletinImage(prefs)
    }

    /** Borra la imagen del boletín guardada y su dirección, para que la pantalla principal no muestre una imagen vieja. */
    private fun clearSavedBulletinImage(prefs: Prefs) {
        SnapshotStore.clearBulletinImages(applicationContext)
        prefs.lastBulletinImage = ""
        prefs.lastBulletinImageUrl = ""
    }

    /**
     * Muestra la notificación del boletín especial: de título, el evento previsto; de texto expandible,
     * el boletín completo (y los departamentos elegidos que menciona, si los hay).
     * Devuelve false si no hay permiso para notificar (Android 13 o superior).
     */
    private fun notifyBulletin(section: String, affected: List<Department>): Boolean {
        val ctx = applicationContext
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return false

        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Avisos meteorológicos", NotificationManager.IMPORTANCE_HIGH
            )
            ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        val openApp = Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(
            ctx, 1, openApp, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // Primera línea del boletín ("Evento meteorológico previsto: ...") como resumen
        val headline = section.lines().firstOrNull()?.trim().orEmpty().ifEmpty { "Boletín especial" }
        val extra = if (affected.isNotEmpty()) {
            "\nMenciona: " + affected.joinToString(", ") { it.label }
        } else {
            ""
        }
        val notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Boletín meteorológico especial")
            .setContentText(headline)
            .setStyle(NotificationCompat.BigTextStyle().bigText(section.take(1_500) + extra))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        // Id propio: no reemplaza a la notificación de los avisos
        NotificationManagerCompat.from(ctx).notify(NOTIF_ID_BULLETIN, notification)
        return true
    }

    /**
     * Descarga la página con una petición HTTP GET y devuelve el HTML como texto.
     * Usa 15 segundos de espera máxima y lanza una excepción si el servidor no responde con código 2xx.
     * La conexión siempre se cierra al terminar.
     */
    private fun fetch(urlStr: String): String {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 15_000
        conn.setRequestProperty("User-Agent", "AvisosMeteorologicos/1.0")
        try {
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("HTTP ${conn.responseCode}")
            }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Descarga un archivo (la imagen del aviso) y devuelve sus bytes.
     * Sigue hasta 3 redirecciones (incluso de http a https, que HttpURLConnection no hace solo),
     * usa 15 segundos de espera máxima y rechaza archivos de más de [MAX_IMAGE_BYTES].
     */
    private fun fetchBytes(urlStr: String): ByteArray {
        var current = urlStr
        repeat(4) {
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "AvisosMeteorologicos/1.0")
            conn.setRequestProperty("Accept", "image/*,application/pdf,*/*;q=0.8")
            try {
                val code = conn.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val location =
                        conn.getHeaderField("Location") ?: throw IllegalStateException("HTTP $code sin destino")
                    current = URL(URL(current), location).toString()
                    return@repeat
                }
                if (code !in 200..299) throw IllegalStateException("HTTP $code")
                if (conn.contentLengthLong > MAX_IMAGE_BYTES) throw IllegalStateException("imagen demasiado grande")
                conn.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        if (out.size() > MAX_IMAGE_BYTES) throw IllegalStateException("imagen demasiado grande")
                    }
                    return out.toByteArray()
                }
            } finally {
                conn.disconnect()
            }
        }
        throw IllegalStateException("demasiadas redirecciones")
    }

    /**
     * Borra el aviso guardado (texto y direcciones) cuando la página ya no tiene ningún aviso vigente,
     * para que la pantalla principal no siga mostrando un aviso que ya venció.
     * También limpia lo que versiones anteriores guardaron por error (la página entera sin aviso).
     */
    private fun clearSavedAlert(prefs: Prefs) {
        val name = prefs.lastSnapshot
        if (name.isEmpty()) return
        SnapshotStore.file(applicationContext, name)?.delete()
        prefs.lastSnapshot = ""
        prefs.lastSnapshotUrl = ""
    }

    /** Borra la imagen guardada y su dirección, para que la pantalla principal no muestre una imagen vieja. */
    private fun clearSavedImage(prefs: Prefs) {
        SnapshotStore.clearImages(applicationContext)
        prefs.lastImage = ""
        prefs.lastImageUrl = ""
    }

    /**
     * Muestra la notificación del aviso. Devuelve true si se mostró, o false si no hay permiso
     * para notificar (en Android 13 o superior el usuario debe conceder POST_NOTIFICATIONS).
     */
    private fun notifyUser(affected: List<Department>): Boolean {
        val ctx = applicationContext
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return false

        // Desde Android 8 las notificaciones necesitan un canal; crearlo varias veces no tiene efecto
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Avisos meteorológicos", NotificationManager.IMPORTANCE_HIGH
            )
            ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        // Al tocar la notificación se abre la pantalla principal, que muestra el último aviso guardado
        val openApp = Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(
            ctx,
            0,
            openApp,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // Título corto, y texto expandible con la lista de departamentos afectados
        val names = affected.joinToString(", ") { it.label }
        val notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Aviso meteorológico")
            .setContentText("Departamentos: $names")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("El aviso incluye: $names. Toca para ver el aviso.")
            )
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        // Se usa siempre el mismo id: una notificación nueva reemplaza a la anterior
        NotificationManagerCompat.from(ctx).notify(NOTIF_ID, notification)
        return true
    }

    companion object {
        /** Tamaño máximo de la imagen del aviso que se descarga (12 MB). */
        const val MAX_IMAGE_BYTES = 12_000_000

        /** Identificador del canal de notificaciones. */
        const val CHANNEL_ID = "avisos_meteorologicos"

        /** Identificador de la notificación; al ser fijo, cada aviso nuevo sustituye al anterior. */
        const val NOTIF_ID = 1001

        /** Identificador de la notificación de los boletines especiales (distinto del de los avisos). */
        const val NOTIF_ID_BULLETIN = 1002

        /** Clave del dato de entrada que indica que la revisión la pidió el usuario con "Revisar ahora". */
        const val KEY_MANUAL = "manual"

        /** Clave del dato de entrada que indica que la revisión se lanzó al abrir la app. */
        const val KEY_REFRESH = "refresh"
    }
}
