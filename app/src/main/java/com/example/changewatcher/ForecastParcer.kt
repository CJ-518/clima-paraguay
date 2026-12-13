package com.example.changewatcher

import android.content.Context
import java.io.File
import java.net.URL

/*
 * ForecastParser.kt
 *
 * Lee dos páginas de la DMH y guarda el resultado en un formato de texto simple:
 *  - Pronóstico (FORECAST_URL): ciudades con tres días de pronóstico (icono, descripción, mínima y máxima).
 *  - Palabras del Meteorólogo (METCOMMENT_URL): el comentario más reciente (título, texto, autor y fecha).
 *
 * Igual que el resto de la app, trabaja sobre el texto que deja [SnapshotStore.htmlToText]; los iconos del
 * clima (<img> con "weather-icons/") se convierten antes en una marca de texto para saber a qué día pertenecen.
 *
 * Formato guardado del pronóstico (una línea por dato, campos separados por "|"):
 *   C|Ciudad|fecha de actualización
 *   D|Día y fecha|icono.png|mínima|máxima|descripción
 */

/** Página del pronóstico extendido (hoy y los dos días siguientes, por ciudad). */
const val FORECAST_URL = "https://www.meteorologia.gov.py/pronostico/"

/** Página de las palabras del meteorólogo (comentarios del pronosticador). */
const val METCOMMENT_URL = "https://www.meteorologia.gov.py/metcoment/"

/** Un día del pronóstico de una ciudad. */
data class ForecastDay(
    val label: String,   // "Sábado 12 Diciembre 2026"
    val icon: String,    // nombre del archivo del icono ("chaparron.png"); vacío si no hay
    val min: String,     // "22"
    val max: String,     // "33"
    val description: String,
)

/** Pronóstico de una ciudad. */
data class CityForecast(
    val city: String,
    val updated: String, // "12/12/2026 05:26 am"
    val days: List<ForecastDay>,
)

/** Comentario del meteorólogo. */
data class MetComment(
    val title: String,
    val body: String,
    val author: String,
    val published: String, // "12/12/2026 a las 06:13am"
)

object ForecastParser {

    /** Ciudades que muestra la página de pronóstico, en el orden de la página (id = nombre sin acentos). */
    val CITIES: List<String> = listOf(
        "Concepción", "San Pedro", "Caacupé", "Villarrica", "Coronel Oviedo", "Caazapá", "Encarnación",
        "San Juan Bautista", "Paraguarí", "Ciudad del Este", "Asunción", "Pilar", "Pedro Juan Caballero",
        "Salto del Guairá", "Pozo Colorado", "Fuerte Olimpo", "Mariscal José Félix Estigarribia",
    )

    /** Ciudad que se muestra por defecto (la del enlace #asuncion). */
    const val DEFAULT_CITY = "Asunción"

    private const val ICON_TOKEN = "@@WI:"
    private val ICON_TAG_REGEX = Regex("(?is)<img\\b[^>]*weather-icons/([A-Za-z0-9_\\-]+\\.png)[^>]*>")
    private val DAY_REGEX = Regex(
        "^(lunes|martes|miercoles|jueves|viernes|sabado|domingo)\\s+\\d{1,2}\\s+\\p{L}+\\s+\\d{4}$"
    )
    private val MIN_REGEX = Regex("minima\\D{0,6}(-?\\d+)")
    private val MAX_REGEX = Regex("maxima\\D{0,6}(-?\\d+)")
    private val UPDATED_REGEX = Regex("(?i)actualizado\\s+el\\s*(.*)$")

    // ------------------------------------------------------------------------------------------
    // Pronóstico
    // ------------------------------------------------------------------------------------------

    /** Convierte el HTML de la página de pronóstico en la lista de ciudades con sus días. Vacía si no se reconoce nada. */
    fun parseForecast(html: String): List<CityForecast> {
        // Cada icono del clima pasa a ser una línea "@@WI:nombre.png@@" para conservar su posición
        val marked = html.replace(ICON_TAG_REGEX) { m -> "\n$ICON_TOKEN${m.groupValues[1]}@@\n" }
        val lines = SnapshotStore.htmlToText(marked).lines().map { it.trim() }.filter { it.isNotEmpty() }

        val cities = ArrayList<CityForecast>()
        var city: String? = null
        var updated = ""
        var days = ArrayList<ForecastDay>()
        var dayLabel: String? = null
        var dayIcon = ""
        var pendingIcon = ""
        val dayLines = ArrayList<String>()
        var prevLine = ""

        fun closeDay() {
            val label = dayLabel ?: return
            val joined = dayLines.joinToString("\n")
            val folded = SnapshotStore.fold(joined)
            val minAt = folded.indexOf("minima")
            val desc = (if (minAt >= 0) joined.substring(0, minAt) else joined)
                .replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
            val flat = folded.replace('\n', ' ')
            val min = MIN_REGEX.find(flat)?.groupValues?.get(1) ?: ""
            val max = MAX_REGEX.find(flat)?.groupValues?.get(1) ?: ""
            days.add(ForecastDay(label, dayIcon, min, max, desc))
            dayLabel = null
            dayLines.clear()
        }

        fun closeCity() {
            closeDay()
            val c = city
            if (c != null && days.isNotEmpty()) cities.add(CityForecast(c, updated, days.toList()))
            days = ArrayList()
            city = null
        }

        for (line in lines) {
            val iconMatch = Regex("^$ICON_TOKEN(.+)@@$").find(line)
            if (iconMatch != null) {
                pendingIcon = iconMatch.groupValues[1]
                continue
            }
            val folded = SnapshotStore.fold(line)

            // Inicio de ciudad: "Asunción actualizado el 12/12/2026 05:26 am" (o el nombre en la línea anterior)
            val upd = UPDATED_REGEX.find(line)
            if (upd != null) {
                closeCity()
                val before = line.substring(0, upd.range.first).trim()
                city = before.ifEmpty { prevLine }
                updated = upd.groupValues[1].trim()
                pendingIcon = ""
                continue
            }

            if (city != null) {
                if (DAY_REGEX.matches(folded)) {
                    closeDay()
                    dayLabel = line
                    dayIcon = pendingIcon
                    pendingIcon = ""
                    continue
                }
                // Fin del bloque de pronósticos: pie de página
                if (folded == "inicio" || folded.startsWith("centro meteorologico nacional")) {
                    closeCity()
                    continue
                }
                if (dayLabel != null) dayLines.add(line)
            }
            prevLine = line
        }
        closeCity()
        return cities
    }

    /** Busca [name] entre las ciudades leídas, sin distinguir mayúsculas ni acentos. */
    fun find(cities: List<CityForecast>, name: String): CityForecast? {
        val key = SnapshotStore.fold(name.trim())
        return cities.firstOrNull { SnapshotStore.fold(it.city.trim()) == key }
    }

    /** Pasa los pronósticos al formato de texto que se guarda (ver el encabezado de este archivo). */
    fun serialize(cities: List<CityForecast>): String = buildString {
        for (c in cities) {
            append("C|").append(clean(c.city)).append('|').append(clean(c.updated)).append('\n')
            for (d in c.days) {
                append("D|").append(clean(d.label)).append('|').append(clean(d.icon)).append('|')
                    .append(clean(d.min)).append('|').append(clean(d.max)).append('|')
                    .append(clean(d.description)).append('\n')
            }
        }
    }.trimEnd()

    /** Lee el texto guardado por [serialize]. Las líneas mal formadas se ignoran. */
    fun deserialize(text: String): List<CityForecast> {
        val out = ArrayList<CityForecast>()
        var city: String? = null
        var updated = ""
        var days = ArrayList<ForecastDay>()
        fun flush() {
            val c = city
            if (c != null && days.isNotEmpty()) out.add(CityForecast(c, updated, days.toList()))
            days = ArrayList()
        }
        for (line in text.lines()) {
            val p = line.split('|', limit = 6)
            when {
                p[0] == "C" && p.size >= 3 -> {
                    flush()
                    city = p[1]
                    updated = p[2]
                }

                p[0] == "D" && p.size >= 6 -> days.add(ForecastDay(p[1], p[2], p[3], p[4], p[5]))
            }
        }
        flush()
        return out
    }

    private fun clean(s: String) = s.replace('|', '/').replace('\n', ' ').trim()

    // ------------------------------------------------------------------------------------------
    // Palabras del Meteorólogo
    // ------------------------------------------------------------------------------------------

    /**
     * Devuelve el comentario más reciente de la página (el primero), o null si no se reconoce ninguno.
     * Cada comentario es: título, uno o más párrafos, una imagen del autor, el nombre del autor y la línea
     * "PUBLICADO dd/mm/aaaa a las hh:mmam". La página los lista del más nuevo al más viejo.
     */
    fun parseLatestComment(html: String): MetComment? {
        // La página trae guiones suaves (U+00AD) dentro de las palabras ("paí\u00ADs"); se quitan
        val lines =
            SnapshotStore.htmlToText(html).replace("\u00AD", "").lines().map { it.trim() }.filter { it.isNotEmpty() }
        // El contenido empieza después del título de la página
        val start = lines.indexOfFirst { SnapshotStore.fold(it) == "palabras del meteorologo" }
        if (start < 0) return null
        val publishedIdx = (start + 1 until lines.size).firstOrNull {
            SnapshotStore.fold(lines[it]).startsWith("publicado")
        } ?: return null
        // Entre el título de la página y "PUBLICADO": título del comentario, párrafos y, al final, el autor
        val block = lines.subList(start + 1, publishedIdx)
        if (block.size < 3) return null
        val author = block.last()
        val title = block.first()
        val body = block.subList(1, block.size - 1).joinToString("\n\n")
        val published = lines[publishedIdx].replace(Regex("(?i)^publicado\\s*"), "").trim()
        return MetComment(title, body, author, published)
    }

    /** Guarda el comentario como texto: título, autor, fecha y cuerpo (separados por líneas "@@"). */
    fun serialize(c: MetComment): String =
        listOf(c.title, c.author, c.published, c.body).joinToString("\n@@\n")

    /** Lee el texto guardado por [serialize] de un comentario; null si está incompleto. */
    fun deserializeComment(text: String): MetComment? {
        val parts = text.split("\n@@\n", limit = 4)
        if (parts.size < 4) return null
        return MetComment(parts[0], parts[3], parts[1], parts[2])
    }

    // ------------------------------------------------------------------------------------------
    // Iconos del clima (se descargan una vez y quedan en el teléfono)
    // ------------------------------------------------------------------------------------------

    private const val ICON_BASE = "https://www.meteorologia.gov.py/wp-content/themes/dmh/assets/images/weather-icons/"

    private fun iconDir(ctx: Context): File = File(ctx.filesDir, "weather-icons").apply { mkdirs() }

    /** Devuelve el archivo del icono si ya está descargado (el nombre se valida para no salir de la carpeta). */
    fun iconFile(ctx: Context, name: String): File? {
        if (!name.matches(Regex("[A-Za-z0-9_\\-]+\\.png"))) return null
        val f = File(iconDir(ctx), name)
        return if (f.exists()) f else null
    }

    /** Descarga el icono si todavía no está guardado. Devuelve true si queda disponible. Debe llamarse fuera del hilo principal. */
    fun ensureIcon(ctx: Context, name: String): Boolean {
        if (!name.matches(Regex("[A-Za-z0-9_\\-]+\\.png"))) return false
        if (iconFile(ctx, name) != null) return true
        return runCatching {
            val conn = URL(ICON_BASE + name).openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("User-Agent", "AvisosMeteorologicos/1.0")
            try {
                if (conn.responseCode !in 200..299) return@runCatching false
                val bytes = conn.inputStream.use { it.readBytes() }
                if (bytes.size > 500_000) return@runCatching false
                File(iconDir(ctx), name).writeBytes(bytes)
                true
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(false)
    }
}
