package com.example.autob1.script

/**
 * Indentation edits for the text script editor, pure Kotlin and unit-tested. Every function
 * takes the text and the selection, and returns the new text with the selection moved along.
 */
object TextIndent {

    const val STEP = "  "

    data class Edit(val text: String, val selStart: Int, val selEnd: Int)

    private fun lineStart(text: String, pos: Int): Int = text.lastIndexOf('\n', (pos - 1).coerceAtLeast(-1)).let {
        if (pos == 0) 0 else it + 1
    }

    /** Starts of the lines that [selStart]..[selEnd] touch (a selection ending at a line start leaves that line out). */
    private fun touchedLines(text: String, selStart: Int, selEnd: Int): List<Int> {
        val end = if (selEnd > selStart && text.getOrNull(selEnd - 1) == '\n') selEnd - 1 else selEnd
        val out = mutableListOf(lineStart(text, selStart))
        var i = text.indexOf('\n', out[0])
        while (i in 0 until end) {
            out.add(i + 1)
            i = text.indexOf('\n', i + 1)
        }
        return out
    }

    /** Tab: no selection inserts 2 spaces at the cursor; a selection indents every line it touches. */
    fun indent(text: String, selStart: Int, selEnd: Int): Edit {
        if (selStart == selEnd) {
            return Edit(text.substring(0, selStart) + STEP + text.substring(selStart), selStart + STEP.length, selStart + STEP.length)
        }
        val starts = touchedLines(text, selStart, selEnd)
        val sb = StringBuilder(text)
        for (s in starts.reversed()) sb.insert(s, STEP)
        val first = starts.first()
        return Edit(sb.toString(), selStart + if (selStart > first || selStart == first) STEP.length else 0,
            selEnd + STEP.length * starts.size)
    }

    /** Shift+tab: removes up to 2 leading spaces from every line the cursor or selection touches. */
    fun outdent(text: String, selStart: Int, selEnd: Int): Edit {
        val starts = touchedLines(text, selStart, selEnd)
        val sb = StringBuilder(text)
        var newStart = selStart
        var newEnd = selEnd
        for (s in starts.reversed()) {
            var n = 0
            while (n < STEP.length && sb.getOrNull(s + n) == ' ') n++
            if (n == 0) continue
            sb.delete(s, s + n)
            // Move the selection back by what was removed before it.
            newStart -= (selStart - s).coerceIn(0, n)
            newEnd -= (selEnd - s).coerceIn(0, n)
        }
        return Edit(sb.toString(), newStart.coerceAtLeast(0), newEnd.coerceAtLeast(0))
    }

    /** The leading spaces of the line holding [pos]. */
    fun indentOf(text: String, pos: Int): String {
        val start = lineStart(text, pos)
        var i = start
        while (i < text.length && text[i] == ' ') i++
        return text.substring(start, i)
    }

    /**
     * A newline was just typed, ending at [cursor] (the `\n` is at cursor - 1): indents the new
     * line like the one above, 2 more after a `{`. If that `{` has no matching `}` yet, the closing
     * `}` goes on its own line below, and the cursor stays on the indented line between.
     * Returns null when there is nothing to add.
     */
    fun onNewline(text: String, cursor: Int): Edit? {
        if (cursor < 1 || text.getOrNull(cursor - 1) != '\n') return null
        val prevEnd = cursor - 1
        val prevStart = lineStart(text, prevEnd)
        val prev = text.substring(prevStart, prevEnd)
        val base = prev.takeWhile { it == ' ' }
        val opens = codePart(prev).trimEnd().endsWith("{")
        val indent = if (opens) base + STEP else base
        // Only what follows the cursor on its line moves down with it.
        val restEnd = text.indexOf('\n', cursor).let { if (it < 0) text.length else it }
        val rest = text.substring(cursor, restEnd)
        val needClose = opens && rest.isBlank() && unclosed(text) > 0
        if (indent.isEmpty() && !needClose) return null
        val insert = indent + if (needClose) "\n" + base + "}" else ""
        val newText = text.substring(0, cursor) + insert + text.substring(cursor)
        return Edit(newText, cursor + indent.length, cursor + indent.length)
    }

    /**
     * A `}` was just typed before [cursor]: on a line of only spaces, it moves back 2 so it lines
     * up with its block. Returns null when nothing changes.
     */
    fun onCloseBrace(text: String, cursor: Int): Edit? {
        if (cursor < 1 || text.getOrNull(cursor - 1) != '}') return null
        val start = lineStart(text, cursor - 1)
        val before = text.substring(start, cursor - 1)
        if (before.length < STEP.length || before.any { it != ' ' }) return null
        val newText = text.substring(0, start) + before.drop(STEP.length) + text.substring(cursor - 1)
        return Edit(newText, cursor - STEP.length, cursor - STEP.length)
    }

    /** A line without its `#` comment and without quoted texts (so braces in them don't count). */
    private fun codePart(line: String): String {
        val sb = StringBuilder()
        var inQuote = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (inQuote) {
                if (c == '\\') i++ else if (c == '"' || c == '”' || c == '“') inQuote = false
            } else {
                if (c == '#') break
                if (c == '"' || c == '“' || c == '”') inQuote = true else sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    /** How many `{` are still open in the whole text (ignoring comments and quotes). */
    fun unclosed(text: String): Int = text.split('\n').sumOf { line ->
        val code = codePart(line)
        code.count { it == '{' } - code.count { it == '}' }
    }
}
