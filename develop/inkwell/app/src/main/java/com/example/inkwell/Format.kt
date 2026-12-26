package com.example.inkwell

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*

// Inline formats: invisible private-use characters, open = E000 + 2*bit, close = open + 1.
// Bits: 0 bold, 1 italic, 2 underline, 3 strike, 4 code, 5 super, 6 sub, 7 small caps, 8 highlight, 9 larger, 10 smaller.
// Line attributes: E100 center, E101 right, E102 justify, E103 drop cap, E104 indent (at the start of a line).
val tags = listOf("strong", "em", "u", "s", "code", "sup", "sub", "span class=\"sc\"", "mark", "span class=\"lg\"", "small")
val prefixes = listOf("", "## ", "### ", "- ", "> ")
val imageLine = Regex("!\\[]\\(([\\w.-]+)\\)")
val hidden = Regex("[\uE000-\uE1FF]")
// A line's block value: bits 0-2 kind, bits 3-4 alignment, bit 5 drop cap, bit 6 indent.
const val ALIGN = 0x18
const val DROP = 0x20
const val INDENT = 0x40
const val KEEP = ALIGN or INDENT
private fun mark(bit: Int, close: Boolean) = (0xE000 + bit * 2 + if (close) 1 else 0).toChar()
private fun closeTag(i: Int) = "</${tags[i].substringBefore(' ')}>"

class Parsed(val text: String, val mask: List<Int>, val blocks: List<Int>)

fun parse(body: String): Parsed {
    val text = StringBuilder()
    val mask = mutableListOf<Int>()
    val blocks = mutableListOf<Int>()
    body.split("\n").forEachIndexed { n, line ->
        if (n > 0) { text.append('\n'); mask.add(0) }
        var rest = line
        var b = 0
        while (rest.isNotEmpty() && rest[0].code in 0xE100..0xE104) {
            b = b or when (rest[0].code - 0xE100) { 0 -> 1 shl 3; 1 -> 2 shl 3; 2 -> 3 shl 3; 3 -> DROP; else -> INDENT }
            rest = rest.substring(1)
        }
        val kind = (1..4).firstOrNull { rest.startsWith(prefixes[it]) } ?: 0
        blocks.add(b or kind)
        var on = 0
        for (c in rest.substring(prefixes[kind].length)) {
            val code = c.code - 0xE000
            if (code in 0 until tags.size * 2) on = if (code % 2 == 0) on or (1 shl code / 2) else on and (1 shl code / 2).inv()
            else { text.append(c); mask.add(on) }
        }
    }
    return Parsed(text.toString(), mask, blocks)
}

/** Writes properly nested markers, so export produces valid XHTML. */
fun write(text: String, mask: List<Int>, blocks: List<Int>): String {
    var at = 0
    return text.split("\n").mapIndexed { n, line ->
        val b = blocks.getOrElse(n) { 0 }
        val out = StringBuilder()
        when ((b shr 3) and 3) { 1 -> out.append('\uE100'); 2 -> out.append('\uE101'); 3 -> out.append('\uE102') }
        if (b and DROP != 0) out.append('\uE103')
        if (b and INDENT != 0) out.append('\uE104')
        out.append(prefixes[b and 7])
        val open = mutableListOf<Int>()
        for (c in line) {
            val m = mask[at++]
            while (open.any { m and (1 shl it) == 0 }) out.append(mark(open.removeAt(open.lastIndex), true))
            for (t in tags.indices) if (m and (1 shl t) != 0 && t !in open) { open.add(t); out.append(mark(t, false)) }
            out.append(c)
        }
        while (open.isNotEmpty()) out.append(mark(open.removeAt(open.lastIndex), true))
        at++
        out.toString()
    }.joinToString("\n")
}

fun spanFor(mask: Int, block: Int): SpanStyle {
    var size = 1.0
    if (block == 1) size *= 1.25
    if (mask and 512 != 0) size *= 1.4
    if (mask and 1024 != 0) size *= 0.8
    if (mask and 96 != 0) size *= 0.75
    return SpanStyle(
        fontWeight = if (mask and 1 != 0 || block == 1 || block == 2) FontWeight.Bold else null,
        fontStyle = if (mask and 2 != 0 || block == 4) FontStyle.Italic else null,
        textDecoration = TextDecoration.combine(listOfNotNull(TextDecoration.Underline.takeIf { mask and 4 != 0 }, TextDecoration.LineThrough.takeIf { mask and 8 != 0 })),
        fontFamily = if (mask and 16 != 0) FontFamily.Monospace else null,
        fontSize = if (size != 1.0) size.em else TextUnit.Unspecified,
        baselineShift = when { mask and 32 != 0 -> BaselineShift.Superscript; mask and 64 != 0 -> BaselineShift.Subscript; else -> null },
        background = if (mask and 256 != 0) Color(0x66E8B75A) else Color.Unspecified,
        fontFeatureSettings = if (mask and 128 != 0) "smcp" else null)
}

fun paraFor(b: Int) = ParagraphStyle(
    textAlign = when ((b shr 3) and 3) { 1 -> TextAlign.Center; 2 -> TextAlign.End; 3 -> TextAlign.Justify; else -> TextAlign.Start },
    textIndent = if (b and INDENT != 0) TextIndent(firstLine = 24.sp) else null)

/** One span per run of identically styled characters, not one per character. */
fun AnnotatedString.Builder.runs(line: String, start: Int, mask: List<Int>, kind: Int, drop: Boolean = false) {
    var k = 0
    while (k < line.length) {
        val m = mask[start + k]
        var e = k + 1
        val cap = drop && k == 0
        if (!cap) while (e < line.length && mask[start + e] == m) e++
        val style = if (cap) spanFor(m, kind).merge(SpanStyle(fontSize = 2.6.em, fontWeight = FontWeight.Bold)) else spanFor(m, kind)
        withStyle(style) { append(line, k, e) }
        k = e
    }
}

/**
 * Builds the styled text. A line with alignment or indent is its own paragraph. A real newline next to a paragraph would add a
 * blank line, so those breaks use a zero-width space instead. Ordinary lines keep real newlines, so the cursor behaves normally.
 */
fun AnnotatedString.Builder.styledLines(lines: List<String>, mask: List<Int>, blocks: List<Int>, onBullet: (Int) -> Unit = {}) {
    var at = 0
    lines.forEachIndexed { n, line ->
        val b = blocks.getOrElse(n) { 0 }
        val own = b and (ALIGN or INDENT) != 0
        val last = n == lines.lastIndex
        val nextOwn = !last && blocks.getOrElse(n + 1) { 0 } and (ALIGN or INDENT) != 0
        fun body() {
            if (b and 7 == 3) { onBullet(at); append("• ") }
            runs(line, at, mask, b and 7, b and DROP != 0)
            if (!last) append(if (own || nextOwn) '\u200B' else '\n')
        }
        if (own) withStyle(paraFor(b)) { body() } else body()
        at += line.length + 1
    }
}

fun styled(body: String) = buildAnnotatedString {
    val p = parse(body)
    styledLines(p.text.split("\n"), p.mask, p.blocks)
}

/** For Markdown-style marks in imported TXT files. */
fun fromMarkdown(text: String): String {
    var s = text
    listOf("**", "*", "__", "~~", "`").forEachIndexed { bit, m ->
        val q = Regex.escape(m)
        s = s.replace(Regex("$q(?=\\S)(.+?)(?<=\\S)$q")) { "${mark(bit, false)}${it.groupValues[1]}${mark(bit, true)}" }
    }
    return s
}

private fun inlineHtml(s: String) = s.replace(hidden) {
    val code = it.value[0].code - 0xE000
    if (code !in 0 until tags.size * 2) "" else if (code % 2 == 0) "<${tags[code / 2]}>" else closeTag(code / 2)
}

private fun classes(attrs: String) = attrs.map { when (it) { '\uE100' -> "c"; '\uE101' -> "r"; '\uE102' -> "j"; '\uE103' -> "drop"; else -> "ind" } }
    .let { if (it.isEmpty()) "" else " class=\"${it.joinToString(" ")}\"" }

/** Chapter heading: inline formats per line, and the first line's alignment for the whole heading. Takes XML-escaped text. */
fun titleHtml(escaped: String): String {
    val lines = escaped.split("\n")
    val align = lines.first().takeWhile { it in '\uE100'..'\uE102' }
    return "<h1${classes(align)}>${lines.joinToString("<br/>") { l -> inlineHtml(l.dropWhile { it in '\uE100'..'\uE104' }) }}</h1>"
}

/** Takes XML-escaped text. */
fun toHtml(escaped: String): String {
    return escaped.split(Regex("\n\\s*\n")).filter { it.isNotBlank() }.joinToString("") { block ->
        val out = StringBuilder()
        val plain = mutableListOf<String>()
        var plainAttrs = ""
        fun flush() { if (plain.isNotEmpty()) out.append("<p${classes(plainAttrs)}>${plain.joinToString("<br/>")}</p>"); plain.clear() }
        block.trim('\n').lines().forEach { l ->
            val attrs = l.takeWhile { it in '\uE100'..'\uE104' }
            val line = l.drop(attrs.length)
            val c = classes(attrs)
            val html = when {
                imageLine.matches(line.trim()) -> "<p$c><img src=\"${line.trim().substringAfter('(').dropLast(1)}\" alt=\"\"/></p>"
                line.trim() == "* * *" -> "<hr/>"
                line.startsWith("### ") -> "<h3$c>${inlineHtml(line.drop(4))}</h3>"
                line.startsWith("## ") -> "<h2$c>${inlineHtml(line.drop(3))}</h2>"
                line.startsWith("- ") -> "<ul><li$c>${inlineHtml(line.drop(2))}</li></ul>"
                line.startsWith("&gt; ") -> "<blockquote$c>${inlineHtml(line.drop(5))}</blockquote>"
                else -> null
            }
            if (html == null) {
                if (plain.isNotEmpty() && attrs != plainAttrs) flush()
                plainAttrs = attrs; plain.add(inlineHtml(line))
                if ('\uE103' in attrs) flush() // a drop cap paragraph stands alone
            } else { flush(); out.append(html) }
        }
        flush(); out.toString()
    }.replace("</ul><ul>", "")
}

fun toMarks(html: String): String {
    var s = html
    listOf("b|strong", "i|em", "u", "s|del|strike", "code", "sup", "sub", null, "mark", null, "small").forEachIndexed { bit, tag ->
        if (tag != null) s = s.replace(Regex("(?i)<($tag)\\b[^>]*>"), mark(bit, false).toString()).replace(Regex("(?i)</($tag)>"), mark(bit, true).toString())
    }
    val stack = ArrayDeque<Int>()
    s = s.replace(Regex("(?i)<span\\b([^>]*)>|</span>")) { m ->
        if (m.value.startsWith("</")) stack.removeLastOrNull()?.takeIf { it >= 0 }?.let { mark(it, true).toString() }.orEmpty()
        else {
            val bit = when { "\"sc\"" in m.groupValues[1] -> 7; "\"lg\"" in m.groupValues[1] -> 9; else -> -1 }
            stack.addLast(bit)
            if (bit >= 0) mark(bit, false).toString() else ""
        }
    }
    s = s.replace(Regex("(?i)<(p|h1|h2|h3|li|blockquote)\\b([^>]*)>")) { m ->
        val a = m.groupValues[2]
        val flat = a.replace(" ", "")
        fun has(x: String) = Regex("class=\"[^\"]*\\b$x\\b").containsMatchIn(a)
        val attrs = buildString {
            when { has("c") || "text-align:center" in flat -> append('\uE100'); has("r") || "text-align:right" in flat -> append('\uE101'); has("j") || "text-align:justify" in flat -> append('\uE102') }
            if (has("drop")) append('\uE103')
            if (has("ind") || "text-indent" in flat) append('\uE104')
        }
        when (m.groupValues[1].lowercase()) {
            "h1" -> "<h1>$attrs"; "h2" -> "<h2>$attrs## "; "h3" -> "<p>$attrs### "; "li" -> "<p>$attrs- "; "blockquote" -> "<p>$attrs&gt; "; else -> "<p>$attrs"
        }
    }
    return s.replace(Regex("(?i)</(li|blockquote)>"), "</p>").replace(Regex("(?i)<hr\\b[^>]*>"), "<p>* * *</p>").replace(Regex("(?i)</?ul\\b[^>]*>"), "")
}
