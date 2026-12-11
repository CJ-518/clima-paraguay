package com.example.changewatcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import androidx.core.text.HtmlCompat
import java.io.File
import java.net.URL
import java.text.Normalizer

/*
 * SnapshotStore.kt
 *
 * Utilidades para trabajar con el texto de los avisos:
 *  - convertir el HTML de la página en texto plano,
 *  - normalizar texto (minúsculas y sin acentos) para comparar,
 *  - recortar solo la parte del aviso que interesa,
 *  - guardar y leer el último aviso en el almacenamiento privado de la app,
 *  - encontrar en el HTML la imagen del aviso, guardarla y leerla.
 */

/**
 * Guarda el texto del aviso como archivo en el almacenamiento privado de la app
 * y ofrece las funciones de procesamiento de texto. Solo se conserva el último aviso.
 */
object SnapshotStore {
    /** Subcarpeta de filesDir donde se guardan los avisos. */
    private const val DIR = "snapshots"

    /** Límite de caracteres por archivo, para no llenar el almacenamiento con una página enorme. */
    private const val MAX_CHARS = 3_000_000

    /** Prefijo de los archivos de boletines especiales dentro de la carpeta de avisos. */
    private const val BULLETIN_PREFIX = "b_"

    /** Subcarpeta de filesDir donde se guardan las imágenes (la del aviso y, con prefijo "b_", la del boletín). */
    private const val IMAGE_DIR = "images"

    /** Marca temporal que se pone en lugar de cada <img> para saber en qué parte del texto estaba. */
    private const val IMG_TOKEN = "@@IMG"

    private val IMG_TOKEN_REGEX = Regex("@@IMG(\\d+)@@")
    private val IMG_TAG_REGEX = Regex("(?is)<img\\b[^>]*>")
    private val ATTR_REGEX =
        Regex("(?is)([a-zA-Z_:][-a-zA-Z0-9_:.]*)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))")

    /** Palabras que indican que la imagen es un adorno de la página (logos, iconos, redes sociales…) y no el aviso. */
    private val JUNK_WORDS = listOf(
        "logo", "icon", "favicon", "sprite", "avatar", "spinner", "loading", "blank", "pixel",
        "tracking", "facebook", "twitter", "instagram", "youtube", "whatsapp", "telegram", "tiktok",
        "flag", "bandera", "europe",
    )

    /** Extensiones de archivo que pueden ser el cartel del boletín (imagen o PDF). */
    private val MEDIA_EXT = setOf("png", "jpg", "jpeg", "webp", "gif", "pdf")

    /** Etiquetas que pueden apuntar al cartel del boletín: enlaces y objetos incrustados. */
    private val MEDIA_TAG_REGEX = Regex("(?is)<(?:a|embed|object|iframe)\\b[^>]*>")

    /** Pie de página del sitio: una línea "Inicio" o "Centro Meteorológico Nacional" (todo lo de ahí en adelante no es del boletín). */
    private val FOOTER_REGEX = Regex("\\n(?:inicio\\n|centro meteorologico nacional)")

    /** Palabras que sugieren que la imagen es la del aviso (mapa de zonas afectadas, aviso, alerta…). */
    private val LIKELY_REGEX = Regex("aviso|alerta|warning|mapa|map|pronostic|zona|region")

    /** Devuelve la carpeta de avisos, creándola si todavía no existe. */
    private fun dir(ctx: Context): File = File(ctx.filesDir, DIR).apply { mkdirs() }

    /**
     * Guarda [text] como texto plano y devuelve el nombre del archivo.
     * El nombre es la hora actual en milisegundos + ".txt", por lo que también sirve como fecha de guardado
     * (ver [savedAt]). Después de escribir, borra todos los avisos anteriores: solo queda el más nuevo.
     */
    fun saveText(ctx: Context, text: String): String {
        val name = "${System.currentTimeMillis()}.txt"
        val content = if (text.length > MAX_CHARS) text.substring(0, MAX_CHARS) else text
        File(dir(ctx), name).writeText(content)
        // Solo se borran los avisos anteriores; el boletín especial (prefijo "b_") se guarda aparte
        dir(ctx).listFiles()?.forEach { f ->
            if (f.name != name && !f.name.startsWith(BULLETIN_PREFIX)) f.delete()
        }
        return name
    }

    /**
     * Guarda el texto de un boletín especial y devuelve el nombre del archivo ("b_" + hora + ".txt").
     * Después de escribir, borra los boletines anteriores: solo queda el más nuevo. No toca el aviso guardado.
     */
    fun saveBulletin(ctx: Context, text: String): String {
        val name = "$BULLETIN_PREFIX${System.currentTimeMillis()}.txt"
        File(dir(ctx), name).writeText(if (text.length > MAX_CHARS) text.substring(0, MAX_CHARS) else text)
        dir(ctx).listFiles()?.forEach { f ->
            if (f.name != name && f.name.startsWith(BULLETIN_PREFIX)) f.delete()
        }
        return name
    }

    /** Borra el boletín especial guardado (cuando la página ya no tiene ninguno). */
    fun clearBulletin(ctx: Context) {
        dir(ctx).listFiles()?.forEach { f -> if (f.name.startsWith(BULLETIN_PREFIX)) f.delete() }
    }

    /**
     * Recorta de [text] (la página de boletines ya convertida a texto) solo el boletín: desde la línea
     * "Evento meteorológico previsto: ..." hasta antes del pie de página (la lista que empieza en "Inicio"
     * o la dirección del Centro Meteorológico). Se descartan las líneas que son solo el nombre de un archivo
     * (el enlace al PDF). Devuelve "" si la página no tiene boletín.
     */
    fun bulletinSection(text: String): String {
        val lines = text.lines()
        val marker = fold(BULLETIN_FROM.trim())
        val startIdx = lines.indexOfFirst { fold(it).contains(marker) }
        if (startIdx < 0) return ""
        val fileNameLine = Regex("^[A-Za-z0-9_.\\-]+$")
        val out = ArrayList<String>()
        for (i in startIdx until lines.size) {
            val line = lines[i].trim()
            val f = fold(line)
            if (i > startIdx && (f == "inicio" || f.startsWith("centro meteorologico nacional"))) break
            if (line.isEmpty()) continue
            if (fileNameLine.matches(line) && (line.contains('_') || line.contains('.'))) continue
            out.add(line)
        }
        return out.joinToString("\n").take(6_000).trim()
    }

    /**
     * Devuelve el archivo guardado con ese nombre, o null si no existe
     * (por ejemplo, porque lo reemplazó un aviso más reciente).
     * Rechaza nombres vacíos o con "/", "\" o ".." para que nadie pueda salir de la carpeta de avisos.
     */
    fun file(ctx: Context, name: String): File? {
        if (name.isBlank() || name.contains('/') || name.contains('\\') || name.contains("..")) return null
        val f = File(dir(ctx), name)
        return if (f.exists()) f else null
    }

    /** Momento en que se guardó el aviso (milisegundos desde 1970), leído del nombre del archivo. Null si el nombre no es válido. */
    fun savedAt(name: String): Long? = name.removePrefix(BULLETIN_PREFIX).substringBefore('.').toLongOrNull()

    /** Quita del HTML los bloques que no son contenido visible (script, style, noscript, head, svg) y los comentarios. */
    private fun stripNonContent(html: String): String = html
        .replace(Regex("(?is)<(script|style|noscript|head|svg)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?is)<!--.*?-->"), " ")

    /**
     * Convierte HTML en texto plano legible, en cuatro pasos:
     * 1. Elimina bloques que no son contenido visible (script, style, noscript, head, svg) y los comentarios HTML.
     * 2. Agrega un salto de línea después de las etiquetas de bloque (p, div, li, tr, títulos, etc.)
     *    para que cada bloque quede en su propia línea.
     * 3. Deja que HtmlCompat quite las etiquetas y decodifique entidades como &amp; o &aacute;.
     * 4. Limpia el resultado: quita caracteres de relleno, recorta cada línea y descarta las vacías.
     */
    fun htmlToText(html: String): String {
        val cleaned = stripNonContent(html)
            // se conserva la etiqueta y se añade un salto de línea después de los elementos de bloque
            .replace(Regex("(?i)<br\\s*/?>|</(p|div|li|tr|h[1-6]|section|article|ul|ol|table)>"), "\$0\n")
        val text = HtmlCompat.fromHtml(cleaned, HtmlCompat.FROM_HTML_MODE_LEGACY).toString()
        return text
            .replace("\uFFFC", "") // carácter de relleno que dejan las imágenes (U+FFFC)
            .replace('\u00A0', ' ') // espacio de no separación (U+00A0) convertido en espacio normal
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    /**
     * Pasa el texto a minúsculas y le quita los acentos (Ñ queda como n, é como e, etc.).
     * Sirve para comparar sin que importen mayúsculas ni tildes.
     *
     * Cada carácter se descompone (NFD) y se toma solo el primero, que es la letra base;
     * por eso el resultado tiene exactamente el mismo largo que el original, y las posiciones
     * encontradas en él valen también para el texto original (se usa para resaltar).
     */
    fun fold(s: String): String = buildString {
        for (c in s) append(Normalizer.normalize(c.toString(), Normalizer.Form.NFD)[0].lowercaseChar())
    }

    /** True si [marker] aparece en [text], sin distinguir mayúsculas ni acentos. */
    fun hasMarker(text: String, marker: String): Boolean = fold(text).contains(fold(marker.trim()))

    /**
     * Recorta de [text] solo la parte que empieza en [from] y termina al final de la línea que contiene [until].
     * Si esa línea solo trae la etiqueta (por ejemplo "Departamentos afectados:"), se incluye también
     * la línea siguiente, que es donde está la lista de departamentos.
     * La búsqueda ignora mayúsculas y acentos. Si [from] no se encuentra, devuelve el texto completo.
     * Si [until] no se encuentra, la parte recortada llega hasta el final del texto.
     */
    fun extractSection(text: String, from: String, until: String): String {
        if (from.isBlank() && until.isBlank()) return text
        val folded = fold(text)

        // Posición de inicio: donde aparece [from]
        var start = 0
        if (from.isNotBlank()) {
            val i = folded.indexOf(fold(from.trim()))
            if (i < 0) return text
            start = i
        }

        // Posición de fin: el final de la línea donde aparece [until] (buscando después de start)
        var end = text.length
        if (until.isNotBlank()) {
            val marker = fold(until.trim())
            val j = folded.indexOf(marker, start)
            if (j >= 0) {
                var eol = text.indexOf('\n', j)
                if (eol < 0) {
                    eol = text.length
                } else {
                    // Lo que queda en la línea después de la etiqueta, sin espacios ni ":"
                    val rest = text.substring(j + marker.length, eol).trim().trim(':').trim()
                    if (rest.isEmpty()) {
                        // La lista está en la línea de abajo: se amplía el final hasta ahí
                        val nextEol = text.indexOf('\n', eol + 1)
                        eol = if (nextEol < 0) text.length else nextEol
                    }
                }
                end = eol
            }
        }
        return text.substring(start, end).trim()
    }

    /**
     * Devuelve la parte "Departamentos afectados: ..." de un aviso guardado, desde la etiqueta hasta el final,
     * o null si esa etiqueta no está. Solo en esta parte se buscan los departamentos, para no confundirlos
     * con otras menciones en el resto del texto.
     */
    fun departmentsPart(section: String): String? {
        val i = fold(section).indexOf(fold(SAVE_UNTIL.trim()))
        return if (i < 0) null else section.substring(i)
    }

    // ------------------------------------------------------------------------------------------
    // Imagen del aviso
    // ------------------------------------------------------------------------------------------

    /**
     * Busca en el HTML de la página la imagen que acompaña al aviso y devuelve su dirección completa (http/https),
     * o null si no hay aviso o no se encontró ninguna imagen.
     *
     * Cada <img> se reemplaza por una marca de texto, se convierte la página a texto y se mira qué marcas
     * quedaron después del título del aviso ([SAVE_FROM]). Así se sabe qué imágenes pertenecen al aviso
     * y no al encabezado o al pie de la página.
     *
     * Orden de preferencia:
     *  1. la primera imagen después del título cuya dirección parezca de un aviso o mapa;
     *  2. la primera imagen válida después del título;
     *  3. una imagen de aviso o mapa que esté antes del título.
     * Los logos, iconos e imágenes diminutas se descartan.
     */
    fun findImageUrl(html: String, pageUrl: String, from: String = SAVE_FROM): String? {
        val urls = ArrayList<String?>()
        val marked = stripNonContent(html).replace(IMG_TAG_REGEX) { m ->
            urls.add(imageUrlFromTag(m.value, pageUrl))
            "\n$IMG_TOKEN${urls.size - 1}@@\n"
        }
        val text = htmlToText(marked)
        val markerAt = fold(text).indexOf(fold(from.trim()))
        if (markerAt < 0) return null

        val found = IMG_TOKEN_REGEX.findAll(text).mapNotNull { m ->
            val url = urls.getOrNull(m.groupValues[1].toInt()) ?: return@mapNotNull null
            m.range.first to url
        }.toList()
        val after = found.filter { it.first > markerAt }.map { it.second }
        val before = found.filter { it.first < markerAt }.map { it.second }

        return after.firstOrNull { LIKELY_REGEX.containsMatchIn(it.lowercase()) }
            ?: after.firstOrNull()
            ?: before.firstOrNull { LIKELY_REGEX.containsMatchIn(it.lowercase()) }
    }

    /**
     * Busca el cartel del boletín especial: la imagen (o el PDF) que la página muestra con el boletín.
     * Devuelve su dirección completa, o null si no hay.
     *
     * A diferencia de [findImageUrl], solo mira la zona del boletín: desde el texto [from] hasta el pie de página
     * (la lista que empieza en "Inicio" o la dirección del Centro Meteorológico). Así nunca toma una imagen del pie
     * (logos, banderas, auspiciantes). Además de las etiquetas <img>, entiende enlaces y objetos incrustados
     * que apunten a una imagen o a un PDF (el cartel puede estar publicado así).
     *
     * Orden de preferencia: imagen con nombre de boletín/aviso/mapa, cualquier otra imagen y, por último, un PDF.
     */
    fun findBulletinMediaUrl(html: String, pageUrl: String, from: String = BULLETIN_FROM): String? {
        val urls = ArrayList<String?>()
        var marked = stripNonContent(html).replace(IMG_TAG_REGEX) { m ->
            urls.add(imageUrlFromTag(m.value, pageUrl))
            "\n$IMG_TOKEN${urls.size - 1}@@\n"
        }
        marked = marked.replace(MEDIA_TAG_REGEX) { m ->
            val url = mediaUrlFromTag(m.value, pageUrl)
            if (url == null) {
                m.value
            } else {
                urls.add(url)
                "\n$IMG_TOKEN${urls.size - 1}@@\n" + m.value
            }
        }
        val text = htmlToText(marked)
        val folded = fold(text)
        val startAt = folded.indexOf(fold(from.trim()))
        if (startAt < 0) return null
        val endAt = FOOTER_REGEX.find(folded, startAt)?.range?.first ?: text.length

        val inRange = IMG_TOKEN_REGEX.findAll(text)
            .filter { it.range.first in (startAt + 1) until endAt }
            .mapNotNull { m -> urls.getOrNull(m.groupValues[1].toInt()) }
            .distinct()
            .toList()

        fun isPdf(u: String) = u.substringBefore('?').lowercase().endsWith(".pdf")
        val images = inRange.filter { !isPdf(it) }
        return images.firstOrNull { LIKELY_REGEX.containsMatchIn(it.lowercase()) || it.lowercase().contains("bolet") }
            ?: images.firstOrNull()
            ?: inRange.firstOrNull()
    }

    /**
     * Saca de una etiqueta <a>, <embed>, <object> o <iframe> la dirección completa de un archivo de imagen o PDF,
     * o null si apunta a otra cosa.
     */
    private fun mediaUrlFromTag(tag: String, pageUrl: String): String? {
        val attrs = HashMap<String, String>()
        for (m in ATTR_REGEX.findAll(tag)) {
            val value = m.groups[2]?.value ?: m.groups[3]?.value ?: m.groups[4]?.value ?: ""
            attrs[m.groupValues[1].lowercase()] = value
        }
        val raw = listOf("href", "src", "data").mapNotNull { attrs[it]?.trim() }.firstOrNull { it.isNotEmpty() }
            ?: return null
        val absolute = runCatching {
            URL(URL(pageUrl), raw.replace("&amp;", "&").replace(" ", "%20")).toString()
        }.getOrNull() ?: return null
        if (!absolute.startsWith("http://", true) && !absolute.startsWith("https://", true)) return null
        val ext = absolute.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase()
        if (ext !in MEDIA_EXT) return null
        val lower = absolute.lowercase()
        if (JUNK_WORDS.any { lower.contains(it) }) return null
        return absolute
    }

    /** True si los bytes son un archivo PDF (empiezan con "%PDF"). */
    fun isPdf(bytes: ByteArray): Boolean =
        bytes.size > 4 && bytes[0] == '%'.code.toByte() && bytes[1] == 'P'.code.toByte() &&
                bytes[2] == 'D'.code.toByte() && bytes[3] == 'F'.code.toByte()

    /**
     * Dibuja la primera página de un PDF como imagen PNG (fondo blanco, [width] píxeles de ancho)
     * y devuelve sus bytes, o null si el PDF no se pudo leer.
     */
    fun renderPdfFirstPage(ctx: Context, pdf: ByteArray, width: Int = 1600): ByteArray? {
        val tmp = File(ctx.cacheDir, "bulletin_tmp.pdf")
        return try {
            tmp.writeBytes(pdf)
            ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { renderer ->
                    if (renderer.pageCount == 0) return null
                    renderer.openPage(0).use { page ->
                        val height = (width.toFloat() * page.height / page.width).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val out = ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                        bmp.recycle()
                        out.toByteArray()
                    }
                }
            }
        } catch (e: Exception) {
            null
        } finally {
            tmp.delete()
        }
    }

    /**
     * Saca de una etiqueta <img> la dirección completa de la imagen, o null si no sirve
     * (sin dirección, imagen en base64, adorno de la página o tamaño diminuto).
     * Entiende imágenes con carga diferida (data-src, data-lazy-src, data-original) y srcset.
     */
    private fun imageUrlFromTag(tag: String, pageUrl: String): String? {
        val attrs = HashMap<String, String>()
        for (m in ATTR_REGEX.findAll(tag)) {
            val value = m.groups[2]?.value ?: m.groups[3]?.value ?: m.groups[4]?.value ?: ""
            attrs[m.groupValues[1].lowercase()] = value
        }
        // Imágenes diminutas (iconos, píxeles de seguimiento)
        val w = attrs["width"]?.filter { it.isDigit() }?.toIntOrNull()
        val h = attrs["height"]?.filter { it.isDigit() }?.toIntOrNull()
        if ((w != null && w in 1..64) || (h != null && h in 1..64)) return null

        var raw = listOf("data-src", "data-lazy-src", "data-original", "src")
            .mapNotNull { attrs[it]?.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("data:", ignoreCase = true) }
        if (raw == null) {
            // srcset: lista "dirección tamaño, dirección tamaño"; se toma la última, que suele ser la más grande
            val set = (attrs["srcset"] ?: attrs["data-srcset"])?.trim()
            raw = set?.split(',')?.lastOrNull()?.trim()?.substringBefore(' ')?.takeIf { it.isNotEmpty() }
        }
        if (raw == null) return null

        val absolute = runCatching {
            URL(URL(pageUrl), raw.replace("&amp;", "&").replace(" ", "%20")).toString()
        }.getOrNull() ?: return null
        if (!absolute.startsWith("http://", true) && !absolute.startsWith("https://", true)) return null

        val lower = absolute.lowercase()
        if (lower.substringBefore('?').endsWith(".svg")) return null
        if (JUNK_WORDS.any { lower.contains(it) }) return null
        return absolute
    }

    /** Devuelve la carpeta de imágenes, creándola si todavía no existe. */
    private fun imageDir(ctx: Context): File = File(ctx.filesDir, IMAGE_DIR).apply { mkdirs() }

    /**
     * Guarda los bytes de una imagen y devuelve el nombre del archivo, o null si no son una imagen válida.
     * Solo se conserva la imagen más reciente de cada tipo: las anteriores del mismo tipo se borran.
     * Con [bulletin] en true es la imagen del boletín especial (nombre con prefijo "b_"); con false, la del aviso.
     * Así la imagen del boletín y la del aviso conviven sin pisarse.
     */
    fun saveImage(ctx: Context, bytes: ByteArray, bulletin: Boolean = false): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val name = (if (bulletin) BULLETIN_PREFIX else "") + "${System.currentTimeMillis()}.img"
        File(imageDir(ctx), name).writeBytes(bytes)
        imageDir(ctx).listFiles()?.forEach { f ->
            if (f.name != name && f.name.startsWith(BULLETIN_PREFIX) == bulletin) f.delete()
        }
        return name
    }

    /** Devuelve el archivo de la imagen guardada con ese nombre, o null si no existe o el nombre no es seguro. */
    fun imageFile(ctx: Context, name: String): File? {
        if (name.isBlank() || name.contains('/') || name.contains('\\') || name.contains("..")) return null
        val f = File(imageDir(ctx), name)
        return if (f.exists()) f else null
    }

    /** Borra la imagen del aviso guardada (cuando el aviso nuevo no trae imagen, para no mostrar la de otro aviso). No toca la del boletín. */
    fun clearImages(ctx: Context) {
        imageDir(ctx).listFiles()?.forEach { f -> if (!f.name.startsWith(BULLETIN_PREFIX)) f.delete() }
    }

    /** Borra la imagen del boletín especial guardada. No toca la del aviso. */
    fun clearBulletinImages(ctx: Context) {
        imageDir(ctx).listFiles()?.forEach { f -> if (f.name.startsWith(BULLETIN_PREFIX)) f.delete() }
    }

    /**
     * Lee la imagen guardada reduciéndola si es muy grande (el lado mayor queda en [maxSide] píxeles o poco más),
     * para no gastar memoria de más. Devuelve null si el archivo no se puede leer.
     */
    fun decodeImage(file: File, maxSide: Int = 2048): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
