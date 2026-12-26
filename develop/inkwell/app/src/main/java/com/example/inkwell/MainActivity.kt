package com.example.inkwell

import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.layout.ContentScale
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.animation.*
import androidx.compose.foundation.shape.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import android.graphics.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.asImageBitmap
import java.util.UUID
import kotlinx.coroutines.delay

private val colors = darkColorScheme(
    background = Color(0xFF141927), surface = Color(0xFF1D2435), surfaceVariant = Color(0xFF283147),
    primary = Color(0xFFE8B75A), onPrimary = Color(0xFF231A06),
    onBackground = Color(0xFFE9E6DD), onSurface = Color(0xFFE9E6DD))

class MainActivity : ComponentActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0)) // reliable keyboard insets
        if (state == null) Store(this).clear() // fresh launch, not a return from the background
        setContent {
            MaterialTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.safeDrawingPadding()) {
                        var open by rememberSaveable { mutableStateOf<String?>(null) }
                        val path = open
                        if (path == null) Library { open = it } else Editor(path, { open = it }) { open = null }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Library(onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val store = remember { Store(context) }
    fun signature() = store.names().map { Triple(it, store.stamp(it), store.draft(it).exists()) }
    var files by remember { mutableStateOf(signature()) }
    LaunchedEffect(Unit) { while (true) { delay(2000); files = signature() } }
    val books = remember(files) { files.map { it to runCatching { store.card(it.first) }.getOrNull() } }
    var doomed by remember { mutableStateOf<String?>(null) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf<String?>(null) }
    fun toast(m: String) = Toast.makeText(context, m, Toast.LENGTH_LONG).show()
    fun act(work: () -> Unit) { runCatching(work).onFailure { toast("That didn’t work") }; files = signature() }
    fun send(uri: android.net.Uri?, work: (Book, java.io.OutputStream) -> Unit) {
        val n = exporting
        if (uri != null && n != null) runCatching { context.contentResolver.openOutputStream(uri, "wt")!!.use { work(store.load(n), it) } }
            .onSuccess { toast("Exported") }.onFailure { toast("Export failed. Try another folder.") }
    }
    val epubExporter = rememberLauncherForActivityResult(CreateDocument("application/epub+zip")) { send(it) { b, o -> writeEpub(b, o) } }
    val txtExporter = rememberLauncherForActivityResult(CreateDocument("text/plain")) { send(it) { b, o -> store.exportTxt(b, o) } }
    val zipExporter = rememberLauncherForActivityResult(CreateDocument("application/zip")) { send(it) { b, o -> store.exportBundle(b, exporting.orEmpty().substringBeforeLast('.'), o) } }
    var pending by remember { mutableStateOf<TextImport?>(null) }
    fun begin(p: TextImport) {
        if (store.source("${p.base}.txt").exists()) pending = p else { store.importText(p.base, p.text, p.files, false); files = signature() }
    }
    val importer = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) runCatching {
            val name = context.contentResolver.query(uri, null, null, null, null)!!.use {
                it.moveToFirst(); it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) }
            val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            val base = name.substringBeforeLast('.')
            when {
                name.endsWith(".epub", true) -> { store.source(store.unique(base, "epub")).writeBytes(bytes); files = signature() }
                name.endsWith(".zip", true) -> {
                    val extra = linkedMapOf<String, ByteArray>()
                    var text: ByteArray? = null
                    var textName = base
                    ZipInputStream(bytes.inputStream()).use { zin ->
                        generateSequence { zin.nextEntry }.filter { !it.isDirectory }.forEach { e ->
                            val data = zin.readBytes()
                            val flat = e.name.substringAfterLast('/')
                            if (!e.name.contains('/') && flat.endsWith(".txt", true)) { text = data; textName = flat.dropLast(4) } else if (flat.isNotEmpty()) extra[flat] = data
                        }
                    }
                    begin(TextImport(textName, text ?: error("No text file in this zip"), extra))
                }
                else -> begin(TextImport(base, bytes, null))
            }
        }.onFailure { toast("Couldn’t import that file") }
    }
    Column(Modifier.fillMaxSize().padding(32.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Your library", fontFamily = FontFamily.Serif, fontSize = 34.sp, modifier = Modifier.weight(1f))
            OutlinedButton({ importer.launch(arrayOf("text/*", "application/epub+zip", "application/zip", "application/x-zip-compressed")) }) { Text("Import") }
            Spacer(Modifier.width(12.dp))
            Button({ val n = store.newName(); store.keep(n, Book("Untitled", "", listOf(Chapter("Chapter 1", ""))), ""); onOpen(n) }) { Text("New book") }
        }
        Spacer(Modifier.height(24.dp))
        if (books.isEmpty()) Text("No books yet. Start a new one or add a file to the books folder.")
        LazyVerticalGrid(GridCells.Adaptive(200.dp), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            items(books, key = { it.first.first }) { (file, book) ->
                val (name, _, unsaved) = file
                val txt = name.endsWith(".txt", true)
                val cover = book?.images?.get(book.cover)
                Box {
                    Card(Modifier.fillMaxWidth().height(300.dp).combinedClickable(onClick = { if (book != null) onOpen(name) }, onLongClick = { menuFor = name })) {
                        Column(Modifier.fillMaxSize()) {
                            if (cover != null) Picture(cover, Modifier.fillMaxWidth().weight(1f), crop = true, max = 500) else Spacer(Modifier.weight(1f))
                            Column(Modifier.padding(16.dp)) {
                                Text(book?.title?.ifBlank { name } ?: name, fontFamily = FontFamily.Serif, fontSize = 20.sp, maxLines = 2)
                                Text(book?.author ?: "Unreadable file", maxLines = 1, color = Color.Gray)
                                Text(if (unsaved) "Unsaved changes" else name.substringAfterLast('.').uppercase(), fontSize = 12.sp, color = Color.Gray)
                            }
                        }
                    }
                    DropdownMenu(menuFor == name, { menuFor = null }) {
                        val saved = store.source(name).exists()
                        @Composable fun entry(label: String, run: () -> Unit) = DropdownMenuItem({ Text(label) }, { menuFor = null; run() })
                        if (saved) entry("Clone") { act { store.clone(name) } }
                        if (saved && txt) entry("Clone to EPUB") { act { store.toEpub(name, false) } }
                        entry("Export EPUB") { exporting = name; epubExporter.launch("${name.substringBeforeLast('.')}.epub") }
                        entry("Export TXT") { exporting = name; txtExporter.launch("${name.substringBeforeLast('.')}.txt") }
                        entry("Export ZIP (TXT + data)") { exporting = name; zipExporter.launch("${name.substringBeforeLast('.')}.zip") }
                        if (saved && txt) entry("Convert to EPUB") { act { store.toEpub(name, true) } }
                        entry(if (unsaved) "Discard changes" else "Delete") { doomed = name }
                    }
                }
            }
        }
    }
    pending?.let { p ->
        AlertDialog(onDismissRequest = { pending = null }, title = { Text("“${p.base}” is already in your library") },
            text = { Text("Update the existing book with this file, or keep both?") },
            confirmButton = { TextButton({ act { store.importText(p.base, p.text, p.files, true) }; pending = null }) { Text("Update") } },
            dismissButton = { TextButton({ act { store.importText(p.base, p.text, p.files, false) }; pending = null }) { Text("Save a copy") } })
    }
    doomed?.let { n ->
        AlertDialog(onDismissRequest = { doomed = null }, title = { Text("Are you sure?") }, text = { Text("This can’t be undone.") },
            confirmButton = { TextButton({ if (store.draft(n).exists()) store.draft(n).delete() else store.delete(n); files = signature(); doomed = null }) { Text("Yes") } },
            dismissButton = { TextButton({ doomed = null }) { Text("Keep") } })
    }
}

@Composable
fun Picture(bytes: ByteArray, modifier: Modifier, crop: Boolean = false, max: Int = 0) {
    val image = remember(bytes, max) {
        val options = BitmapFactory.Options()
        if (max > 0) { // library covers are decoded small to save memory
            options.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            options.inSampleSize = (maxOf(options.outWidth, options.outHeight) / max).coerceAtLeast(1)
            options.inJustDecodeBounds = false
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
    }
    if (image != null) Image(image, null, modifier, contentScale = if (crop) ContentScale.Crop else ContentScale.Fit)
}

@Composable
fun Editor(name: String, onRename: (String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("app", 0) }
    val store = remember { Store(context) }
    var book by remember { mutableStateOf(store.load(name)) }
    var saved by remember { mutableStateOf(if (store.draft(name).exists()) null else book) }
    var base by remember { mutableStateOf(store.stamp(name)) }
    var details by rememberSaveable { mutableStateOf(false) }
    var forCover by rememberSaveable { mutableStateOf(false) }
    var index by rememberSaveable { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(prefs.getBoolean("menu", true)) }
    var reading by rememberSaveable { mutableStateOf(false) }
    var toolbar by remember { mutableStateOf(prefs.getBoolean("toolbar", true)) }
    var dual by remember { mutableStateOf(prefs.getBoolean("dual", false)) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var picked by rememberSaveable { mutableIntStateOf(-1) }
    var stamp by remember { mutableIntStateOf(0) }
    val i = index.coerceIn(0, book.chapters.lastIndex)
    val chapter = book.chapters[i]
    var state by remember(i, stamp) { mutableStateOf(rich(chapter.body)) }
    val current = if (state.body == chapter.body) state else rich(chapter.body)
    val undo = remember(i, stamp) { mutableStateListOf<String>() }
    val redo = remember(i, stamp) { mutableStateListOf<String>() }
    var tstate by remember(i, stamp) { mutableStateOf(rich(chapter.title)) }
    val tcurrent = if (tstate.body == chapter.title) tstate else rich(chapter.title)
    var menusOpen by remember { mutableIntStateOf(0) }
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val keyboard by remember { derivedStateOf { ime.getBottom(density) > 0 } }
    var onTitle by remember { mutableStateOf(false) } // which field the formatting buttons act on
    val target = if (onTitle) tcurrent else current
    val words = remember(current.value.text) {
        var n = 0; var inWord = false
        for (c in current.value.text) { val w = !c.isWhitespace(); if (w && !inWord) n++; inWord = w }
        n
    }
    fun edit(c: Chapter) { book = book.copy(chapters = book.chapters.toMutableList().also { it[i] = c }) }
    fun chapters(list: List<Chapter>, to: Int) { book = book.copy(chapters = list); index = to; picked = to; stamp++ }
    fun apply(next: Rich, force: Boolean = true) {
        val old = chapter.body
        val new = next.body
        if (new != old) {
            val typed = next.value.text.getOrNull(next.value.selection.start - 1)
            if (force || undo.isEmpty() || next.value.text == current.value.text || kotlin.math.abs(new.length - old.length) > 1 || typed?.isWhitespace() == true) undo.add(old)
            if (undo.size > 100) undo.removeAt(0)
            redo.clear(); edit(book.chapters[i].copy(body = new))
        }
        state = next
    }
    fun change(v0: TextFieldValue) {
        // With the keyboard hidden there's no typing, so drop the keyboard's word underline.
        val v = if (keyboard) v0 else v0.copy(composition = null)
        // Opening a popup menu can make the field report "deselected"; keep the selection so the menu can use it.
        if (menusOpen > 0 && v.text == current.value.text && v.selection.collapsed && !current.value.selection.collapsed) return
        apply(current.edit(v), false)
    }
    fun applyTitle(next: Rich) {
        if (next.body != chapter.title) edit(chapter.copy(title = next.body))
        tstate = next
    }
    fun changeTitle(v0: TextFieldValue) {
        val v = if (keyboard) v0 else v0.copy(composition = null)
        if (menusOpen > 0 && v.text == tcurrent.value.text && v.selection.collapsed && !tcurrent.value.selection.collapsed) return
        applyTitle(tcurrent.edit(v))
    }
    fun commit(next: Rich) = if (onTitle) applyTitle(next) else apply(next)
    fun step(from: MutableList<String>, to: MutableList<String>) {
        val body = from.removeAt(from.lastIndex); to.add(chapter.body)
        state = rich(body, current.value.selection.start); edit(chapter.copy(body = body))
    }
    // Hiding the keyboard also drops focus, so it can't keep marking the word at the cursor.
    fun setDual(on: Boolean) { dual = on; prefs.edit().putBoolean("dual", on).apply() }
    fun dirty() = book != saved
    fun keep() { synchronized(Store.lock) { if (dirty()) store.keep(name, book, base) } }
    // Writes the working copy off the main thread, so typing doesn't stutter.
    LaunchedEffect(book) { delay(800); withContext(Dispatchers.IO) { synchronized(Store.lock) { if (isActive) keep() } } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { keep() }
    fun close() { keep(); onClose() }
    val picker = rememberLauncherForActivityResult(GetContent()) { uri ->
        if (uri != null) runCatching {
            val png = context.contentResolver.getType(uri) == "image/png"
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
                d.setTargetSampleSize((maxOf(info.size.width, info.size.height) + 1599) / 1600)
            }
            val out = ByteArrayOutputStream()
            bitmap.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 88, out)
            val id = "img-${UUID.randomUUID().toString().take(8)}.${if (png) "png" else "jpg"}"
            book = book.copy(images = book.images + (id to out.toByteArray()), cover = if (forCover) id else book.cover)
            if (!forCover) {
                val at = current.value.selection.max; val t = current.value.text; val tag = "\n\n![]($id)\n\n"
                change(TextFieldValue(t.substring(0, at) + tag + t.substring(at), TextRange(at + tag.length)))
            }
        }.onFailure { Toast.makeText(context, "Couldn’t add that image", Toast.LENGTH_SHORT).show() }
    }
    val exporter = rememberLauncherForActivityResult(CreateDocument("application/epub+zip")) { uri ->
        if (uri != null) {
            val ok = runCatching { writeEpub(book, context.contentResolver.openOutputStream(uri, "wt")!!) }.isSuccess
            Toast.makeText(context, if (ok) "Exported" else "Export failed. Try another folder.", Toast.LENGTH_SHORT).show()
        }
    }
    if (reading) {
        Reader(book, name, i, dual, { setDual(!dual) }) { reading = false }
        return
    }
    BackHandler { close() }
    Row(Modifier.fillMaxSize().imePadding()) {
        if (menu) Column(Modifier.width(280.dp).fillMaxHeight().background(colors.surface).padding(12.dp)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { picked = -1; editing = null }) {
            TextButton({ close() }) { Text("← Library") }
            val rows = buildList<Triple<String, String, (String) -> Unit>> {
                add(Triple("Title", book.title) { book = book.copy(title = it) })
                if (details) {
                    add(Triple("Author", book.author) { book = book.copy(author = it) })
                    (listOf("language") + extraFields).forEach { k ->
                        add(Triple(k.replaceFirstChar { it.uppercase() }, book.meta[k].orEmpty()) { book = book.copy(meta = book.meta + (k to it)) })
                    }
                    add(Triple("Identifier", book.id) { book = book.copy(id = it) })
                }
            }
            rows.forEach { (label, value, set) ->
                Row(Modifier.fillMaxWidth().clickable { editing = if (editing == label) null else label }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(0.38f), fontSize = 13.sp, color = Color.Gray)
                    Text(value.ifBlank { "—" }, Modifier.weight(0.62f), color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (label == "Title") {
                        val turn by animateFloatAsState(if (details) 90f else 0f, label = "arrow")
                        TextButton({ details = !details }, contentPadding = PaddingValues(8.dp, 0.dp)) { Text("▶", Modifier.rotate(turn)) }
                    }
                }
                AnimatedVisibility(editing == label, enter = expandVertically(), exit = shrinkVertically()) {
                    val focus = remember { FocusRequester() }
                    when (label) {
                        "Date" -> DateField(value, set, Modifier.fillMaxWidth().padding(bottom = 8.dp))
                        "Language" -> LanguageField(value, set, Modifier.fillMaxWidth().padding(bottom = 8.dp))
                        else -> OutlinedTextField(value, set, Modifier.fillMaxWidth().padding(bottom = 8.dp).focusRequester(focus), singleLine = label != "Description")
                    }
                    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                }
            }
            if (details) {
                book.images[book.cover]?.let { Picture(it, Modifier.height(140.dp).padding(top = 8.dp)) }
                Row {
                    TextButton({ forCover = true; picker.launch("image/*") }) { Text("Choose cover") }
                    if (book.cover.isNotEmpty()) TextButton({ book = book.copy(cover = "") }) { Text("Remove") }
                }
            }
            var askDelete by remember { mutableStateOf(false) }
            val gold = MaterialTheme.colorScheme.primary
            fun move(to: Int) = chapters(book.chapters.toMutableList().also { it.add(to, it.removeAt(picked)) }, to)
            fun remove() {
                chapters(book.chapters.filterIndexed { n, _ -> n != picked }.ifEmpty { listOf(Chapter("Chapter 1", "")) }, (picked - 1).coerceAtLeast(0))
                picked = -1
            }
            @Composable fun tool(label: String, enabled: Boolean, click: () -> Unit) =
                Box(Modifier.size(28.dp).clip(RoundedCornerShape(4.dp)).clickable(enabled = enabled, onClick = click), contentAlignment = Alignment.Center) {
                    Text(label, fontSize = 14.sp, color = if (enabled) gold else Color.Gray.copy(alpha = 0.5f))
                }
            Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Chapters", Modifier.weight(1f), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
                tool("+", true) { chapters(book.chapters + Chapter("Chapter ${book.chapters.size + 1}", ""), book.chapters.size) }
            }
            Column(Modifier.fillMaxWidth().background(colors.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(6.dp)).heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                book.chapters.forEachIndexed { n, c ->
                    Row(Modifier.fillMaxWidth().background(if (n == picked) gold.copy(alpha = 0.3f) else Color.Transparent)
                        .clickable { picked = n; index = n }.padding(start = 12.dp, end = 4.dp, top = 3.dp, bottom = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(c.title.replace(hidden, "").ifBlank { "Chapter ${n + 1}" }.replace("\n", " – "), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (n == picked) MaterialTheme.colorScheme.onSurface else Color.Gray)
                        if (n == picked) {
                            tool("▲", n > 0) { move(n - 1) }
                            tool("▼", n < book.chapters.lastIndex) { move(n + 1) }
                            tool("✕", true) { if (c.body.isNotBlank()) askDelete = true else remove() }
                        }
                    }
                }
            }
            if (askDelete) AlertDialog(onDismissRequest = { askDelete = false }, title = { Text("Delete this chapter?") },
                text = { Text("It contains text, and deleting it can’t be undone.") },
                confirmButton = { TextButton({ askDelete = false; remove() }) { Text("Delete") } },
                dismissButton = { TextButton({ askDelete = false }) { Text("Keep") } })
            Text("$words words", Modifier.padding(top = 6.dp), fontSize = 13.sp, color = Color.Gray)
            }
            @Composable fun option(label: String, on: Boolean, set: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth().clickable { set(!on) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f))
                val tint = if (on) MaterialTheme.colorScheme.primary else Color.Gray
                Box(Modifier.size(22.dp).clip(CircleShape).background(if (on) tint else Color.Transparent).border(2.dp, tint, CircleShape), contentAlignment = Alignment.Center) {
                    if (on) Text("✓", fontSize = 14.sp, color = MaterialTheme.colorScheme.onPrimary)
                }
            }
            option("Toolbar", toolbar) { toolbar = it; prefs.edit().putBoolean("toolbar", it).apply() }
            option("Two-page reader", dual, ::setDual)
            Spacer(Modifier.height(16.dp))
            OutlinedButton({
                synchronized(Store.lock) {
                    val replaced = store.stamp(name) != base // changed outside the app: don't overwrite it
                    val to = store.publish(name, book, !replaced)
                    saved = book; base = store.stamp(to); onRename(to)
                    Toast.makeText(context, if (replaced) "File had changed, so saved as $to" else "Saved", Toast.LENGTH_LONG).show()
                }
            }, Modifier.fillMaxWidth()) { Text("Save") }
            OutlinedButton({ reading = true }, Modifier.fillMaxWidth()) { Text("Read") }
            OutlinedButton({ exporter.launch("${book.title.ifBlank { "Untitled" }}.epub") }, Modifier.fillMaxWidth()) { Text("Export EPUB") }
        }
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ menu = !menu; prefs.edit().putBoolean("menu", menu).apply() },
                    colors = ButtonDefaults.textButtonColors(contentColor = if (menu) MaterialTheme.colorScheme.primary else Color.Gray)) { Text("☰", fontSize = 22.sp) }
                Spacer(Modifier.weight(1f))
                if (toolbar) {
                    val clipboard = LocalClipboardManager.current
                    @Composable fun entry(label: String, on: Boolean, enabled: Boolean = true, click: () -> Unit) = DropdownMenuItem({ Text(label) }, click, enabled = enabled,
                        leadingIcon = { Box(Modifier.width(20.dp)) { if (on) Text("✓", color = MaterialTheme.colorScheme.primary) } })
                    @Composable fun iconBtn(label: String, enabled: Boolean = true, bold: Boolean = false, click: () -> Unit) =
                        Box(Modifier.size(36.dp, 40.dp).clip(RoundedCornerShape(6.dp)).clickable(enabled = enabled, onClick = click), contentAlignment = Alignment.Center) {
                            Text(label, fontSize = 20.sp, fontWeight = if (bold) FontWeight.Bold else null, color = Color.Gray.copy(alpha = if (enabled) 1f else 0.4f))
                        }
                    @Composable fun group(icon: String, bold: Boolean = false, content: @Composable ColumnScope.(() -> Unit) -> Unit) {
                        var open by remember { mutableStateOf(false) }
                        DisposableEffect(open) { if (open) menusOpen++; onDispose { if (open) menusOpen-- } }
                        Box {
                            iconBtn(icon, bold = bold) { open = true }
                            DropdownMenu(open, { open = false }) { this.content { open = false } }
                        }
                    }
                    group("✎") { close ->
                        entry("Undo", false, undo.isNotEmpty()) { step(undo, redo) }
                        entry("Redo", false, redo.isNotEmpty()) { step(redo, undo) }
                        HorizontalDivider()
                        val sel = target.value.selection
                        fun copyOrCut(cut: Boolean) {
                            clipboard.setText(AnnotatedString(target.value.text.substring(sel.min, sel.max)))
                            if (cut) commit(target.edit(TextFieldValue(target.value.text.removeRange(sel.min, sel.max), TextRange(sel.min))))
                        }
                        entry("Cut", false, !sel.collapsed) { close(); copyOrCut(true) }
                        entry("Copy", false, !sel.collapsed) { close(); copyOrCut(false) }
                        entry("Paste", false, clipboard.hasText()) {
                            close()
                            clipboard.getText()?.text?.let { p ->
                                commit(target.edit(TextFieldValue(target.value.text.replaceRange(sel.min, sel.max, p), TextRange(sel.min + p.length))))
                            }
                        }
                        entry("Select all", false) { close(); commit(target.copy(value = target.value.copy(selection = TextRange(0, target.value.text.length)))) }
                    }
                    group("B", bold = true) {
                        listOf("Bold" to 0, "Italic" to 1, "Underline" to 2, "Strikethrough" to 3, "Code" to 4, "Highlight" to 8)
                            .forEach { (label, bit) -> entry(label, target.active(bit)) { commit(target.toggle(bit)) } }
                    }
                    group("Aa") {
                        listOf("Larger" to 9, "Smaller" to 10, "Superscript" to 5, "Subscript" to 6, "Small caps" to 7)
                            .forEach { (label, bit) -> entry(label, target.active(bit)) { commit(target.toggle(bit)) } }
                    }
                    group("≡") {
                        listOf("Left", "Center", "Right", "Justify").forEachIndexed { a, label -> entry(label, target.isAlign(a)) { commit(target.align(a)) } }
                        if (!onTitle) entry("Indent", current.isFlag(INDENT)) { apply(current.flag(INDENT)) }
                    }
                    if (!onTitle) {
                        group("¶") {
                            listOf("Heading", "Subheading", "List", "Quote").forEachIndexed { n, label -> entry(label, current.isBlock(n + 1)) { apply(current.block(n + 1)) } }
                            entry("Drop cap", current.isFlag(DROP)) { apply(current.flag(DROP)) }
                        }
                        group("+") { close ->
                            entry("Image", false) { close(); forCover = false; picker.launch("image/*") }
                            entry("Scene break", false) {
                                close()
                                val s = current.value.selection.max
                                val t = current.value.text
                                change(TextFieldValue(t.substring(0, s) + "\n\n* * *\n\n" + t.substring(s), TextRange(s + 9)))
                            }
                        }
                    }
                }
            }
            val clear = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent)
            Column(Modifier.widthIn(max = 720.dp).fillMaxSize().align(Alignment.CenterHorizontally).padding(horizontal = 24.dp)) {
                CompositionLocalProvider(LocalTextToolbar provides NoToolbar) { // the system cut/copy bar would cover the menus
                TextField(tcurrent.value, ::changeTitle, Modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) onTitle = true }, maxLines = 4, colors = clear,
                    textStyle = TextStyle(fontFamily = FontFamily.Serif, fontSize = 30.sp), placeholder = { Text("Chapter title") },
                    visualTransformation = remember(tcurrent.value.text, tcurrent.mask, tcurrent.blocks) { display(tcurrent) })
                TextField(current.value, ::change, Modifier.fillMaxWidth().weight(1f).onFocusChanged { if (it.isFocused) { onTitle = false; editing = null; picked = -1 } }, colors = clear,
                    textStyle = TextStyle(fontFamily = FontFamily.Serif, fontSize = 19.sp, lineHeight = 31.sp), placeholder = { Text("Start writing") },
                    visualTransformation = remember(current.value.text, current.mask, current.blocks) { display(current) })
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateField(value: String, set: (String) -> Unit, modifier: Modifier) {
    var picking by remember { mutableStateOf(false) }
    val parsed = runCatching { LocalDate.parse(value.trim()) }.getOrNull()
    OutlinedTextField(value, set, modifier, singleLine = true, placeholder = { Text("YYYY-MM-DD") },
        isError = value.isNotBlank() && parsed == null,
        supportingText = { if (value.isNotBlank() && parsed == null) Text("Use year-month-day, like 2026-12-22") },
        trailingIcon = { TextButton({ picking = true }) { Text("Pick") } })
    if (picking) {
        val state = rememberDatePickerState(parsed?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli())
        DatePickerDialog({ picking = false },
            confirmButton = { TextButton({
                state.selectedDateMillis?.let { set(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString()) }
                picking = false
            }) { Text("OK") } },
            dismissButton = { TextButton({ picking = false }) { Text("Cancel") } }) { DatePicker(state) }
    }
}

private val languages = listOf("en" to "English", "es" to "Spanish", "fr" to "French", "de" to "German", "it" to "Italian", "pt" to "Portuguese",
    "nl" to "Dutch", "sv" to "Swedish", "da" to "Danish", "no" to "Norwegian", "fi" to "Finnish", "pl" to "Polish", "cs" to "Czech", "ru" to "Russian",
    "uk" to "Ukrainian", "el" to "Greek", "tr" to "Turkish", "ar" to "Arabic", "he" to "Hebrew", "hi" to "Hindi", "ja" to "Japanese", "ko" to "Korean",
    "zh" to "Chinese", "la" to "Latin")

@Composable
fun LanguageField(value: String, set: (String) -> Unit, modifier: Modifier) {
    var open by remember { mutableStateOf(false) }
    val code = value.ifBlank { "en" }
    Box(modifier) {
        OutlinedButton({ open = true }, Modifier.fillMaxWidth()) { Text(languages.firstOrNull { it.first == code }?.let { "${it.second} (${it.first})" } ?: code) }
        DropdownMenu(open, { open = false }) {
            languages.forEach { (c, n) -> DropdownMenuItem({ Text("$n ($c)") }, { set(c); open = false }) }
        }
    }
}

private object NoToolbar : TextToolbar {
    override val status = TextToolbarStatus.Hidden
    override fun hide() {}
    override fun showMenu(rect: Rect, onCopyRequested: (() -> Unit)?, onPasteRequested: (() -> Unit)?, onCutRequested: (() -> Unit)?, onSelectAllRequested: (() -> Unit)?) {}
}

private class TextImport(val base: String, val text: ByteArray, val files: Map<String, ByteArray>?)
