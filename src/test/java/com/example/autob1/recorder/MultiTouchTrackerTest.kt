package com.example.autob1.recorder

import com.example.autob1.recorder.MultiTouchTracker.Companion.ABS_MT_POSITION_X
import com.example.autob1.recorder.MultiTouchTracker.Companion.ABS_MT_POSITION_Y
import com.example.autob1.recorder.MultiTouchTracker.Companion.ABS_MT_SLOT
import com.example.autob1.recorder.MultiTouchTracker.Companion.ABS_MT_TRACKING_ID
import com.example.autob1.recorder.MultiTouchTracker.Companion.BTN_TOUCH
import com.example.autob1.recorder.MultiTouchTracker.Companion.EV_ABS
import com.example.autob1.recorder.MultiTouchTracker.Companion.EV_KEY
import com.example.autob1.recorder.MultiTouchTracker.Companion.EV_SYN
import com.example.autob1.recorder.MultiTouchTracker.Companion.SYN_REPORT
import org.junit.Assert.assertEquals
import org.junit.Test

class MultiTouchTrackerTest {

    private val gestures = mutableListOf<List<List<RawPoint>>>()
    private val tracker = MultiTouchTracker { gestures.add(it) }

    private fun slot(s: Int) = tracker.handle(EV_ABS, ABS_MT_SLOT, s, 0)
    private fun id(v: Int) = tracker.handle(EV_ABS, ABS_MT_TRACKING_ID, v, 0)
    private fun pos(x: Int, y: Int) { tracker.handle(EV_ABS, ABS_MT_POSITION_X, x, 0); tracker.handle(EV_ABS, ABS_MT_POSITION_Y, y, 0) }
    private fun syn(t: Long) = tracker.handle(EV_SYN, SYN_REPORT, 0, t)

    private fun show(g: List<List<RawPoint>>) = g.map { f -> f.joinToString(" ") { "${it.x},${it.y}@${it.timeMs}" } }

    @Test
    fun pinchIsOneGestureWithTwoFingers() {
        slot(0); id(1); pos(100, 100)
        slot(1); id(2); pos(200, 200)
        syn(0)
        slot(0); pos(90, 90)
        slot(1); pos(210, 210)
        syn(10)
        slot(0); id(-1)
        syn(20)
        assertEquals(0, gestures.size) // one finger still down
        slot(1); pos(220, 220)
        syn(30)
        id(-1)
        syn(40)
        assertEquals(1, gestures.size)
        assertEquals(listOf(
            "100,100@0 90,90@10 90,90@20",
            "200,200@0 210,210@10 220,220@30 220,220@40",
        ), show(gestures[0]))
    }

    @Test
    fun separateTapsAreSeparateGestures() {
        slot(0); id(5); pos(1, 1); syn(0)
        id(-1); syn(50)
        id(6); pos(2, 2); syn(100)
        id(-1); syn(120)
        assertEquals(listOf(listOf("1,1@0 1,1@50"), listOf("2,2@100 2,2@120")), gestures.map { show(it) })
    }

    @Test
    fun unchangedPositionsAreRememberedPerSlot() {
        // Slot 1's position is only sent once; slot 0 moving must not move slot 1.
        slot(1); id(1); pos(300, 300)
        slot(0); id(2); pos(10, 10)
        syn(0)
        pos(20, 20); syn(10)
        id(-1); slot(1); id(-1); syn(20)
        assertEquals(listOf("300,300@0 300,300@20", "10,10@0 20,20@10 20,20@20").sorted(), show(gestures[0]).sorted())
    }

    @Test
    fun singleTouchDevicesUseBtnTouch() {
        tracker.handle(EV_KEY, BTN_TOUCH, 1, 0); pos(7, 8); syn(0)
        tracker.handle(EV_KEY, BTN_TOUCH, 0, 0); syn(30)
        assertEquals(listOf(listOf("7,8@0 7,8@30")), gestures.map { show(it) })
    }
}
