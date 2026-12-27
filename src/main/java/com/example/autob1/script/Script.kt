package com.example.autob1.script

/**
 * One step of a script. Steps are mutable and compared by identity, so the editor can
 * select, move and edit a particular step inside the tree.
 */
sealed class Step {
    /** A step that holds other steps: loops, while loops, handlers and switch branches. */
    interface Block { val steps: MutableList<Step> }

    /** Performs a recorded touch (see recorder.RecordedTouch), referenced by id. */
    class Touch(var touchId: Long) : Step()

    /** Runs [steps] [times] times in a row. Loops can contain loops. */
    class Loop(var times: Int, override val steps: MutableList<Step> = mutableListOf()) : Step(), Block

    /** Runs all steps of another script, then continues. Never allowed to lead back to the caller. */
    class RunScript(var scriptId: Long) : Step()

    /**
     * Phase 8: waits up to [withinMs] (null = as long as the time limit allows) for the first of its
     * branches' conditions, then runs that branch; when the time runs out it runs the else branch
     * (condition null, always last) or just goes on. With no branches at all it is a plain pause,
     * written `wait 2s`.
     */
    class Switch(var withinMs: Long?, val branches: MutableList<Branch> = mutableListOf()) : Step() {
        /** A plain pause: no conditions and no else. */
        val isPause get() = branches.isEmpty()
        val cases get() = branches.filter { it.condition != null }
        val elseBranch get() = branches.firstOrNull { it.condition == null }
    }

    /** One branch of a [Switch]: its [condition], or null for else. */
    class Branch(var condition: Condition?, override val steps: MutableList<Step> = mutableListOf()) : Step(), Block

    /**
     * Repeats [steps] while [condition] is true, checked before each round (capped by the time limit).
     * With [forMs] it also ends that long after it started, even in the middle of a round.
     */
    class While(
        var condition: Condition,
        override val steps: MutableList<Step> = mutableListOf(),
        var forMs: Long? = null
    ) : Step(), Block

    /**
     * A handler at the top of a script: whenever [condition] happens during the run, the current
     * step is interrupted, [steps] run, and the script resumes by restarting that step.
     */
    class On(var condition: Condition, override val steps: MutableList<Step> = mutableListOf()) : Step(), Block

    /** A note for the reader, kept with the script (text: a line starting with #). Does nothing when run. */
    class Comment(var text: String) : Step()

    /** Ends the whole run. */
    class Stop : Step()

    /** Leaves the nearest loop or while (outside any loop: ends the current script). */
    class Break : Step()

    /** Phase 4 actions besides touches (see ActionCatalog for what each does). */
    sealed class Action : Step()

    /** Presses a key by its ActionCatalog name, e.g. "BACK". */
    class Key(var key: String) : Action()

    /** Types text into the focused field. */
    class TypeText(var text: String) : Action()

    /** Opens an app by package name. */
    class OpenApp(var packageName: String) : Action()

    /** Force-stops an app by package name. */
    class CloseApp(var packageName: String) : Action()

    /** Runs a shell command through Shizuku and waits for it. */
    class Shell(var command: String) : Action()

    /**
     * Phase 7: takes a photo with one camera and saves it to the Gallery. [camera] is a camera id
     * as Android numbers them ("0"), or "logical:physical" ("0:4") for one lens of a multi-lens camera.
     */
    class Photo(var camera: String, var flash: Flash = Flash.OFF, var zoom: Float = 1f) : Action()

    /**
     * Records a video of [durationMs] with one camera, saved to the Gallery (Movies/AutoClicker).
     * [light] keeps the flash on while recording; [sound] records the microphone too.
     *
     * With [follow] it stops early when the while around it stops being true (or at that while's
     * time), so [durationMs] is then the most it records.
     */
    class Video(
        var camera: String,
        var durationMs: Long,
        var zoom: Float = 1f,
        var light: Boolean = false,
        var sound: Boolean = true,
        var follow: Boolean = false
    ) : Action()

    enum class Flash { OFF, ON, AUTO }

    fun deepCopy(): Step = when (this) {
        is Touch -> Touch(touchId)
        is Loop -> Loop(times, copy(steps))
        is Switch -> Switch(withinMs, branches.mapTo(mutableListOf()) { Branch(it.condition, copy(it.steps)) })
        is Branch -> Branch(condition, copy(steps))
        is While -> While(condition, copy(steps), forMs)
        is On -> On(condition, copy(steps))
        is Comment -> Comment(text)
        is Stop -> Stop()
        is Break -> Break()
        is RunScript -> RunScript(scriptId)
        is Key -> Key(key)
        is TypeText -> TypeText(text)
        is OpenApp -> OpenApp(packageName)
        is CloseApp -> CloseApp(packageName)
        is Shell -> Shell(command)
        is Photo -> Photo(camera, flash, zoom)
        is Video -> Video(camera, durationMs, zoom, light, sound, follow)
    }

    companion object {
        /** A plain pause of [ms]: a switch with no conditions. */
        fun pause(ms: Long) = Switch(ms)

        /**
         * The steps that replace an old video with its own hold condition (before videos followed
         * their while): `video … while C` = `while C { video … follow  break }`, and `when C` first
         * waits for C with `while not C { }`. One video, recorded while C holds, as before.
         */
        fun oldHeldVideo(video: Video, hold: Condition, waitFirst: Boolean): List<Step> {
            video.follow = true
            val record = While(hold, mutableListOf(video, Break()))
            if (!waitFirst) return listOf(record)
            val notHold = (hold as? Condition.Not)?.inner ?: Condition.Not(hold)
            return listOf(While(notHold), record)
        }

        private fun copy(steps: List<Step>) = steps.mapTo(mutableListOf()) { it.deepCopy() }
    }
}

/**
 * A named list of steps. Every script has a time limit: when it is run (phase 3),
 * it is stopped once it has been running for [timeLimitMs], whatever step it is on.
 */
class Script(
    val id: Long,
    var name: String,
    var timeLimitMs: Long = DEFAULT_TIME_LIMIT_MS,
    val steps: MutableList<Step> = mutableListOf()
) {
    fun deepCopy() = Script(id, name, timeLimitMs, steps.mapTo(mutableListOf()) { it.deepCopy() })

    companion object {
        const val DEFAULT_TIME_LIMIT_MS = 60_000L
        const val MIN_TIME_LIMIT_MS = 1_000L
        const val MAX_TIME_LIMIT_MS = 24 * 60 * 60_000L
        const val MAX_LOOP_TIMES = 10_000
        const val MAX_WAIT_MS = 60 * 60_000L
        const val MIN_ZOOM = 1f
        const val MAX_ZOOM = 10f
        const val MIN_VIDEO_MS = 1_000L
        const val MAX_VIDEO_MS = 60 * 60_000L
    }
}

/**
 * What a switch, while or on checks. Immutable: the editor replaces it to change it.
 *
 * In a switch or on these are events (a tap happens, a button is pressed, the color appears);
 * in a while they are states (a finger is down, the button is held, the color is shown now).
 */
sealed class Condition {
    /** Switch/on: a real finger lifting anywhere. While: a finger is down anywhere. */
    object Tap : Condition()

    /** Switch/on: a real tap that starts inside this rectangle (screen pixels). While: a finger held in it. */
    data class TapIn(val left: Int, val top: Int, val right: Int, val bottom: Int) : Condition() {
        fun contains(x: Int, y: Int) = x in left until right && y in top until bottom
    }

    /** Switch/on: a physical button press; while: the button is held. [key] is a [ButtonKey] name. */
    data class Button(val key: String) : Condition()

    /** The pixel at ([x], [y]) shows [rgb] (0xRRGGBB), each channel within [tolerance]. */
    data class Color(val x: Int, val y: Int, val rgb: Int, val tolerance: Int = DEFAULT_TOLERANCE) : Condition() {
        fun matches(r: Int, g: Int, b: Int): Boolean =
            kotlin.math.abs(r - (rgb shr 16 and 0xFF)) <= tolerance &&
                kotlin.math.abs(g - (rgb shr 8 and 0xFF)) <= tolerance &&
                kotlin.math.abs(b - (rgb and 0xFF)) <= tolerance

        companion object {
            const val DEFAULT_TOLERANCE = 30
            const val MAX_TOLERANCE = 255
        }
    }

    /** `1`: always true (while only). */
    object Always : Condition()

    /** `not …`: true when [inner] is false (while only). */
    data class Not(val inner: Condition) : Condition()

    /**
     * `a and b and …`: all [parts] true at the same time, as states (a finger down, a button held,
     * the color shown). In a switch or on it happens the moment the last part joins while the others
     * still hold. Each tap part needs its own finger, so `tap and tap` is two fingers at once.
     * Parts are never [All] themselves.
     */
    data class All(val parts: List<Condition>) : Condition()

    /** True for conditions that only make sense in a while ([Always], [Not]). */
    val whileOnly: Boolean get() = this is Always || this is Not || (this is All && parts.any { it.whileOnly })

    companion object {
        /** [parts] joined with and; nested ands are flattened, one part stays itself. */
        fun all(parts: List<Condition>): Condition {
            val flat = parts.flatMap { if (it is All) it.parts else listOf(it) }
            return flat.singleOrNull() ?: All(flat)
        }

        /**
         * Whether [c] holds now, as a state: [fingers] are the screen points of the fingers down,
         * [keysDown] the Linux key codes held, [color] tells whether a color condition is shown.
         */
        fun holds(c: Condition, fingers: List<Pair<Int, Int>>, keysDown: Set<Int>, color: (Color) -> Boolean): Boolean = when (c) {
            Tap -> fingers.isNotEmpty()
            is TapIn -> fingers.any { c.contains(it.first, it.second) }
            is Button -> ButtonKey.byName(c.key)?.linuxCode in keysDown
            is Color -> color(c)
            Always -> true
            is Not -> !holds(c.inner, fingers, keysDown, color)
            is All -> {
                val taps = c.parts.filter { it is Tap || it is TapIn }
                c.parts.all { it in taps || holds(it, fingers, keysDown, color) } && fingersFor(taps, fingers)
            }
        }

        /** Whether every tap condition in [taps] can get a different finger (a small matching). */
        private fun fingersFor(taps: List<Condition>, fingers: List<Pair<Int, Int>>): Boolean {
            if (taps.size > fingers.size) return false
            val owner = IntArray(fingers.size) { -1 } // finger -> tap
            fun fits(tap: Condition, f: Pair<Int, Int>) = tap !is TapIn || tap.contains(f.first, f.second)
            fun assign(t: Int, seen: BooleanArray): Boolean {
                for (f in fingers.indices) {
                    if (seen[f] || !fits(taps[t], fingers[f])) continue
                    seen[f] = true
                    if (owner[f] < 0 || assign(owner[f], seen)) { owner[f] = t; return true }
                }
                return false
            }
            return taps.indices.all { assign(it, BooleanArray(fingers.size)) }
        }
    }
}

/** Buttons a script can wait for, with their Linux key codes (as read from /dev/input). */
enum class ButtonKey(val linuxCode: Int, val label: String) {
    VOLUME_UP(115, "KEY_VOLUMEUP"),
    VOLUME_DOWN(114, "KEY_VOLUMEDOWN");

    companion object {
        fun byName(name: String) = entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}
