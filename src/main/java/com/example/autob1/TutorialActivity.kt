package com.example.autob1

import android.graphics.Typeface
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** Menu → Tutorial: a first script, step by step (the same text as the tutorial in docs/PROJECT.md). */
class TutorialActivity : AppCompatActivity() {

    private class Part(val title: String, val steps: List<String>, val code: String? = null, val after: String? = null)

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
                    mono -> Typeface.MONOSPACE
                    bold -> Typeface.DEFAULT_BOLD
                    else -> Typeface.DEFAULT
                }
                setPadding(0, (top * dp).toInt(), 0, 0)
                setTextIsSelectable(true)
            })

        text("Tutorial: your first script", 22f, bold = true)
        text("Record two taps, repeat them 5 times, then wait for a button press. About 10 minutes.", 13f, top = 4)
        PARTS.forEachIndexed { i, p ->
            text("$i. ${p.title}", 17f, bold = true, top = 18)
            p.steps.forEach { text("•  $it", 14f, top = 4) }
            p.code?.let { text(it, 13f, mono = true, top = 6) }
            p.after?.let { text(it, 14f, top = 6) }
        }
        text("More, with the reasons behind each part, in docs/PROJECT.md of the project on GitHub.", 13f, top = 24)

        setContentView(scroll)
    }

    private companion object {
        val PARTS = listOf(
            Part("Before you start", listOf(
                "This app needs Shizuku, a free app that lends it the rights a computer has over a phone " +
                    "connected with a cable (ADB), without root. It uses them to touch the screen for you.",
                "Install Shizuku and start it, with wireless debugging or with adb from a computer. After the " +
                    "phone restarts, start Shizuku again.",
                "The first time something needs them, this app asks you to allow Shizuku and \"Display over other apps\"."
            )),
            Part("Record two taps", listOf(
                "On the first screen, tap Touch Recorder, then ● Start recording.",
                "The app goes to the background and a red REC bubble appears. In any app, tap two places.",
                "Tap the REC bubble to stop. The two touches are now in the list, each with an id number.",
                "Optional: long-press a touch to give it a name (e.g. \"Open menu\")."
            )),
            Part("Make a script", listOf(
                "Back on the first screen, tap Scripts, then + New script, and give it a name. The script editor opens.",
                "+ Touches → tick both touches. Keep \"Copy the recorded waits\": you get touch, wait, touch.",
                "Set Time limit (seconds) to 60. A script always stops at its limit."
            )),
            Part("Repeat them", listOf(
                "Tap the three steps to select them (tap again to unselect), then Loop → 5. They now sit inside a loop that repeats them 5 times.",
                "Select the last touch inside the loop → + Control → Wait a time → 500. New steps go right after the selected one, so each round now ends with a half-second pause.",
                "⇤ Out moves selected steps out of their loop, ⇥ In moves them into the block above, ↑ Up / ↓ Down move them."
            )),
            Part("Run it", listOf(
                "▶ Run script. A bubble counts down (3 s by default, in Settings): open the app the taps are for.",
                "While it runs, the Stop bubble shows the step and the time. Tap it to stop at once.",
                "At the end a message says how it went."
            )),
            Part("React to something (switch)", listOf(
                "A switch waits for one of several things to happen and runs the steps of the one that happened first.",
                "Unselect every step (new steps go at the end), then + Control → Switch.",
                "Wait up to: 10s → + Add a condition → Button → volume up → OK, and OK again.",
                "Select the ◆ button VOLUME_UP row → + Action → Key → BACK. It goes inside that condition.",
                "Run it and press volume up within 10 s after the loop ends: the phone goes back, as if you had pressed Back."
            ), after = "Long-press any row to change it. Long-press the switch to add more conditions or an else (steps that run when nothing happened in time)."),
            Part("The same script as text", listOf(
                "In the editor, ✎ Edit as text shows the script as text, roughly like this:"
            ), code = "# tap two spots five times\nloop 5 {\n  touch 1\n  wait 640\n  touch 2\n  wait 500\n}\nswitch within 10s {\n  button VOLUME_UP {\n    key BACK\n  }\n}",
                after = "A line that starts with # is a comment: a note for you, kept with the script, that does nothing when it runs " +
                    "(+ Control → Comment adds one in the editor). " +
                    "Scripts can be written like this from the start (Scripts → ✎ Write), exported and imported. " +
                    "Help lists every step and its text form."),
            Part("Where next", listOf(
                "Help (on the first screen): every action, condition and control step, and how each one works.",
                "Try a while (repeat while a finger is down), an on handler, a color condition, or a photo step.",
                "Auto clicker (repeat forever): the simple clicker, with floating targets and no script."
            ))
        )
    }
}
