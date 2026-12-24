package com.example.inkwell

import androidx.compose.ui.text.*
import androidx.compose.ui.text.input.*

class Rich(val value: TextFieldValue, val mask: List<Int>, val blocks: List<Int>, val typing: Int? = null, shared: Lazy<String>? = null) {
    private val text get() = value.text
    private val cache = shared ?: lazy { write(value.text, mask, blocks) }
    /** Serialized once per edit; moving the cursor reuses it. */
    val body get() = cache.value
    fun copy(value: TextFieldValue = this.value, mask: List<Int> = this.mask, blocks: List<Int> = this.blocks, typing: Int? = this.typing) =
        Rich(value, mask, blocks, typing, if (mask === this.mask && blocks === this.blocks && value.text == this.value.text) cache else null)
    private fun lineOf(at: Int): Int { var n = 0; for (k in 0 until at) if (text[k] == '\n') n++; return n }
    private fun has(i: Int, m: Int) = i in text.indices && mask[i] and m != 0
    private fun inherited(at: Int) = if (at > 0 && text[at - 1] != '\n') mask[at - 1] else 0

    fun edit(v: TextFieldValue): Rich {
        val new = v.text
        if (new == text) return copy(value = v, typing = if (v.selection == value.selection) typing else null)
        val p = minOf(text.commonPrefixWith(new).length, value.selection.min, v.selection.min)
        val s = text.substring(p).commonSuffixWith(new.substring(p)).length
        val end = text.length - s
        val added = new.substring(p, new.length - s)
        val style = typing ?: if (end > p) mask[p] else inherited(p)
        val line = lineOf(p)
        val b = blocks[line]
        val kind = b and 7
        // Enter on an empty list item or quote ends it.
        if (added == "\n" && end == p && kind >= 3 && (p == 0 || text[p - 1] == '\n') && (p == text.length || text[p] == '\n'))
            return copy(blocks = blocks.mapIndexed { n, k -> if (n == line) k and KEEP else k })
        val carry = if (added == "\n") (b and KEEP) or (if (kind >= 3) kind else 0) else 0
        val removed = text.substring(p, end).count { it == '\n' }
        return Rich(v, mask.subList(0, p) + added.map { if (it == '\n') 0 else style } + mask.subList(end, mask.size),
            blocks.take(line + 1) + List(added.count { it == '\n' }) { carry } + blocks.drop(line + 1 + removed), typing)
    }

    fun active(bit: Int): Boolean {
        val m = 1 shl bit
        val sel = value.selection
        if (sel.collapsed) return typing?.let { it and m != 0 } ?: (has(sel.start, m) || has(sel.start - 1, m))
        var any = false
        for (k in sel.min until sel.max) {
            if (text[k].isWhitespace()) continue
            any = true
            if (!has(k, m)) return false
        }
        return any
    }

    fun toggle(bit: Int): Rich {
        val m = 1 shl bit
        val c = value.selection.min
        var from = c
        var to = value.selection.max
        if (value.selection.collapsed) {
            if (typing != null) return copy(typing = typing xor m)
            val formatted = has(c, m) || has(c - 1, m)
            val inWord = c > 0 && c < text.length && text[c - 1].isLetterOrDigit() && text[c].isLetterOrDigit()
            if (!formatted && !inWord) return copy(typing = inherited(c) xor m)
            val joins = { i: Int -> if (formatted) has(i, m) else i in text.indices && text[i].isLetterOrDigit() }
            while (joins(from - 1)) from--
            while (joins(to)) to++
        }
        val chars = (from until to).filter { !text[it].isWhitespace() }
        val off = chars.isNotEmpty() && chars.all { has(it, m) }
        return copy(mask = mask.mapIndexed { i, old -> if (i !in from until to || text[i] == '\n') old else if (off) old and m.inv() else old or m })
    }

    private fun selectedLines(): IntRange {
        val sel = value.selection
        val hi = if (sel.max > sel.min && text[sel.max - 1] == '\n') sel.max - 1 else sel.max
        return lineOf(sel.min)..lineOf(hi)
    }

    private fun breakAt(q: Int): Rich {
        val line = lineOf(q)
        return Rich(TextFieldValue(text.substring(0, q) + "\n" + text.substring(q), TextRange(q + 1)),
            mask.subList(0, q) + 0 + mask.subList(q, mask.size), blocks.take(line + 1) + blocks[line] + blocks.drop(line + 1), typing)
    }

    /** Splits the paragraph at both ends of a partial selection, so the selected text becomes its own paragraph. */
    private fun isolate(): Rich {
        val sel = value.selection
        if (sel.collapsed) return this
        var r = this
        var start = sel.min
        var end = sel.max
        if (end < text.length && text[end] != '\n' && text[end - 1] != '\n') r = r.breakAt(end)
        if (start > 0 && text[start - 1] != '\n') { r = r.breakAt(start); start++; end++ }
        return r.copy(value = r.value.copy(selection = TextRange(start, end)))
    }
    fun isBlock(kind: Int) = selectedLines().all { blocks[it] and 7 == kind }
    fun block(kind: Int): Rich {
        val r = isolate()
        val set = if (r.isBlock(kind)) 0 else kind
        val lines = r.selectedLines()
        return r.copy(blocks = r.blocks.mapIndexed { n, k -> if (n in lines) (k and 7.inv()) or set else k })
    }
    fun isAlign(a: Int) = selectedLines().all { (blocks[it] shr 3) and 3 == a }
    fun align(a: Int): Rich {
        val r = isolate()
        val set = if (r.isAlign(a)) 0 else a
        val lines = r.selectedLines()
        return r.copy(blocks = r.blocks.mapIndexed { n, k -> if (n in lines) (k and ALIGN.inv()) or (set shl 3) else k })
    }
    fun isFlag(f: Int) = selectedLines().all { blocks[it] and f != 0 }
    fun flag(f: Int): Rich {
        val r = if (f == INDENT) isolate() else this
        val on = r.isFlag(f)
        val lines = r.selectedLines()
        return r.copy(blocks = r.blocks.mapIndexed { n, k -> if (n in lines) (if (on) k and f.inv() else k or f) else k })
    }
}

fun rich(body: String, cursor: Int = 0) = parse(body).let {
    Rich(TextFieldValue(it.text, TextRange(cursor.coerceAtMost(it.text.length))), it.mask, it.blocks)
}

/** Styles the text in place and draws list bullets, without any visible markers. */
fun display(r: Rich) = VisualTransformation { source ->
    val lines = source.text.split("\n")
    val bullets = mutableListOf<Int>()
    val shown = buildAnnotatedString {
        var at = 0
        lines.forEachIndexed { n, line ->
            val b = r.blocks.getOrElse(n) { 0 }
            withStyle(paraFor(b)) {
                if (b and 7 == 3) { bullets.add(at); append("• ") }
                runs(line, at, r.mask, b and 7, b and DROP != 0)
                if (n < lines.lastIndex) append('\u200B')
            }
            at += line.length + 1
        }
    }
    TransformedText(shown, object : OffsetMapping {
        override fun originalToTransformed(offset: Int) = offset + 2 * bullets.count { it <= offset }
        override fun transformedToOriginal(offset: Int): Int {
            var result = offset
            bullets.forEachIndexed { i, start -> val at = start + 2 * i; if (offset > at) result -= minOf(2, offset - at) }
            return result
        }
    })
}
