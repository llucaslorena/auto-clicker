package com.example.autob1.script

/**
 * Where to color a text script (pure Kotlin, unit-tested): step and condition words, quoted
 * texts, comments, numbers and times, and braces. A small lexer with offsets, separate from
 * [ScriptText]'s parser, so a half-typed script still gets its colors.
 */
object ScriptHighlight {

    enum class Kind { KEYWORD, STRING, COMMENT, NUMBER, BRACE }

    data class Span(val start: Int, val end: Int, val kind: Kind)

    /** Words colored as keywords: every step word plus the words used inside steps. */
    val KEYWORDS: Set<String> = ScriptText.STEP_WORDS + setOf(
        "tap", "in", "button", "color", "tolerance", "and", "not", "else", "within", "for", "follow",
        "zoom", "flash", "light", "mute", "on", "off", "auto"
    )

    private val NUMBER = Regex("""\d+(\.\d+)?(ms|s|m|h|x)?""", RegexOption.IGNORE_CASE)
    private val QUOTES = "\"“”"

    fun spans(text: String): List<Span> {
        val out = mutableListOf<Span>()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '#' -> {
                    val start = i
                    while (i < text.length && text[i] != '\n') i++
                    out.add(Span(start, i, Kind.COMMENT))
                }
                c in QUOTES -> {
                    val start = i
                    i++
                    while (i < text.length && text[i] != '\n') {
                        if (text[i] == '\\') { i += 2; continue }
                        if (text[i] in QUOTES) { i++; break }
                        i++
                    }
                    out.add(Span(start, i.coerceAtMost(text.length), Kind.STRING))
                }
                c == '{' || c == '}' -> { out.add(Span(i, i + 1, Kind.BRACE)); i++ }
                c.isWhitespace() -> i++
                else -> {
                    val start = i
                    while (i < text.length && !text[i].isWhitespace() && text[i] !in "{}#" && text[i] !in QUOTES) i++
                    val word = text.substring(start, i)
                    when {
                        word.lowercase() in KEYWORDS -> out.add(Span(start, i, Kind.KEYWORD))
                        NUMBER.matches(word) -> out.add(Span(start, i, Kind.NUMBER))
                    }
                }
            }
        }
        return out
    }
}
