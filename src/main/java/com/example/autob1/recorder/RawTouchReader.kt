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

    fun find(): TouchscreenInfo? = parse(dump())

    /** The text of `getevent -pl`: every input device with its events (also used for buttons). */
    fun dump(): String {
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
        return text.toString()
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
 * (first finger down → last finger up), following every finger (see MultiTouchTracker).
 */
class RawTouchReader(
    info: TouchscreenInfo,
    /** After every complete frame, once [fingersDown] is up to date. */
    private val onFrame: () -> Unit = {},
    /** One point list per finger, in the order the fingers went down. */
    private val onGesture: (List<List<RawPoint>>) -> Unit
) {
    private val tracker = MultiTouchTracker { gesture ->
        try { onGesture(gesture) } catch (e: Exception) { Log.e(TAG, "onGesture failed", e) }
    }
    private val reader = RawInputReader(info.devicePath) { type, code, value, timeMs ->
        tracker.handle(type, code, value, timeMs)
        if (type == MultiTouchTracker.EV_SYN && code == MultiTouchTracker.SYN_REPORT) {
            try { onFrame() } catch (e: Exception) { Log.e(TAG, "onFrame failed", e) }
        }
    }

    /** Blocks until [stop] is called or the stream ends. Returns the error that ended it, if any. */
    fun run(): Throwable? = reader.run()

    fun stop() = reader.stop()

    /** The fingers on the screen right now, in raw units (see MultiTouchTracker.fingersDown). */
    fun fingersDown(): List<RawPoint> = tracker.fingersDown
}

/**
 * Streams raw Linux `input_event`s from one device node, read through Shizuku (shell user).
 *
 * The node is read in binary with `cat` instead of parsing `getevent` text, because `cat` writes
 * every event as soon as it arrives while getevent's piped output may be buffered.
 */
class RawInputReader(
    private val devicePath: String,
    /** type, code, value, kernel time in ms; called on the reading thread. */
    private val onEvent: (Int, Int, Int, Long) -> Unit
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
            val p = Shizuku.newProcess(arrayOf("cat", devicePath), null, null)
            process = p
            if (stopped) { p.destroy(); return null }
            val input = DataInputStream(p.inputStream)
            Log.d(TAG, "Listening on $devicePath")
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
                onEvent(type, code, value, sec * 1000 + usec / 1000)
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
}

/** Finds which input devices report a given key, from `getevent -pl` text (see TouchscreenProbe.dump). */
object KeyDeviceProbe {
    private val deviceRe = Regex("""^add device \d+:\s*(\S+)""")

    /** Device paths whose event list contains [keyLabel], e.g. "KEY_VOLUMEUP". */
    fun devicesWithKey(text: String, keyLabel: String): List<String> {
        val out = mutableListOf<String>()
        var path: String? = null
        val keyRe = Regex("""(^|\s)${Regex.escape(keyLabel)}(\s|$)""")
        for (line in text.lineSequence()) {
            val m = deviceRe.find(line)
            if (m != null) { path = m.groupValues[1]; continue }
            val p = path ?: continue
            if (keyRe.containsMatchIn(line) && p !in out) out.add(p)
        }
        return out
    }
}
