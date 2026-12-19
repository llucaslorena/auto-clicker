package com.example.autob1.script

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.autob1.recorder.TouchStore

/**
 * Phase 5: a script as text. Opened for a saved script (shows it as text), for a new script, or
 * with an imported file's text. Nothing is saved until the text checks out; shell commands that
 * are new (or any, for an imported file) are shown for confirmation first.
 */
class ScriptTextActivity : AppCompatActivity() {

    companion object {
        /** The script to edit; leave out (or -1) for a new script. */
        const val EXTRA_SCRIPT_ID = "script_id"
        /** Text to start with instead of the saved script's text (e.g. an imported file). */
        const val EXTRA_TEXT = "text"
        /** True when [EXTRA_TEXT] came from a file: every shell command is then shown before saving. */
        const val EXTRA_IMPORTED = "imported"

        const val NEW_SCRIPT_TEMPLATE = "name \"New script\"\nlimit 60s\n\n# One step per line. See Actions help (-h).\nwait 500\n"
    }

    private var scriptId = -1L
    private var imported = false
    /** Shell commands the saved script already had: editing it again doesn't ask about them. */
    private var knownShell: Set<String> = emptySet()
    private var savedText = ""

    private lateinit var etText: EditText
    private lateinit var tvStatus: TextView
    private var normalColor = Color.GRAY

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TouchStore.init(this)
        ScriptStore.init(this)

        scriptId = intent.getLongExtra(EXTRA_SCRIPT_ID, -1L)
        imported = intent.getBooleanExtra(EXTRA_IMPORTED, false)
        val existing = if (scriptId >= 0) ScriptStore.get(scriptId) ?: run { finish(); return } else null
        if (existing != null) {
            savedText = toText(existing)
            knownShell = ScriptTree.flatten(existing.steps).mapNotNull { (it.step as? Step.Shell)?.command }.toSet()
        }
        val startText = intent.getStringExtra(EXTRA_TEXT) ?: savedText.ifEmpty { NEW_SCRIPT_TEMPLATE }

        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom)
            insets
        }

        root.addView(TextView(this).apply {
            text = when {
                imported -> "Imported script"
                existing != null -> "${existing.name} as text"
                else -> "New script from text"
            }
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = "One step per line, written like in Actions help (-h). \"name\" and \"limit\" set the script's " +
                "name and time limit; # starts a comment. Nothing is saved until you press Save."
            textSize = 12f
            setPadding(0, (2 * dp).toInt(), 0, (6 * dp).toInt())
        })

        fun button(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { action() }
        }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button("Check") { check() })
            addView(button("Help (-h)") { startActivity(Intent(this@ScriptTextActivity, ActionHelpActivity::class.java)) })
            addView(button("Save") { save() })
        })

        tvStatus = TextView(this).apply {
            textSize = 12f
            maxLines = 6
            movementMethod = ScrollingMovementMethod()
            setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
        }
        normalColor = tvStatus.currentTextColor
        root.addView(tvStatus)

        etText = EditText(this).apply {
            setText(startText)
            typeface = Typeface.MONOSPACE
            textSize = 14f
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setHorizontallyScrolling(false)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        root.addView(etText)
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (etText.text.toString() == savedText) { finish(); return }
                AlertDialog.Builder(this@ScriptTextActivity)
                    .setMessage("Leave without saving? Your changes to the text will be lost.")
                    .setPositiveButton("Leave") { _, _ -> finish() }
                    .setNegativeButton("Stay", null)
                    .show()
            }
        })
        if (imported) check()
    }

    private fun toText(s: Script) = ScriptText.format(
        s,
        scriptName = { id -> ScriptStore.get(id)?.name },
        touchName = { id -> TouchStore.all().firstOrNull { it.id == id }?.name }
    )

    private fun parse(): ScriptText.Parsed {
        val scripts = ScriptStore.all()
        val touchIds = TouchStore.all().map { it.id }.toSet()
        return ScriptText.parse(etText.text.toString(), object : ScriptText.Lookup {
            override fun scriptIds(name: String) =
                scripts.filter { it.name.equals(name, ignoreCase = true) }.map { it.id }
            override fun canRun(scriptId: Long) =
                this@ScriptTextActivity.scriptId < 0 ||
                    ScriptTree.canCall(this@ScriptTextActivity.scriptId, scriptId) { ScriptStore.stepsOf(it) }
            override fun touchExists(touchId: Long) = touchId in touchIds
        })
    }

    /** Shows the result of checking the text; returns it. */
    private fun check(): ScriptText.Parsed {
        val p = parse()
        if (!p.ok) {
            tvStatus.setTextColor(Color.parseColor("#D32F2F"))
            tvStatus.text = "${p.errors.size} problem(s):\n" + p.errors.joinToString("\n") +
                if (p.errors.size >= ScriptText.MAX_ERRORS) "\n…" else ""
        } else {
            val durations = TouchStore.all().associate { it.id to it.durationMs }
            val est = ScriptTree.estimateMs(p.steps, { durations[it] }, { ScriptStore.stepsOf(it) },
                if (scriptId >= 0) setOf(scriptId) else emptySet())
            val limit = p.timeLimitMs ?: currentLimit()
            val lines = mutableListOf("✓ OK: ${ScriptTree.flatten(p.steps).size} step(s), about ${formatDuration(est)}" +
                ", limit ${formatDuration(limit)}" + if (est > limit) "  ⚠ longer than its limit" else "")
            lines.addAll(p.warnings)
            tvStatus.setTextColor(if (p.warnings.isEmpty() && est <= limit) Color.parseColor("#388E3C") else normalColor)
            tvStatus.text = lines.joinToString("\n")
        }
        tvStatus.scrollTo(0, 0)
        return p
    }

    private fun currentLimit() =
        (if (scriptId >= 0) ScriptStore.get(scriptId)?.timeLimitMs else null) ?: Script.DEFAULT_TIME_LIMIT_MS

    private fun save() {
        val p = check()
        if (!p.ok) {
            Toast.makeText(this, "Fix the problems first", Toast.LENGTH_SHORT).show()
            return
        }
        val toConfirm = if (imported) p.shellCommands.distinct() else p.shellCommands.filter { it !in knownShell }.distinct()
        if (toConfirm.isEmpty()) { store(p); return }
        AlertDialog.Builder(this)
            .setTitle("⚠ Shell commands")
            .setMessage(
                "This script runs these shell commands with Shizuku's shell permissions, without asking each time. " +
                    "Only save it if you understand every one:\n\n" + toConfirm.joinToString("\n\n") { "• $it" }
            )
            .setPositiveButton("Save anyway") { _, _ -> store(p) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun store(p: ScriptText.Parsed) {
        val script = (if (scriptId >= 0) ScriptStore.get(scriptId) else null)
            ?: ScriptStore.create(p.name ?: if (imported) "Imported script" else "New script")
        p.name?.let { script.name = it }
        p.timeLimitMs?.let { script.timeLimitMs = it }
        script.steps.clear()
        script.steps.addAll(p.steps)
        ScriptStore.save(script)
        scriptId = script.id
        Toast.makeText(this, "Saved \"${script.name}\"", Toast.LENGTH_SHORT).show()
        finish()
    }
}
