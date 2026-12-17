package com.example.autob1.script

import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import com.example.autob1.ClickerService.InputInjector
import com.example.autob1.ClickerService.PersistentShell
import com.example.autob1.recorder.RecordedTouch
import com.example.autob1.recorder.TouchPoint
import com.example.autob1.recorder.TouchType
import kotlinx.coroutines.delay
import rikka.shizuku.Shizuku

/**
 * Performs recorded touches on the screen, the same way the auto clicker does:
 * fast Binder injection through Shizuku first (taps, long presses and swipes along their recorded
 * path and timing), and `input tap` / `input swipe` shell commands when that is not available.
 */
object TouchPlayer {
    private const val TAG = "TouchPlayer"

    @Volatile private var lastX = -1
    @Volatile private var lastY = -1
    @Volatile private var lastAt = 0L

    /** Prepares fast injection. Call off the main thread. Returns false when only the shell fallback will work. */
    fun prepare(): Boolean {
        if (InputInjector.init()) return true
        try {
            // Same as ClickerService: relax the hidden API policy, then try again.
            @Suppress("DEPRECATION")
            Shizuku.newProcess(
                arrayOf("sh", "-c", "settings put global hidden_api_policy 1; settings put global hidden_api_policy_p_apps 1"),
                null, null
            ).waitFor()
        } catch (e: Exception) {
            Log.w(TAG, "Could not relax hidden API policy: ${e.message}")
        }
        return InputInjector.init()
    }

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
