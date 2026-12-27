package com.example.autob1.script

import android.app.Service
import android.graphics.Point
import android.graphics.Rect
import android.util.Log
import com.example.autob1.recorder.KeyDeviceProbe
import com.example.autob1.recorder.RawInputReader
import com.example.autob1.recorder.RawTouchReader
import com.example.autob1.recorder.ScreenMapper
import com.example.autob1.recorder.TouchscreenInfo
import com.example.autob1.recorder.TouchscreenProbe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Watches the conditions of switch, while and on steps (phase 8) during one script run.
 *
 * Taps and buttons are read from the raw input devices through Shizuku, like the touch recorder:
 * the app only listens, so the tap still reaches the app under it and the button still works.
 * Injected touches (the script's own) never show up there, so they can't trigger anything. Readers
 * start the first time a condition needs them and stop when the run ends ([close]).
 */
class ConditionWatcher(
    private val service: Service,
    private val scope: CoroutineScope,
    /** Taps on the floating Stop bubble don't count. */
    private val ignoreArea: () -> Rect
) {
    private val setup = Mutex()
    private var touchReader: RawTouchReader? = null
    private var touchInfo: TouchscreenInfo? = null
    private val taps = MutableSharedFlow<Point>(extraBufferCapacity = 16)
    private val keyReaders = HashMap<String, RawInputReader>()
    private val keys = MutableSharedFlow<Int>(extraBufferCapacity = 16)
    /** Linux key codes held down now. */
    private val keysDown = ConcurrentHashMap.newKeySet<Int>()
    /** A finger moved, went down or up, or a button was pressed or released: states may have changed. */
    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private var deviceDump: String? = null

    /**
     * Starts, ahead of time, the readers that [conditions] will need, so they are already listening
     * when the first step comes (finding and opening an input device takes up to about a second).
     * Problems are only logged here: the step that needs the condition reports them.
     */
    suspend fun prepareAll(conditions: Collection<Condition>) {
        for (c in conditions) {
            try { prepare(listOf(c)) } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "can't watch ${ActionCatalog.describe(c)} yet: ${e.message}")
            }
        }
    }

    /** Index of the first of [conditions] that happens within [timeoutMs], or null. */
    suspend fun waitForAny(conditions: List<Condition>, timeoutMs: Long): Int? {
        prepare(conditions)
        return withTimeoutOrNull(timeoutMs) { flow(conditions, colorOnlyWhenItAppears = false).first() }
    }

    /** Waits up to [timeoutMs] until [condition] holds as a state (as in a while); false if it never did. */
    suspend fun waitUntilTrue(condition: Condition, timeoutMs: Long): Boolean {
        prepare(listOf(condition))
        // A one-part "and" fires the moment its state becomes true (or at once if it is already).
        return withTimeoutOrNull(timeoutMs) { flow(listOf(Condition.All(listOf(condition))), colorOnlyWhenItAppears = false).first() } != null
    }

    /** Every time one of [conditions] happens, its index. A color counts each time it appears. */
    fun events(conditions: List<Condition>): Flow<Int> = channelFlow {
        prepare(conditions)
        flow(conditions, colorOnlyWhenItAppears = true).collect { send(it) }
    }

    /** Whether [condition] holds right now: a finger down (in the area), the button held, the color shown. */
    suspend fun isTrue(condition: Condition): Boolean {
        prepare(listOf(condition))
        val shown = HashMap<Condition.Color, Boolean>()
        for (c in colorsIn(condition)) shown[c] = colorShown(c, fresh = false)
        return holdsNow(condition) { shown[it] == true }
    }

    private fun holdsNow(c: Condition, color: (Condition.Color) -> Boolean): Boolean =
        Condition.holds(c, fingersOnScreen().map { it.x to it.y }, keysDown, color)

    private fun colorsIn(c: Condition): List<Condition.Color> = when (c) {
        is Condition.Color -> listOf(c)
        is Condition.Not -> colorsIn(c.inner)
        is Condition.All -> c.parts.flatMap { colorsIn(it) }
        else -> emptyList()
    }

    private fun fingersOnScreen(): List<Point> {
        val reader = touchReader ?: return emptyList()
        val info = touchInfo ?: return emptyList()
        val mapper = ScreenMapper.current(service, info)
        return reader.fingersDown().map { mapper.map(it) }.filter { !ignoreArea().contains(it.x, it.y) }
    }

    private suspend fun colorShown(c: Condition.Color, fresh: Boolean): Boolean {
        val v = ScreenColor.read(c.x, c.y, fresh) ?: return false
        return c.matches(v shr 16 and 0xFF, v shr 8 and 0xFF, v and 0xFF)
    }

    /** One stream of indexes for all [conditions] at once. */
    private fun flow(conditions: List<Condition>, colorOnlyWhenItAppears: Boolean): Flow<Int> = channelFlow {
        for ((i, c) in conditions.withIndex()) {
            when (c) {
                Condition.Tap -> launch { taps.collect { send(i) } }
                is Condition.TapIn -> launch { taps.collect { if (c.contains(it.x, it.y)) send(i) } }
                is Condition.Button -> {
                    val code = ButtonKey.byName(c.key)?.linuxCode ?: continue
                    launch { keys.collect { if (it == code) send(i) } }
                }
                is Condition.Color -> launch {
                    var misses = 0
                    var wasShown = colorOnlyWhenItAppears && colorShown(c, fresh = false)
                    while (true) {
                        val shown = colorShown(c, fresh = misses % 20 == 19)
                        if (shown && !wasShown) send(i)
                        wasShown = shown && colorOnlyWhenItAppears
                        if (!shown) misses++
                        delay(COLOR_POLL_MS)
                    }
                }
                // Fires when all parts become true together, re-checked after every touch frame,
                // button change and color read.
                is Condition.All -> launch {
                    val shown = ConcurrentHashMap<Condition.Color, Boolean>()
                    val colorRead = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
                    val colors = colorsIn(c).distinct()
                    for (col in colors) shown[col] = colorShown(col, fresh = false) // known before the first check
                    for (col in colors) launch {
                        delay(COLOR_POLL_MS)
                        var n = 0
                        while (true) {
                            shown[col] = colorShown(col, fresh = n++ % 20 == 19 && shown[col] != true)
                            colorRead.tryEmit(Unit)
                            delay(COLOR_POLL_MS)
                        }
                    }
                    var was: Boolean? = if (colorOnlyWhenItAppears) null else false
                    merge(changes, colorRead).onStart { emit(Unit) }.collect {
                        val now = holdsNow(c) { shown[it] == true }
                        // In an on handler a combo already true at the start waits until it is let go.
                        if (now && was == false) send(i)
                        was = now
                    }
                }
                Condition.Always, is Condition.Not -> {} // while only
            }
        }
    }

    /** Starts the readers [conditions] need. Throws when one can't be watched at all. */
    private suspend fun prepare(conditions: List<Condition>) = setup.withLock {
        for (c in conditions) prepareOne(c)
    }

    private suspend fun prepareOne(c: Condition) {
        when (c) {
            Condition.Tap, is Condition.TapIn -> startTouches()
            is Condition.Button -> startKey(ButtonKey.byName(c.key) ?: throw IllegalStateException("unknown button ${c.key}"))
            is Condition.Not -> prepareOne(c.inner)
            is Condition.All -> c.parts.forEach { prepareOne(it) }
            is Condition.Color, Condition.Always -> {}
        }
    }

    private suspend fun dump(): String =
        deviceDump ?: withContext(Dispatchers.IO) { TouchscreenProbe.dump() }.also { deviceDump = it }

    private suspend fun startTouches() {
        if (touchReader != null) return
        val info = TouchscreenProbe.parse(dump())
            ?: throw IllegalStateException("could not find the touchscreen to watch for taps")
        val reader = RawTouchReader(info, onFrame = { changes.tryEmit(Unit) }) { fingers ->
            val first = fingers.firstOrNull()?.firstOrNull() ?: return@RawTouchReader
            val p = ScreenMapper.current(service, info).map(first)
            if (!ignoreArea().contains(p.x, p.y)) taps.tryEmit(p)
        }
        touchInfo = info
        touchReader = reader
        scope.launch(Dispatchers.IO) { reader.run()?.let { Log.w(TAG, "touch reader ended: ${it.message}") } }
        delay(READER_WARMUP_MS)
    }

    private suspend fun startKey(key: ButtonKey) {
        val paths = KeyDeviceProbe.devicesWithKey(dump(), key.label)
        if (paths.isEmpty()) throw IllegalStateException("this phone has no ${key.name} button to watch")
        var started = false
        for (path in paths) {
            if (path in keyReaders) continue
            val reader = RawInputReader(path) { type, code, value, _ ->
                if (type != EV_KEY) return@RawInputReader
                when (value) {
                    1 -> { keysDown.add(code); keys.tryEmit(code); changes.tryEmit(Unit) }   // pressed
                    0 -> { keysDown.remove(code); changes.tryEmit(Unit) }                   // released (2 = auto-repeat)
                }
            }
            keyReaders[path] = reader
            scope.launch(Dispatchers.IO) { reader.run()?.let { Log.w(TAG, "key reader ended: ${it.message}") } }
            started = true
        }
        if (started) delay(READER_WARMUP_MS)
    }

    /** Stops every reader. Call when the run ends. */
    fun close() {
        touchReader?.stop()
        touchReader = null
        keyReaders.values.forEach { it.stop() }
        keyReaders.clear()
        keysDown.clear()
    }

    private companion object {
        const val TAG = "ConditionWatcher"
        const val EV_KEY = 0x01
        const val COLOR_POLL_MS = 150L
        /** Gives `cat` a moment to open the device, so a tap right away isn't missed. */
        const val READER_WARMUP_MS = 150L
    }
}
