package com.example.autob1.script

import com.example.autob1.recorder.TouchPoint
import org.junit.Assert.assertEquals
import org.junit.Test

class MultiTouchPlanTest {

    /** "t:KIND[index] id@x,y id@x,y" for each event. */
    private fun show(events: List<MultiTouchPlan.Event>) = events.map { e ->
        "${e.t}:${e.kind}[${e.actionIndex}] " + e.pointers.joinToString(" ") { "${it.id}@${it.x},${it.y}" }
    }

    private fun p(x: Int, y: Int, t: Long) = TouchPoint(x, y, t)

    @Test
    fun pinchOutWithTwoFingersDownTogether() {
        val events = MultiTouchPlan.build(listOf(
            listOf(p(500, 500, 0), p(400, 400, 50), p(300, 300, 100)),
            listOf(p(600, 600, 0), p(700, 700, 50), p(800, 800, 100)),
        ))
        assertEquals(listOf(
            "0:DOWN[0] 0@500,500",
            "0:POINTER_DOWN[1] 0@500,500 1@600,600",
            "50:MOVE[0] 0@400,400 1@700,700",
            "100:MOVE[0] 0@300,300 1@800,800",
            "100:POINTER_UP[0] 0@300,300 1@800,800",
            "100:UP[0] 1@800,800",
        ), show(events))
    }

    @Test
    fun secondFingerJoinsLaterAndLiftsFirst() {
        val events = MultiTouchPlan.build(listOf(
            listOf(p(10, 10, 0), p(10, 10, 300)),
            listOf(p(50, 50, 100), p(60, 60, 150), p(60, 60, 200)),
        ))
        assertEquals(listOf(
            "0:DOWN[0] 0@10,10",
            "100:POINTER_DOWN[1] 0@10,10 1@50,50",
            "150:MOVE[0] 0@10,10 1@60,60",
            "200:POINTER_UP[1] 0@10,10 1@60,60",
            "300:UP[0] 0@10,10",
        ), show(events))
    }

    @Test
    fun aSingleFingerIsAnOrdinarySwipe() {
        val events = MultiTouchPlan.build(listOf(listOf(p(1, 1, 0), p(2, 2, 40))))
        assertEquals(listOf("0:DOWN[0] 0@1,1", "40:MOVE[0] 0@2,2", "40:UP[0] 0@2,2"), show(events))
    }

    @Test
    fun aOnePointFingerStillLifts() {
        val events = MultiTouchPlan.build(listOf(listOf(p(5, 5, 0)), emptyList()))
        assertEquals(listOf("0:DOWN[0] 0@5,5", "0:UP[0] 0@5,5"), show(events))
    }

    @Test
    fun everyFingerThatGoesDownGoesUp() {
        val events = MultiTouchPlan.build(listOf(
            listOf(p(0, 0, 0), p(1, 1, 30)),
            listOf(p(5, 5, 10), p(6, 6, 30)),
            listOf(p(9, 9, 20), p(9, 9, 25)),
        ))
        val downs = events.count { it.kind == MultiTouchPlan.Kind.DOWN || it.kind == MultiTouchPlan.Kind.POINTER_DOWN }
        val ups = events.count { it.kind == MultiTouchPlan.Kind.UP || it.kind == MultiTouchPlan.Kind.POINTER_UP }
        assertEquals(3, downs)
        assertEquals(3, ups)
        assertEquals(MultiTouchPlan.Kind.UP, events.last().kind)
        assertEquals(1, events.count { it.kind == MultiTouchPlan.Kind.DOWN })
    }
}
