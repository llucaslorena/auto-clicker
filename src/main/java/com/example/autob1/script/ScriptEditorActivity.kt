package com.example.autob1.script

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.autob1.recorder.RecordedTouch
import com.example.autob1.recorder.TouchStore
import com.example.autob1.recorder.TouchType
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.IdentityHashMap
import java.util.Locale

/**
 * Phase 2 editor for one script. Every change is saved immediately.
 *
 * Tap steps to select them, then use the buttons: add touches / waits / scripts after the
 * selection, move a step up or down (moving across a loop's edge enters or leaves the loop),
 * put selected steps in a loop, take a loop's steps out of it, or delete.
 * Long-press a step to change its value.
 */
class ScriptEditorActivity : AppCompatActivity() {

    private lateinit var script: Script
    private lateinit var etName: EditText
    private lateinit var etLimit: EditText
    /** True while ScriptTextActivity is editing this script. */
    private var editingAsText = false
    private val selected: MutableSet<Step> = Collections.newSetFromMap(IdentityHashMap())
    private val rows = mutableListOf<ScriptTree.Row>()
    private var touches: Map<Long, RecordedTouch> = emptyMap()
    private var touchLabels: Map<Long, String> = emptyMap()

    private lateinit var tvEstimate: TextView
    private lateinit var adapter: ArrayAdapter<ScriptTree.Row>
    private lateinit var btnDelete: Button
    private lateinit var btnUp: Button
    private lateinit var btnDown: Button
    private lateinit var btnLoop: Button
    private lateinit var btnUnloop: Button
    private var normalTextColor = Color.BLACK

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TouchStore.init(this)
        ScriptStore.init(this)
        script = ScriptStore.get(intent.getLongExtra(EXTRA_SCRIPT_ID, -1)) ?: run { finish(); return }

        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom)
            insets
        }

        // Name
        etName = EditText(this).apply {
            setText(script.name)
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            hint = "Script name"
        }
        etName.addTextChangedListener(afterChange { text ->
            val name = text.trim()
            if (name.isNotEmpty()) { script.name = name; ScriptStore.save(script) }
        })
        root.addView(etName)

        // Time limit
        val limitRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        limitRow.addView(TextView(this).apply { text = "Time limit (seconds): "; textSize = 15f })
        etLimit = EditText(this).apply {
            setText((script.timeLimitMs / 1000).toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            textSize = 15f
            minEms = 4
        }
        etLimit.addTextChangedListener(afterChange { text ->
            val ms = text.toLongOrNull()?.times(1000)
            if (ms == null || ms < Script.MIN_TIME_LIMIT_MS || ms > Script.MAX_TIME_LIMIT_MS) {
                etLimit.error = "From 1 to ${Script.MAX_TIME_LIMIT_MS / 1000} seconds"
            } else {
                script.timeLimitMs = ms
                ScriptStore.save(script)
                updateEstimate()
            }
        })
        limitRow.addView(etLimit)
        root.addView(limitRow)

        tvEstimate = TextView(this).apply { textSize = 13f; setPadding(0, 0, 0, (6 * dp).toInt()) }
        normalTextColor = tvEstimate.currentTextColor
        root.addView(tvEstimate)

        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(Button(this@ScriptEditorActivity).apply {
                text = "▶ Run script"
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    ScriptStore.save(script)
                    ScriptLauncher.run(this@ScriptEditorActivity, script.id)
                }
            })
            addView(Button(this@ScriptEditorActivity).apply {
                text = "✎ Edit as text"
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    ScriptStore.save(script)
                    editingAsText = true
                    startActivity(Intent(this@ScriptEditorActivity, ScriptTextActivity::class.java)
                        .putExtra(ScriptTextActivity.EXTRA_SCRIPT_ID, script.id))
                }
            })
        })

        root.addView(TextView(this).apply {
            text = "Tap steps to select them. Long-press a step to change it. \"+ Action\" adds keys, typing, apps and shell commands."
            textSize = 12f
        })

        // Steps
        val empty = TextView(this).apply {
            text = "No steps yet. Use \"+ Touches\" to add recorded touches."
            setPadding(0, (24 * dp).toInt(), 0, 0)
        }
        adapter = object : ArrayAdapter<ScriptTree.Row>(this, android.R.layout.simple_list_item_1, rows) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getView(position, convertView, parent) as TextView
                val row = rows[position]
                tv.text = "│  ".repeat(row.depth) + describe(row.step)
                tv.typeface = if (row.step is Step.Loop) Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) else Typeface.MONOSPACE
                tv.textSize = 14f
                tv.setTextColor(if (isMissing(row.step)) Color.parseColor("#D32F2F") else normalTextColor)
                tv.setBackgroundColor(if (row.step in selected) Color.parseColor("#553399FF") else Color.TRANSPARENT)
                return tv
            }
        }
        root.addView(empty)
        root.addView(ListView(this).apply {
            adapter = this@ScriptEditorActivity.adapter
            emptyView = empty
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setOnItemClickListener { _, _, pos, _ ->
                val step = rows[pos].step
                if (!selected.remove(step)) selected.add(step)
                refresh()
            }
            setOnItemLongClickListener { _, _, pos, _ -> editStep(rows[pos].step); true }
        })

        // Buttons
        fun button(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            textSize = 12f
            isAllCaps = false
            minWidth = 0; minimumWidth = 0
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { action() }
        }
        fun buttonRow(vararg buttons: Button) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            buttons.forEach { addView(it) }
        }
        btnDelete = button("Delete") { deleteSelected() }
        btnUp = button("↑ Up") { moveSelected(up = true) }
        btnDown = button("↓ Down") { moveSelected(up = false) }
        btnLoop = button("Loop") { loopSelected() }
        btnUnloop = button("Unloop") { unloopSelected() }
        root.addView(buttonRow(
            button("+ Touches") { addTouches() },
            button("+ Wait") { addWait() },
            button("+ Action") { addAction() },
            button("+ Script") { addScript() }
        ))
        root.addView(buttonRow(btnUp, btnDown, btnLoop, btnUnloop, btnDelete))

        setContentView(root)
        refresh()
    }

    override fun onPause() {
        super.onPause()
        // While the text screen is open, the stored script is the one being changed: don't overwrite it.
        if (::script.isInitialized && !editingAsText) ScriptStore.save(script)
    }

    override fun onResume() {
        super.onResume()
        if (!editingAsText) return
        editingAsText = false
        // Back from the text screen: show what it saved.
        val fresh = ScriptStore.get(script.id) ?: run { finish(); return }
        script = fresh
        selected.clear()
        etName.setText(fresh.name)
        etLimit.setText((fresh.timeLimitMs / 1000).toString())
        refresh()
    }

    // ── Display ──────────────────────────────────────────────────────────

    private fun refresh() {
        val all = TouchStore.all()
        touches = all.associateBy { it.id }
        touchLabels = labelTouches(all)

        val flat = ScriptTree.flatten(script.steps)
        // Forget selected steps that are no longer in the script.
        val present: MutableSet<Step> = Collections.newSetFromMap(IdentityHashMap())
        flat.forEach { present.add(it.step) }
        selected.retainAll(present)

        rows.clear()
        rows.addAll(flat)
        adapter.notifyDataSetChanged()
        updateEstimate()
        updateButtons()
    }

    private fun updateEstimate() {
        val est = ScriptStore.estimateMs(script)
        val over = est > script.timeLimitMs
        tvEstimate.text = "Estimated run time: ${formatDuration(est)} (limit ${formatDuration(script.timeLimitMs)})" +
            if (over) "\n⚠ Longer than the limit: it will be stopped before the end." else ""
        tvEstimate.setTextColor(if (over) Color.parseColor("#D32F2F") else normalTextColor)
    }

    private fun updateButtons() {
        val one = selected.singleOrNull()
        btnDelete.isEnabled = selected.isNotEmpty()
        btnUp.isEnabled = one != null
        btnDown.isEnabled = one != null
        btnLoop.isEnabled = ScriptTree.areSiblings(script.steps, selected)
        btnUnloop.isEnabled = one is Step.Loop
    }

    private fun describe(step: Step): String = when (step) {
        is Step.Touch -> touches[step.touchId]?.let { "${describeTouch(it)}   ${touchLabels[it.id]}" }
            ?: "⚠ missing touch (id ${step.touchId})"
        is Step.Wait -> "wait ${formatDuration(step.ms)}"
        is Step.Loop -> "repeat ${step.times}×  (${step.steps.size} step${if (step.steps.size == 1) "" else "s"})"
        is Step.RunScript -> ScriptStore.get(step.scriptId)?.let { "run script \"${it.name}\"" }
            ?: "⚠ missing script (id ${step.scriptId})"
        is Step.Action -> ActionCatalog.describe(step) { appLabel(it) }
    }

    private fun isMissing(step: Step) = when (step) {
        is Step.Touch -> step.touchId !in touches
        is Step.RunScript -> ScriptStore.get(step.scriptId) == null
        is Step.Action -> ActionCatalog.shellCommand(step) == null  // e.g. an unknown key or bad package name
        else -> false
    }

    // ── Changes ──────────────────────────────────────────────────────────

    private fun changed() {
        ScriptStore.save(script)
        refresh()
    }

    /** Inserts after the last selected step (in screen order), or at the end; the new steps become the selection. */
    private fun insert(newSteps: List<Step>) {
        if (newSteps.isEmpty()) return
        val anchor = rows.lastOrNull { it.step in selected }?.step
        ScriptTree.insertAfter(script.steps, anchor, newSteps)
        selected.clear()
        selected.addAll(newSteps)
        changed()
    }

    private fun addTouches() {
        val all = TouchStore.all()
        if (all.isEmpty()) {
            toast("No recorded touches yet. Record some in Menu → Touch Recorder first.")
            return
        }
        val dp = resources.displayMetrics.density
        val copyWaits = CheckBox(this).apply {
            text = "Copy the recorded waits between the touches"
            isChecked = true
        }
        val list = ListView(this).apply {
            choiceMode = AbsListView.CHOICE_MODE_MULTIPLE
            adapter = ArrayAdapter(
                this@ScriptEditorActivity, android.R.layout.simple_list_item_multiple_choice,
                all.map { "${touchLabels[it.id]}  ${describeTouch(it)}" }
            )
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (16 * dp).toInt()
            setPadding(p, p / 2, p, 0)
            addView(copyWaits)
            addView(list, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (minOf(all.size, 7) * 52 * dp).toInt()
            ))
        }
        AlertDialog.Builder(this)
            .setTitle("Choose touches")
            .setView(box)
            .setPositiveButton("Add") { _, _ ->
                val checked = list.checkedItemPositions
                val chosen = all.filterIndexed { i, _ -> checked.get(i) }
                insert(ScriptTree.stepsFromTouches(chosen, all, copyWaits.isChecked, DEFAULT_GAP_MS))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun addWait() {
        askNumber("Wait (milliseconds)", DEFAULT_GAP_MS, 1, Script.MAX_WAIT_MS) { insert(listOf(Step.Wait(it))) }
    }

    private fun addScript() {
        // Only scripts that can never lead back to this one: no script runs itself.
        val stepsOf = { id: Long -> if (id == script.id) script.steps else ScriptStore.stepsOf(id) }
        val candidates = ScriptStore.all().filter { ScriptTree.canCall(script.id, it.id, stepsOf) }
        if (candidates.isEmpty()) {
            toast("No script can be added here. A script cannot run itself, even through another script.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Run which script?")
            .setItems(candidates.map { it.name }.toTypedArray()) { _, which ->
                insert(listOf(Step.RunScript(candidates[which].id)))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun deleteSelected() {
        val doDelete = { ScriptTree.delete(script.steps, selected.toList()); selected.clear(); changed() }
        val loopsWithSteps = selected.count { it is Step.Loop && it.steps.isNotEmpty() }
        if (loopsWithSteps == 0) { doDelete(); return }
        AlertDialog.Builder(this)
            .setMessage("Delete ${selected.size} step(s)? Loops are deleted with all the steps inside them.")
            .setPositiveButton("Delete") { _, _ -> doDelete() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun moveSelected(up: Boolean) {
        val step = selected.singleOrNull() ?: return
        val moved = if (up) ScriptTree.moveUp(script.steps, step) else ScriptTree.moveDown(script.steps, step)
        if (moved) changed()
    }

    private fun loopSelected() {
        if (!ScriptTree.areSiblings(script.steps, selected)) {
            toast("Select steps that are at the same level to put them in a loop.")
            return
        }
        askNumber("Repeat how many times?", 2, 1, Script.MAX_LOOP_TIMES.toLong()) { times ->
            val loop = ScriptTree.wrapInLoop(script.steps, selected.toList(), times.toInt()) ?: return@askNumber
            selected.clear()
            selected.add(loop)
            changed()
        }
    }

    private fun unloopSelected() {
        val loop = selected.singleOrNull() as? Step.Loop ?: return
        ScriptTree.unwrap(script.steps, loop)
        selected.clear()
        selected.addAll(loop.steps)
        changed()
    }

    private fun editStep(step: Step) {
        when (step) {
            is Step.Wait -> askNumber("Wait (milliseconds)", step.ms, 1, Script.MAX_WAIT_MS) { step.ms = it; changed() }
            is Step.Loop -> askNumber("Repeat how many times?", step.times.toLong(), 1, Script.MAX_LOOP_TIMES.toLong()) {
                step.times = it.toInt(); changed()
            }
            is Step.Touch -> {
                val t = touches[step.touchId]
                val msg = if (t == null) "This touch was deleted from the recorded list. It will be skipped."
                    else "${describeTouch(t)}\nHeld for ${formatDuration(t.durationMs)}\nRecorded ${touchLabels[t.id]}"
                AlertDialog.Builder(this).setTitle("Touch").setMessage(msg).setPositiveButton("OK", null).show()
            }
            is Step.RunScript -> {
                val s = ScriptStore.get(step.scriptId)
                val msg = if (s == null) "This script was deleted. The step will be skipped."
                    else "Runs all steps of \"${s.name}\" (about ${formatDuration(ScriptStore.estimateMs(s))}), then continues."
                AlertDialog.Builder(this).setTitle("Run script").setMessage(msg).setPositiveButton("OK", null).show()
            }
            is Step.Key -> pickKey { step.key = it; changed() }
            is Step.TypeText -> askText("Type text", step.text, typing = true) { step.text = it; changed() }
            is Step.OpenApp -> pickApp("Open which app?") { step.packageName = it; changed() }
            is Step.CloseApp -> pickApp("Close which app?") { step.packageName = it; changed() }
            is Step.Shell -> askText("Shell command", step.command, typing = false) { step.command = it; changed() }
        }
    }

    // ── Actions (phase 4) ────────────────────────────────────────────────

    private fun addAction() {
        val options = arrayOf(
            "Key (Home, Back, Enter, volume…)",
            "Type text",
            "Open app",
            "Close app",
            "Shell command (advanced)",
            "? Actions help (-h)"
        )
        AlertDialog.Builder(this)
            .setTitle("Add an action")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> pickKey { insert(listOf(Step.Key(it))) }
                    1 -> askText("Type text", "", typing = true) { insert(listOf(Step.TypeText(it))) }
                    2 -> pickApp("Open which app?") { insert(listOf(Step.OpenApp(it))) }
                    3 -> pickApp("Close which app?") { insert(listOf(Step.CloseApp(it))) }
                    4 -> askText("Shell command", "", typing = false) { insert(listOf(Step.Shell(it))) }
                    5 -> startActivity(android.content.Intent(this, ActionHelpActivity::class.java))
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickKey(onPick: (String) -> Unit) {
        val keys = ActionCatalog.KEYS
        AlertDialog.Builder(this)
            .setTitle("Press which key?")
            .setItems(keys.map { "${it.name} — ${it.description}" }.toTypedArray()) { _, which -> onPick(keys[which].name) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Installed apps that have a launcher icon, sorted by name, as (label, package). */
    private val launchableApps: List<Pair<String, String>> by lazy {
        val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
            .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
        packageManager.queryIntentActivities(intent, 0)
            .map { it.loadLabel(packageManager).toString() to it.activityInfo.packageName }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
    }

    private val labelCache = HashMap<String, String?>()

    private fun appLabel(pkg: String): String? = labelCache.getOrPut(pkg) {
        launchableApps.firstOrNull { it.second == pkg }?.first
    }

    private fun pickApp(title: String, onPick: (String) -> Unit) {
        val apps = launchableApps
        val items = listOf("Type a package name…") + apps.map { "${it.first}  (${it.second})" }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(items.toTypedArray()) { _, which ->
                if (which > 0) onPick(apps[which - 1].second)
                else askText("Package name", "com.", typing = false) { pkg ->
                    if (ActionCatalog.isValidPackage(pkg)) onPick(pkg)
                    else toast("\"$pkg\" is not a package name (e.g. com.whatsapp)")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * Asks for one line of text. With [typing], only keyboard characters are allowed (for Type text);
     * otherwise it is a shell command, shown with a warning.
     */
    private fun askText(title: String, initial: String, typing: Boolean, onOk: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(initial)
            setSelection(initial.length)
            inputType = InputType.TYPE_CLASS_TEXT or
                (if (typing) 0 else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            if (!typing) typeface = Typeface.MONOSPACE
        }
        val box = LinearLayout(this).apply {
            val p = (20 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, 0)
            addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val message = if (typing) "Types into the field that has focus. Keyboard characters only, no emoji or accents."
            else "Runs through Shizuku with shell permissions, WITHOUT asking. Only use commands you understand. " +
                "Test it first on a PC with: adb shell <command>"
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setView(box)
            .setPositiveButton("OK") { _, _ ->
                val text = input.text.toString()
                when {
                    text.isBlank() -> toast("Nothing entered")
                    typing && !ActionCatalog.isTypeable(text) -> toast("Only keyboard characters can be typed (no emoji or accents)")
                    else -> onOk(if (typing) text else text.trim())
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
        input.requestFocus()
    }

    // ── Helpers ──────────────────────────────────────────────────────────

    private fun askNumber(title: String, initial: Long, min: Long, max: Long, onOk: (Long) -> Unit) {
        val input = EditText(this).apply {
            setText(initial.toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            setSelectAllOnFocus(true)
        }
        val box = LinearLayout(this).apply {
            val p = (20 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, 0)
            addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("OK") { _, _ ->
                val v = input.text.toString().toLongOrNull()
                if (v == null || v < min || v > max) toast("Enter a number from $min to $max")
                else onOk(v)
            }
            .setNegativeButton("Cancel", null)
            .show()
        input.requestFocus()
    }

    private fun afterChange(onText: (String) -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) = onText(s?.toString() ?: "")
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    companion object {
        const val EXTRA_SCRIPT_ID = "script_id"
        private const val DEFAULT_GAP_MS = 500L
        private val dateFmt = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())

        /** e.g. "\"Open menu\" TAP (540, 1203)"; the name is left out when the touch has none. */
        fun describeTouch(t: RecordedTouch): String {
            val what = when (t.type) {
                TouchType.TAP -> "TAP (${t.x}, ${t.y})"
                TouchType.LONG_PRESS -> "LONG PRESS (${t.x}, ${t.y}) ${formatDuration(t.durationMs)}"
                TouchType.SWIPE -> "SWIPE (${t.x}, ${t.y})→(${t.endX}, ${t.endY})"
                TouchType.MULTI -> "MULTI ${t.fingers.size} fingers (${t.x}, ${t.y}) ${formatDuration(t.durationMs)}"
            }
            return t.name?.let { "\"$it\" $what" } ?: what
        }

        /** "17/12 19:40 #3": the recording's start time and the touch's number inside that recording. */
        fun labelTouches(all: List<RecordedTouch>): Map<Long, String> {
            val out = HashMap<Long, String>()
            for ((session, group) in all.groupBy { it.sessionId }) {
                group.sortedBy { it.id }.forEachIndexed { i, t -> out[t.id] = "${dateFmt.format(Date(session))} #${i + 1}" }
            }
            return out
        }
    }
}
