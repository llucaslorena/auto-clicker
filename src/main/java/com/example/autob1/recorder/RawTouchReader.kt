package com.example.autob1.recorder

import android.os.Build
import android.util.Log
import rikka.shizuku.Shizuku
import java.io.DataInputStream
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The touchscreen's input device and the raw range of its X/Y axes. */
data class TouchscreenInfo(
    val devicePath: String,
    val name: String,
    val minX: Int, val maxX: Int,
    val minY: Int, val maxY: Int
)

/** A finger point in the touchscreen's raw units; [timeMs] is the kernel event time. */
data class RawPoint(val x: Int, val y: Int, val timeMs: Long)

private const val TAG = "RawTouchReader"

/**
 * Finds the touchscreen by running `getevent -pl` through Shizuku (shell user, which may
 * read /dev/input) and picking the device that reports multi-touch X/Y axes.
 */
object TouchscreenProbe {

    fun find(): TouchscreenInfo? {
        @Suppress("DEPRECATION")
        val proc = Shizuku.newProcess(arrayOf("getevent", "-pl"), null, null)
        // getevent -p normally exits by itself; make sure it never hangs us.
        val watchdog = Thread {
            try { Thread.sleep(5000); proc.destroy() } catch (_: InterruptedException) {}
        }.apply { isDaemon = true; start() }

        val text = StringBuilder()
        try {
            proc.inputStream.bufferedReader().use { r ->
                while (true) text.appendLine(r.readLine() ?: break)
            }
        } catch (e: Exception) {
            Log.w(TAG, "getevent -pl ended: ${e.message}")
        } finally {
            watchdog.interrupt()
            proc.destroy()
        }
        return parse(text.toString())
    }

    private val deviceRe = Regex("""^add device \d+:\s*(\S+)""")
    private val nameRe = Regex("""^\s*name:\s*"(.*)"""")
    private val axisRe = Regex(
        """(ABS_MT_POSITION_[XY])\s*:\s*value\s+-?\d+,\s*min\s+(-?\d+),\s*max\s+(-?\d+)"""
    )

    fun parse(text: String): TouchscreenInfo? {
        val found = mutableListOf<TouchscreenInfo>()
        var path: String? = null
        var name = ""
        var x: IntArray? = null
        var y: IntArray? = null

        fun flush() {
            val p = path; val xx = x; val yy = y
            if (p != null && xx != null && yy != null && xx[1] > xx[0] && yy[1] > yy[0]) {
                found.add(TouchscreenInfo(p, name, xx[0], xx[1], yy[0], yy[1]))
            }
        }

        for (line in text.lineSequence()) {
            deviceRe.find(line)?.let {
                flush()
                path = it.groupValues[1]; name = ""; x = null; y = null
                return@let
            }
            nameRe.find(line)?.let { name = it.groupValues[1] }
            axisRe.find(line)?.let {
                val range = intArrayOf(it.groupValues[2].toInt(), it.groupValues[3].toInt())
                if (it.groupValues[1].endsWith("X")) x = range else y = range
            }
        }
        flush()

        // Prefer a device that calls itself a touchscreen over e.g. a stylus digitizer.
        return found.firstOrNull { it.name.contains("touch", ignoreCase = true) } ?: found.firstOrNull()
    }
}

/**
 * Streams raw Linux input events from the touchscreen and turns them into finished gestures
 * (finger down → finger up). It only follows the first finger (multi-touch slot 0).
 *
 * The device node is read in binary with `cat` instead of parsing `getevent` text, because
 * `cat` writes every event as soon as it arrives while getevent's piped output may be buffered.
 */
class RawTouchReader(
    private val info: TouchscreenInfo,
    private val onGesture: (List<RawPoint>) -> Unit
) {
    @Volatile private var stopped = false
    @Volatile private var process: Process? = null

    /** Blocks until [stop] is called or the stream ends. Returns the error that ended it, if any. */
    fun run(): Throwable? {
        // struct input_event: timeval (2 × long) + u16 type + u16 code + s32 value.
        val is64 = Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()
        val size = if (is64) 24 else 16
        val buf = ByteArray(size)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)

        return try {
            @Suppress("DEPRECATION")
            val p = Shizuku.newProcess(arrayOf("cat", info.devicePath), null, null)
            process = p
            if (stopped) { p.destroy(); return null }
            val input = DataInputStream(p.inputStream)
            Log.d(TAG, "Listening on ${info.devicePath} (${info.name})")
            while (!stopped) {
                input.readFully(buf)
                val sec: Long; val usec: Long; val type: Int; val code: Int; val value: Int
                if (is64) {
                    sec = bb.getLong(0); usec = bb.getLong(8)
                    type = bb.getShort(16).toInt() and 0xffff
                    code = bb.getShort(18).toInt() and 0xffff
                    value = bb.getInt(20)
                } else {
                    sec = bb.getInt(0).toLong() and 0xffffffffL
                    usec = bb.getInt(4).toLong() and 0xffffffffL
                    type = bb.getShort(8).toInt() and 0xffff
                    code = bb.getShort(10).toInt() and 0xffff
                    value = bb.getInt(12)
                }
                handle(type, code, value, sec * 1000 + usec / 1000)
            }
            null
        } catch (e: EOFException) {
            if (stopped) null else e
        } catch (e: Throwable) {
            if (stopped) null else e
        } finally {
            process?.destroy()
        }
    }

    fun stop() {
        stopped = true
        process?.destroy()
    }

    // ── Event state machine ──────────────────────────────────────────────

    private var slot = 0
    private var x = 0          // last known position of slot 0 (the kernel skips unchanged values)
    private var y = 0
    private var pendingDown = false
    private var pendingUp = false
    private var down = false
    private val points = ArrayList<RawPoint>()

    private fun handle(type: Int, code: Int, value: Int, timeMs: Long) {
        when (type) {
            EV_ABS -> when (code) {
                ABS_MT_SLOT -> slot = value
                ABS_MT_TRACKING_ID -> if (slot == 0) { if (value < 0) pendingUp = true else pendingDown = true }
                ABS_MT_POSITION_X -> if (slot == 0) x = value
                ABS_MT_POSITION_Y -> if (slot == 0) y = value
            }
            // Older single-touch style devices only report BTN_TOUCH.
            EV_KEY -> if (code == BTN_TOUCH) { if (value == 0) pendingUp = true else pendingDown = true }
            EV_SYN -> if (code == SYN_REPORT) onFrame(timeMs)
        }
    }

    private fun onFrame(timeMs: Long) {
        if (pendingDown && !down) {
            down = true
            points.clear()
            points.add(RawPoint(x, y, timeMs))
        } else if (down) {
            val last = points.last()
            if (last.x != x || last.y != y) points.add(RawPoint(x, y, timeMs))
        }
        if (pendingUp && down) {
            down = false
            val last = points.last()
            // Always end with a point at lift time so the duration is right.
            if (last.timeMs != timeMs) points.add(RawPoint(x, y, timeMs))
            val gesture = points.toList()
            points.clear()
            try { onGesture(gesture) } catch (e: Exception) { Log.e(TAG, "onGesture failed", e) }
        }
        pendingDown = false
        pendingUp = false
    }

    private companion object {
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
