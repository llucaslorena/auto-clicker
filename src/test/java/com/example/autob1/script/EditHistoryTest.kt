package com.example.autob1.script

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditHistoryTest {

    private fun s(text: String) = EditHistory.Snapshot(text, text.length, text.length)

    @Test
    fun typingIsGroupedUntilAPause() {
        val h = EditHistory(s(""))
        h.record(s("a"), 0)
        h.record(s("ab"), 300)
        h.record(s("abc"), 600)
        h.record(s("abcd"), 2000)   // after a pause: a new step
        assertEquals("abc", h.undo()!!.text)
        assertEquals("", h.undo()!!.text)
        assertFalse(h.canUndo)
        assertNull(h.undo())
    }

    @Test
    fun aNewLineAndAButtonEditAreStepsOfTheirOwn() {
        val h = EditHistory(s("x"))
        h.record(s("xa"), 0)
        h.record(s("xa\n"), 100)               // new line
        h.record(s("xa\n  "), 200, force = true) // ⇥
        h.record(s("xa\n  b"), 300)
        assertEquals("xa\n  ", h.undo()!!.text)
        assertEquals("xa\n", h.undo()!!.text)
        assertEquals("xa", h.undo()!!.text)
    }

    @Test
    fun redoGoesForwardAndANewChangeClearsIt() {
        val h = EditHistory(s(""))
        h.record(s("a"), 0, force = true)
        h.record(s("ab"), 10, force = true)
        h.undo()
        assertTrue(h.canRedo)
        assertEquals("ab", h.redo()!!.text)
        h.undo()
        h.record(s("ac"), 20)
        assertFalse(h.canRedo)
        assertNull(h.redo())
    }

    @Test
    fun keepsAtMostMaxSteps() {
        val h = EditHistory(s(""))
        repeat(EditHistory.MAX + 20) { h.record(s("x".repeat(it + 1)), it.toLong(), force = true) }
        var n = 0
        while (h.undo() != null) n++
        assertEquals(EditHistory.MAX - 1, n)
    }
}
