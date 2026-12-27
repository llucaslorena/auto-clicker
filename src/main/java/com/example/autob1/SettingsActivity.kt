package com.example.autob1

import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** Menu → Settings: options that apply to every script run. Changes are saved at once. */
class SettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom)
            insets
        }
        fun text(s: String, size: Float, bold: Boolean = false, top: Int = 0) = TextView(this).apply {
            text = s
            textSize = size
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, (top * dp).toInt(), 0, 0)
        }.also { root.addView(it) }

        text("Settings", 22f, bold = true)

        // Start delay
        text("Start delay", 17f, bold = true, top = 20)
        text("Seconds of countdown before a script starts, from 0 to ${AppSettings.MAX_START_DELAY_S}. " +
            "Gives you time to open the right screen. 0 starts at once.", 13f)
        val etDelay = EditText(this).apply {
            setText(AppSettings.startDelaySeconds(this@SettingsActivity).toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            minEms = 4
        }
        etDelay.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val v = s.toString().toIntOrNull()
                if (v == null || v < 0 || v > AppSettings.MAX_START_DELAY_S) {
                    etDelay.error = "From 0 to ${AppSettings.MAX_START_DELAY_S} seconds"
                } else {
                    AppSettings.setStartDelaySeconds(this@SettingsActivity, v)
                }
            }
        })
        root.addView(etDelay)

        // Dark screen
        text("Dark screen while running", 17f, bold = true, top = 20)
        text("Hides the screen and saves battery during runs: brightness goes to the minimum and a dark " +
            "layer covers the screen. Android only lets taps pass through a layer that is at most 80% dark, " +
            "so the screen is very dim, not fully black. Your brightness comes back when the run ends.", 13f)
        root.addView(CheckBox(this).apply {
            text = "Darken the screen while a script runs"
            isChecked = AppSettings.darkScreen(this@SettingsActivity)
            setOnCheckedChangeListener { _, on -> AppSettings.setDarkScreen(this@SettingsActivity, on) }
        })

        // Camera window
        text("Camera window for photos and videos", 17f, bold = true, top = 20)
        text("Android only lets an app use the camera while one of its windows is visible on the screen, " +
            "so the camera can never be fully hidden during a photo or video step. You choose how it shows:\n" +
            "• Small (default): a tiny preview in the bottom-right corner. It doesn't really hide the camera, " +
            "it only makes it as small as possible; taps on the rest of the screen still reach the app below.\n" +
            "• Full screen: the preview fills the screen, so you see exactly what is being shot. While it " +
            "shows (about 2 s for a photo, the whole length of a video), the screen under it can't be touched, " +
            "so the script's own taps during a video land on the camera window instead.", 13f)
        val group = android.widget.RadioGroup(this)
        val small = android.widget.RadioButton(this).apply { id = 1; text = "Small, in the bottom-right corner (\"hide\")" }
        val full = android.widget.RadioButton(this).apply { id = 2; text = "Full screen (\"show\")" }
        group.addView(small)
        group.addView(full)
        group.check(if (AppSettings.cameraFullScreen(this)) 2 else 1)
        group.setOnCheckedChangeListener { _, id -> AppSettings.setCameraFullScreen(this@SettingsActivity, id == 2) }
        root.addView(group)

        setContentView(android.widget.ScrollView(this).apply { addView(root) })
    }
}
