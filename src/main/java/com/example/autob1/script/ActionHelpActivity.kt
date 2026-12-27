package com.example.autob1.script

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Help: every step a script can use, with what it does, how it works (tap to open), its text
 * form, an example and the equivalent ADB shell command. Generated from [ActionCatalog], so it
 * always matches the app. A short summary and tappable contents come first.
 */
class ActionHelpActivity : AppCompatActivity() {

    private class Section(val title: String, val intro: String, val fill: () -> Unit)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val accent = Color.parseColor("#1E6FD9")

        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(column); setPadding(pad, pad, pad, pad); clipToPadding = false }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom)
            insets
        }

        fun text(s: String, size: Float = 14f, bold: Boolean = false, mono: Boolean = false, top: Int = 0) =
            TextView(this).apply {
                text = s
                textSize = size
                typeface = when {
                    mono && bold -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                    mono -> Typeface.MONOSPACE
                    bold -> Typeface.DEFAULT_BOLD
                    else -> Typeface.DEFAULT
                }
                setPadding(0, (top * dp).toInt(), 0, 0)
                setTextIsSelectable(true)
            }.also { column.addView(it) }

        fun link(s: String, size: Float = 15f, top: Int = 0, onClick: () -> Unit) =
            TextView(this).apply {
                text = s
                textSize = size
                setTextColor(accent)
                setPadding(0, (top * dp).toInt(), 0, (4 * dp).toInt())
                setOnClickListener { onClick() }
            }.also { column.addView(it) }

        fun entries(list: List<ActionCatalog.Entry>) {
            for (e in list) {
                text(e.name, 16f, bold = true, top = 16)
                text(e.description, 14f, top = 2)
                text("Text:  ${e.syntax}", 13f, mono = true, bold = true, top = 4)
                text("Example:  ${e.example}", 13f, mono = true, top = 2)
                e.shellEquivalent?.let { text("Same as:  adb shell $it", 12f, mono = true, top = 2) }
                e.notes?.let { notes ->
                    lateinit var body: TextView
                    val toggle = link("ⓘ How it works ▸", 14f, top = 4) {}
                    body = text(notes, 13f, top = 0).apply {
                        visibility = View.GONE
                        setPadding((10 * dp).toInt(), 0, 0, (4 * dp).toInt())
                    }
                    toggle.setOnClickListener {
                        val open = body.visibility != View.VISIBLE
                        body.visibility = if (open) View.VISIBLE else View.GONE
                        toggle.text = if (open) "ⓘ How it works ▾" else "ⓘ How it works ▸"
                    }
                }
            }
        }

        val sections = listOf(
            Section("Basics", "The steps every script is made of: recorded touches, waits, loops, other scripts " +
                "and comments.") { entries(ActionCatalog.STRUCTURE) },
            Section("Actions", "Things a script does besides touching the screen: keys, typing, apps, photos, " +
                "videos and shell commands.") { entries(ActionCatalog.ACTIONS) },
            Section("Conditions", "What a script can react to. They are used by switch, while and on (next " +
                "section).") { entries(ActionCatalog.CONDITIONS) },
            Section("Control", "Steps that decide what runs and when, like if, while and event handlers in a " +
                "programming language.") { entries(ActionCatalog.CONTROL) },
            Section("Script settings in text", "Lines that only exist in text scripts (Scripts → ✎ Write, " +
                "Edit as text, exported files).") { entries(ActionCatalog.TEXT) },
            Section("Key names", "The names to use with key.") {
                val width = ActionCatalog.KEYS.maxOf { it.name.length } + 2
                text(ActionCatalog.KEYS.joinToString("\n") { it.name.padEnd(width) + it.description }, 13f, mono = true, top = 6)
            },
            Section("Camera ids on this phone", "The ids to use with photo and video.") {
                val lenses = CameraLenses.list(this)
                text(if (lenses.isEmpty()) "This phone doesn't let apps use any camera."
                    else lenses.joinToString("\n") { "${it.id.padEnd(6)}${it.label}" }, 13f, mono = true, top = 6)
            },
            Section("Notes", "Good to know for every script.") {
                text(
                    "• Every script has a time limit: a run always ends there, even in the middle of a step.\n" +
                        "• Keys and typing use the fast Shizuku method when available; apps and shell commands " +
                        "always run as shell commands through Shizuku.\n" +
                        "• Problems (an app not installed, a failing command) are listed in the message at the end of the run.\n" +
                        "• Shell commands can change or delete things without asking. Test them first on a PC with " +
                        "adb shell <command>, and never run shell steps from a script you have not read.",
                    13f, top = 6
                )
            },
        )

        text("Help", 24f, bold = true)
        text("In short", 18f, bold = true, top = 12)
        text(
            "• A script is a list of steps, run from top to bottom.\n" +
                "• In the editor, add steps with + Touches, + Control, + Action and + Script. Select steps to " +
                "move them, put them in a Loop, or take them in and out of blocks with ⇥ In / ⇤ Out.\n" +
                "• Every step also has a text form (the \"Text:\" lines below), used in Scripts → ✎ Write and in " +
                "exported files.\n" +
                "• Conditions let a script react: to a tap, a tap in an area, a volume button or a color.\n" +
                "• A run always ends at the script's time limit, or when you tap the floating Stop bubble.\n" +
                "• Tap \"ⓘ How it works\" under an entry to see how it behaves and its limits.",
            14f, top = 4
        )

        text("Contents", 18f, bold = true, top = 16)
        val headers = mutableListOf<View>()
        sections.forEachIndexed { i, sec ->
            link("${i + 1}. ${sec.title}", 15f, top = 2) { scroll.smoothScrollTo(0, headers[i].top) }
        }
        for (sec in sections) {
            headers.add(text(sec.title, 20f, bold = true, top = 28))
            link("↑ Top", 13f) { scroll.smoothScrollTo(0, 0) }
            text(sec.intro, 13f, top = 0)
            sec.fill()
        }

        setContentView(scroll)
    }
}
