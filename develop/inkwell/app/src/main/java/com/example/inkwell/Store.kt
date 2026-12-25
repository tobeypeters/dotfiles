package com.example.inkwell

import android.content.Context
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** books = saved files (watched). temp = unsaved working copies. */
class Store(context: Context) {
    companion object { val lock = Any() }
    val books = File(context.getExternalFilesDir(null), "books").apply { mkdirs() }
    private val temp = File(context.filesDir, "temp").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("app", 0)
    fun source(n: String) = File(books, n)
    fun draft(n: String) = File(temp, "$n.draft")
    fun stamp(n: String) = source(n).let { if (it.exists()) "${it.lastModified()}:${it.length()}" else "" }
    fun newName() = "new-${UUID.randomUUID()}.epub"
    fun unique(base: String, ext: String): String {
        val clean = base.replace(Regex("[\\\\/:*?\"<>|]"), "").trim().take(80).ifEmpty { "Untitled" }
        return generateSequence(1) { it + 1 }.map { if (it == 1) "$clean.$ext" else "$clean ($it).$ext" }.first { !source(it).exists() && !(ext == "txt" && File(books, it.substringBeforeLast('.')).exists()) }
    }
    fun names(): List<String> {
        fun drafts() = temp.list().orEmpty().filter { it.endsWith(".draft") }.map { it.removeSuffix(".draft") }
        // A draft whose saved file changed or vanished becomes its own unsaved book.
        drafts().filter { prefs.getString("base:$it", "") != stamp(it) }.forEach {
            val n = newName(); prefs.edit().putString("base:$n", "").apply(); draft(it).renameTo(draft(n))
        }
        val saved = books.list().orEmpty().filter { it.endsWith(".epub", true) || it.endsWith(".txt", true) }
        return (drafts() + saved.sorted()).distinct()
    }
    fun load(n: String): Book = when {
        draft(n).exists() -> readEpub(draft(n))
        isTxt(n) -> loadText(n)
        else -> readEpub(source(n))
    }
    fun keep(n: String, book: Book, base: String) {
        if (!draft(n).exists()) prefs.edit().putString("base:$n", base).apply()
        save(book, draft(n))
    }
    fun assets(n: String) = File(books, n.substringBeforeLast('.'))
    private fun isTxt(n: String) = n.endsWith(".txt", true)
    private fun readJson(n: String) = File(assets(n), "content.json").takeIf { it.exists() }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }

    /** Title, author and cover only, so the library doesn't load whole books. */
    fun card(n: String): Book? = when {
        draft(n).exists() -> readEpub(draft(n), light = true)
        isTxt(n) -> {
            val json = readJson(n)
            val cover = json?.optString("cover").orEmpty()
            val bytes = File(assets(n), cover).takeIf { cover.isNotEmpty() && it.exists() }?.readBytes()
            Book(json?.optString("title").orEmpty().ifBlank { n.dropLast(4) }, json?.optString("author").orEmpty(), emptyList(),
                cover = cover, images = if (bytes != null) mapOf(cover to bytes) else emptyMap())
        }
        else -> readEpub(source(n), light = true)
    }

    /** A TXT book is the .txt plus a folder of the same name holding images and content.json (metadata and formatting). */
    private fun loadText(n: String): Book {
        val bytes = source(n).readBytes()
        var book = fromText(n.dropLast(4), bytes)
        val json = readJson(n) ?: return book
        val images = assets(n).listFiles().orEmpty().filter { it.name != "content.json" }.associate { it.name to it.readBytes() }
        val meta = json.optJSONObject("meta")?.let { m -> m.keys().asSequence().associateWith { m.getString(it) } }.orEmpty()
        book = book.copy(title = json.optString("title").ifBlank { book.title }, author = json.optString("author"),
            id = json.optString("id").ifBlank { book.id }, meta = meta, cover = json.optString("cover"), images = images)
        // Chapters whose text is unchanged keep their formatting, even if the .txt was edited elsewhere.
        val list = json.optJSONArray("chapters")
        val old = if (list == null) emptyList() else (0 until list.length()).map { list.getJSONObject(it).let { c -> Chapter(c.getString("title"), c.getString("body")) } }
        val byText = old.associateBy { plainKey(it) }
        book = book.copy(chapters = book.chapters.map { byText[plainKey(it)] ?: it })
        return book
    }

    private fun plainBody(body: String) = parse(body).text.lines().filterNot { imageLine.matches(it.trim()) }.joinToString("\n").trim()
    private fun plainTitle(c: Chapter) = c.title.replace(hidden, "").replace("\n", " - ").trim()
    private fun plainKey(c: Chapter) = plainTitle(c) + "\u0000" + plainBody(c.body)

    fun plainText(book: Book) = book.chapters.joinToString("\n\n") { c -> "# ${plainTitle(c).ifBlank { "Untitled" }}\n\n${plainBody(c.body)}" }

    private fun contentJson(book: Book) = JSONObject().apply {
        put("title", book.title); put("author", book.author); put("id", book.id); put("cover", book.cover)
        put("meta", JSONObject(book.meta))
        put("chapters", JSONArray(book.chapters.map { JSONObject().put("title", it.title).put("body", it.body) }))
    }.toString()

    private fun saveText(n: String, book: Book) {
        val tmp = File(books, "$n.tmp")
        tmp.writeText(plainText(book))
        check(tmp.renameTo(source(n))) { "Could not save" }
        val dir = assets(n).apply { mkdirs() }
        book.images.forEach { (name, bytes) -> File(dir, name).takeIf { !it.exists() || it.length() != bytes.size.toLong() }?.writeBytes(bytes) }
        dir.listFiles().orEmpty().filter { it.name != "content.json" && it.name !in book.images }.forEach { it.delete() }
        File(dir, "content.json").writeText(contentJson(book))
    }

    fun exportTxt(book: Book, out: OutputStream) = out.write(plainText(book).toByteArray())

    /** One zip with the .txt plus its folder, so the cover, metadata and formatting travel with the text. */
    fun exportBundle(book: Book, base: String, out: OutputStream) = ZipOutputStream(out).use { zip ->
        fun put(name: String, bytes: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
        put("$base.txt", plainText(book).toByteArray())
        put("$base/content.json", contentJson(book).toByteArray())
        book.images.forEach { (name, bytes) -> put("$base/$name", bytes) }
    }

    /** files = the bundle's folder contents, or null for a bare .txt (an update then keeps the existing folder). */
    fun importText(base: String, text: ByteArray, files: Map<String, ByteArray>?, update: Boolean): String {
        val target = if (update) "$base.txt" else unique(base, "txt")
        source(target).writeBytes(text)
        if (files != null) {
            val dir = assets(target)
            dir.deleteRecursively(); dir.mkdirs()
            files.forEach { (name, bytes) -> File(dir, name).writeBytes(bytes) }
        }
        return target
    }

    fun publish(n: String, book: Book, overwrite: Boolean): String {
        val txt = isTxt(n)
        val target = if (overwrite && source(n).exists() && (txt || n.endsWith(".epub", true))) n else unique(book.title, if (txt) "txt" else "epub")
        if (isTxt(target)) saveText(target, book) else save(book, source(target))
        draft(n).delete()
        prefs.edit().putStringSet("marks$target", prefs.getStringSet("marks$n", emptySet())).apply()
        return target
    }

    fun clone(n: String): String {
        val target = unique(n.substringBeforeLast('.') + " copy", n.substringAfterLast('.').lowercase())
        source(n).copyTo(source(target))
        if (isTxt(n) && assets(n).exists()) assets(n).copyRecursively(assets(target), overwrite = true)
        return target
    }

    fun toEpub(n: String, remove: Boolean): String {
        val book = load(n)
        val target = unique(book.title.ifBlank { n.substringBeforeLast('.') }, "epub")
        save(book, source(target))
        if (remove) delete(n)
        return target
    }

    fun delete(n: String) {
        source(n).delete(); draft(n).delete()
        if (isTxt(n)) assets(n).deleteRecursively()
    }

    fun clear() = temp.listFiles().orEmpty().forEach { it.delete() }
}
