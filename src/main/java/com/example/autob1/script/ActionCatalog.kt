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
            "write 2s or 1m.", "wait 500"),
        Entry("Loop", "loop <times> { … }", "Repeats the steps inside the braces 1 to 10,000 times. Loops can be nested.",
            "loop 3 { touch 15  wait 300 }"),
        Entry("Run script", "run \"<script name>\"", "Runs another saved script, then continues. A script can never run itself.",
            "run \"Close popup\""),
    )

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
    }

    /** Wraps [s] in single quotes for `sh`, so spaces and symbols are passed through literally. */
    fun shellQuote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private val packageRe = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+""")

    /** True for a well-formed package name such as `com.whatsapp` (also keeps shell commands safe). */
    fun isValidPackage(pkg: String) = packageRe.matches(pkg)

    /** True when every character can be typed with a plain keyboard (printable ASCII). */
    fun isTypeable(text: String) = text.all { it in ' '..'~' }
}
