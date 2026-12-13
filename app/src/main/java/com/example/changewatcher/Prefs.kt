package com.example.changewatcher

import android.content.Context

/*
 * Prefs.kt
 *
 * Configuración y estado persistente de la app.
 *
 * Todo se guarda en SharedPreferences (archivo "watcher"), así que sobrevive
 * al cierre de la app y al reinicio del teléfono. Lo usan tanto la pantalla
 * principal (MainActivity) como el trabajo en segundo plano (CheckWorker).
 */

/** Única página que la app revisa: la lista de avisos meteorológicos. */
const val PAGE_URL = "https://www.meteorologia.gov.py/avisos/"

/** Segunda página, opcional: los boletines meteorológicos especiales (se revisa solo si el usuario lo activa). */
const val BULLETIN_URL = "https://www.meteorologia.gov.py/boletin-especial/"

/**
 * Texto con el que empieza el contenido de un boletín especial ("Evento meteorológico previsto: ...").
 * El título de la página y el menú también nombran los boletines, por eso se busca esta frase y no el título.
 * Si no aparece en la página, se considera que no hay ningún boletín.
 */
const val BULLETIN_FROM = "Evento meteorológico previsto"

/** Repositorio del proyecto en GitHub; se abre desde la pantalla de Configuración. */
const val REPO_URL = "https://github.com/CJ-518/clima-paraguay"

/**
 * Texto con el que empieza la parte del aviso que se guarda.
 * Si esta frase no aparece en la página, se considera que no hay ningún aviso activo.
 */
const val SAVE_FROM = "Detalle de Aviso Meteorologico"

/**
 * Texto con el que termina la parte guardada. Termina al final de la línea
 * (o párrafo) que contiene esta etiqueta, porque ahí se listan los departamentos afectados.
 */
const val SAVE_UNTIL = "Departamentos afectados"

/**
 * Frase que la página muestra cuando NO hay ningún aviso vigente. Esa página conserva el título
 * [SAVE_FROM], el menú y el pie de página, por lo que el título solo no basta para saber que hay un aviso:
 * si esta frase aparece, se considera que no hay aviso y no se guarda nada.
 */
const val NO_ALERT_TEXT = "No hay aviso meteorológico vigente"

/** Una sección de la pantalla principal que se puede ordenar. */
/** [label] es el nombre corto (botón inferior y lista de Configuración); [title] es el título de la pantalla. */
data class ScreenSection(val id: String, val label: String, val title: String)

/** Secciones de la pantalla principal y su orden por defecto. */
object Sections {
    val all: List<ScreenSection> = listOf(
        ScreenSection("alerts", "Avisos", "Avisos meteorológicos"),
        ScreenSection("bulletin", "Boletín", "Boletín especial"),
        ScreenSection("forecast", "Pronóstico", "Pronóstico y comentarios"),
    )

    /** Orden por defecto (el de [all]). */
    val DEFAULT: List<String> = all.map { it.id }

    /** Deja solo ids conocidos y sin repetir, en el orden dado, y añade al final los que falten. */
    fun normalize(saved: List<String>): List<String> {
        val known = saved.filter { it in DEFAULT }.distinct()
        return known + DEFAULT.filter { it !in known }
    }

    fun label(id: String): String = all.firstOrNull { it.id == id }?.label ?: id

    fun title(id: String): String = all.firstOrNull { it.id == id }?.title ?: id
}

/**
 * Ajustes que elige el usuario.
 *
 * @param departments ids de los departamentos a vigilar (ver [Departments]).
 * @param intervalMinutes cada cuántos minutos se revisa la página (WorkManager exige mínimo 15).
 * @param enabled true si el monitoreo periódico está activado.
 * @param watchBulletins true si, además de los avisos, se revisa la página de boletines especiales.
 * @param showForecast true si se muestra en la pantalla principal el pronóstico de las ciudades elegidas.
 * @param forecastCities nombres de las ciudades del pronóstico (ver [ForecastParser.CITIES]).
 * @param showComment true si se muestra el último comentario de «Palabras del Meteorólogo».
 * @param sectionOrder orden de los botones de la barra inferior (ids de [Sections]).
 */
data class WatchConfig(
    val departments: Set<String> = emptySet(),
    val intervalMinutes: Long = 15,
    val enabled: Boolean = false,
    val watchBulletins: Boolean = false,
    val showForecast: Boolean = true,
    val forecastCities: Set<String> = setOf(ForecastParser.DEFAULT_CITY),
    val showComment: Boolean = true,
    val sectionOrder: List<String> = Sections.DEFAULT,
)

/**
 * Lectura y escritura de ajustes y estado usando SharedPreferences.
 * Además de la configuración, guarda datos de seguimiento: el último aviso
 * guardado, el último notificado, el estado de la última revisión y el último texto guardado.
 */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("watcher", Context.MODE_PRIVATE)

    /** Lee la configuración guardada; si no hay nada, devuelve los valores por defecto. */
    fun load() = WatchConfig(
        departments = (sp.getStringSet("departments", emptySet()) ?: emptySet()).toSet(),
        intervalMinutes = sp.getLong("interval", 15),
        enabled = sp.getBoolean("enabled", false),
        watchBulletins = sp.getBoolean("watchBulletins", false),
        showForecast = sp.getBoolean("showForecast", true),
        forecastCities = (sp.getStringSet("forecastCities", null) ?: setOf(ForecastParser.DEFAULT_CITY)).toSet(),
        showComment = sp.getBoolean("showComment", true),
        sectionOrder = Sections.normalize(
            (sp.getString("sectionOrder", "") ?: "").split(',').filter { it.isNotBlank() }),
    )

    /**
     * Guarda la configuración. Se copia el conjunto de departamentos en un HashSet nuevo
     * porque SharedPreferences no debe recibir el mismo objeto que se modificó antes.
     */
    fun save(c: WatchConfig) {
        sp.edit()
            .putStringSet("departments", HashSet(c.departments))
            .putLong("interval", c.intervalMinutes)
            .putBoolean("enabled", c.enabled)
            .putBoolean("watchBulletins", c.watchBulletins)
            .putBoolean("showForecast", c.showForecast)
            .putStringSet("forecastCities", HashSet(c.forecastCities))
            .putBoolean("showComment", c.showComment)
            .putString("sectionOrder", Sections.normalize(c.sectionOrder).joinToString(","))
            .apply()
    }

    /** Lee los ajustes de apariencia; por defecto, colores del teléfono y modo del sistema. */
    fun loadTheme() = ThemeSettings(
        dynamic = sp.getBoolean("themeDynamic", true),
        accent = sp.getString("themeAccent", ACCENTS[0].id) ?: ACCENTS[0].id,
        mode = runCatching { ThemeMode.valueOf(sp.getString("themeMode", "SYSTEM") ?: "SYSTEM") }
            .getOrDefault(ThemeMode.SYSTEM),
    )

    /** Guarda los ajustes de apariencia. */
    fun saveTheme(t: ThemeSettings) {
        sp.edit()
            .putBoolean("themeDynamic", t.dynamic)
            .putString("themeAccent", t.accent)
            .putString("themeMode", t.mode.name)
            .apply()
    }

    /**
     * Huella (hash) del último aviso guardado, mencione o no los departamentos elegidos.
     * Permite guardar solo cuando el aviso es nuevo o cambió, y no en cada revisión.
     * Queda vacía cuando la página no tiene aviso, para que uno futuro vuelva a guardarse.
     */
    var lastAlertHash: String
        get() = sp.getString("lastAlertHash", "") ?: ""
        set(v) = sp.edit().putString("lastAlertHash", v).apply()

    /**
     * Huella (hash) del último aviso que coincidió con los departamentos elegidos y se notificó
     * (o se mostró con la app abierta). Evita notificar dos veces el mismo aviso.
     * Queda vacía cuando el aviso actual no coincide, para que uno futuro vuelva a notificar.
     */
    var lastNotifiedHash: String
        get() = sp.getString("lastNotifiedHash", "") ?: ""
        set(v) = sp.edit().putString("lastNotifiedHash", v).apply()

    /**
     * Mensaje con el resultado de la última revisión.
     * Al guardarlo también se anota la hora (ver [lastCheckMillis]), salvo que la revisión haya fallado,
     * porque una revisión fallida no cuenta como actualización.
     */
    var lastStatus: String
        get() = sp.getString("lastStatus", "Aún no se hizo ninguna revisión") ?: "Aún no se hizo ninguna revisión"
        set(v) {
            val editor = sp.edit().putString("lastStatus", v)
            if (!v.contains("falló")) editor.putLong("lastCheckMillis", System.currentTimeMillis())
            editor.apply()
        }

    /** Fecha y hora (en milisegundos) de la última revisión que terminó bien; 0 si todavía no hubo ninguna. */
    val lastCheckMillis: Long
        get() = sp.getLong("lastCheckMillis", 0L)

    /**
     * Versión nueva de la app (por ejemplo "1.6") de la que ya se avisó al usuario al abrir la app.
     * Sirve para avisar una sola vez por versión: si el usuario ignora el aviso, no se repite.
     */
    var notifiedUpdateVersion: String
        get() = sp.getString("notifiedUpdateVersion", "") ?: ""
        set(v) = sp.edit().putString("notifiedUpdateVersion", v).apply()

    /** Nombre del archivo del último aviso guardado (vacío si todavía no hay ninguno). */
    var lastSnapshot: String
        get() = sp.getString("lastSnapshot", "") ?: ""
        set(v) = sp.edit().putString("lastSnapshot", v).apply()

    /**
     * Huella (hash) del último boletín especial guardado. Permite guardar y notificar solo cuando el boletín
     * es nuevo o cambió. Queda vacía cuando la página no tiene boletín o se activa la opción de nuevo.
     */
    var lastBulletinHash: String
        get() = sp.getString("lastBulletinHash", "") ?: ""
        set(v) = sp.edit().putString("lastBulletinHash", v).apply()

    /** Nombre del archivo del último boletín especial guardado (vacío si todavía no hay ninguno). */
    var lastBulletin: String
        get() = sp.getString("lastBulletin", "") ?: ""
        set(v) = sp.edit().putString("lastBulletin", v).apply()

    /** Nombre del archivo de la imagen del último boletín especial guardado (vacío si el boletín no tiene imagen). */
    var lastBulletinImage: String
        get() = sp.getString("lastBulletinImage", "") ?: ""
        set(v) = sp.edit().putString("lastBulletinImage", v).apply()

    /** Dirección de la que se descargó la imagen del boletín guardada (para detectar si la página la cambió). */
    var lastBulletinImageUrl: String
        get() = sp.getString("lastBulletinImageUrl", "") ?: ""
        set(v) = sp.edit().putString("lastBulletinImageUrl", v).apply()

    /** Dirección de la página de donde se tomó el último aviso guardado. */
    var lastSnapshotUrl: String
        get() = sp.getString("lastSnapshotUrl", "") ?: ""
        set(v) = sp.edit().putString("lastSnapshotUrl", v).apply()

    /** Nombre del archivo de la imagen del último aviso guardado (vacío si el aviso no tiene imagen). */
    var lastImage: String
        get() = sp.getString("lastImage", "") ?: ""
        set(v) = sp.edit().putString("lastImage", v).apply()

    /**
     * Dirección de la que se descargó la imagen guardada. Sirve para saber si la imagen de la página
     * cambió (aunque el texto del aviso sea el mismo) y para no descargarla de nuevo en cada revisión.
     */
    var lastImageUrl: String
        get() = sp.getString("lastImageUrl", "") ?: ""
        set(v) = sp.edit().putString("lastImageUrl", v).apply()

    /** Último pronóstico guardado, en el formato de [ForecastParser.serialize] (todas las ciudades de la página). */
    var lastForecast: String
        get() = sp.getString("lastForecast", "") ?: ""
        set(v) = sp.edit().putString("lastForecast", v).apply()

    /** Último comentario de «Palabras del Meteorólogo» guardado, en el formato de [ForecastParser.serialize]. */
    var lastComment: String
        get() = sp.getString("lastComment", "") ?: ""
        set(v) = sp.edit().putString("lastComment", v).apply()
}
