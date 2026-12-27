package com.example.autob1.script

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.HorizontalScrollView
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

        const val NEW_SCRIPT_TEMPLATE = "name \"New script\"\nlimit 60s\n\n" +
            "# A line that starts with # is a comment: a note for you, saved with\n" +
            "# the script, that does nothing when it runs. Tap Help for every step.\n" +
            "wait 500\n"

        /** The live check runs this long after the last change. */
        private const val CHECK_DELAY_MS = 800L
        private const val COLOR_DELAY_MS = 150L
    }

    private var scriptId = -1L
    private var imported = false
    /** Shell commands the saved script already had: editing it again doesn't ask about them. */
    private var knownShell: Set<String> = emptySet()
    private var savedText = ""

    private lateinit var etText: ScriptEditText
    private lateinit var tvStatus: TextView
    private lateinit var history: EditHistory
    private var normalColor = Color.GRAY
    private val handler = Handler(Looper.getMainLooper())
    private val checkLater = Runnable { check() }
    private val colorLater = Runnable { etText.highlight() }
    /** True while the app itself changes the text (auto-indent, undo…): not recorded as typing. */
    private var editing = false
    /** What the user just typed, seen in onTextChanged: a newline or a } at this end position. */
    private var typedNewlineAt = -1
    private var typedBraceAt = -1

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
            text = "One step per line, written like in Help. A line starting with # is a comment, kept with the " +
                "script (a # after a step is not kept). Problems show by themselves: tap one to go to its line. " +
                "Nothing is saved until you press Save."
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
            addView(button("Tidy") { tidy() })
            addView(button("Help") { startActivity(Intent(this@ScriptTextActivity, ActionHelpActivity::class.java)) })
            addView(button("Save") { save() })
        })

        tvStatus = TextView(this).apply {
            textSize = 12f
            maxLines = 6
            movementMethod = LinkMovementMethod.getInstance()
            setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
        }
        normalColor = tvStatus.currentTextColor
        root.addView(tvStatus)

        etText = ScriptEditText(this).apply {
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
        history = EditHistory(snapshot())
        etText.highlight()
        etText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                if (editing || before != 0 || count != 1) return
                when (s[start]) {
                    '\n' -> typedNewlineAt = start + 1
                    '}' -> typedBraceAt = start + 1
                }
            }
            override fun afterTextChanged(s: Editable) {
                if (editing) return
                val text = s.toString()
                val auto = when {
                    typedNewlineAt >= 0 -> TextIndent.onNewline(text, typedNewlineAt)
                    typedBraceAt >= 0 -> TextIndent.onCloseBrace(text, typedBraceAt)
                    else -> null
                }
                typedNewlineAt = -1
                typedBraceAt = -1
                if (auto != null) apply(auto.text, auto.selStart, auto.selEnd)
                history.record(snapshot(), SystemClock.uptimeMillis())
                textChanged()
            }
        })

        // Above the keyboard: what is hard to type on a phone, plus tab, shift+tab, undo and redo.
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun key(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 16f
            minWidth = (48 * dp).toInt()
            minimumWidth = (48 * dp).toInt()
            setOnClickListener { action() }
        }.also { bar.addView(it) }
        for (sym in listOf("{", "}", "\"", "#")) key(sym) { typeSymbol(sym) }
        key("⇥") { buttonEdit(TextIndent.indent(etText.text.toString(), selStart(), selEnd())) }
        key("⇤") { buttonEdit(TextIndent.outdent(etText.text.toString(), selStart(), selEnd())) }
        key("↶") { history.undo()?.let { apply(it.text, it.selStart, it.selEnd); textChanged() } ?: toast("Nothing to undo") }
        key("↷") { history.redo()?.let { apply(it.text, it.selStart, it.selEnd); textChanged() } ?: toast("Nothing to redo") }
        root.addView(HorizontalScrollView(this).apply { addView(bar) })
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
        check()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun selStart() = minOf(etText.selectionStart, etText.selectionEnd).coerceAtLeast(0)
    private fun selEnd() = maxOf(etText.selectionStart, etText.selectionEnd).coerceAtLeast(0)
    private fun snapshot() = EditHistory.Snapshot(etText.text.toString(), selStart(), selEnd())

    /** After any change: colors soon, the check a moment after typing stops. */
    private fun textChanged() {
        handler.removeCallbacks(colorLater)
        handler.postDelayed(colorLater, COLOR_DELAY_MS)
        handler.removeCallbacks(checkLater)
        handler.postDelayed(checkLater, CHECK_DELAY_MS)
    }

    /**
     * Puts [newText] in the box by replacing only the part that differs, so the scroll position
     * and the rest of the text stay as they are, then sets the selection.
     */
    private fun apply(newText: String, selStart: Int, selEnd: Int) {
        val e = etText.text ?: return
        val old = e.toString()
        var p = 0
        while (p < old.length && p < newText.length && old[p] == newText[p]) p++
        var o = old.length
        var n = newText.length
        while (o > p && n > p && old[o - 1] == newText[n - 1]) { o--; n-- }
        editing = true
        try {
            e.replace(p, o, newText, p, n)
            etText.setSelection(selStart.coerceIn(0, e.length), selEnd.coerceIn(0, e.length))
        } finally {
            editing = false
        }
    }

    /** A button's edit: one undo step of its own. */
    private fun buttonEdit(edit: TextIndent.Edit) {
        apply(edit.text, edit.selStart, edit.selEnd)
        history.record(snapshot(), SystemClock.uptimeMillis(), force = true)
        textChanged()
        etText.requestFocus()
    }

    private fun typeSymbol(sym: String) {
        val text = etText.text.toString()
        val a = selStart()
        val b = selEnd()
        buttonEdit(TextIndent.Edit(text.substring(0, a) + sym + text.substring(b), a + sym.length, a + sym.length))
    }

    /** Moves the cursor to the start of [line] (counted from 1) and shows it. */
    private fun goToLine(line: Int) {
        val text = etText.text.toString()
        var pos = 0
        repeat(line - 1) {
            val nl = text.indexOf('\n', pos)
            if (nl < 0) return@repeat
            pos = nl + 1
        }
        etText.requestFocus()
        etText.setSelection(pos.coerceIn(0, text.length))
        etText.bringPointIntoView(pos.coerceIn(0, text.length))
        getSystemService(InputMethodManager::class.java)?.showSoftInput(etText, InputMethodManager.SHOW_IMPLICIT)
    }

    /** Rewrites the text with clean indentation, keeping the comments. Only when it has no problems. */
    private fun tidy() {
        val p = check()
        if (!p.ok) { toast("Fix the problems first"); return }
        val existing = if (scriptId >= 0) ScriptStore.get(scriptId) else null
        val tidy = Script(-1, p.name ?: existing?.name ?: "New script", p.timeLimitMs ?: currentLimit(), p.steps)
        val text = toText(tidy)
        if (text == etText.text.toString()) { toast("Already tidy"); return }
        buttonEdit(TextIndent.Edit(text, 0, 0))
        etText.scrollTo(0, 0)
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
        handler.removeCallbacks(checkLater)
        if (!p.ok) {
            tvStatus.setTextColor(Color.parseColor("#D32F2F"))
            tvStatus.text = withLinks("${p.errors.size} problem(s), tap one to go to its line:\n" +
                p.errors.joinToString("\n") + if (p.errors.size >= ScriptText.MAX_ERRORS) "\n…" else "")
        } else {
            val durations = TouchStore.all().associate { it.id to it.durationMs }
            val est = ScriptTree.estimateMs(p.steps, { durations[it] }, { ScriptStore.stepsOf(it) },
                if (scriptId >= 0) setOf(scriptId) else emptySet())
            val limit = p.timeLimitMs ?: currentLimit()
            val lines = mutableListOf("✓ OK: ${ScriptTree.flatten(p.steps).size} step(s), about ${formatDuration(est)}" +
                ", limit ${formatDuration(limit)}" + if (est > limit) "  ⚠ longer than its limit" else "")
            lines.addAll(p.warnings)
            tvStatus.setTextColor(if (p.warnings.isEmpty() && est <= limit) Color.parseColor("#388E3C") else normalColor)
            tvStatus.text = withLinks(lines.joinToString("\n"))
        }
        tvStatus.scrollTo(0, 0)
        return p
    }

    /** Makes every "line N: …" of [status] tappable: it moves the cursor to line N. */
    private fun withLinks(status: String): CharSequence {
        val out = SpannableString(status)
        var start = 0
        for (row in status.split('\n')) {
            val n = Regex("""^line (\d+):""").find(row)?.groupValues?.get(1)?.toIntOrNull()
            if (n != null) out.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) = goToLine(n)
                override fun updateDrawState(ds: TextPaint) { ds.isUnderlineText = true }
            }, start, start + row.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            start += row.length + 1
        }
        return out
    }

    private fun currentLimit() =
        (if (scriptId >= 0) ScriptStore.get(scriptId)?.timeLimitMs else null) ?: Script.DEFAULT_TIME_LIMIT_MS

    private fun save() {
        val p = check()
        if (!p.ok) {
            toast("Fix the problems first")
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
