package com.example.inkwell

import android.net.Uri
import android.text.Html
import java.io.*
import java.net.URI
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.zip.*
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

data class Chapter(val title: String, val body: String)
data class Book(val title: String, val author: String, val chapters: List<Chapter>, val id: String = "urn:uuid:${UUID.randomUUID()}",
    val meta: Map<String, String> = emptyMap(), val cover: String = "", val images: Map<String, ByteArray> = emptyMap())
val extraFields = listOf("contributor", "publisher", "description", "subject", "date", "rights")

private fun esc(s: String) = s.filter { it == '\n' || it == '\t' || it >= ' ' }
    .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

private const val STYLE = "p{margin:0 0 .6em}.c{text-align:center}.r{text-align:right}.j{text-align:justify}.ind{text-indent:1.5em}.sc{font-variant:small-caps}" +
    ".lg{font-size:1.5em}small{font-size:.8em}mark{background:#ffe08a}p.drop::first-letter{float:left;font-size:3.2em;line-height:.85;padding-right:.08em;font-weight:bold}" +
    "blockquote{margin:1em 2em;font-style:italic}hr{margin:1.5em 30%}"

private fun page(title: String, body: String) =
    """<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>${esc(title)}</title><link rel="stylesheet" type="text/css" href="style.css"/></head><body>$body</body></html>"""

fun writeEpub(book: Book, out: OutputStream) = ZipOutputStream(out).use { zip ->
    fun put(name: String, text: String, stored: Boolean = false) {
        val bytes = text.toByteArray()
        val entry = ZipEntry(name)
        if (stored) {
            entry.method = ZipEntry.STORED
            entry.size = bytes.size.toLong()
            entry.crc = CRC32().apply { update(bytes) }.value
        }
        zip.putNextEntry(entry); zip.write(bytes); zip.closeEntry()
    }
    put("mimetype", "application/epub+zip", stored = true)
    put("META-INF/container.xml", """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
    put("OEBPS/style.css", STYLE)
    val used = book.images.filterKeys { n -> n == book.cover || book.chapters.any { "]($n)" in it.body } }
    used.forEach { (n, bytes) -> zip.putNextEntry(ZipEntry("OEBPS/$n")); zip.write(bytes); zip.closeEntry() }
    val pictures = used.keys.joinToString("") { n ->
        val type = when (n.substringAfterLast('.').lowercase()) { "png" -> "png"; "gif" -> "gif"; "webp" -> "webp"; else -> "jpeg" }
        """<item id="$n" href="$n" media-type="image/$type"${if (n == book.cover) " properties=\"cover-image\"" else ""}/>"""
    }
    val extras = extraFields.joinToString("") { k ->
        val v = book.meta[k].orEmpty()
        (if (k == "subject") v.split(",") else listOf(v)).filter { it.isNotBlank() }.joinToString("") { "<dc:$k>${esc(it.trim())}</dc:$k>" }
    } + if (book.cover in used) """<meta name="cover" content="${book.cover}"/>""" else ""
    val ids = book.chapters.indices.map { "c${it + 1}" }
    val manifest = ids.joinToString("") { """<item id="$it" href="$it.xhtml" media-type="application/xhtml+xml"/>""" }
    val spine = ids.joinToString("") { """<itemref idref="$it"/>""" }
    put("OEBPS/content.opf", """<?xml version="1.0" encoding="UTF-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">${esc(book.id)}</dc:identifier><dc:title>${esc(book.title.ifBlank { "Untitled" })}</dc:title><dc:creator>${esc(book.author)}</dc:creator><dc:language>${esc(book.meta["language"].orEmpty().ifBlank { "en" })}</dc:language>$extras<meta property="dcterms:modified">${Instant.now().truncatedTo(ChronoUnit.SECONDS)}</meta></metadata><manifest><item id="nav" href="nav.xhtml" properties="nav" media-type="application/xhtml+xml"/><item id="css" href="style.css" media-type="text/css"/>$manifest$pictures</manifest><spine>$spine</spine></package>""")
    val toc = book.chapters.mapIndexed { i, c -> """<li><a href="c${i + 1}.xhtml">${esc(c.title.replace(hidden, "").ifBlank { "Chapter ${i + 1}" }.replace("\n", " "))}</a></li>""" }.joinToString("")
    put("OEBPS/nav.xhtml", page("Contents", """<nav epub:type="toc"><h1>Contents</h1><ol>$toc</ol></nav>"""))
    book.chapters.forEachIndexed { i, c ->
        put("OEBPS/c${i + 1}.xhtml", page(c.title.replace(hidden, "").replace("\n", " "), titleHtml(esc(c.title)) + toHtml(esc(c.body))))
    }
}

fun save(book: Book, file: File) {
    val tmp = File(file.path + ".tmp")
    writeEpub(book, tmp.outputStream())
    check(tmp.renameTo(file)) { "Could not save" }
}

fun readEpub(file: File, light: Boolean = false): Book = ZipFile(file).use { zip ->
    fun text(path: String) = zip.getInputStream(zip.getEntry(path) ?: error("Missing $path")).readBytes().decodeToString()
    fun xml(path: String) = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(text(path).byteInputStream())
    fun org.w3c.dom.Document.all(tag: String) = getElementsByTagNameNS("*", tag).let { n -> (0 until n.length).map { n.item(it) as Element } }
    val opfPath = xml("META-INF/container.xml").all("rootfile").first().getAttribute("full-path")
    val opf = xml(opfPath)
    val items = opf.all("item").associateBy { it.getAttribute("id") }
    val base = URI("file:/$opfPath")
    val images = mutableMapOf<String, ByteArray>()
    fun image(from: URI, href: String): String? {
        val p = Uri.decode(from.resolve(href.replace(" ", "%20")).rawPath).removePrefix("/")
        val ext = p.substringAfterLast('.').lowercase()
        val entry = zip.getEntry(p) ?: return null
        if (ext !in listOf("jpg", "jpeg", "png", "gif", "webp")) return null
        return "img-${p.hashCode().toUInt()}.$ext".also { images[it] = zip.getInputStream(entry).readBytes() }
    }
    val coverId = opf.all("meta").firstOrNull { it.getAttribute("name") == "cover" }?.getAttribute("content")
    val coverItem = items.values.firstOrNull { "cover-image" in it.getAttribute("properties") } ?: items[coverId]
    val cover = coverItem?.let { image(base, it.getAttribute("href")) }.orEmpty()
    val chapters = if (light) emptyList<Chapter>() else opf.all("itemref").mapNotNull { ref ->
        val item = items[ref.getAttribute("idref")] ?: return@mapNotNull null
        if ("nav" in item.getAttribute("properties").split(" ")) return@mapNotNull null
        val href = item.getAttribute("href").replace(" ", "%20")
        var html = toMarks(text(Uri.decode(base.resolve(href).rawPath).removePrefix("/")))
            .replace(Regex("(?is)<head.*?</head>"), "")
        html = html.replace(Regex("(?i)<img\\b[^>]*?\\bsrc=[\"']([^\"']+)[\"'][^>]*>")) { m ->
            image(base.resolve(href), m.groupValues[1])?.let { "<p>![]($it)</p>" }.orEmpty()
        }
        val heading = Regex("(?is)<h[12][^>]*>(.*?)</h[12]>").find(html)
        val title = heading?.let { Html.fromHtml(it.groupValues[1], 0).toString().replaceFirst("## ", "").trim() } ?: ""
        if (heading != null) html = html.removeRange(heading.range)
        Chapter(title, Html.fromHtml(html, 0).toString().replace("\uFFFC", "").trim())
    }
    fun meta(tag: String) = opf.all(tag).firstOrNull()?.textContent.orEmpty()
    Book(meta("title"), meta("creator"), chapters.ifEmpty { listOf(Chapter("Chapter 1", "")) }, meta("identifier").ifBlank { "urn:uuid:${UUID.randomUUID()}" },
        (extraFields + "language").associateWith { k -> opf.all(k).joinToString(", ") { it.textContent } }, cover, images)
}

fun fromText(name: String, bytes: ByteArray): Book {
    var text = bytes.decodeToString()
    if ('\uFFFD' in text) text = String(bytes, charset("windows-1252"))
    val heading = Regex("(?i)^(#\\s+.+|(chapter|part)\\s+(\\d+|[ivxlc]+|one|two|three|four|five|six|seven|eight|nine|ten)\\b.*|(prologue|epilogue)\\s*)$")
    val chapters = mutableListOf<Chapter>()
    var title = ""
    val body = StringBuilder()
    fun flush() {
        if (title.isNotEmpty() || body.isNotBlank()) chapters += Chapter(title.ifEmpty { "Opening" }, fromMarkdown(body.toString().trim()))
        body.clear()
    }
    text.removePrefix("\uFEFF").lines().forEach { line ->
        if (heading.matches(line.trim())) { flush(); title = line.trim().removePrefix("#").trim() }
        else body.appendLine(line)
    }
    flush()
    return Book(name, "", chapters.ifEmpty { listOf(Chapter("Chapter 1", "")) })
}
