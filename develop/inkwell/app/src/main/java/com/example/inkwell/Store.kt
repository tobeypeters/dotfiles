package com.example.inkwell

import android.content.Context
import java.io.File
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
    private fun stampOf(text: String) = "${text.length}:${text.hashCode()}"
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
        if (json.optString("stamp") == stampOf(bytes.decodeToString())) { // the text wasn't edited elsewhere, so keep the formatting
            val list = json.getJSONArray("chapters")
            val rich = (0 until list.length()).map { list.getJSONObject(it).let { c -> Chapter(c.getString("title"), c.getString("body")) } }
            book = book.copy(chapters = rich.ifEmpty { book.chapters })
        }
        return book
    }

    private fun saveText(n: String, book: Book) {
        val text = book.chapters.joinToString("\n\n") { c ->
            val body = parse(c.body).text.lines().filterNot { imageLine.matches(it.trim()) }.joinToString("\n").trim()
            "# ${c.title.replace(hidden, "").replace("\n", " - ").ifBlank { "Untitled" }}\n\n$body"
        }
        val tmp = File(books, "$n.tmp")
        tmp.writeText(text)
        check(tmp.renameTo(source(n))) { "Could not save" }
        val dir = assets(n).apply { mkdirs() }
        book.images.forEach { (name, bytes) -> File(dir, name).takeIf { !it.exists() || it.length() != bytes.size.toLong() }?.writeBytes(bytes) }
        dir.listFiles().orEmpty().filter { it.name != "content.json" && it.name !in book.images }.forEach { it.delete() }
        File(dir, "content.json").writeText(JSONObject().apply {
            put("stamp", stampOf(text)); put("title", book.title); put("author", book.author); put("id", book.id); put("cover", book.cover)
            put("meta", JSONObject(book.meta))
            put("chapters", JSONArray(book.chapters.map { JSONObject().put("title", it.title).put("body", it.body) }))
        }.toString())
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
