package com.example.autob1.script

/**
 * The list of everything a script can do, in one place (pure Kotlin, unit-tested).
 *
 * It feeds the "Actions help (-h)" screen and describes each step in the editor. The `syntax`
 * lines are the text form that hand-written scripts will use (phase 5), so the help screen
 * already documents that language.
 */
object ActionCatalog {

    /** One help entry: [syntax] is the text form, [example] a ready-to-use line. */
    data class Entry(
        val name: String,
        val syntax: String,
        val description: String,
        val example: String,
        val shellEquivalent: String? = null
    )

    /** A key a [Step.Key] can press: [code] is the Android KEYCODE_ name. */
    data class Key(val name: String, val code: String, val description: String)

    val KEYS: List<Key> = listOf(
        Key("HOME", "KEYCODE_HOME", "Go to the home screen"),
        Key("BACK", "KEYCODE_BACK", "Go back / close a popup"),
        Key("RECENTS", "KEYCODE_APP_SWITCH", "Open the recent apps"),
        Key("ENTER", "KEYCODE_ENTER", "Enter / send / confirm"),
        Key("DELETE", "KEYCODE_DEL", "Delete the character before the cursor"),
        Key("TAB", "KEYCODE_TAB", "Move to the next field"),
        Key("SPACE", "KEYCODE_SPACE", "Space"),
        Key("ESCAPE", "KEYCODE_ESCAPE", "Escape"),
        Key("UP", "KEYCODE_DPAD_UP", "Arrow up"),
        Key("DOWN", "KEYCODE_DPAD_DOWN", "Arrow down"),
        Key("LEFT", "KEYCODE_DPAD_LEFT", "Arrow left"),
        Key("RIGHT", "KEYCODE_DPAD_RIGHT", "Arrow right"),
        Key("VOLUME_UP", "KEYCODE_VOLUME_UP", "Volume up"),
        Key("VOLUME_DOWN", "KEYCODE_VOLUME_DOWN", "Volume down"),
        Key("MUTE", "KEYCODE_VOLUME_MUTE", "Mute / unmute"),
        Key("PLAY_PAUSE", "KEYCODE_MEDIA_PLAY_PAUSE", "Play or pause media"),
        Key("NEXT", "KEYCODE_MEDIA_NEXT", "Next track"),
        Key("PREVIOUS", "KEYCODE_MEDIA_PREVIOUS", "Previous track"),
        Key("WAKE", "KEYCODE_WAKEUP", "Turn the screen on"),
        Key("SLEEP", "KEYCODE_SLEEP", "Turn the screen off"),
        Key("POWER", "KEYCODE_POWER", "Press the power button"),
        Key("SCREENSHOT", "KEYCODE_SYSRQ", "Take a screenshot"),
        Key("NOTIFICATIONS", "KEYCODE_NOTIFICATION", "Open the notifications"),
        Key("SEARCH", "KEYCODE_SEARCH", "Search"),
        Key("CAMERA", "KEYCODE_CAMERA", "Camera button"),
    )

    fun keyByName(name: String): Key? = KEYS.firstOrNull { it.name.equals(name, ignoreCase = true) }

    /** Steps that build the script's structure, with recorded touches. */
    val STRUCTURE: List<Entry> = listOf(
        Entry("Touch", "touch <id>", "Performs a recorded tap, long press or swipe (ids are in Touch Recorder).",
            "touch 12", "input tap <x> <y>  /  input swipe …"),
        Entry("Wait", "wait <milliseconds>", "Pauses before the next step (1 ms to 1 hour). In text you can also " +
            "write 2s or 1m. (It is a switch with no conditions.)", "wait 500"),
        Entry("Loop", "loop <times> { … }", "Repeats the steps inside the braces 1 to 10,000 times. Loops can be nested.",
            "loop 3 { touch 15  wait 300 }"),
        Entry("Run script", "run \"<script name>\"", "Runs another saved script, then continues. A script can never run itself.",
            "run \"Close popup\""),
    )

    /** Phase 8: control flow. A switch is also how a script waits for something. */
    val CONTROL: List<Entry> = listOf(
        Entry("Switch", "switch within <time> { <condition> { … }  …  else { … } }", "Waits up to that time " +
            "(a number of seconds, or with ms, s, m or h; leave out \"within …\" to wait as long as the time " +
            "limit allows) for the FIRST of its conditions, then runs that condition's steps. If none happens " +
            "in time it runs else, or just goes on when there is no else. One condition plus else works like " +
            "an if.", "switch within 30s {\n  tap { key BACK }\n  button VOLUME_UP { run \"Other\" }\n  else { stop }\n}"),
        Entry("Condition: tap", "tap", "In a switch or on: you tap anywhere (your tap still reaches the app). " +
            "In a while: a finger is on the screen.", "switch within 10s { tap { touch 3 } }"),
        Entry("Condition: tap in an area", "tap in <left> <top> <right> <bottom>", "A tap that starts inside " +
            "the rectangle (screen pixels); in a while: a finger held inside it. In the editor you can draw it " +
            "on the screen.", "switch within 30s { tap in 0 0 540 400 { key HOME } }"),
        Entry("Condition: button", "button <VOLUME_UP|VOLUME_DOWN>", "A press of a physical button (it still " +
            "changes the volume); in a while: the button is held down.", "on button VOLUME_DOWN { stop }"),
        Entry("Condition: color", "color <x> <y> <RRGGBB> [tolerance <0-255>]", "The pixel at x, y shows that " +
            "color (checked about once a second with a screenshot, so it must stay on screen 1-1.5 s). Tolerance is how far each of red, green and blue may " +
            "differ (default ${Condition.Color.DEFAULT_TOLERANCE}). In the editor you can pick the point and " +
            "its color on the screen.", "while color 540 1200 33CC66 { touch 4 }"),
        Entry("Condition: and", "<condition> and <condition> [and …]", "All of them at the same time. In a " +
            "switch or on it happens the moment the last one joins while the others are still held, e.g. " +
            "both volume buttons pressed together. Each tap needs its own finger: tap and tap is two fingers " +
            "at once; tap in one area and tap in another is a finger in each. not goes with the condition " +
            "right after it (while only).",
            "switch within 30s { button VOLUME_DOWN and button VOLUME_UP { photo 0 } }"),
        Entry("While", "while [not] <condition | 1> { … }", "Repeats the steps while the condition holds, " +
            "checked before each round. 1 means always (until break, stop or the time limit); not turns a " +
            "condition around. The time limit always ends it.", "while not tap { touch 7  wait 1s }"),
        Entry("On (handler)", "on <condition> { … }", "At the top of a script: whenever the condition happens, " +
            "the step in progress is interrupted, these steps run, then the script goes on by restarting that " +
            "step. Put stop inside to end the run; break leaves the loop the script is in.",
            "on button VOLUME_DOWN { key HOME  stop }"),
        Entry("Stop", "stop", "Ends the run.", "switch within 5s { tap { stop } }"),
        Entry("Break", "break", "Leaves the loop or while it is in (in a called script outside loops: ends " +
            "that script).", "while 1 { touch 2  switch within 1s { tap { break } } }"),
    )

    /** Text form of a condition, e.g. `tap in 0 0 540 400` or `not button VOLUME_UP`. */
    fun describe(c: Condition): String = when (c) {
        Condition.Tap -> "tap"
        is Condition.TapIn -> "tap in ${c.left} ${c.top} ${c.right} ${c.bottom}"
        is Condition.Button -> "button ${c.key}"
        is Condition.Color -> "color ${c.x} ${c.y} ${hex(c.rgb)}" +
            if (c.tolerance != Condition.Color.DEFAULT_TOLERANCE) " tolerance ${c.tolerance}" else ""
        Condition.Always -> "1"
        is Condition.Not -> "not ${describe(c.inner)}"
        is Condition.All -> c.parts.joinToString(" and ") { describe(it) }
    }

    /** The first line of a switch: `switch within 30s`, `switch` (no time) or `wait 500` (a pause). */
    fun describeSwitch(s: Step.Switch): String = when {
        s.isPause && s.withinMs != null -> "wait ${s.withinMs}"
        else -> "switch" + (s.withinMs?.let { " within ${ScriptText.formatLimit(it)}" } ?: "")
    }

    /** "33CC66" for 0x33CC66. */
    fun hex(rgb: Int) = String.format(java.util.Locale.US, "%06X", rgb and 0xFFFFFF)

    /** Lines that only exist in text scripts (phase 5: Scripts → Write / Import / Edit as text). */
    val TEXT: List<Entry> = listOf(
        Entry("Name", "name \"<script name>\"", "The script's name. Optional, once, at the top.", "name \"Open and farm\""),
        Entry("Time limit", "limit <time>", "The script's time limit, 1 s to 24 h: a number of seconds, or with " +
            "s, m or h. Optional (default 60 s).", "limit 5m"),
        Entry("Comment", "# <anything>", "Ignored, until the end of the line. Also works after a step.", "touch 12  # open menu"),
    )

    /** The extra actions (phase 4). */
    val ACTIONS: List<Entry> = listOf(
        Entry("Key", "key <KEY>", "Presses a key or button. KEY is one of the names listed below.",
            "key BACK", "input keyevent KEYCODE_BACK"),
        Entry("Type text", "type \"<text>\"", "Types text into the field that has focus. Letters, digits and symbols " +
            "of a normal keyboard; no emoji.", "type \"hello world\"", "input text 'hello%sworld'"),
        Entry("Open app", "open <package>", "Opens an app by its package name, as from the launcher.",
            "open com.whatsapp", "monkey -p com.whatsapp -c android.intent.category.LAUNCHER 1"),
        Entry("Close app", "close <package>", "Closes an app completely (force stop), so the next open starts fresh.",
            "close com.whatsapp", "am force-stop com.whatsapp"),
        Entry("Photo", "photo <camera> [zoom <1-10>x] [flash off|on|auto]", "Takes a photo with that camera " +
            "and saves it to the Gallery (Pictures/AutoClicker). zoom is digital (up to what the camera allows). " +
            "The camera ids of this phone are listed at the end of this screen. A small camera window shows " +
            "for a moment while it takes the photo.", "photo 0 zoom 2x flash auto"),
        Entry("Video", "video <camera> <time> [zoom <1-10>x] [light on] [mute] [while|when <condition>]",
            "Records a video for that time (e.g. 30s, 2m) and saves it to the Gallery (Movies/AutoClicker). " +
            "The script waits until it ends; Stop ends it early and keeps it. light on keeps the flash lit; " +
            "mute records without sound. A small camera window shows while recording. With while <condition> " +
            "it records only while the condition holds (a finger down, a button held, a color shown), the time " +
            "being the most; if it isn't true at the start nothing is recorded. when <condition> first waits " +
            "for it to become true (as long as the time limit allows), then records while it stays true.",
            "video 0 60s when tap"),
        Entry("Shell command", "shell \"<command>\"", "Advanced: runs any shell command through Shizuku and waits for it " +
            "to finish. It runs with shell permissions WITHOUT asking: only use commands you understand.",
            "shell \"cmd statusbar expand-notifications\""),
    )

    // ── Describing steps ─────────────────────────────────────────────────

    /** Short text for an action step, e.g. `key BACK` or `open com.whatsapp`. [appLabel] adds an app's name. */
    fun describe(action: Step.Action, appLabel: (String) -> String? = { null }): String = when (action) {
        is Step.Key -> "key ${action.key}"
        is Step.TypeText -> "type ${quoted(action.text)}"
        is Step.OpenApp -> "open ${withLabel(action.packageName, appLabel)}"
        is Step.CloseApp -> "close ${withLabel(action.packageName, appLabel)}"
        is Step.Shell -> "shell ${quoted(action.command)}"
        is Step.Photo -> "photo ${action.camera}" + zoomText(action.zoom) +
            if (action.flash != Step.Flash.OFF) " flash ${action.flash.name.lowercase()}" else ""
        is Step.Video -> "video ${action.camera} ${ScriptText.formatLimit(action.durationMs)}" + zoomText(action.zoom) +
            (if (action.light) " light on" else "") + (if (!action.sound) " mute" else "") +
            (action.hold?.let { (if (action.waitForHold) " when " else " while ") + describe(it) } ?: "")
    }

    private fun withLabel(pkg: String, appLabel: (String) -> String?) =
        appLabel(pkg)?.let { "$it ($pkg)" } ?: pkg

    private fun quoted(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    // ── Shell form ───────────────────────────────────────────────────────

    /** The shell command that performs [action], or null when it cannot be expressed safely. */
    fun shellCommand(action: Step.Action): String? = when (action) {
        is Step.Key -> keyByName(action.key)?.let { "input keyevent ${it.code}" }
        is Step.TypeText -> if (action.text.isEmpty() || !isTypeable(action.text)) null
            else "input text " + shellQuote(action.text.replace(" ", "%s"))
        is Step.OpenApp -> if (!isValidPackage(action.packageName)) null
            else "monkey -p ${action.packageName} -c android.intent.category.LAUNCHER 1"
        is Step.CloseApp -> if (!isValidPackage(action.packageName)) null else "am force-stop ${action.packageName}"
        is Step.Shell -> action.command.takeIf { it.isNotBlank() }
        is Step.Photo, is Step.Video -> null // done by the app itself (CameraActivity), not a shell command
    }

    private val cameraRe = Regex("""\d+(:\d+)?""")

    /** " zoom 2x" (nothing for 1x). */
    private fun zoomText(z: Float) = if (z == 1f) "" else " zoom ${formatZoom(z)}"

    /** "2x", "1.5x". */
    fun formatZoom(z: Float): String =
        (if (z == z.toInt().toFloat()) z.toInt().toString() else String.format(java.util.Locale.US, "%.1f", z)) + "x"

    /** Reads "2x", "2", "1.5x" → 2.0, 2.0, 1.5; null when not a zoom between MIN_ZOOM and MAX_ZOOM. */
    fun parseZoom(s: String): Float? {
        val v = s.lowercase().removeSuffix("x").toFloatOrNull() ?: return null
        return v.takeIf { it >= Script.MIN_ZOOM && it <= Script.MAX_ZOOM }
    }

    /** True for a camera id such as "0" or "0:4" (logical camera : physical lens). */
    fun isValidCamera(id: String) = cameraRe.matches(id)

    /** Wraps [s] in single quotes for `sh`, so spaces and symbols are passed through literally. */
    fun shellQuote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private val packageRe = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+""")

    /** True for a well-formed package name such as `com.whatsapp` (also keeps shell commands safe). */
    fun isValidPackage(pkg: String) = packageRe.matches(pkg)

    /** True when every character can be typed with a plain keyboard (printable ASCII). */
    fun isTypeable(text: String) = text.all { it in ' '..'~' }
}
