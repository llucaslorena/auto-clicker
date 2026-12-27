package com.example.autob1.script

/**
 * The list of everything a script can do, in one place (pure Kotlin, unit-tested).
 *
 * It feeds the Help screen and describes each step in the editor. The `syntax`
 * lines are the text form that hand-written scripts will use (phase 5), so the help screen
 * already documents that language.
 */
object ActionCatalog {

    /**
     * One help entry: [syntax] is the text form, [example] a ready-to-use line, [notes] how it
     * works and its limits ("ⓘ How it works" in Help).
     */
    data class Entry(
        val name: String,
        val syntax: String,
        val description: String,
        val example: String,
        val shellEquivalent: String? = null,
        val notes: String? = null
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
        Entry("Touch", "touch <id>", "Performs a recorded tap, long press, swipe or multi-finger gesture " +
            "(the ids are in Touch Recorder).", "touch 12", "input tap <x> <y>  /  input swipe …",
            notes = "It happens where it was recorded, with its recorded timing and path. A touch that would land " +
                "on the Stop bubble is ignored, so drag the bubble away from the spots the script touches. " +
                "Several fingers need the fast method; the backup shell commands replay only the first finger."),
        Entry("Wait", "wait <milliseconds>", "Pauses before the next step (1 ms to 1 hour). In text you can also " +
            "write 2s or 1m.", "wait 500",
            notes = "It is cut short when the script's time limit (or the for time of a while around it) is " +
                "reached. Inside the app it is a switch with no conditions."),
        Entry("Loop", "loop <times> { … }", "Repeats the steps inside the braces 1 to 10,000 times. Loops can be nested.",
            "loop 3 { touch 15  wait 300 }",
            notes = "An inner loop finishes all its rounds before the outer loop starts its next round. " +
                "break leaves the loop at once."),
        Entry("Run script", "run \"<script name>\"", "Runs another saved script, then continues.",
            "run \"Close popup\"",
            notes = "A script can never lead back to itself (A runs B runs A is refused), so every run ends. " +
                "The called script uses the caller's time limit."),
        Entry("Comment", "# <text>", "A note for you, kept with the script and shown in the editor as a gray " +
            "row. It does nothing when the script runs.", "# open the menu first",
            notes = "Only a line that starts with # is kept. A # after a step on the same line is not kept " +
                "(the app writes touch names there itself). A comment between a switch's conditions is not " +
                "kept either: put it inside a condition's { }."),
    )

    /** Why a single volume key press may seem to do nothing; shown in the help and the editor. */
    const val VOLUME_KEY_NOTE = "Volume keys: when nothing is playing, Android's first press only shows the " +
        "volume slider and doesn't change the volume; the next presses, while the slider shows, change it. " +
        "To change the volume from one step, press twice, e.g. loop 2 { key VOLUME_UP }, or play media first."

    fun isVolumeKey(name: String) = name.equals("VOLUME_UP", ignoreCase = true) || name.equals("VOLUME_DOWN", ignoreCase = true)

    /** What a switch, while, on or video-in-a-while can watch for. */
    val CONDITIONS: List<Entry> = listOf(
        Entry("Tap", "tap", "In a switch or on: you tap anywhere. In a while: a finger is on the screen.",
            "switch within 10s { tap { touch 3 } }",
            notes = "In a switch or on it happens when the finger lifts; inside an and it counts while the finger " +
                "is down. Your tap still reaches the app under it. Taps on the Stop bubble and the script's own " +
                "touches never count. Listening starts during the countdown, so the first tap counts."),
        Entry("Tap in an area", "tap in <left> <top> <right> <bottom>", "A tap that starts inside the rectangle " +
            "(screen pixels); in a while: a finger held inside it. In the editor you can draw it on the screen.",
            "switch within 30s { tap in 0 0 540 400 { key HOME } }",
            notes = "Like tap, but the finger must go down inside the area."),
        Entry("Button", "button <VOLUME_UP|VOLUME_DOWN>", "A press of a volume button; in a while: the button is held down.",
            "on button VOLUME_DOWN { stop }",
            notes = "The app only listens: the button still changes the volume. Listening starts during the " +
                "countdown, so the first press counts."),
        Entry("Color", "color <x> <y> <RRGGBB> [tolerance <0-255>]", "The pixel at x, y shows that color. " +
            "Tolerance is how far each of red, green and blue may differ (default ${Condition.Color.DEFAULT_TOLERANCE}). " +
            "In the editor you can pick the point and its color on the screen.",
            "while color 540 1200 33CC66 { touch 4 }",
            notes = "The screen is read with a screenshot about once every 1.2 s, so the color must stay on " +
                "screen for 1 to 1.5 s. A color that only flashes past is missed."),
        Entry("And", "<condition> and <condition> [and …]", "All of them at the same time, e.g. both volume " +
            "buttons pressed together.", "switch within 30s { button VOLUME_DOWN and button VOLUME_UP { photo 0 } }",
            notes = "In a switch or on it happens the moment the last one joins while the others are still held. " +
                "Each tap needs its own finger: tap and tap is two fingers at once; tap in one area and tap in " +
                "another is a finger in each. In a while, not goes with the condition right after it."),
    )

    /** Phase 8: control flow. A switch is also how a script waits for something. */
    val CONTROL: List<Entry> = listOf(
        Entry("Switch", "switch within <time> { <condition> { … }  …  else { … } }", "Waits up to that time " +
            "(a number of seconds, or with ms, s, m or h; leave out \"within …\" to wait as long as the time " +
            "limit allows) for the FIRST of its conditions, then runs that condition's steps. If none happens " +
            "in time it runs else, or just goes on when there is no else. One condition plus else works like " +
            "an if.", "switch within 30s {\n  tap { key BACK }\n  button VOLUME_UP { run \"Other\" }\n  else { stop }\n}",
            notes = "It watches all its conditions at once and the first one wins. With no conditions it just " +
                "waits, then runs else. In the run-time estimate it counts its whole time plus its longest branch."),
        Entry("While", "while [not] <condition | 1> [for <time>] { … }", "Repeats the steps while the condition " +
            "holds. 1 means always (until break, stop or the time limit); not turns a condition around; for " +
            "<time> makes it last at most that long.", "while not tap { touch 7  wait 1s }",
            notes = "The condition is checked at the start of each round only, so a round that has started always " +
                "finishes: in while tap { photo 0  wait 5s }, lifting the finger stops it only after the photo " +
                "and the 5 s wait. For a quick reaction, keep each round short (wait 1s instead of wait 5s). " +
                "A video with follow is the exception: it stops as soon as the while stops being true. for <time> " +
                "ends the while exactly at that time, even in the middle of a round, like the time limit."),
        Entry("On (handler)", "on <condition> { … }", "At the top of a script: whenever the condition happens, " +
            "these steps run. Put stop inside to end the run; break leaves the loop the script is in.",
            "on button VOLUME_DOWN { key HOME  stop }",
            notes = "It interrupts the step in progress, runs its steps, then the script goes on by starting that " +
                "step again. Several handlers of the same condition all run, top to bottom; a stop in one ends the run. " +
                "While handlers run, the condition happening again is ignored. A color counts each time it appears."),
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
    )

    /** The extra actions (phase 4). */
    val ACTIONS: List<Entry> = listOf(
        Entry("Key", "key <KEY>", "Presses a key or button. KEY is one of the names listed below.",
            "key BACK", "input keyevent KEYCODE_BACK", notes = VOLUME_KEY_NOTE),
        Entry("Type text", "type \"<text>\"", "Types text into the field that has focus. Letters, digits and symbols " +
            "of a normal keyboard; no emoji.", "type \"hello world\"", "input text 'hello%sworld'",
            notes = "It types into whatever field is active, so tap the field first (a touch step). Emoji and " +
                "other characters a keyboard can't type are not sent."),
        Entry("Open app", "open <package>", "Opens an app by its package name, as from the launcher.",
            "open com.whatsapp", "monkey -p com.whatsapp -c android.intent.category.LAUNCHER 1",
            notes = "It goes through the monkey tool, like the launcher icon. An app that isn't installed is " +
                "listed in the end-of-run message. Give it a moment to open (a wait) before touching it."),
        Entry("Close app", "close <package>", "Closes an app completely (force stop), so the next open starts fresh.",
            "close com.whatsapp", "am force-stop com.whatsapp",
            notes = "Force-stopping loses anything the app hadn't saved."),
        Entry("Photo", "photo <camera> [zoom <1-10>x] [flash off|on|auto]", "Takes a photo with that camera " +
            "and saves it to the Gallery (Pictures/AutoClicker). zoom is digital (up to what the camera allows). " +
            "The camera ids of this phone are listed at the end of this screen.", "photo 0 zoom 2x flash auto",
            notes = "Android only lets a visible app use the camera, so a camera window shows for about 2 s " +
                "(small in the corner or full screen, see Settings). The camera is opened up to 3 times before " +
                "giving up. It can't work with the screen off or locked."),
        Entry("Video", "video <camera> <time> [zoom <1-10>x] [light on] [mute] [follow]",
            "Records a video for that time (e.g. 30s, 2m) and saves it to the Gallery (Movies/AutoClicker). " +
            "The script waits until it ends. light on keeps the flash lit; mute records without sound; follow, " +
            "inside a while, stops it as soon as the while stops being true (the time is then the most it records).",
            "video 0 60s zoom 2x light on",
            notes = "The camera window stays for the whole recording. Stop and the time limit end it early and " +
                "still save it. follow uses the nearest while around the video: while tap { video 0 60s follow } " +
                "records while a finger is down; while 1 for 30s { … } makes it stop at 30 s. Outside a while, " +
                "follow does nothing."),
        Entry("Shell command", "shell \"<command>\"", "Advanced: runs any shell command through Shizuku and waits for it " +
            "to finish. It runs with shell permissions WITHOUT asking: only use commands you understand.",
            "shell \"cmd statusbar expand-notifications\"",
            notes = "It is stopped when the script's time limit is reached. Its problems are listed at the end of " +
                "the run. Imported and new shell commands are always shown before saving."),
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
            (if (action.follow) " follow" else "")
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
