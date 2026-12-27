package com.example.autob1.script

import com.example.autob1.script.ScriptHighlight.Kind
import org.junit.Assert.assertEquals
import org.junit.Test

class ScriptHighlightTest {

    /** Each colored piece of [text] with its kind, e.g. "loop:KEYWORD". */
    private fun show(text: String) = ScriptHighlight.spans(text).joinToString(" ") { text.substring(it.start, it.end) + ":" + it.kind }

    @Test
    fun colorsWordsTextsNumbersBracesAndComments() {
        assertEquals(
            "loop:KEYWORD 3:NUMBER {:BRACE type:KEYWORD \"a # b\":STRING }:BRACE # note { x:COMMENT",
            show("loop 3 { type \"a # b\" } # note { x")
        )
    }

    @Test
    fun timesAndZoomAreNumbersAndUnknownWordsAreLeftAlone() {
        assertEquals("wait:KEYWORD 2s:NUMBER", show("wait 2s"))
        assertEquals("photo:KEYWORD 0:NUMBER zoom:KEYWORD 1.5x:NUMBER", show("photo 0 zoom 1.5x"))
        assertEquals("", show("hello world"))
        assertEquals(Kind.KEYWORD, ScriptHighlight.spans("WHILE").single().kind)   // case doesn't matter
    }

    @Test
    fun anUnclosedQuoteEndsAtTheLineEnd() {
        assertEquals("type:KEYWORD \"abc:STRING touch:KEYWORD 1:NUMBER", show("type \"abc\ntouch 1"))
    }
}
