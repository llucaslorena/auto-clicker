package com.example.autob1.script

import android.graphics.Typeface
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * "Actions help (-h)": every step a script can use, with its text syntax, an example and the
 * equivalent ADB shell command. Generated from [ActionCatalog], so it always matches the app.
 */
class ActionHelpActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()

        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(column); setPadding(pad, pad, pad, pad); clipToPadding = false }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom)
            insets
        }

        fun text(s: String, size: Float = 14f, bold: Boolean = false, mono: Boolean = false, top: Int = 0) =
            column.addView(TextView(this).apply {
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
            })

        fun entries(list: List<ActionCatalog.Entry>) {
            for (e in list) {
                text(e.name, 16f, bold = true, top = 14)
                text(e.syntax, 14f, mono = true, bold = true, top = 2)
                text(e.description, 14f, top = 2)
                text("Example:  ${e.example}", 13f, mono = true, top = 2)
                e.shellEquivalent?.let { text("Same as:  adb shell $it", 12f, mono = true, top = 2) }
            }
        }

        text("Actions help (-h)", 22f, bold = true)
        text(
            "Everything a script can do. In the editor, add these with + Touches, + Control, + Action, " +
                "+ Script and Loop. The lines in bold are the text form: write them in Scripts → ✎ Write, " +
                "or long-press a script → Edit as text. Exported files use the same lines.", 13f, top = 4
        )

        text("Touches, timing and structure", 18f, bold = true, top = 20)
        entries(ActionCatalog.STRUCTURE)

        text("Control: switch, while, on, stop, break", 18f, bold = true, top = 24)
        entries(ActionCatalog.CONTROL)

        text("Actions", 18f, bold = true, top = 24)
        entries(ActionCatalog.ACTIONS)

        text("Text scripts only", 18f, bold = true, top = 24)
        entries(ActionCatalog.TEXT)

        text("Key names for \"key\"", 18f, bold = true, top = 24)
        val width = ActionCatalog.KEYS.maxOf { it.name.length } + 2
        text(ActionCatalog.KEYS.joinToString("\n") { it.name.padEnd(width) + it.description }, 13f, mono = true, top = 6)

        text("Camera ids for \"photo\" and \"video\" on this phone", 18f, bold = true, top = 24)
        val lenses = CameraLenses.list(this)
        text(if (lenses.isEmpty()) "This phone doesn't let apps use any camera."
            else lenses.joinToString("\n") { "${it.id.padEnd(6)}${it.label}" }, 13f, mono = true, top = 6)

        text("Notes", 18f, bold = true, top = 24)
        text(
            "• Every script still has its time limit: a slow action or shell command is stopped when the limit is reached.\n" +
                "• Keys and typing use the fast Shizuku method when available; apps and shell commands always run as " +
                "shell commands through Shizuku.\n" +
                "• Problems (an app not installed, a failing command) are listed in the message at the end of the run.\n" +
                "• Shell commands can change or delete things without asking. Test them first on a PC with " +
                "adb shell <command>, and never run shell steps from a script you have not read.",
            13f, top = 6
        )

        setContentView(scroll)
    }
}
