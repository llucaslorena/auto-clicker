package com.example.autob1.script

import android.content.Intent
import android.widget.ScrollView
import android.graphics.Color
import android.graphics.Rect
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
    /** Runs once when the editor is back in front (after picking a point or area on the screen). */
    private var afterReturn: (() -> Unit)? = null
    private val selected: MutableSet<Step> = Collections.newSetFromMap(IdentityHashMap())
    private val rows = mutableListOf<ScriptTree.Row>()
    private var touches: Map<Long, RecordedTouch> = emptyMap()
    private var touchLabels: Map<Long, String> = emptyMap()
    /** Steps in a place where they can't work (see ScriptTree.problems). */
    private var problems: Map<Step, String> = emptyMap()

    private lateinit var tvEstimate: TextView
    private lateinit var adapter: ArrayAdapter<ScriptTree.Row>
    private lateinit var btnDelete: Button
    private lateinit var btnUp: Button
    private lateinit var btnDown: Button
    private lateinit var btnLoop: Button
    private lateinit var btnUnloop: Button
    private lateinit var btnOut: Button
    private lateinit var btnIn: Button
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
            text = "Tap steps to select them. Long-press a step to change it (a switch: add conditions or else). " +
                "\"+ Control\" adds waits, switch, while, on, stop and break."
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
                val header = row.step is Step.Loop || row.step is Step.While || row.step is Step.On ||
                    row.step is Step.Branch || (row.step is Step.Switch && !(row.step as Step.Switch).isPause)
                tv.typeface = when {
                    header -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                    row.step is Step.Comment -> Typeface.create(Typeface.MONOSPACE, Typeface.ITALIC)
                    else -> Typeface.MONOSPACE
                }
                tv.textSize = 14f
                tv.setTextColor(when {
                    isMissing(row.step) -> Color.parseColor("#D32F2F")
                    row.step is Step.Comment -> Color.GRAY
                    else -> normalTextColor
                })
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
        btnOut = button("⇤ Out") { outdentSelected() }
        btnIn = button("⇥ In") { indentSelected() }
        root.addView(buttonRow(
            button("+ Touches") { addTouches() },
            button("+ Control") { addControl() },
            button("+ Action") { addAction() },
            button("+ Script") { addScript() }
        ))
        root.addView(buttonRow(btnUp, btnDown, btnOut, btnIn))
        root.addView(buttonRow(btnLoop, btnUnloop, btnDelete))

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
        // Back from picking on the screen: reopen the dialog with the picked values.
        afterReturn?.let { afterReturn = null; it() }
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
        problems = IdentityHashMap(ScriptTree.problems(script.steps))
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
        btnUnloop.isEnabled = one is Step.Loop || one is Step.While
        // Out / In stay pressable when they can't work, to say why.
        btnOut.isEnabled = selected.isNotEmpty()
        btnIn.isEnabled = selected.isNotEmpty()
    }

    private fun describe(step: Step): String = when (step) {
        is Step.Touch -> touches[step.touchId]?.let { "${describeTouch(it)}   ${touchLabels[it.id]}" }
            ?: "⚠ missing touch (id ${step.touchId})"
        is Step.Switch -> when {
            step.isPause && step.withinMs != null -> "wait ${formatDuration(step.withinMs!!)}"
            step.isPause -> "wait until the time limit"
            else -> "⑂ switch " + (step.withinMs?.let { "within ${formatDuration(it)}" } ?: "(as long as the limit allows)") +
                if (step.cases.isEmpty()) ", then:" else ", first of:"
        }
        is Step.Branch -> "◆ " + (step.condition?.let { ActionCatalog.describe(it) } ?: "else (nothing happened in time)")
        is Step.While -> "↻ while ${ActionCatalog.describe(step.condition)}" +
            (step.forMs?.let { ", for at most ${formatDuration(it)}" } ?: "")
        is Step.Comment -> "# ${step.text}"
        is Step.On -> "⚡ on ${ActionCatalog.describe(step.condition)}"
        is Step.Stop -> "■ stop the script"
        is Step.Break -> "⤴ break (leave the loop)"
        is Step.Loop -> "repeat ${step.times}×  (${step.steps.size} step${if (step.steps.size == 1) "" else "s"})"
        is Step.RunScript -> ScriptStore.get(step.scriptId)?.let { "run script \"${it.name}\"" }
            ?: "⚠ missing script (id ${step.scriptId})"
        is Step.Photo -> "photo: " + lensName(step.camera) + zoomNote(step.zoom) +
            if (step.flash != Step.Flash.OFF) ", flash ${step.flash.name.lowercase()}" else ""
        is Step.Video -> "video " + (if (step.follow) "up to " else "") + "${formatDuration(step.durationMs)}: " +
            lensName(step.camera) + zoomNote(step.zoom) +
            (if (step.light) ", light on" else "") + (if (!step.sound) ", no sound" else "") +
            (if (step.follow) ", follows the while" else "")
        is Step.Key -> ActionCatalog.describe(step) + if (ActionCatalog.isVolumeKey(step.key)) "  ⓘ" else ""
        is Step.Action -> ActionCatalog.describe(step) { appLabel(it) }
    }

    private fun isMissing(step: Step) = step in problems || when (step) {
        is Step.Touch -> step.touchId !in touches
        is Step.RunScript -> ScriptStore.get(step.scriptId) == null
        is Step.Photo -> !ActionCatalog.isValidCamera(step.camera)
        is Step.Video -> !ActionCatalog.isValidCamera(step.camera)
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
            toast("No recorded touches yet. Record some in Touch Recorder (on the menu) first.")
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

    // ── Control (phase 8): wait, switch, while, on, stop, break ──────────

    private fun addControl() {
        val options = arrayOf(
            "Wait a time",
            "Switch: wait for one or more things (like if / else)",
            "While: repeat while something is true",
            "On: do something whenever it happens (goes to the top)",
            "Stop the script",
            "Break out of the loop",
            "Comment: a note for you (not run)"
        )
        AlertDialog.Builder(this)
            .setTitle("Add control")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> askNumber("Wait (milliseconds)", DEFAULT_GAP_MS, 1, Script.MAX_WAIT_MS) { insert(listOf(Step.pause(it))) }
                    1 -> switchDialog(SwitchDraft(null))
                    2 -> pickConditionKind(allowAlways = true) { c ->
                        conditionDialog(CondRequest("New while", Use.WHILE, whileTime = true) { cond, r ->
                            insert(listOf(Step.While(cond, forMs = r.forMs())))
                        }, c)
                    }
                    3 -> pickConditionKind(allowAlways = false) { c ->
                        conditionDialog(CondRequest("New on (handler)", Use.ON) { cond, _ -> insert(listOf(Step.On(cond))) }, c)
                    }
                    4 -> insert(listOf(Step.Stop()))
                    5 -> insert(listOf(Step.Break()))
                    6 -> askComment("") { insert(listOf(Step.Comment(it))) }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Where a condition is used: events in a switch or on, states in a while. */
    private enum class Use { SWITCH, WHILE, ON }

    /** What a [conditionDialog] is for. The values typed so far survive a trip to the screen picker. */
    private class CondRequest(
        val title: String,
        val use: Use,
        var not: Boolean = false,
        /** A part of an and: always worded as a state (held, shown), whatever [use] is. */
        val part: Boolean = false,
        /** Called when the dialog is cancelled (not when it leaves for the screen picker). */
        val onCancel: (() -> Unit)? = null,
        /** A while's condition: also shows how a while checks it, and its "for" time ([forText]). */
        val whileTime: Boolean = false,
        var forText: String = "",
        val onDone: (Condition, CondRequest) -> Unit
    ) {
        /** The while's `for` time typed, or null when empty or not a time. */
        fun forMs(): Long? = forText.replace(" ", "").takeIf { it.isNotEmpty() }
            ?.let { ScriptText.parseDuration(it, 1000L) }?.takeIf { it in 1..Script.MAX_TIME_LIMIT_MS }
    }

    /**
     * For a while: how its condition is checked, and the field for its `for` time, kept in [req].
     * Returns a check to call before closing (false: the time is not valid), or null for other uses.
     */
    private fun whileExtras(box: LinearLayout, req: CondRequest): (() -> Boolean)? {
        if (!req.whileTime) return null
        val dp = resources.displayMetrics.density
        box.addView(TextView(this).apply {
            text = "\nⓘ The condition is checked at the start of each round only: a round that has started always " +
                "finishes (e.g. a photo and a 5 s wait), even if the condition stops being true in the middle. " +
                "For a quick reaction, keep each round short. A video set to follow stops at once."
            textSize = 12f
        })
        box.addView(TextView(this).apply {
            text = "\nRepeat for at most (e.g. 30s, 2m; empty = until it stops being true):"
            textSize = 13f
        })
        val et = EditText(this).apply {
            hint = "no time of its own"
            setText(req.forText)
            inputType = InputType.TYPE_CLASS_TEXT
            setPadding(paddingLeft, paddingTop, paddingRight, (8 * dp).toInt())
        }
        box.addView(et)
        return {
            req.forText = et.text.toString().trim()
            if (req.forText.isNotEmpty() && req.forMs() == null) {
                toast("The time must be like 30s or 2m (1 ms to 24 h), or empty"); false
            } else true
        }
    }

    /** [current] (if given) is marked, so Change shows what it is now. */
    private fun pickConditionKind(allowAlways: Boolean, allowCombo: Boolean = true, current: Condition? = null,
                                  onCancel: (() -> Unit)? = null, onPick: (Condition) -> Unit) {
        val kinds = mutableListOf<Pair<String, Condition>>(
            "Tap (anywhere)" to Condition.Tap,
            "Tap in an area" to Condition.TapIn(0, 0, 0, 0),
            "Button (volume up / down)" to Condition.Button(ButtonKey.VOLUME_UP.name),
            "Color on the screen" to Condition.Color(0, 0, 0)
        )
        if (allowCombo) kinds.add("Several at the same time (and): e.g. both volume buttons, two fingers" to Condition.All(emptyList()))
        if (allowAlways) kinds.add("1: always (until break, stop or the time limit)" to Condition.Always)
        val base = (current as? Condition.Not)?.inner ?: current
        AlertDialog.Builder(this)
            .setTitle(if (current == null) "Which condition?" else "Change to which condition?")
            .setItems(kinds.map { (label, k) ->
                if (base != null && sameKind(k, base)) "✓ $label  (now)" else label
            }.toTypedArray()) { _, which -> onPick(kinds[which].second) }
            .setNegativeButton("Cancel") { _, _ -> onCancel?.invoke() }
            .setOnCancelListener { onCancel?.invoke() }
            .show()
    }

    /**
     * Builds an and: a list of [parts] that must all be true at the same time. Each part is edited
     * with [conditionDialog]; this dialog closes meanwhile and opens again with the change.
     */
    private fun comboDialog(req: CondRequest, parts: MutableList<Condition>) {
        val dp = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (20 * dp).toInt()
            setPadding(p, p / 2, p, 0)
        }
        fun label(t: String) = TextView(this).apply { text = t; textSize = 13f }.also { box.addView(it) }
        label(if (req.use == Use.WHILE) "True while all of these are true at the same time."
            else "Happens the moment all of these are true together: the last one joins while the others are " +
                "still held. Each tap needs its own finger, so two taps = two fingers at once.")
        var dialog: AlertDialog? = null
        val again = { comboDialog(req, parts) }
        var keepTime: () -> Unit = {}
        fun editPart(index: Int?) {
            keepTime()
            dialog?.dismiss()
            if (index == null) pickConditionKind(allowAlways = false, allowCombo = false, onCancel = again) { k ->
                conditionDialog(CondRequest("Add to the combo", req.use, part = true, onCancel = again) { c, _ ->
                    parts.add(c); again()
                }, k)
            }
            else changeCondition(parts[index], req.use, "Change this part", allowCombo = false, part = true,
                onCancel = again) { c -> parts[index] = c; again() }
        }
        parts.forEachIndexed { i, c ->
            box.addView(Button(this).apply {
                text = (if (i > 0) "and " else "") + ActionCatalog.describe(c)
                isAllCaps = false
                setOnClickListener {
                    AlertDialog.Builder(this@ScriptEditorActivity)
                        .setTitle(ActionCatalog.describe(c))
                        .setItems(arrayOf("Change", "Remove")) { _, which ->
                            if (which == 0) editPart(i) else { dialog?.dismiss(); parts.removeAt(i); again() }
                        }
                        .show()
                }
            })
        }
        box.addView(Button(this).apply {
            text = if (parts.isEmpty()) "+ Add the first condition" else "+ Add another (and …)"
            isAllCaps = false
            setOnClickListener { editPart(null) }
        })
        val extras = whileExtras(box, req)
        keepTime = { extras?.invoke() }
        dialog = AlertDialog.Builder(this)
            .setTitle(req.title)
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("OK", null)
            .setNegativeButton("Cancel") { _, _ -> req.onCancel?.invoke() }
            .setOnCancelListener { req.onCancel?.invoke() }
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            when {
                parts.size < 2 -> toast("Add at least two conditions (for one, choose it directly)")
                extras?.invoke() == false -> {}
                else -> { dialog?.dismiss(); req.onDone(Condition.all(parts), req) }
            }
        }
    }

    /**
     * Fields for one condition, starting from [condition] (never a [Condition.Not]: that is
     * [CondRequest.not]). "Pick on screen" leaves and comes back here with the picked values.
     */
    private fun conditionDialog(req: CondRequest, condition: Condition) {
        if (condition is Condition.All) { comboDialog(req, condition.parts.toMutableList()); return }
        val dp = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (20 * dp).toInt()
            setPadding(p, p / 2, p, 0)
        }
        fun label(t: String) = TextView(this).apply { text = t; textSize = 13f }.also { box.addView(it) }
        fun number(hint: String, v: Int?) = EditText(this).apply {
            this.hint = hint
            if (v != null) setText(v.toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        fun row(vararg views: View) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            views.forEach { addView(it) }
        }.also { box.addView(it) }
        val state = req.use == Use.WHILE || req.part
        val allowNot = req.use == Use.WHILE

        var read: () -> Condition? = { condition }
        when (condition) {
            Condition.Tap -> label(if (state) "True while a finger is on the screen anywhere."
                else "Happens when you tap the screen anywhere. Your tap still reaches the app under it.")
            is Condition.TapIn -> {
                label(if (state) "True while a finger is held inside this rectangle (screen pixels)."
                    else "Happens when you tap inside this rectangle (screen pixels). Your tap still reaches the app.")
                val has = condition.right > condition.left
                val l = number("left", condition.left.takeIf { has }); val t = number("top", condition.top.takeIf { has })
                val r = number("right", condition.right.takeIf { has }); val b = number("bottom", condition.bottom.takeIf { has })
                row(l, t, r, b)
                val preview = ScreenPreview(this).also { box.addView(it) }
                fun showArea() {
                    val v = listOf(l, t, r, b).map { it.text.toString().toIntOrNull() }
                    preview.area = if (v.any { it == null } || v[2]!! <= v[0]!! || v[3]!! <= v[1]!!) null
                        else Rect(v[0]!!, v[1]!!, v[2]!!, v[3]!!)
                }
                listOf(l, t, r, b).forEach { it.addTextChangedListener(afterChange { showArea() }) }
                showArea()
                box.addView(Button(this).apply {
                    text = if (has) "Show / adjust the area on the screen" else "Choose the area on the screen"
                    isAllCaps = false; tag = "pick"
                })
                read = {
                    val v = listOf(l, t, r, b).map { it.text.toString().toIntOrNull() }
                    if (v.any { it == null } || v[2]!! <= v[0]!! || v[3]!! <= v[1]!!) null
                    else Condition.TapIn(v[0]!!, v[1]!!, v[2]!!, v[3]!!)
                }
            }
            is Condition.Button -> {
                label(if (state) "True while the button is held down."
                    else "Happens when you press the button. It still does its normal job (the volume changes).")
                val group = android.widget.RadioGroup(this)
                ButtonKey.entries.forEachIndexed { i, k ->
                    group.addView(android.widget.RadioButton(this).apply {
                        id = 1000 + i
                        text = if (k == ButtonKey.VOLUME_UP) "Volume up" else "Volume down"
                        isChecked = k.name == condition.key
                    })
                }
                box.addView(group)
                read = { ButtonKey.entries.getOrNull(group.checkedRadioButtonId - 1000)?.let { Condition.Button(it.name) } }
            }
            is Condition.Color -> {
                label((if (state) "True while the pixel at x, y shows this color. "
                    else "Happens when the pixel at x, y shows this color (checked about once a second, so it must stay 1-1.5 s). ") +
                    "Tolerance: how far red, green and blue may each differ (0-255).")
                val has = condition.x > 0 || condition.y > 0 || condition.rgb != 0
                val x = number("x", condition.x.takeIf { has }); val y = number("y", condition.y.takeIf { has })
                row(x, y)
                val swatch = View(this).apply {
                    layoutParams = LinearLayout.LayoutParams((36 * dp).toInt(), (36 * dp).toInt())
                    setBackgroundColor(Color.rgb(condition.rgb shr 16 and 0xFF, condition.rgb shr 8 and 0xFF, condition.rgb and 0xFF))
                }
                val hex = EditText(this).apply {
                    hint = "RRGGBB"
                    if (has) setText(ActionCatalog.hex(condition.rgb))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val tol = number("tolerance", condition.tolerance)
                row(swatch, hex, tol)
                val preview = ScreenPreview(this).also { box.addView(it) }
                fun showPoint() {
                    val xv = x.text.toString().toIntOrNull(); val yv = y.text.toString().toIntOrNull()
                    val h = hex.text.toString().trim().removePrefix("#")
                    preview.point = if (xv != null && yv != null) android.graphics.Point(xv, yv) else null
                    preview.pointColor = if (Regex("[0-9A-Fa-f]{6}").matches(h)) h.toInt(16) else null
                }
                hex.addTextChangedListener(afterChange { t ->
                    t.trim().removePrefix("#").toIntOrNull(16)?.takeIf { t.trim().removePrefix("#").length == 6 }?.let {
                        swatch.setBackgroundColor(Color.rgb(it shr 16 and 0xFF, it shr 8 and 0xFF, it and 0xFF))
                    }
                    showPoint()
                })
                x.addTextChangedListener(afterChange { showPoint() })
                y.addTextChangedListener(afterChange { showPoint() })
                showPoint()
                box.addView(Button(this).apply {
                    text = if (has) "Show / move the point on the screen" else "Pick the point and color on the screen"
                    isAllCaps = false; tag = "pick"
                })
                box.addView(Button(this).apply {
                    text = "Choose from a color grid"
                    isAllCaps = false
                    setOnClickListener { colorGrid { c -> hex.setText(ActionCatalog.hex(c)) } }
                })
                read = {
                    val xv = x.text.toString().toIntOrNull(); val yv = y.text.toString().toIntOrNull()
                    val h = hex.text.toString().trim().removePrefix("#")
                    val c = if (Regex("[0-9A-Fa-f]{6}").matches(h)) h.toInt(16) else null
                    val tv = tol.text.toString().toIntOrNull() ?: Condition.Color.DEFAULT_TOLERANCE
                    if (xv == null || yv == null || c == null || tv !in 0..Condition.Color.MAX_TOLERANCE) null
                    else Condition.Color(xv, yv, c, tv)
                }
            }
            Condition.Always -> label("Always true: the while repeats until a break, a stop or the time limit.")
            is Condition.Not, is Condition.All -> {}
        }

        val cbNot = CheckBox(this).apply {
            text = "not: repeat while this is NOT true (e.g. until you tap)"
            isChecked = req.not
        }
        if (req.part && allowNot) cbNot.text = "not: this part must NOT be true"
        if (allowNot && condition != Condition.Always) box.addView(cbNot)
        val extras = whileExtras(box, req)

        val dialog = AlertDialog.Builder(this)
            .setTitle(req.title)
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("OK", null)
            .setNegativeButton("Cancel") { _, _ -> req.onCancel?.invoke() }
            .setOnCancelListener { req.onCancel?.invoke() }
            .show()

        /** Keeps the "not" choice in [req] (it survives a trip to the screen picker). */
        fun keepExtras() { req.not = cbNot.isChecked; extras?.invoke() }

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val c = read()
            when {
                c == null -> toast(when (condition) {
                    is Condition.TapIn -> "Enter the area (right > left, bottom > top) or draw it on the screen"
                    is Condition.Color -> "Enter x, y and a color like 33CC66 (tolerance 0-255), or pick them on the screen"
                    else -> "Choose a button"
                })
                extras?.invoke() == false -> {}
                else -> {
                    keepExtras()
                    dialog.dismiss()
                    req.onDone(if (allowNot && req.not && c != Condition.Always) Condition.Not(c) else c, req)
                }
            }
        }

        // "Pick on screen": leave, pick, come back to this dialog with the picked values.
        box.findViewWithTag<Button>("pick")?.setOnClickListener {
            keepExtras()
            dialog.dismiss()
            val mode = if (condition is Condition.Color) ScreenPicker.Mode.POINT else ScreenPicker.Mode.AREA
            ScriptStore.save(script)
            moveTaskToBack(true)
            val start = read() ?: condition
            val initialPoint = (start as? Condition.Color)?.let { android.graphics.Point(it.x, it.y) }
            val initialArea = (start as? Condition.TapIn)?.let { Rect(it.left, it.top, it.right, it.bottom) }
            ScreenPicker.start(this, mode, initialPoint, initialArea) { result ->
                val picked: Condition = when (result) {
                    is ScreenPicker.Result.Point -> {
                        nearbyColors = result.nearby
                        if (result.color == null) toast("Couldn't read the screen's color; enter it by hand")
                        Condition.Color(result.x, result.y, result.color ?: 0,
                            (condition as? Condition.Color)?.tolerance ?: Condition.Color.DEFAULT_TOLERANCE)
                    }
                    is ScreenPicker.Result.Area -> Condition.TapIn(result.rect.left, result.rect.top, result.rect.right, result.rect.bottom)
                    ScreenPicker.Result.Cancelled -> start
                }
                afterReturn = { conditionDialog(req, picked) }
                startActivity(Intent(this, ScriptEditorActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    /** Colors around the last point picked on the screen, for the color grid. */
    private var nearbyColors: List<Int> = emptyList()

    /** A grid of colors to tap: the ones around the last picked point, then a general palette. */
    private fun colorGrid(onPick: (Int) -> Unit) {
        val dp = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (16 * dp).toInt()
            setPadding(p, p / 2, p, 0)
        }
        var dialog: AlertDialog? = null
        fun grid(colors: List<Int>, columns: Int, cellDp: Int) {
            val g = android.widget.GridLayout(this).apply { columnCount = columns }
            for (c in colors) g.addView(View(this).apply {
                setBackgroundColor(c or 0xFF000000.toInt())
                layoutParams = android.widget.GridLayout.LayoutParams().apply {
                    width = (cellDp * dp).toInt(); height = (cellDp * dp).toInt()
                    setMargins(1, 1, 1, 1)
                }
                contentDescription = ActionCatalog.hex(c)
                setOnClickListener { dialog?.dismiss(); onPick(c and 0xFFFFFF) }
            })
            box.addView(g)
        }
        if (nearbyColors.isNotEmpty()) {
            box.addView(TextView(this).apply { text = "Around the picked point (the middle one is the point)"; textSize = 13f })
            grid(nearbyColors, ScreenPicker.NEARBY, 40)
            box.addView(TextView(this).apply { text = "\nAll colors"; textSize = 13f })
        }
        // 12 hues from light to dark, then a row of grays.
        val palette = ArrayList<Int>()
        val rows = listOf(0.3f to 1f, 0.6f to 1f, 1f to 1f, 1f to 0.7f, 1f to 0.4f) // (saturation, brightness)
        for ((sat, value) in rows) for (hue in 0 until 12) palette.add(Color.HSVToColor(floatArrayOf(hue * 30f, sat, value)))
        for (i in 0 until 12) { val v = (255 * i / 11f).toInt(); palette.add(Color.rgb(v, v, v)) }
        grid(palette, 12, 22)
        dialog = AlertDialog.Builder(this)
            .setTitle("Choose a color")
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** A small drawing of the screen with the chosen area or point on it. */
    private class ScreenPreview(context: android.content.Context) : View(context) {
        var area: Rect? = null; set(v) { field = v; invalidate() }
        var point: android.graphics.Point? = null; set(v) { field = v; invalidate() }
        var pointColor: Int? = null; set(v) { field = v; invalidate() }
        private val dp = context.resources.displayMetrics.density
        private val screen: android.graphics.Point = android.graphics.Point().also {
            @Suppress("DEPRECATION")
            context.getSystemService(android.view.WindowManager::class.java).defaultDisplay.getRealSize(it)
        }
        private val frame = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE; strokeWidth = 2 * dp; color = Color.GRAY
        }
        private val bg = android.graphics.Paint().apply { color = Color.parseColor("#22000000") }
        private val fill = android.graphics.Paint().apply { color = Color.parseColor("#883399FF") }
        private val dot = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val ring = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE; strokeWidth = 2 * dp; color = Color.BLACK
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val h = (140 * dp).toInt()
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), h + (8 * dp).toInt())
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            val h = 140 * dp
            val scale = h / screen.y
            val w = screen.x * scale
            val left = (width - w) / 2
            val top = 4 * dp
            canvas.drawRect(left, top, left + w, top + h, bg)
            area?.let { canvas.drawRect(left + it.left * scale, top + it.top * scale, left + it.right * scale, top + it.bottom * scale, fill) }
            point?.let {
                val cx = left + it.x * scale; val cy = top + it.y * scale
                dot.color = (pointColor ?: Color.RED) or 0xFF000000.toInt()
                canvas.drawCircle(cx, cy, 6 * dp, dot)
                canvas.drawCircle(cx, cy, 6 * dp, ring)
            }
            canvas.drawRoundRect(left, top, left + w, top + h, 6 * dp, 6 * dp, frame)
        }
    }

    private fun sameKind(a: Condition, b: Condition) = a::class == b::class

    /**
     * Changes [current]: first asks which kind of condition (the current one marked), then opens its
     * fields, starting from the current values when the kind stays the same. A "not" is kept.
     */
    private fun changeCondition(current: Condition, use: Use, title: String, allowCombo: Boolean = true,
                                part: Boolean = false, onCancel: (() -> Unit)? = null, whileStep: Step.While? = null,
                                save: (Condition) -> Unit) {
        val base = (current as? Condition.Not)?.inner ?: current
        pickConditionKind(allowAlways = use == Use.WHILE && !part, allowCombo = allowCombo, current = current,
            onCancel = onCancel) { kind ->
            conditionDialog(CondRequest(title, use, not = current is Condition.Not, part = part, onCancel = onCancel,
                whileTime = whileStep != null, forText = whileStep?.forMs?.let { ScriptText.formatLimit(it) } ?: "") { c, r ->
                whileStep?.forMs = r.forMs()
                save(c)
            }, if (sameKind(kind, base)) base else kind)
        }
    }

    /** Changes the condition of a row in place ([use] decides the wording). */
    private fun editCondition(current: Condition, use: Use, title: String, save: (Condition) -> Unit) =
        changeCondition(current, use, title) { c -> save(c); changed() }

    /**
     * The state of the switch screen while it is closed for a moment (choosing or picking a
     * condition): its time as typed, its conditions with their branches (null = new), and the else.
     */
    private class SwitchDraft(val existing: Step.Switch?) {
        var timeText: String = existing?.withinMs?.let { ScriptText.formatLimit(it) } ?: if (existing == null) "30s" else ""
        val items: MutableList<Pair<Condition, Step.Branch?>> =
            existing?.cases?.mapTo(mutableListOf()) { it.condition!! to it } ?: mutableListOf()
        var withElse: Boolean = existing == null || existing.elseBranch != null
    }

    /**
     * One screen for a switch, new or existing: how long it waits, its conditions (one more can always
     * be added), and the else. With no conditions it is just a wait (then else, if ticked).
     */
    private fun switchDialog(d: SwitchDraft) {
        val dp = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (20 * dp).toInt()
            setPadding(p, p / 2, p, 0)
        }
        fun label(t: String) = TextView(this).apply { text = t; textSize = 13f }.also { box.addView(it) }
        label("Waits up to this time for the FIRST of its conditions and runs that condition's steps. " +
            "With no conditions it just waits. Else runs when nothing happened in time.")
        label("\nWait up to (e.g. 30, 30s, 500ms, 2m; empty = as long as the time limit allows):")
        val etTime = EditText(this).apply {
            hint = "as long as the limit allows"
            setText(d.timeText)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        box.addView(etTime)
        val cbElse = CheckBox(this).apply {
            text = "else: run steps when nothing happened in time"
            isChecked = d.withElse
        }
        var dialog: AlertDialog? = null
        val again = { switchDialog(d) }
        /** Closes this screen for a moment, keeping what was typed. */
        fun leave() {
            d.timeText = etTime.text.toString()
            d.withElse = cbElse.isChecked
            dialog?.dismiss()
        }

        label("\nConditions:")
        if (d.items.isEmpty()) label("none: it just waits")
        d.items.forEachIndexed { i, (c, branch) ->
            val n = branch?.steps?.size ?: 0
            box.addView(Button(this).apply {
                text = "◆ " + ActionCatalog.describe(c) + if (n > 0) "  ($n step${if (n == 1) "" else "s"})" else ""
                isAllCaps = false
                setOnClickListener {
                    AlertDialog.Builder(this@ScriptEditorActivity)
                        .setTitle(ActionCatalog.describe(c))
                        .setItems(arrayOf("Change", "Remove")) { _, which ->
                            if (which == 0) {
                                leave()
                                changeCondition(c, Use.SWITCH, "Change the condition", onCancel = again) { nc ->
                                    d.items[i] = nc to branch
                                    again()
                                }
                            } else if (n == 0) {
                                leave(); d.items.removeAt(i); again()
                            } else {
                                AlertDialog.Builder(this@ScriptEditorActivity)
                                    .setMessage("Remove this condition and its $n step(s)?")
                                    .setPositiveButton("Remove") { _, _ -> leave(); d.items.removeAt(i); again() }
                                    .setNegativeButton("Cancel", null)
                                    .show()
                            }
                        }
                        .show()
                }
            })
        }
        box.addView(Button(this).apply {
            text = "+ Add a condition"
            isAllCaps = false
            setOnClickListener {
                leave()
                pickConditionKind(allowAlways = false, onCancel = again) { k ->
                    conditionDialog(CondRequest("Add a condition", Use.SWITCH, onCancel = again) { nc, _ ->
                        d.items.add(nc to null)
                        again()
                    }, k)
                }
            }
        })
        box.addView(cbElse)

        dialog = AlertDialog.Builder(this)
            .setTitle(if (d.existing == null) "New switch" else "Switch")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("OK", null)
            .setNegativeButton("Cancel", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val text = etTime.text.toString().trim()
            val ms = if (text.isEmpty()) null else ScriptText.parseDuration(text.replace(" ", ""), defaultUnitMs = 1000L)
            if (text.isNotEmpty() && (ms == null || ms < 1 || ms > Script.MAX_TIME_LIMIT_MS)) {
                toast("Wait up to 1 ms to 24 h, e.g. 30s, 500ms or 2m, or leave it empty")
                return@setOnClickListener
            }
            val oldElse = d.existing?.elseBranch
            if (!cbElse.isChecked && oldElse != null && oldElse.steps.isNotEmpty()) {
                AlertDialog.Builder(this)
                    .setMessage("Remove the else branch and its ${oldElse.steps.size} step(s)?")
                    .setPositiveButton("Remove") { _, _ -> dialog?.dismiss(); applySwitch(d, ms, withElse = false) }
                    .setNegativeButton("Cancel", null)
                    .show()
                return@setOnClickListener
            }
            dialog?.dismiss()
            applySwitch(d, ms, cbElse.isChecked)
        }
    }

    /** Writes the switch screen's choices: a new switch is inserted, an existing one keeps its branches' steps. */
    private fun applySwitch(d: SwitchDraft, withinMs: Long?, withElse: Boolean) {
        val branches = d.items.mapTo(mutableListOf()) { (c, b) -> (b ?: Step.Branch(c)).also { it.condition = c } }
        if (withElse) branches.add(d.existing?.elseBranch ?: Step.Branch(null))
        val sw = d.existing
        if (sw == null) {
            insert(listOf(Step.Switch(withinMs, branches)))
            return
        }
        sw.withinMs = withinMs
        sw.branches.clear()
        sw.branches.addAll(branches)
        selected.retainAll { ScriptTree.locate(script.steps, it) != null } // removed branches and their steps
        changed()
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
        val withSteps = selected.count { ScriptTree.all(ScriptTree.children(it)).any { c -> c !is Step.Branch } }
        if (withSteps == 0) { doDelete(); return }
        AlertDialog.Builder(this)
            .setMessage("Delete ${selected.size} step(s)? Loops, whiles, handlers, switches and branches are " +
                "deleted with all the steps inside them.")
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

    /** ⇤ Out (like shift+tab): the selected steps leave their loop, while, handler or switch branch. */
    private fun outdentSelected() {
        if (!ScriptTree.canOutdent(script.steps, selected)) {
            toast(when {
                selected.any { it is Step.Branch || it is Step.On } -> "Conditions and handlers stay where they are; select steps inside them."
                !ScriptTree.areSiblings(script.steps, selected) -> "Select steps that are at the same level."
                else -> "These steps are already at the top."
            })
            return
        }
        ScriptTree.outdent(script.steps, selected.toList())
        changed() // the selection stays, so ⇤ again takes them one more level out
    }

    /** ⇥ In (like tab): the selected steps go to the end of the loop, while, handler or switch just above them. */
    private fun indentSelected() {
        if (!ScriptTree.canIndent(script.steps, selected)) {
            toast(when {
                selected.any { it is Step.Branch || it is Step.On } -> "Conditions and handlers stay where they are; select steps inside them."
                !ScriptTree.areSiblings(script.steps, selected) -> "Select steps that are at the same level."
                else -> "Put a loop, while or switch just above these steps, or use Loop."
            })
            return
        }
        ScriptTree.indent(script.steps, selected.toList())
        changed()
    }

    private fun unloopSelected() {
        val loop = selected.singleOrNull()?.takeIf { it is Step.Loop || it is Step.While } ?: return
        ScriptTree.unwrap(script.steps, loop)
        selected.clear()
        selected.addAll((loop as Step.Block).steps)
        changed()
    }

    private fun editStep(step: Step) {
        problems[step]?.let { toast("⚠ $it") }
        when (step) {
            is Step.Switch -> if (step.isPause) {
                askNumber("Wait (milliseconds)", step.withinMs ?: DEFAULT_GAP_MS, 1, Script.MAX_WAIT_MS) { step.withinMs = it; changed() }
            } else switchDialog(SwitchDraft(step))
            is Step.Branch -> {
                val c = step.condition
                if (c == null) AlertDialog.Builder(this).setTitle("else")
                    .setMessage("Runs when none of the switch's conditions happened in time. To remove it, long-press the switch.")
                    .setPositiveButton("OK", null).show()
                else editCondition(c, Use.SWITCH, "Change the condition") { step.condition = it }
            }
            is Step.While -> changeCondition(step.condition, Use.WHILE, "Change the while", whileStep = step) {
                step.condition = it; changed()
            }
            is Step.On -> editCondition(step.condition, Use.ON, "Change the handler") { step.condition = it }
            is Step.Comment -> askComment(step.text) { step.text = it; changed() }
            is Step.Stop -> AlertDialog.Builder(this).setTitle("Stop").setMessage("Ends the run here.")
                .setPositiveButton("OK", null).show()
            is Step.Break -> AlertDialog.Builder(this).setTitle("Break")
                .setMessage("Leaves the loop or while it is in. In an on handler: leaves the loop the script is in at that moment.")
                .setPositiveButton("OK", null).show()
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
            is Step.Key -> if (ActionCatalog.isVolumeKey(step.key)) volumeNote(changeKey = { pickKey { step.key = it; changed() } })
                else pickKey { step.key = it; changed() }
            is Step.TypeText -> askText("Type text", step.text, typing = true) { step.text = it; changed() }
            is Step.OpenApp -> pickApp("Open which app?") { step.packageName = it; changed() }
            is Step.CloseApp -> pickApp("Close which app?") { step.packageName = it; changed() }
            is Step.Shell -> askText("Shell command", step.command, typing = false) { step.command = it; changed() }
            is Step.Photo -> withCamera { cameraDialog(step, null) { changed() } }
            is Step.Video -> withCamera { cameraDialog(step, ScriptTree.enclosingWhile(script.steps, step)) { changed() } }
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
            "Take a photo",
            "Record a video",
            "? Help"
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
                    5 -> withCamera { newCameraStep(Step.Photo("0")) }
                    6 -> withCamera { newCameraStep(Step.Video("0", 10_000L)) }
                    7 -> startActivity(android.content.Intent(this, ActionHelpActivity::class.java))
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ── Photo (phase 7) ──────────────────────────────────────────────────

    private var afterCameraAllowed: (() -> Unit)? = null
    private val cameraPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        val next = afterCameraAllowed
        afterCameraAllowed = null
        if (granted) next?.invoke() else toast("Photos need the camera permission")
    }

    /** Runs [then] once the app may use the camera (asks the first time). */
    private fun withCamera(then: () -> Unit) {
        if (checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            then()
        } else {
            afterCameraAllowed = then
            cameraPermission.launch(android.Manifest.permission.CAMERA)
        }
    }

    private val micPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted -> if (!granted) toast("Without the microphone permission videos are recorded without sound") }

    /** Opens the camera dialog for a new photo / video step; the step is added only when OK is pressed. */
    private fun newCameraStep(step: Step.Action) {
        CameraLenses.list(this).firstOrNull()?.let { lens ->
            when (step) { is Step.Photo -> step.camera = lens.id; is Step.Video -> step.camera = lens.id; else -> {} }
        }
        // The new step goes after the last selected one (inside it for a switch branch or a handler).
        val anchor = rows.lastOrNull { it.step in selected }?.step
        val around = anchor?.let { ScriptTree.enclosingWhile(script.steps, it) }
        if (step is Step.Video) step.follow = around != null
        cameraDialog(step, around) { insert(listOf(step)) }
    }

    /**
     * One dialog for a photo or video step: the camera, the zoom, and the flash (photo) or the
     * length, light and sound (video). Writes the choices into [step] and calls [onOk]. [around]:
     * the while the step is in, if any (a video can then follow it).
     */
    private fun cameraDialog(step: Step.Action, around: Step.While?, onOk: () -> Unit) {
        val photo = step as? Step.Photo
        val video = step as? Step.Video
        if (photo == null && video == null) return
        val lenses = CameraLenses.list(this)
        if (lenses.isEmpty()) { toast("This phone doesn't let apps use any camera"); return }

        val dp = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (20 * dp).toInt()
            setPadding(p, p / 2, p, 0)
        }
        fun label(t: String) = TextView(this).apply { text = t; textSize = 13f }.also { box.addView(it) }
        fun radios(items: List<String>, checked: Int) = android.widget.RadioGroup(this).apply {
            items.forEachIndexed { i, t ->
                addView(android.widget.RadioButton(this@ScriptEditorActivity).apply { id = 1000 + i; text = t; isChecked = i == checked })
            }
        }.also { box.addView(it) }

        val currentCamera = photo?.camera ?: video!!.camera
        label("Camera")
        val lensGroup = radios(lenses.map { it.label }, lenses.indexOfFirst { it.id == currentCamera }.coerceAtLeast(0))

        label("\nZoom (1 to 10, e.g. 2 or 1.5; digital, the phone may allow less)")
        val etZoom = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(ActionCatalog.formatZoom(photo?.zoom ?: video!!.zoom).removeSuffix("x"))
        }
        box.addView(etZoom)

        var flashGroup: android.widget.RadioGroup? = null
        var etLength: EditText? = null
        var cbLight: CheckBox? = null
        var cbSound: CheckBox? = null
        var cbFollow: CheckBox? = null
        if (photo != null) {
            label("\nFlash")
            flashGroup = radios(listOf("Off", "On", "Auto"), Step.Flash.entries.indexOf(photo.flash))
        } else {
            label("\nLength in seconds, at most (1 to 3600; the script's time limit can cut it short)")
            etLength = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText((video!!.durationMs / 1000).toString())
            }
            box.addView(etLength)
            if (around != null || video!!.follow) {
                cbFollow = CheckBox(this).apply {
                    text = if (around != null) "Stop when the while around it stops being true " +
                        "(while ${ActionCatalog.describe(around.condition)})"
                        else "Stop when the while around it stops being true (⚠ it is not inside a while)"
                    isChecked = video!!.follow
                }
                box.addView(cbFollow)
                label("Then the length is the most it records, e.g. while tap: record while a finger is down.")
            } else {
                box.addView(TextView(this).apply {
                    text = "Put the video inside a while to record only while something holds " +
                        "(e.g. while a finger is down)."
                    textSize = 12f
                    setTextColor(Color.GRAY)
                })
            }
            cbLight = CheckBox(this).apply { text = "Light on while recording"; isChecked = video!!.light }
            box.addView(cbLight)
            cbSound = CheckBox(this).apply { text = "Record sound (asks for the microphone)"; isChecked = video!!.sound }
            box.addView(cbSound)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (photo != null) "Take a photo" else "Record a video")
            .setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton("OK", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val camera = lenses.getOrNull(lensGroup.checkedRadioButtonId - 1000)?.id
                    ?: run { toast("Choose a camera"); return@setOnClickListener }
                val zoom = ActionCatalog.parseZoom(etZoom.text.toString().trim().replace(',', '.').ifEmpty { "1" })
                    ?: run { toast("Zoom must be from 1 to 10"); return@setOnClickListener }
                if (photo != null) {
                    photo.camera = camera
                    photo.zoom = zoom
                    photo.flash = Step.Flash.entries.getOrNull(flashGroup!!.checkedRadioButtonId - 1000) ?: Step.Flash.OFF
                } else {
                    val seconds = etLength!!.text.toString().toLongOrNull()
                    if (seconds == null || seconds * 1000 < Script.MIN_VIDEO_MS || seconds * 1000 > Script.MAX_VIDEO_MS) {
                        toast("The length must be from 1 to 3600 seconds"); return@setOnClickListener
                    }
                    video!!.camera = camera
                    video.zoom = zoom
                    video.durationMs = seconds * 1000
                    video.light = cbLight!!.isChecked
                    video.sound = cbSound!!.isChecked
                    video.follow = cbFollow?.isChecked ?: false
                    if (video.sound && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
                        android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        micPermission.launch(android.Manifest.permission.RECORD_AUDIO)
                    }
                }
                dialog.dismiss()
                onOk()
            }
        }
        dialog.show()
    }

    private val lensLabels: Map<String, String> by lazy { CameraLenses.list(this).associate { it.id to it.label } }

    private fun lensName(camera: String) = lensLabels[camera] ?: "camera $camera (not on this phone)"

    private fun zoomNote(zoom: Float) = if (zoom > 1f) ", zoom ${ActionCatalog.formatZoom(zoom)}" else ""

    private fun pickKey(onPick: (String) -> Unit) {
        val keys = ActionCatalog.KEYS
        AlertDialog.Builder(this)
            .setTitle("Press which key?")
            .setItems(keys.map { "${it.name} — ${it.description}" + if (ActionCatalog.isVolumeKey(it.name)) "  ⓘ" else "" }
                .toTypedArray()) { _, which ->
                val name = keys[which].name
                onPick(name)
                if (ActionCatalog.isVolumeKey(name)) volumeNote()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** ⓘ Why a single volume key press may seem to do nothing. [changeKey]: also offer to pick another key. */
    private fun volumeNote(changeKey: (() -> Unit)? = null) {
        val b = AlertDialog.Builder(this)
            .setTitle("ⓘ Volume keys")
            .setMessage(ActionCatalog.VOLUME_KEY_NOTE.removePrefix("Volume keys: ").replaceFirstChar { it.uppercase() })
            .setPositiveButton("OK", null)
        if (changeKey != null) b.setNeutralButton("Change key") { _, _ -> changeKey() }
        b.show()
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
    /** Asks for a comment's text (a note kept with the script); an empty text is refused. */
    private fun askComment(initial: String, onOk: (String) -> Unit) =
        askText("Comment (a note for you, not run)", initial, typing = true) { t ->
            val text = t.replace('\n', ' ').trim()
            if (text.isEmpty()) toast("Write something, or delete the comment") else onOk(text)
        }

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
