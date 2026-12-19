package com.example.autob1.script

import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import com.example.autob1.ClickerService.InputInjector
import com.example.autob1.ClickerService.PersistentShell
import com.example.autob1.recorder.RecordedTouch
import com.example.autob1.recorder.TouchPoint
import com.example.autob1.recorder.TouchType
import kotlinx.coroutines.delay

/**
 * Performs recorded touches on the screen, the same way the auto clicker does:
 * fast Binder injection through Shizuku first (taps, long presses and swipes along their recorded
 * path and timing, and several fingers at once for MULTI touches such as a pinch), and
 * `input tap` / `input swipe` shell commands when that is not available (one finger only).
 */
object TouchPlayer {

    @Volatile private var lastX = -1
    @Volatile private var lastY = -1
    @Volatile private var lastAt = 0L

    /** Prepares fast injection. Call off the main thread. Returns false when only the shell fallback will work. */
    fun prepare(): Boolean = InputInjector.init()

    /**
     * True when a touch was just injected inside [rect]. Used by the floating Stop button, so a
     * script touch that lands on it does not stop the run.
     */
    fun injectedRecentlyInside(rect: Rect): Boolean =
        SystemClock.uptimeMillis() - lastAt < 500 && rect.contains(lastX, lastY)

    suspend fun perform(t: RecordedTouch) {
        when (t.type) {
            TouchType.TAP -> {
                mark(t.x, t.y)
                if (!InputInjector.injectTap(t.x.toFloat(), t.y.toFloat())) PersistentShell.tap(t.x, t.y)
            }
            TouchType.LONG_PRESS -> {
                val hold = t.durationMs.coerceAtLeast(500)
                if (InputInjector.isReady) {
                    gesture(listOf(TouchPoint(t.x, t.y, 0), TouchPoint(t.x, t.y, hold)))
                } else {
                    mark(t.x, t.y)
                    PersistentShell.swipe(t.x, t.y, t.x, t.y, hold)
                    delay(hold)
                }
            }
            TouchType.MULTI -> {
                val fingers = t.fingers.filter { it.isNotEmpty() }
                if (InputInjector.isReady && fingers.isNotEmpty()) {
                    multiGesture(fingers)
                } else {
                    // `input` can only move one finger: replay the first finger as a swipe.
                    val f = fingers.firstOrNull() ?: listOf(TouchPoint(t.x, t.y, 0), TouchPoint(t.endX, t.endY, t.durationMs))
                    val dur = (f.last().t - f.first().t).coerceAtLeast(50)
                    delay(f.first().t)
                    mark(f.last().x, f.last().y)
                    PersistentShell.swipe(f.first().x, f.first().y, f.last().x, f.last().y, dur)
                    delay(dur)
                }
            }
            TouchType.SWIPE -> {
                val path = t.path.ifEmpty {
                    listOf(TouchPoint(t.x, t.y, 0), TouchPoint(t.endX, t.endY, t.durationMs.coerceAtLeast(50)))
                }
                if (InputInjector.isReady) {
                    gesture(path)
                } else {
                    val dur = t.durationMs.coerceAtLeast(50)
                    mark(t.endX, t.endY)
                    PersistentShell.swipe(t.x, t.y, t.endX, t.endY, dur)
                    delay(dur)
                }
            }
        }
    }

    /** Plays every finger together through fast injection (see MultiTouchPlan). */
    private suspend fun multiGesture(fingers: List<List<TouchPoint>>) {
        val events = MultiTouchPlan.build(fingers)
        if (events.isEmpty()) return
        val downTime = SystemClock.uptimeMillis()
        var lastSent: MultiTouchPlan.Event? = null
        try {
            for (e in events) {
                val wait = downTime + e.t - SystemClock.uptimeMillis()
                if (wait > 0) delay(wait)
                inject(downTime, e)
                lastSent = e
            }
        } finally {
            // Stopped in the middle (Stop button, time limit): lift every finger still down,
            // or the system would keep them pressed.
            val last = lastSent
            if (last != null && last.kind != MultiTouchPlan.Kind.UP) {
                inject(downTime, last.copy(kind = MultiTouchPlan.Kind.MOVE), cancel = true)
            }
        }
    }

    private fun inject(downTime: Long, e: MultiTouchPlan.Event, cancel: Boolean = false) {
            val n = e.pointers.size
            val props = Array(n) { i ->
                MotionEvent.PointerProperties().apply { id = e.pointers[i].id; toolType = MotionEvent.TOOL_TYPE_FINGER }
            }
            val coords = Array(n) { i ->
                MotionEvent.PointerCoords().apply {
                    x = e.pointers[i].x.toFloat(); y = e.pointers[i].y.toFloat(); pressure = 1f; size = 1f
                }
            }
            val base = when (e.kind) {
                MultiTouchPlan.Kind.DOWN -> MotionEvent.ACTION_DOWN
                MultiTouchPlan.Kind.POINTER_DOWN -> MotionEvent.ACTION_POINTER_DOWN
                MultiTouchPlan.Kind.MOVE -> MotionEvent.ACTION_MOVE
                MultiTouchPlan.Kind.POINTER_UP -> MotionEvent.ACTION_POINTER_UP
                MultiTouchPlan.Kind.UP -> MotionEvent.ACTION_UP
            }
            val action = if (cancel) MotionEvent.ACTION_CANCEL
                else base or (e.actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            e.pointers.firstOrNull()?.let { mark(it.x, it.y) }
            val ev = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, n, props, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            InputInjector.injectEvent(ev)
            ev.recycle()
    }

    /** Injects DOWN at the first point, MOVE at the middle ones and UP at the last, at their recorded times. */
    private suspend fun gesture(points: List<TouchPoint>) {
        if (points.isEmpty()) return
        val downTime = SystemClock.uptimeMillis()
        for ((i, p) in points.withIndex()) {
            val wait = downTime + p.t - SystemClock.uptimeMillis()
            if (wait > 0) delay(wait)
            val action = when (i) {
                0 -> MotionEvent.ACTION_DOWN
                points.lastIndex -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            mark(p.x, p.y)
            val ev = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, p.x.toFloat(), p.y.toFloat(), 0)
            ev.source = InputDevice.SOURCE_TOUCHSCREEN
            InputInjector.injectEvent(ev)
            ev.recycle()
        }
        if (points.size == 1) {
            // A single point still needs a finger lift.
            val p = points[0]
            val up = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, p.x.toFloat(), p.y.toFloat(), 0)
            up.source = InputDevice.SOURCE_TOUCHSCREEN
            InputInjector.injectEvent(up)
            up.recycle()
        }
    }

    private fun mark(x: Int, y: Int) {
        lastX = x; lastY = y; lastAt = SystemClock.uptimeMillis()
    }
}
