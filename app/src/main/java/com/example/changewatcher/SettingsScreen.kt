package com.example.changewatcher

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import kotlin.math.roundToInt
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animate
import androidx.compose.ui.zIndex
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/*
 * SettingsScreen.kt
 *
 * Pantalla de configuración, dividida en cuatro secciones con pestañas arriba (se cambia de una a otra con una barra
 * inferior con iconos, como la de la pantalla principal; no hay deslizamiento lateral). Ocupa toda la pantalla: la
 * barra inferior de la app no se muestra mientras se está aquí (solo la de estas secciones) y se vuelve con la
 * flecha de la cabecera o con el botón Atrás del teléfono:
 *  - Notificaciones: interruptor principal, boletines especiales, departamentos a vigilar e intervalo de revisión.
 *  - Pantalla: pronóstico, palabras del meteorólogo y orden de los botones inferiores.
 *  - Apariencia: colores y modo claro u oscuro.
 *  - Acerca de: muestra la versión instalada, busca versiones nuevas en los Releases
 * de GitHub (ver UpdateChecker.kt), las descarga e inicia su instalación, y tiene un botón para abrir
 * el repositorio del proyecto.
 * Los cambios de ajustes se guardan al instante (no hay botón Guardar).
 *
 * También contiene dos utilidades que usa esta pantalla y la principal:
 * [applySchedule] (programa o cancela las revisiones) y [rememberNotificationPermissionAsker].
 */

/** Intervalos de revisión que se pueden elegir, en minutos (el mínimo de WorkManager es 15). */
val INTERVAL_OPTIONS = listOf(15L, 30L, 45L, 60L)

/** Nombre único del trabajo periódico. Permite reemplazarlo o cancelarlo sin duplicarlo. */
private const val WORK_NAME = "url_watcher"

/**
 * Programa o cancela las revisiones según [cfg].
 * Si está activado:
 *  - programa la alarma exacta de [AlarmScheduler], que es la principal y la más puntual;
 *  - mantiene además un trabajo periódico de WorkManager como respaldo (solo corre con conexión).
 *    Si ambos coinciden no hay avisos repetidos, porque [CheckWorker] compara el hash del aviso.
 * Si está desactivado, cancela la alarma y el trabajo periódico.
 */
fun applySchedule(ctx: Context, cfg: WatchConfig) {
    val wm = WorkManager.getInstance(ctx)
    if (cfg.enabled) {
        AlarmScheduler.schedule(ctx, cfg.intervalMinutes)
        val request = PeriodicWorkRequestBuilder<CheckWorker>(cfg.intervalMinutes, TimeUnit.MINUTES)
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            )
            .build()
        wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    } else {
        AlarmScheduler.cancel(ctx)
        wm.cancelUniqueWork(WORK_NAME)
    }
}

/**
 * Devuelve una función que pide el permiso de notificaciones solo si hace falta
 * (Android 13+ y aún no concedido). El worker revisa el permiso antes de notificar.
 */
@Composable
fun rememberNotificationPermissionAsker(): () -> Unit {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    return remember(launcher) {
        {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(
                    ctx, Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

/** Abre una dirección web en el navegador; si el teléfono no tiene ninguno, no hace nada. */
private fun openUrl(ctx: Context, url: String) {
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

/** Fila con un botón de opción y su texto; se puede tocar toda la fila. */
@Composable
private fun OptionRow(selected: Boolean, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick, enabled = enabled)
        Text(label)
    }
}

/**
 * Lista de secciones que se reordena arrastrando el asa (≡) de cada fila.
 *
 * Durante el arrastre la lista NO cambia: la fila arrastrada sigue al dedo y las demás se desplazan con una
 * animación suave para dejar el hueco donde caerá, así se ve el resultado antes de soltar. Al soltar, la fila
 * se acomoda en su lugar y entonces se llama a [onReorder] con el orden final (una sola vez por arrastre).
 */
@Composable
private fun ReorderableSections(order: List<String>, onReorder: (List<String>) -> Unit) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val rowHeight = 52.dp
    val rowHeightPx = with(density) { rowHeight.toPx() }
    val scope = rememberCoroutineScope()
    val currentOrder by rememberUpdatedState(order)
    val currentOnReorder by rememberUpdatedState(onReorder)
    var draggingId by remember { mutableStateOf<String?>(null) }   // fila que se está arrastrando
    var dragOffset by remember { mutableFloatStateOf(0f) }         // cuánto se movió esa fila desde su lugar, en píxeles
    var releasing by remember { mutableStateOf(false) }            // true mientras la fila soltada se acomoda

    // Lugar donde caería la fila arrastrada si se soltara ahora
    val fromIndex = draggingId?.let { order.indexOf(it) } ?: -1
    val targetIndex = if (fromIndex < 0) -1 else {
        (fromIndex + (dragOffset / rowHeightPx).roundToInt()).coerceIn(0, order.lastIndex)
    }

    /** Termina el arrastre: la fila se acomoda en su hueco (o vuelve a su lugar si se canceló) y se guarda el orden. */
    fun finishDrag(commit: Boolean) {
        val id = draggingId ?: return
        if (releasing) return
        val list = currentOrder
        val from = list.indexOf(id)
        val target = if (commit) {
            (from + (dragOffset / rowHeightPx).roundToInt()).coerceIn(0, list.lastIndex)
        } else {
            from
        }
        releasing = true
        scope.launch {
            animate(
                initialValue = dragOffset,
                targetValue = (target - from) * rowHeightPx,
                animationSpec = tween(durationMillis = 120),
            ) { value, _ -> dragOffset = value }
            draggingId = null
            dragOffset = 0f
            releasing = false
            if (target != from) {
                currentOnReorder(list.toMutableList().also { it.add(target, it.removeAt(from)) })
            }
        }
    }

    Column {
        order.forEachIndexed { index, id ->
            // La clave incluye el orden: al guardarse uno nuevo las filas se recrean ya en su lugar, sin animación
            androidx.compose.runtime.key(id, order.joinToString(",")) {
                val dragging = id == draggingId
                // Cuánto se corre esta fila (si no es la arrastrada) para abrir el hueco de la fila arrastrada
                val shiftTarget = when {
                    fromIndex < 0 || dragging -> 0f
                    fromIndex < targetIndex && index in (fromIndex + 1)..targetIndex -> -rowHeightPx
                    fromIndex > targetIndex && index in targetIndex until fromIndex -> rowHeightPx
                    else -> 0f
                }
                val shift by animateFloatAsState(
                    targetValue = shiftTarget,
                    animationSpec = tween(durationMillis = 150),
                    label = "rowShift",
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(rowHeight)
                        .zIndex(if (dragging) 1f else 0f)
                        .graphicsLayer {
                            translationY = if (dragging) dragOffset else shift
                            shadowElevation = if (dragging) 8.dp.toPx() else 0f
                        }
                        .background(
                            if (dragging) MaterialTheme.colorScheme.surfaceVariant
                            else MaterialTheme.colorScheme.surface
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        DragHandleIcon,
                        contentDescription = "Arrastrar para mover ${Sections.label(id)}",
                        modifier = Modifier
                            .size(rowHeight)
                            .padding(14.dp)
                            .pointerInput(id) {
                                detectDragGestures(
                                    onDragStart = {
                                        if (!releasing && draggingId == null) {
                                            draggingId = id
                                            dragOffset = 0f
                                        }
                                    },
                                    onDragEnd = { if (draggingId == id) finishDrag(commit = true) },
                                    onDragCancel = { if (draggingId == id) finishDrag(commit = false) },
                                    onDrag = { change, amount ->
                                        if (draggingId == id && !releasing) {
                                            change.consume()
                                            val list = currentOrder
                                            val from = list.indexOf(id)
                                            // La fila no puede salirse de la lista ni por arriba ni por abajo
                                            dragOffset = (dragOffset + amount.y).coerceIn(
                                                -from * rowHeightPx,
                                                (list.lastIndex - from) * rowHeightPx,
                                            )
                                        }
                                    },
                                )
                            },
                    )
                    Text(
                        "${index + 1}. ${Sections.label(id)}",
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                    )
                }
            }
        }
    }
}

/** Flecha de volver, con el trazo del icono Material "Arrow back". */
private val BackArrowIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "ArrowBack",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).addPath(
        pathData = addPathNodes("M20,11H7.83l5.59,-5.59L12,4l-8,8 8,8 1.41,-1.41L7.83,13H20v-2z"),
        fill = SolidColor(Color.Black),
    ).build()
}

/** Asa para arrastrar (tres rayas), con el trazo del icono Material "Drag handle". */
private val DragHandleIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "DragHandle",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).addPath(
        pathData = addPathNodes("M20,9H4v2h16V9zM4,15h16v-2H4v2z"),
        fill = SolidColor(Color.Black),
    ).build()
}

/** Índice de la sección «Acerca de» dentro de Configuración (para abrirla directo, p. ej. desde el aviso de actualización). */
const val SETTINGS_ABOUT_PAGE = 3

/** Secciones de Configuración, en el orden de las pestañas. */
private val SETTINGS_PAGES = listOf("Notificaciones", "Pantalla", "Apariencia", "Acerca de")

/** Grupo de ajustes: un título de color arriba y, debajo, un recuadro con los ajustes relacionados. */
@Composable
private fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 4.dp),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

/** Texto de ayuda en letra pequeña y color suave. */
@Composable
private fun HintText(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Ajuste con interruptor: título y explicación a la izquierda, interruptor a la derecha; se toca toda la fila. */
@Composable
private fun SwitchRow(
    title: String,
    description: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    // Sin recorte redondeado: con esquinas de 8 dp la primera letra del título y de la última línea quedaban cortadas
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (description != null) HintText(description)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** Recuadro que muestra la selección actual y se abre o se cierra al tocarlo (departamentos, ciudades). */
@Composable
private fun SelectorHeader(label: String, summary: String, expanded: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(
                summary,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
            contentDescription = if (expanded) "Cerrar lista" else "Abrir lista",
        )
    }
}

/** Fila con casilla y texto; se puede tocar la fila entera o solo la casilla. */
@Composable
private fun CheckRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(label)
    }
}

/**
 * Pantalla de configuración a pantalla completa, dividida en secciones con una barra inferior con iconos.
 * Se cambia de sección tocando su botón.
 *
 * @param theme ajustes de apariencia actuales.
 * @param onThemeChange se llama con los ajustes nuevos cuando el usuario cambia la apariencia.
 * @param page índice de la sección abierta (0 = Notificaciones … [SETTINGS_ABOUT_PAGE] = Acerca de).
 * @param onPageChange se llama cuando el usuario cambia de sección, con el índice nuevo.
 * @param onBack se llama al tocar la flecha de la cabecera (vuelve a las pestañas principales).
 */
@Composable
fun SettingsScreen(
    theme: ThemeSettings,
    onThemeChange: (ThemeSettings) -> Unit,
    page: Int = 0,
    onPageChange: (Int) -> Unit = {},
    onBack: () -> Unit = {},
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val initial = remember { prefs.load() }

    var selected by remember { mutableStateOf(initial.departments) }          // ids de departamentos marcados
    var interval by remember {                                                // intervalo elegido, en minutos
        // Si lo guardado no es una de las opciones (versiones anteriores), se usa la más cercana
        mutableStateOf(INTERVAL_OPTIONS.minByOrNull { abs(it - initial.intervalMinutes) } ?: 15L)
    }
    var enabled by remember { mutableStateOf(initial.enabled) }               // interruptor de notificaciones
    var bulletins by remember { mutableStateOf(initial.watchBulletins) }      // también vigilar los boletines especiales
    var showForecast by remember { mutableStateOf(initial.showForecast) }     // mostrar el pronóstico por ciudad
    var cities by remember { mutableStateOf(initial.forecastCities) }         // ciudades del pronóstico marcadas
    var showComment by remember { mutableStateOf(initial.showComment) }       // mostrar las palabras del meteorólogo
    var order by remember { mutableStateOf(initial.sectionOrder) }            // orden de las secciones de la pantalla principal
    var citiesExpanded by remember { mutableStateOf(false) }                  // lista de ciudades abierta o cerrada
    var expanded by remember { mutableStateOf(false) }                        // menú de departamentos abierto o cerrado
    var message by remember { mutableStateOf<String?>(null) }                 // aviso informativo
    var error by remember { mutableStateOf<String?>(null) }                   // error de validación

    val askNotificationPermission = rememberNotificationPermissionAsker()

    // ---- Actualizaciones (ver UpdateChecker.kt) ----
    val scope = rememberCoroutineScope()
    val currentVersion = remember { Updater.currentVersionName(ctx) }         // versión instalada
    var checking by remember { mutableStateOf(false) }                        // true = consultando GitHub
    var update by remember { mutableStateOf<ReleaseInfo?>(null) }             // versión nueva encontrada
    var updateMessage by remember { mutableStateOf<String?>(null) }           // resultado o error de la actualización
    var downloading by remember { mutableStateOf(false) }                     // true = descargando el APK
    var progress by remember { mutableFloatStateOf(-1f) }                     // avance 0..1 (-1 = no se conoce)
    var downloadedFile by remember { mutableStateOf<File?>(null) }            // APK ya descargado, listo para instalar

    // Al abrir la pantalla se borran los APK de descargas anteriores que ya no sirven
    LaunchedEffect(Unit) { Updater.cleanObsolete(ctx) }

    /** Abre el instalador de Android; si falta el permiso de instalar apps, lleva a concederlo. */
    fun startInstall(file: File) {
        if (!Updater.canInstall(ctx)) {
            updateMessage = "Permite a Clima Paraguay instalar aplicaciones, vuelve aquí y toca «Instalar»."
            runCatching { Updater.openInstallPermissionSettings(ctx) }
            return
        }
        runCatching { Updater.installApk(ctx, file) }.onFailure {
            updateMessage = "No se pudo abrir el instalador: ${it.message ?: it.javaClass.simpleName}"
        }
    }

    /** Consulta en GitHub si hay una versión más nueva que la instalada. */
    fun checkUpdates() {
        if (checking || downloading) return
        checking = true
        update = null
        downloadedFile = null
        updateMessage = null
        scope.launch {
            when (val result = Updater.checkForUpdate(ctx)) {
                is UpdateResult.Available -> update = result.release
                is UpdateResult.UpToDate ->
                    updateMessage = "Ya tienes la última versión (${result.release.versionName})."

                UpdateResult.NoReleases ->
                    updateMessage = "Todavía no hay versiones publicadas en GitHub."

                is UpdateResult.Failed ->
                    updateMessage = "No se pudo buscar actualizaciones: ${result.reason}."
            }
            checking = false
        }
    }

    /** Descarga el APK del release y, al terminar, abre el instalador (si la app sigue a la vista). */
    fun startDownload(release: ReleaseInfo) {
        if (checking || downloading) return
        downloading = true
        progress = -1f
        updateMessage = null
        scope.launch {
            try {
                val file = Updater.downloadApk(ctx, release) { progress = it }
                downloading = false
                downloadedFile = file
                if (Foreground.isActive) {
                    startInstall(file)
                } else {
                    updateMessage = "Descarga lista. Toca «Instalar» para continuar."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateMessage = "La descarga falló: ${Updater.friendlyError(e)}."
            } finally {
                downloading = false
            }
        }
    }

    /** Arma la configuración completa con lo que hay en pantalla (así ningún cambio pisa a otro ajuste). */
    fun currentConfig(
        departments: Set<String> = selected,
        minutes: Long = interval,
        monitoring: Boolean = enabled,
        watchBulletins: Boolean = bulletins,
    ) = WatchConfig(
        departments = departments,
        intervalMinutes = minutes,
        enabled = monitoring,
        watchBulletins = watchBulletins,
        showForecast = showForecast,
        forecastCities = cities,
        showComment = showComment,
        sectionOrder = order,
    )

    /** Cambia los departamentos y guarda al instante. */
    fun setSelected(new: Set<String>) {
        selected = new
        error = null
        prefs.save(currentConfig(departments = new))
    }

    /** Cambia las ciudades del pronóstico y guarda al instante. */
    fun setCities(new: Set<String>) {
        cities = new
        prefs.save(currentConfig())
    }

    /** Cambia el intervalo, lo guarda y, si las notificaciones están activas, reprograma las revisiones. */
    fun setInterval(minutes: Long) {
        interval = minutes
        val cfg = currentConfig(minutes = minutes)
        prefs.save(cfg)
        if (enabled) applySchedule(ctx, cfg)
    }

    /** Activa o desactiva las notificaciones: valida, pide permisos, guarda y programa (o cancela) las revisiones. */
    fun toggleNotifications(wantOn: Boolean) {
        if (wantOn) {
            if (selected.isEmpty()) {
                error = "Selecciona al menos un departamento"
                return
            }
            askNotificationPermission()
        }
        error = null
        enabled = wantOn
        val cfg = currentConfig(monitoring = wantOn)
        prefs.save(cfg)
        // Al activar de nuevo, el aviso actual puede volver a guardarse y notificarse
        prefs.lastAlertHash = ""
        applySchedule(ctx, cfg)
        // Android 12+: para alarmas exactas el usuario debe conceder el permiso en los ajustes.
        // Mientras tanto se usa una alarma normal, que se vuelve exacta sola al concederlo.
        message = null
        if (wantOn && !AlarmScheduler.canScheduleExact(ctx)) {
            message =
                "Activa «Alarmas y recordatorios» para esta app y vuelve, para que las revisiones sean puntuales"
            AlarmScheduler.openExactAlarmSettings(ctx)
        }
    }

    // Texto que resume la selección mientras el menú está cerrado
    val summary = when {
        selected.isEmpty() -> "Ninguno seleccionado"
        selected.size == Departments.all.size -> "Todos (${Departments.all.size})"
        else -> Departments.byIds(selected).joinToString(", ") { it.label }
    }

    // Texto que resume las ciudades del pronóstico mientras la lista está cerrada
    val citiesSummary = when {
        cities.isEmpty() -> "Ninguna seleccionada"
        cities.size == ForecastParser.CITIES.size -> "Todas (${ForecastParser.CITIES.size})"
        else -> ForecastParser.CITIES.filter { it in cities }.joinToString(", ")
    }

    val dynamicSupported = Build.VERSION.SDK_INT >= 31
    val dynamicOn = theme.dynamic && dynamicSupported
    val startPage = page.coerceIn(0, SETTINGS_PAGES.lastIndex)

    // Sección abierta: la fija el padre (así se conserva al salir y volver, y se puede abrir «Acerca de» directo)
    val selectedPage = startPage

    Column(modifier = Modifier.fillMaxSize()) {
        // Cabecera: flecha para volver a las pestañas principales y el título
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(BackArrowIcon, contentDescription = "Volver")
            }
            Text("Configuración", style = MaterialTheme.typography.headlineMedium)
        }

        // Solo se compone la sección abierta, con su propio desplazamiento vertical (se reinicia al cambiar de sección)
        val pageIndex = selectedPage
        key(pageIndex) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                when (pageIndex) {
                    // ---------------- Notificaciones ----------------
                    0 -> {
                        SettingsGroup("Avisos en el teléfono") {
                            SwitchRow(
                                title = "Notificaciones",
                                description = if (enabled) {
                                    "Activadas: la app revisa la página y te avisa cuando hay algo nuevo."
                                } else {
                                    "Desactivadas: la app no revisa la página en segundo plano."
                                },
                                checked = enabled,
                                onCheckedChange = { toggleNotifications(it) },
                            )
                            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                            message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }

                            // Boletines especiales: segunda página que se revisa junto con la de avisos
                            SwitchRow(
                                title = "Boletines especiales",
                                description = "Revisa también la página de Boletines Meteorológicos Especiales. " +
                                        "Un boletín nuevo se notifica aunque no nombre departamentos, " +
                                        "porque suele referirse a todo el territorio.",
                                checked = bulletins,
                                onCheckedChange = { on ->
                                    bulletins = on
                                    prefs.save(currentConfig(watchBulletins = on))
                                    // Al activar, el boletín que esté publicado ahora se guarda y se muestra en la pantalla principal
                                    if (on) prefs.lastBulletinHash = ""
                                },
                            )
                        }

                        // Departamentos: minimizado hasta que se toca
                        SettingsGroup("Departamentos") {
                            SelectorHeader(
                                label = "Departamentos a vigilar",
                                summary = summary,
                                expanded = expanded,
                                onClick = { expanded = !expanded },
                            )
                            if (expanded) {
                                // Atajos para marcar o desmarcar todos los departamentos
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { setSelected(Departments.all.map { it.id }.toSet()) }) {
                                        Text("Marcar todos")
                                    }
                                    TextButton(onClick = { setSelected(emptySet()) }) {
                                        Text("Desmarcar todos")
                                    }
                                }
                                Column {
                                    Departments.all.forEach { d ->
                                        val checked = d.id in selected
                                        CheckRow(d.label, checked) { on ->
                                            setSelected(if (on) selected + d.id else selected - d.id)
                                        }
                                    }
                                }
                            }
                            if (enabled && selected.isEmpty()) {
                                Text(
                                    "Sin departamentos seleccionados no se hacen revisiones.",
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }

                        // Intervalo de revisión: tiempos predefinidos
                        SettingsGroup("Frecuencia de revisión") {
                            Text("Revisar cada (minutos)", style = MaterialTheme.typography.labelMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                INTERVAL_OPTIONS.forEach { minutes ->
                                    val isSelected = interval == minutes
                                    val label = "$minutes"
                                    val padding = PaddingValues(horizontal = 0.dp)
                                    if (isSelected) {
                                        Button(
                                            onClick = { setInterval(minutes) },
                                            modifier = Modifier.weight(1f),
                                            contentPadding = padding,
                                        ) { Text(label, maxLines = 1) }
                                    } else {
                                        OutlinedButton(
                                            onClick = { setInterval(minutes) },
                                            modifier = Modifier.weight(1f),
                                            contentPadding = padding,
                                        ) { Text(label, maxLines = 1) }
                                    }
                                }
                            }
                            HintText(
                                "Android hace las revisiones aproximadamente en el intervalo indicado; " +
                                        "la hora exacta depende de la batería y de la red."
                            )
                        }
                    }

                    // ---------------- Pantalla ----------------
                    1 -> {
                        SettingsGroup("Pronóstico") {
                            SwitchRow(
                                title = "Mostrar pronóstico",
                                description = "Pronóstico de hoy y los dos días siguientes para las ciudades que elijas, " +
                                        "tomado de la página de Pronósticos Meteorológicos. " +
                                        "Solo se muestra en la app; no envía notificaciones.",
                                checked = showForecast,
                                onCheckedChange = { on ->
                                    showForecast = on
                                    prefs.save(currentConfig())
                                },
                            )
                            if (showForecast) {
                                SelectorHeader(
                                    label = "Ciudades del pronóstico",
                                    summary = citiesSummary,
                                    expanded = citiesExpanded,
                                    onClick = { citiesExpanded = !citiesExpanded },
                                )
                                if (citiesExpanded) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(onClick = { setCities(ForecastParser.CITIES.toSet()) }) {
                                            Text("Marcar todas")
                                        }
                                        TextButton(onClick = { setCities(emptySet()) }) { Text("Desmarcar todas") }
                                    }
                                    Column {
                                        ForecastParser.CITIES.forEach { name ->
                                            val checked = name in cities
                                            CheckRow(name, checked) { on ->
                                                setCities(if (on) cities + name else cities - name)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        SettingsGroup("Palabras del meteorólogo") {
                            SwitchRow(
                                title = "Mostrar palabras del meteorólogo",
                                description = "Muestra el comentario más reciente del pronosticador de la DMH.",
                                checked = showComment,
                                onCheckedChange = { on ->
                                    showComment = on
                                    prefs.save(currentConfig())
                                },
                            )
                        }

                        // Orden de los botones de la barra inferior
                        SettingsGroup("Botones inferiores") {
                            Text("Orden de los botones", style = MaterialTheme.typography.labelMedium)
                            ReorderableSections(
                                order = order,
                                onReorder = {
                                    order = it
                                    prefs.save(currentConfig())
                                },
                            )
                            HintText(
                                "Arrastra el asa de la izquierda (las tres rayas) para cambiar el orden. Los botones de las secciones desactivadas " +
                                        "(boletines o pronóstico y comentarios) no aparecen, aunque tengan lugar en la lista."
                            )
                        }
                    }

                    // ---------------- Apariencia ----------------
                    2 -> {
                        SettingsGroup("Colores") {
                            Column {
                                OptionRow(
                                    selected = dynamicOn,
                                    label = if (dynamicSupported) "Dinámico (colores del teléfono)" else "Dinámico (requiere Android 12)",
                                    enabled = dynamicSupported,
                                ) { onThemeChange(theme.copy(dynamic = true)) }
                                OptionRow(selected = !dynamicOn, label = "Manual") {
                                    onThemeChange(theme.copy(dynamic = false))
                                }
                            }

                            // Color del tema manual: círculos de colores; el elegido lleva un borde
                            if (!dynamicOn) {
                                val current = ACCENTS.firstOrNull { it.id == theme.accent } ?: ACCENTS[0]
                                Text("Color: ${current.label}", style = MaterialTheme.typography.labelMedium)
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    ACCENTS.forEach { a ->
                                        val isSelected = a.id == current.id
                                        Box(
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(CircleShape)
                                                .background(a.primaryLight)
                                                .clickable { onThemeChange(theme.copy(accent = a.id)) }
                                                .then(
                                                    if (isSelected) {
                                                        Modifier.border(
                                                            3.dp,
                                                            MaterialTheme.colorScheme.onSurface,
                                                            CircleShape
                                                        )
                                                    } else {
                                                        Modifier
                                                    }
                                                ),
                                        )
                                    }
                                }
                            }
                        }

                        SettingsGroup("Modo") {
                            Column {
                                ThemeMode.values().forEach { m ->
                                    OptionRow(selected = theme.mode == m, label = m.label) {
                                        onThemeChange(theme.copy(mode = m))
                                    }
                                }
                            }
                        }
                    }

                    // ---------------- Acerca de ----------------
                    else -> {
                        SettingsGroup("Clima Paraguay") {
                            Text("Versión actual: $currentVersion", style = MaterialTheme.typography.bodyLarge)

                            // Búsqueda de actualizaciones en los Releases de GitHub
                            OutlinedButton(
                                enabled = !checking && !downloading,
                                onClick = { checkUpdates() },
                            ) { Text(if (checking) "Buscando…" else "Buscar actualizaciones") }
                            if (checking) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            updateMessage?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }

                            OutlinedButton(onClick = { openUrl(ctx, REPO_URL) }) { Text("Ver repositorio en GitHub") }
                        }

                        // Versión nueva encontrada: notas, descarga con progreso e instalación
                        update?.let { release ->
                            val shape = RoundedCornerShape(12.dp)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(shape)
                                    .border(1.dp, MaterialTheme.colorScheme.primary, shape)
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    "Nueva versión disponible: ${release.versionName}",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text("Tienes la versión $currentVersion.", style = MaterialTheme.typography.bodySmall)
                                if (release.notes.isNotBlank()) {
                                    Text(
                                        release.notes.trim(),
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 8,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }

                                val ready = downloadedFile
                                when {
                                    downloading -> {
                                        Text(
                                            if (progress >= 0f) "Descargando… ${(progress * 100).toInt()} %" else "Descargando…",
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                        if (progress >= 0f) {
                                            LinearProgressIndicator(
                                                progress = { progress },
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        } else {
                                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                        }
                                        Text(
                                            "Mantén esta pantalla abierta hasta que termine.",
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    }

                                    ready != null -> Button(onClick = { startInstall(ready) }) {
                                        Text("Instalar versión ${release.versionName}")
                                    }

                                    release.apkUrl != null -> Button(onClick = { startDownload(release) }) {
                                        val size =
                                            if (release.apkSize > 0) " (${Updater.formatSize(release.apkSize)})" else ""
                                        Text("Descargar e instalar$size")
                                    }

                                    else -> Text(
                                        "Este release no incluye un archivo APK; puedes verlo en GitHub.",
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }

                                TextButton(onClick = {
                                    openUrl(
                                        ctx,
                                        release.pageUrl
                                    )
                                }) { Text("Ver release en GitHub") }
                            }
                        }
                    }
                }
            }
        }

        // Barra inferior con las secciones de Configuración (mismo estilo que la de la pantalla principal)
        NavigationBar {
            SETTINGS_PAGES.forEachIndexed { i, title ->
                NavigationBarItem(
                    selected = i == selectedPage,
                    onClick = { onPageChange(i) },
                    icon = { Icon(SETTINGS_PAGE_ICONS[i], contentDescription = title) },
                    label = {
                        Text(
                            title,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            softWrap = false,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    },
                )
            }
        }
    }
}

/** Arma un icono de 24x24 a partir del trazo de un icono Material. */
private fun settingsIcon(name: String, path: String): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).addPath(pathData = addPathNodes(path), fill = SolidColor(Color.Black)).build()

/** Iconos de las secciones de Configuración, en el mismo orden que [SETTINGS_PAGES]: campana, teléfono, paleta e información. */
private val SETTINGS_PAGE_ICONS: List<ImageVector> by lazy {
    listOf(
        settingsIcon(
            "Notifications",
            "M12,22c1.1,0 2,-0.9 2,-2h-4c0,1.1 0.89,2 2,2zM18,16v-5c0,-3.07 -1.64,-5.64 -4.5,-6.32V4c0,-0.83 -0.67,-1.5 -1.5,-1.5s-1.5,0.67 -1.5,1.5v0.68C7.63,5.36 6,7.92 6,11v5l-2,2v1h16v-1l-2,-2z"
        ),
        settingsIcon(
            "Smartphone",
            "M17,1.01L7,1c-1.1,0 -2,0.9 -2,2v18c0,1.1 0.9,2 2,2h10c1.1,0 2,-0.9 2,-2V3c0,-1.1 -0.9,-1.99 -2,-1.99zM17,19H7V5h10v14z"
        ),
        settingsIcon(
            "Palette",
            "M12,3c-4.97,0 -9,4.03 -9,9s4.03,9 9,9c0.83,0 1.5,-0.67 1.5,-1.5 0,-0.39 -0.15,-0.74 -0.39,-1.01 -0.23,-0.26 -0.38,-0.61 -0.38,-0.99 0,-0.83 0.67,-1.5 1.5,-1.5H16c2.76,0 5,-2.24 5,-5 0,-4.42 -4.03,-8 -9,-8zM6.5,12c-0.83,0 -1.5,-0.67 -1.5,-1.5S5.67,9 6.5,9 8,9.67 8,10.5 7.33,12 6.5,12zM9.5,8C8.67,8 8,7.33 8,6.5S8.67,5 9.5,5s1.5,0.67 1.5,1.5S10.33,8 9.5,8zM14.5,8c-0.83,0 -1.5,-0.67 -1.5,-1.5S13.67,5 14.5,5s1.5,0.67 1.5,1.5S15.33,8 14.5,8zM17.5,12c-0.83,0 -1.5,-0.67 -1.5,-1.5S16.67,9 17.5,9s1.5,0.67 1.5,1.5S18.33,12 17.5,12z"
        ),
        settingsIcon(
            "Info",
            "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM13,17h-2v-6h2v6zM13,9h-2L11,7h2v2z"
        ),
    )
}
