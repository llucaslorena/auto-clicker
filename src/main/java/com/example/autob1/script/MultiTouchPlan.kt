package com.example.autob1.script

import com.example.autob1.recorder.TouchPoint

/**
 * Plans how to replay several fingers at once (pure Kotlin, unit-tested). TouchPlayer turns each
 * [Event] into one MotionEvent.
 *
 * Android describes multi-touch as: DOWN for the first finger, POINTER_DOWN for each extra
 * finger, MOVE with every finger's position, POINTER_UP when a finger lifts while others stay,
 * and UP for the last finger. Every event lists all fingers touching at that moment.
 */
object MultiTouchPlan {

    enum class Kind { DOWN, POINTER_DOWN, MOVE, POINTER_UP, UP }

    /** A finger in an event: [id] is its index in the recorded finger list (stays the same all along). */
    data class Pointer(val id: Int, val x: Int, val y: Int)

    /**
     * One event at [t] ms after the start. [pointers] are the fingers down at that moment, ordered
     * by id; [actionIndex] is the position in [pointers] of the finger going down or up.
     */
    data class Event(val t: Long, val kind: Kind, val actionIndex: Int, val pointers: List<Pointer>)

    fun build(fingers: List<List<TouchPoint>>): List<Event> {
        val paths = fingers.filter { it.isNotEmpty() }.map { p -> p.sortedBy { it.t } }
        if (paths.isEmpty()) return emptyList()
        val times = paths.flatMap { p -> p.map { it.t } }.toSortedSet()
        val start = paths.map { it.first().t }
        val end = paths.map { it.last().t }
        val next = IntArray(paths.size)               // next point of each finger to use
        val pos = arrayOfNulls<Pointer>(paths.size)   // where each finger is now (null: not down)
        val events = ArrayList<Event>()

        fun down() = pos.filterNotNull().sortedBy { it.id }

        for (t in times) {
            // 1. Fingers already down move to their point at t.
            var moved = false
            for (i in paths.indices) {
                val before = pos[i] ?: continue
                var now = before
                while (next[i] < paths[i].size && paths[i][next[i]].t <= t) {
                    val q = paths[i][next[i]++]
                    now = Pointer(i, q.x, q.y)
                }
                if (now != before) { pos[i] = now; moved = true }
            }
            if (moved) events.add(Event(t, Kind.MOVE, 0, down()))

            // 2. Fingers going down at t.
            for (i in paths.indices) {
                if (pos[i] != null || start[i] != t || next[i] != 0) continue
                val q = paths[i][0]
                next[i] = 1
                val wasEmpty = pos.all { it == null }
                pos[i] = Pointer(i, q.x, q.y)
                val now = down()
                events.add(Event(t, if (wasEmpty) Kind.DOWN else Kind.POINTER_DOWN, now.indexOfFirst { it.id == i }, now))
                // Points recorded at the very same time as the touch-down are already applied.
                while (next[i] < paths[i].size && paths[i][next[i]].t <= t) {
                    val r = paths[i][next[i]++]
                    pos[i] = Pointer(i, r.x, r.y)
                }
            }

            // 3. Fingers lifting at t (after reaching their last point).
            for (i in paths.indices) {
                if (pos[i] == null || end[i] != t || next[i] < paths[i].size) continue
                val now = down()
                events.add(Event(t, if (now.size == 1) Kind.UP else Kind.POINTER_UP, now.indexOfFirst { it.id == i }, now))
                pos[i] = null
            }
        }
        // A finger that somehow never lifted (bad data) lifts at the end, so no finger stays down.
        val lastT = times.last()
        while (pos.any { it != null }) {
            val now = down()
            val i = now.last().id
            events.add(Event(lastT, if (now.size == 1) Kind.UP else Kind.POINTER_UP, now.lastIndex, now))
            pos[i] = null
        }
        return events
    }
}
