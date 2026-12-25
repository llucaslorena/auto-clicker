package com.example.autob1.recorder

/**
 * Turns raw Linux multi-touch events (protocol B: slots and tracking ids) into finished gestures,
 * pure Kotlin so it can be unit-tested.
 *
 * A gesture starts when the first finger goes down and ends when the last finger lifts, so a pinch
 * (two fingers together) is one gesture. It is reported as one point list per finger, in the order
 * the fingers went down; each point has the event time in ms. Devices that only report BTN_TOUCH
 * (no tracking ids) are followed as a single finger.
 */
class MultiTouchTracker(private val onGesture: (List<List<RawPoint>>) -> Unit) {

    private class Slot {
        var x = 0          // last known position (the kernel skips values that did not change)
        var y = 0
        var finger: MutableList<RawPoint>? = null   // the path of the finger now in this slot
        var pendingDown = false
        var pendingUp = false
    }

    private val slots = HashMap<Int, Slot>()
    private var slot = 0
    private var sawTrackingId = false
    /** Fingers of the gesture in progress, in the order they went down (finished ones stay). */
    private val fingers = ArrayList<MutableList<RawPoint>>()

    private fun slot(i: Int) = slots.getOrPut(i) { Slot() }

    /** Where the fingers on the screen are now (raw units), as of the last complete frame. */
    @Volatile var fingersDown: List<RawPoint> = emptyList()
        private set

    fun handle(type: Int, code: Int, value: Int, timeMs: Long) {
        when (type) {
            EV_ABS -> when (code) {
                ABS_MT_SLOT -> slot = value
                ABS_MT_TRACKING_ID -> {
                    sawTrackingId = true
                    if (value < 0) slot(slot).pendingUp = true else slot(slot).pendingDown = true
                }
                ABS_MT_POSITION_X -> slot(slot).x = value
                ABS_MT_POSITION_Y -> slot(slot).y = value
            }
            // Older single-touch style devices only report BTN_TOUCH.
            EV_KEY -> if (code == BTN_TOUCH && !sawTrackingId) {
                if (value == 0) slot(0).pendingUp = true else slot(0).pendingDown = true
            }
            EV_SYN -> if (code == SYN_REPORT) onFrame(timeMs)
        }
    }

    private fun onFrame(timeMs: Long) {
        for (s in slots.values) {
            val f = s.finger
            if (s.pendingDown && f == null) {
                if (fingers.size < MAX_FINGERS) {
                    val path = arrayListOf(RawPoint(s.x, s.y, timeMs))
                    s.finger = path
                    fingers.add(path)
                }
            } else if (f != null) {
                val last = f.last()
                if (last.x != s.x || last.y != s.y) f.add(RawPoint(s.x, s.y, timeMs))
                if (s.pendingDown) {
                    // A new contact in a slot whose lift we missed: end the old finger here.
                    s.finger = null
                    if (fingers.size < MAX_FINGERS) {
                        val path = arrayListOf(RawPoint(s.x, s.y, timeMs))
                        s.finger = path
                        fingers.add(path)
                    }
                }
            }
            if (s.pendingUp) {
                s.finger?.let { path ->
                    // Always end with a point at lift time so the duration is right.
                    if (path.last().timeMs != timeMs) path.add(RawPoint(s.x, s.y, timeMs))
                }
                s.finger = null
            }
            s.pendingDown = false
            s.pendingUp = false
        }
        fingersDown = slots.values.filter { it.finger != null }.map { RawPoint(it.x, it.y, timeMs) }
        if (fingers.isNotEmpty() && slots.values.none { it.finger != null }) {
            val gesture = fingers.map { it.toList() }
            fingers.clear()
            onGesture(gesture)
        }
    }

    companion object {
        /** MotionEvent handles up to 10 pointers comfortably; more fingers are ignored. */
        const val MAX_FINGERS = 10

        const val EV_SYN = 0x00
        const val EV_KEY = 0x01
        const val EV_ABS = 0x03
        const val SYN_REPORT = 0x00
        const val BTN_TOUCH = 0x14a
        const val ABS_MT_SLOT = 0x2f
        const val ABS_MT_POSITION_X = 0x35
        const val ABS_MT_POSITION_Y = 0x36
        const val ABS_MT_TRACKING_ID = 0x39
    }
}
