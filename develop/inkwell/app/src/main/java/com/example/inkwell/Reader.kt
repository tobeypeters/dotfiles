package com.example.inkwell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import kotlinx.coroutines.launch

private class Page(val chapter: Int, val start: Int, val text: AnnotatedString, val image: String? = null)

@Composable
fun Reader(book: Book, id: String, startChapter: Int, dual: Boolean, toggleDual: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("app", 0) }
    val fonts = listOf("Serif" to FontFamily.Serif, "Sans" to FontFamily.SansSerif, "Monospace" to FontFamily.Monospace, "Cursive" to FontFamily.Cursive)
    var font by remember { mutableIntStateOf(prefs.getInt("font", 0)) }
    var size by remember { mutableIntStateOf(prefs.getInt("size", 19)) }
    var marks by remember { mutableStateOf(prefs.getStringSet("marks$id", emptySet())!!.toSet()) }
    var chapter by rememberSaveable { mutableIntStateOf(startChapter) }
    var offset by rememberSaveable { mutableIntStateOf(if (startChapter == 0) -1 else 0) }
    val saved = remember { prefs.getString("pos$id", null)?.split(":")?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 2 } }
    var asked by rememberSaveable { mutableStateOf(saved == null || (saved[0] == 0 && saved[1] <= 0)) }
    var fontMenu by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf(false) }
    var chooser by remember { mutableStateOf(false) }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var themeIdx by remember { mutableIntStateOf(prefs.getInt("theme", 0)) } // 0 = follow the system
    val theme = readerThemes[if (themeIdx == 0) (if (isSystemInDarkTheme()) 1 else 0) else themeIdx - 1].second
    val ink = theme.text
    val accent = theme.accent
    BackHandler(onBack = onClose)
    Surface(Modifier.fillMaxSize().drawBehind { paper(theme) }, color = Color.Transparent, contentColor = ink) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val per = if (dual) 2 else 1
        val width = minOf(maxWidth / per - 64.dp, 640.dp)
        val height = maxHeight - 190.dp
        val style = TextStyle(fontFamily = fonts[font].second, fontSize = size.sp, lineHeight = (size * 1.6f).sp, color = ink)
        val pages = remember(book, font, size, width, height, density) {
            val w = with(density) { width.roundToPx() }
            val h = with(density) { height.toPx() }
            book.chapters.flatMapIndexed { c, ch ->
                val out = mutableListOf<Page>()
                if (c == 0 && book.cover in book.images) out.add(Page(0, -1, AnnotatedString(""), book.cover))
                var pos = 0
                val pending = mutableListOf<String>()
                var heading = true
                fun flow() {
                    val text = buildAnnotatedString {
                        if (heading) { withStyle(SpanStyle(fontSize = 1.4.em, fontWeight = FontWeight.Bold)) { append(styled(ch.title)) }
                            withStyle(ParagraphStyle()) { append('\u200B') } }
                        append(styled(pending.joinToString("\n").trim('\n')))
                    }
                    heading = false; pending.clear()
                    if (text.isEmpty()) return
                    val layout = measurer.measure(text, style, constraints = Constraints(maxWidth = w))
                    var first = 0
                    while (first < layout.lineCount) {
                        var end = first + 1
                        while (end < layout.lineCount && layout.getLineBottom(end) - layout.getLineTop(first) <= h) end++
                        val from = layout.getLineStart(first)
                        out.add(Page(c, pos + from, text.subSequence(from, layout.getLineEnd(end - 1))))
                        first = end
                    }
                    pos += text.length + 1
                }
                ch.body.lines().forEach { line ->
                    val img = imageLine.matchEntire(line.replace(hidden, "").trim())?.groupValues?.get(1)
                    if (img == null) pending.add(line) else { flow(); out.add(Page(c, pos++, AnnotatedString(""), img)) }
                }
                flow()
                out
            }
        }
        val views = pages.chunked(per)
        val pager = rememberPagerState { views.size }
        fun find(c: Int, o: Int) = pages.indexOfLast { it.chapter < c || (it.chapter == c && it.start <= o) }.coerceAtLeast(0)
        LaunchedEffect(pages, per, asked) { pager.scrollToPage(find(chapter, offset) / per) }
        LaunchedEffect(pager.settledPage) {
            if (asked) views.getOrNull(pager.settledPage)?.first()?.let {
                chapter = it.chapter; offset = it.start
                prefs.edit().putString("pos$id", "${it.chapter}:${it.start}").apply()
            }
        }
        if (!asked && saved != null) AlertDialog(onDismissRequest = {}, title = { Text("Continue reading?") },
            text = { Text("Pick up where you left off, in chapter ${saved[0] + 1}, or start from the beginning.") },
            confirmButton = { TextButton({ chapter = saved[0].coerceIn(0, book.chapters.lastIndex); offset = saved[1]; asked = true }) { Text("Continue") } },
            dismissButton = { TextButton({ chapter = 0; offset = -1; prefs.edit().putString("pos$id", "0:-1").apply(); asked = true }) { Text("From the beginning") } })
        val current = pager.currentPage.coerceIn(0, views.lastIndex)
        val shown = views[current]
        val first = current * per + 1
        val last = first + shown.size - 1
        fun onView(mark: String): Boolean {
            val (c, o) = mark.split(":").map { it.toInt() }
            return shown.any { it.chapter == c && o >= it.start && o < it.start + it.text.length.coerceAtLeast(1) }
        }
        val marked = marks.any { onView(it) }
        fun keep(set: Set<String>) { marks = set; prefs.edit().putStringSet("marks$id", set).apply() }

        if (panel) Dialog({ panel = false }, DialogProperties(usePlatformDefaultWidth = false)) {
            var tab by remember { mutableIntStateOf(0) }
            Surface(Modifier.width(420.dp).heightIn(max = 560.dp), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface) {
                Column {
                    TabRow(tab) { listOf("Chapters", "Bookmarks", "Notes").forEachIndexed { n, label -> Tab(tab == n, { tab = n }, text = { Text(label) }) } }
                    when (tab) {
                        0 -> LazyColumn(Modifier.weight(1f, fill = false)) {
                            itemsIndexed(book.chapters) { n, c ->
                                Text(c.title.replace(hidden, "").ifBlank { "Chapter ${n + 1}" }.replace("\n", " – "),
                                    Modifier.fillMaxWidth()
                                        .background(if (n == shown.first().chapter) MaterialTheme.colorScheme.primary.copy(alpha = 0.3f) else Color.Transparent)
                                        .clickable {
                                            panel = false
                                            scope.launch { pager.scrollToPage(pages.indexOfFirst { it.chapter == n && it.start >= 0 }.coerceAtLeast(0) / per) }
                                        }.padding(16.dp, 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        1 -> {
                            val list = marks.map { m -> m.split(":").map { it.toInt() } }.filter { it[0] < book.chapters.size }.sortedBy { find(it[0], it[1]) }
                            if (list.isEmpty()) Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) { Text("No bookmarks yet", color = Color.Gray) }
                            else LazyColumn(Modifier.weight(1f, fill = false)) {
                                items(list) { (c, o) ->
                                    Row(Modifier.fillMaxWidth().clickable { panel = false; scope.launch { pager.scrollToPage(find(c, o) / per) } }.padding(start = 16.dp),
                                        verticalAlignment = Alignment.CenterVertically) {
                                        Text("Chapter ${c + 1}, page ${find(c, o) + 1}", Modifier.weight(1f))
                                        TextButton({ keep(marks - "$c:$o") }) { Text("✕", color = Color.Gray) }
                                    }
                                }
                            }
                        }
                        else -> Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) { Text("Nothing here yet", color = Color.Gray) }
                    }
                }
            }
        }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClose, colors = ButtonDefaults.textButtonColors(contentColor = accent)) { Text("←", fontSize = 26.sp) }
                IconButton({ panel = true }) {
                    val tint = ink
                    Canvas(Modifier.size(24.dp).semantics { contentDescription = "Chapters and bookmarks" }) {
                        val u = 1.dp.toPx()
                        listOf(5f, 12f, 19f).forEach { y ->
                            drawCircle(tint, 1.7f * u, Offset(4 * u, y * u))
                            drawLine(tint, Offset(9 * u, y * u), Offset(21 * u, y * u), strokeWidth = 2 * u)
                        }
                    }
                }
                Text(book.title.ifBlank { "Untitled" }, Modifier.weight(1f).padding(horizontal = 8.dp), fontFamily = FontFamily.Serif, fontSize = 18.sp, color = ink.copy(alpha = 0.55f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                IconButton({ keep(if (marked) marks.filterNot { onView(it) }.toSet() else marks + "${shown.first().chapter}:${shown.first().start}") }) {
                    val tint = if (marked) accent else ink.copy(alpha = 0.4f)
                    Canvas(Modifier.size(18.dp, 24.dp).semantics { contentDescription = if (marked) "Remove bookmark" else "Add bookmark" }) {
                        val p = Path().apply { moveTo(0f, 0f); lineTo(this@Canvas.size.width, 0f); lineTo(this@Canvas.size.width, this@Canvas.size.height)
                            lineTo(this@Canvas.size.width / 2, this@Canvas.size.height * 0.7f); lineTo(0f, this@Canvas.size.height); close() }
                        drawPath(p, tint, style = if (marked) Fill else Stroke(2.dp.toPx()))
                    }
                }
                Box {
                    IconButton({ fontMenu = true }) {
                        Text("Aa", color = ink.copy(alpha = 0.55f), fontFamily = FontFamily.Serif, fontSize = 22.sp, modifier = Modifier.semantics { contentDescription = "Font" })
                    }
                    DropdownMenu(fontMenu, { fontMenu = false }) {
                        fonts.forEachIndexed { n, (name, family) ->
                            DropdownMenuItem({ Text(if (n == font) "✓ $name" else name, fontFamily = family) }, { font = n; prefs.edit().putInt("font", n).apply() })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            fun resize(to: Int) { size = to; prefs.edit().putInt("size", to).apply() }
                            TextButton({ resize(size - 1) }, enabled = size > 12) { Text("A−") }
                            Text("$size")
                            TextButton({ resize(size + 1) }, enabled = size < 36) { Text("A+") }
                        }
                        HorizontalDivider()
                        Text("Theme", Modifier.padding(horizontal = 16.dp, vertical = 4.dp), fontSize = 12.sp, color = Color.Gray)
                        (listOf("System") + readerThemes.map { it.first }).forEachIndexed { n, name ->
                            DropdownMenuItem({ Text(if (n == themeIdx) "✓ $name" else name) }, { themeIdx = n; prefs.edit().putInt("theme", n).apply() })
                        }
                    }
                }
            }
            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth()) { v ->
                Row(Modifier.fillMaxSize()) {
                    repeat(per) { n ->
                        Box(Modifier.weight(1f).fillMaxHeight().padding(vertical = 16.dp), contentAlignment = Alignment.TopCenter) {
                            views.getOrNull(v)?.getOrNull(n)?.let { p ->
                                val bytes = p.image?.let { book.images[it] }
                                if (bytes != null) Picture(bytes, Modifier.size(width, height)) else Text(p.text, Modifier.width(width), style = style)
                            }
                        }
                    }
                }
            }
            Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                @Composable fun arrow(label: String, enabled: Boolean, click: () -> Unit) =
                    Box(Modifier.size(44.dp, 36.dp).clip(RoundedCornerShape(6.dp)).clickable(enabled = enabled, onClick = click), contentAlignment = Alignment.Center) {
                        Text(label, fontSize = 30.sp, color = if (enabled) accent else Color.Gray.copy(alpha = 0.4f))
                    }
                Text("Chapter ${shown.first().chapter + 1}", fontSize = 14.sp)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    arrow("‹", current > 0) { scope.launch { pager.animateScrollToPage(current - 1) } }
                    LinearProgressIndicator({ last.toFloat() / pages.size }, Modifier.weight(1f), color = accent, trackColor = ink.copy(alpha = 0.2f))
                    arrow("›", current < views.lastIndex) { scope.launch { pager.animateScrollToPage(current + 1) } }
                }
                Box {
                    Text((if (shown.size > 1) "Pages $first–$last" else "Page $first") + " of ${pages.size} - ${last * 100 / pages.size}%",
                        Modifier.clip(RoundedCornerShape(6.dp)).clickable { chooser = true }.padding(horizontal = 12.dp, vertical = 2.dp))
                    DropdownMenu(chooser, { chooser = false }) {
                        var pos by remember { mutableFloatStateOf(first.toFloat()) }
                        Column(Modifier.width(300.dp).padding(horizontal = 16.dp)) {
                            Text("Go to page ${pos.roundToInt()} of ${pages.size}")
                            Slider(pos, { pos = it }, valueRange = 1f..pages.size.toFloat().coerceAtLeast(2f), steps = if (pages.size in 3..60) pages.size - 2 else 0,
                                onValueChangeFinished = { scope.launch { pager.scrollToPage((pos.roundToInt() - 1) / per) } })
                        }
                    }
                }
            }
        }
    }
    }
}

private class ReaderTheme(val bg: Color, val text: Color, val accent: Color, val worn: Color? = null)

private val readerThemes = listOf(
    "Light" to ReaderTheme(Color(0xFFFBFAF6), Color(0xFF1C1C1C), Color(0xFF9A6A12)),
    "Dark" to ReaderTheme(Color(0xFF141927), Color(0xFFE9E6DD), Color(0xFFE8B75A)),
    "Sepia" to ReaderTheme(Color(0xFFF4ECD8), Color(0xFF5B4636), Color(0xFF9A6A12)),
    "Coffee" to ReaderTheme(Color(0xFF2B1D14), Color(0xFFE3CFB4), Color(0xFFD9A25A)),
    "Night" to ReaderTheme(Color(0xFF000000), Color(0xFFB4B4B4), Color(0xFFE8B75A)),
    "Old map" to ReaderTheme(Color(0xFFD9BC8C), Color(0xFF3B2A18), Color(0xFF7A4A12), worn = Color(0xFF5E3F1C)))

/** Paper colour, plus (for themes with `worn`) darkened edges and a couple of coffee-ring stains. */
private fun DrawScope.paper(t: ReaderTheme) {
    drawRect(t.bg)
    val worn = t.worn ?: return
    drawRect(Brush.radialGradient(listOf(Color.Transparent, Color.Transparent, worn.copy(alpha = 0.6f)), center = center, radius = maxOf(size.width, size.height) * 0.72f))
    listOf(Triple(0.82f, 0.22f, 0.07f), Triple(0.14f, 0.78f, 0.05f)).forEach { (x, y, k) ->
        val at = Offset(size.width * x, size.height * y)
        drawCircle(worn.copy(alpha = 0.06f), size.width * k, at)
        drawCircle(worn.copy(alpha = 0.2f), size.width * k, at, style = Stroke(size.width * 0.006f))
    }
    drawRect(worn.copy(alpha = 0.45f), style = Stroke(10f))
}
