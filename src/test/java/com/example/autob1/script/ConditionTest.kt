package com.example.autob1.script

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConditionTest {

    private val up = ButtonKey.VOLUME_UP.linuxCode
    private val down = ButtonKey.VOLUME_DOWN.linuxCode
    private fun holds(c: Condition, fingers: List<Pair<Int, Int>> = emptyList(), keys: Set<Int> = emptySet(),
                      color: (Condition.Color) -> Boolean = { false }) = Condition.holds(c, fingers, keys, color)

    @Test
    fun bothButtonsMustBeHeld() {
        val both = Condition.all(listOf(Condition.Button("VOLUME_DOWN"), Condition.Button("VOLUME_UP")))
        assertFalse(holds(both, keys = setOf(up)))
        assertFalse(holds(both, keys = setOf(down)))
        assertTrue(holds(both, keys = setOf(up, down)))
    }

    @Test
    fun eachTapNeedsItsOwnFinger() {
        val two = Condition.all(listOf(Condition.Tap, Condition.Tap))
        assertFalse(holds(two, listOf(5 to 5)))
        assertTrue(holds(two, listOf(5 to 5, 900 to 900)))

        val left = Condition.TapIn(0, 0, 540, 1000)
        val anywhere = Condition.TapIn(0, 0, 1080, 1000)
        val both = Condition.all(listOf(anywhere, left))
        // One finger on the left can't count for both areas.
        assertFalse(holds(both, listOf(100 to 100)))
        // The finger on the left must go to "left", the other to "anywhere" (needs re-matching).
        assertTrue(holds(Condition.all(listOf(anywhere, left)), listOf(100 to 100, 800 to 100)))
        assertTrue(holds(Condition.all(listOf(left, anywhere)), listOf(100 to 100, 800 to 100)))
        assertFalse(holds(both, listOf(800 to 100, 900 to 100)))
    }

    @Test
    fun notAndColorsMixIn() {
        val c = Condition.all(listOf(Condition.Not(Condition.Tap), Condition.Button("VOLUME_UP"), Condition.Color(1, 2, 0xFFFFFF)))
        assertTrue(holds(c, keys = setOf(up), color = { true }))
        assertFalse(holds(c, listOf(1 to 1), setOf(up), { true }))
        assertFalse(holds(c, keys = setOf(up), color = { false }))
        assertTrue(c.whileOnly)
        assertFalse(Condition.all(listOf(Condition.Tap, Condition.Button("VOLUME_UP"))).whileOnly)
    }

    @Test
    fun andsAreFlattenedAndOnePartStaysItself() {
        assertEquals(Condition.Tap, Condition.all(listOf(Condition.Tap)))
        val nested = Condition.all(listOf(Condition.Tap, Condition.all(listOf(Condition.Tap, Condition.Button("VOLUME_UP")))))
        assertEquals(Condition.All(listOf(Condition.Tap, Condition.Tap, Condition.Button("VOLUME_UP"))), nested)
    }
}
