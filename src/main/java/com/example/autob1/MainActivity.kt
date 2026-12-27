package com.example.autob1

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.autob1.recorder.TouchRecorderActivity
import com.example.autob1.script.ActionHelpActivity
import com.example.autob1.script.ScriptListActivity

/** The first screen: the menu of every tool in the app. */
class MainActivity : AppCompatActivity() {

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

        column.addView(TextView(this).apply {
            text = "Auto-clicker"
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
        })
        column.addView(TextView(this).apply {
            text = "Record touches, build scripts from them and run them on the screen, through Shizuku."
            textSize = 14f
            setPadding(0, (4 * dp).toInt(), 0, (8 * dp).toInt())
        })

        fun item(title: String, about: String, target: Class<out Activity>) {
            column.addView(Button(this).apply {
                text = title
                textSize = 17f
                isAllCaps = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (12 * dp).toInt() }
                setOnClickListener { startActivity(Intent(this@MainActivity, target)) }
            })
            column.addView(TextView(this).apply {
                text = about
                textSize = 13f
                setPadding((4 * dp).toInt(), 0, (4 * dp).toInt(), 0)
            })
        }

        item("Scripts", "Build and run scripts: touches, waits, loops, keys, apps, photos, conditions.",
            ScriptListActivity::class.java)
        item("Touch Recorder", "Record the touches you make in any app, to use them in scripts.",
            TouchRecorderActivity::class.java)
        item("Auto clicker (repeat forever)", "Floating targets that tap or swipe again and again until you stop them.",
            ClickerActivity::class.java)
        item("Tutorial", "Your first script, step by step.", TutorialActivity::class.java)
        item("Help", "Every step a script can use: what it does, how it works, its text form and an example.",
            ActionHelpActivity::class.java)
        item("Settings", "Start delay, dark screen while running, camera window.", SettingsActivity::class.java)

        setContentView(scroll)
    }
}
