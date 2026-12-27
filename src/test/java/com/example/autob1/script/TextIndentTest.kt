package com.example.autob1.script

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextIndentTest {

    /** The text with the selection drawn in: [ and ] around it, or | for a cursor. */
    private fun show(e: TextIndent.Edit): String =
        if (e.selStart == e.selEnd) e.text.substring(0, e.selStart) + "|" + e.text.substring(e.selStart)
        else e.text.substring(0, e.selStart) + "[" + e.text.substring(e.selStart, e.selEnd) + "]" + e.text.substring(e.selEnd)

    @Test
    fun tabWithoutSelectionInsertsTwoSpacesAtTheCursor() {
        assertEquals("ab  |c", show(TextIndent.indent("abc", 2, 2)))
    }

    @Test
    fun tabIndentsEveryLineTheSelectionTouches() {
        val text = "a\nb\nc\nd"
        // From the middle of line "b" to the middle of line "c".
        assertEquals("a\n  [b\n  c]\nd", show(TextIndent.indent(text, 2, 5)))
        // A selection ending right at the start of a line leaves that line alone.
        assertEquals("  [a\n]b\nc\nd", show(TextIndent.indent(text, 0, 2)))
    }

    @Test
    fun shiftTabRemovesUpToTwoSpaces() {
        assertEquals("a\n|b", show(TextIndent.outdent("a\n  b", 4, 4)))
        assertEquals("a\n|b", show(TextIndent.outdent("a\n b", 3, 3)))
        assertEquals("a\n|b", show(TextIndent.outdent("a\nb", 2, 2)))   // nothing to remove
        assertEquals("  [x\ny\n z]", show(TextIndent.outdent("    x\n  y\n   z", 4, 14)))
    }

    @Test
    fun enterKeepsTheIndentAndAddsAfterABrace() {
        assertEquals("  a\n  |", show(TextIndent.onNewline("  a\n", 4)!!))
        // After an unclosed { : one more level, and the } goes on its own line.
        assertEquals("loop 3 {\n  |\n}", show(TextIndent.onNewline("loop 3 {\n", 9)!!))
        // When the } is already there, it is not added again.
        assertEquals("loop 3 {\n  |\n}", show(TextIndent.onNewline("loop 3 {\n\n}", 9)!!))
        // Braces in comments and quotes don't count.
        assertNull(TextIndent.onNewline("type \"{\"\n", 9))
        assertNull(TextIndent.onNewline("a\n", 2))
    }

    @Test
    fun aClosingBraceOnAnEmptyLineMovesBack() {
        assertEquals("loop 3 {\n  x\n}|", show(TextIndent.onCloseBrace("loop 3 {\n  x\n  }", 16)!!))
        assertNull(TextIndent.onCloseBrace("x }", 3))
    }
}
