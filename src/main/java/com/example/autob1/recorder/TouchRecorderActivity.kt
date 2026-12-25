package com.example.autob1.recorder

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.autob1.script.ScriptEditorActivity
import com.example.autob1.script.ScriptStore
import rikka.shizuku.Shizuku
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Phase 1 screen: start/stop recording touches and browse everything recorded so far.
 * Tap a touch to see its details; long-press a touch to rename or delete it, or a recording header to delete it.
 */
class TouchRecorderActivity : AppCompatActivity() {

    private sealed class Row {
        data class Header(val sessionId: Long, val count: Int) : Row()
        data class Item(val touch: RecordedTouch, val indexInSession: Int) : Row()
    }

    private lateinit var tvStatus: TextView
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var tvEmpty: TextView
    private lateinit var adapter: ArrayAdapter<Row>
    private val rows = mutableListOf<Row>()

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode != SHIZUKU_CODE) return@OnRequestPermissionResultListener
        if (grantResult == PackageManager.PERMISSION_GRANTED) startRecording()
        else toast("Shizuku permission denied!")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TouchStore.init(this)
        ScriptStore.init(this)
        Shizuku.addRequestPermissionResultListener(permissionListener)

        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom)
            insets
        }

        val title = TextView(this).apply {
            text = "Touch Recorder"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
        }
        val help = TextView(this).apply {
            text = "Press Start, then use your phone normally. Every touch (tap, long press, swipe) " +
                "is saved with its position and the wait since the previous touch. " +
                "Tap the red REC bubble to stop."
            textSize = 13f
            setPadding(0, (4 * dp).toInt(), 0, (12 * dp).toInt())
        }
        tvStatus = TextView(this).apply {
            textSize = 15f
            setPadding(0, 0, 0, (8 * dp).toInt())
        }

        val buttonRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val weighted = { LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        btnStart = Button(this).apply {
            text = "● Start recording"
            layoutParams = weighted().apply { marginEnd = (8 * dp).toInt() }
            setOnClickListener { startRecording() }
        }
        btnStop = Button(this).apply {
            text = "■ Stop"
            layoutParams = weighted()
            setOnClickListener {
                startService(Intent(this@TouchRecorderActivity, TouchRecorderService::class.java)
                    .setAction(TouchRecorderService.ACTION_STOP))
            }
        }
        buttonRow.addView(btnStart)
        buttonRow.addView(btnStop)

        val btnClear = Button(this).apply {
            text = "Delete…"
            setOnClickListener { showDeleteMenu() }
        }

        tvEmpty = TextView(this).apply {
            text = "No touches recorded yet."
            gravity = Gravity.CENTER
            setPadding(0, (32 * dp).toInt(), 0, 0)
        }

        adapter = object : ArrayAdapter<Row>(this, android.R.layout.simple_list_item_1, rows) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getView(position, convertView, parent) as TextView
                when (val row = rows[position]) {
                    is Row.Header -> {
                        tv.text = "Recording · ${dateFmt.format(Date(row.sessionId))} · ${row.count} touch(es)"
                        tv.typeface = Typeface.DEFAULT_BOLD
                        tv.textSize = 15f
                        tv.setBackgroundColor(Color.parseColor("#223399FF"))
                    }
                    is Row.Item -> {
                        tv.text = describe(row.touch, row.indexInSession)
                        tv.typeface = Typeface.MONOSPACE
                        tv.textSize = 13f
                        tv.background = null
                    }
                }
                return tv
            }
        }
        val list = ListView(this).apply {
            adapter = this@TouchRecorderActivity.adapter
            emptyView = tvEmpty
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setOnItemClickListener { _, _, pos, _ -> (rows[pos] as? Row.Item)?.let { showDetails(it.touch) } }
            setOnItemLongClickListener { _, _, pos, _ ->
                when (val row = rows[pos]) {
                    is Row.Header -> confirmDeleteSession(row)
                    is Row.Item -> showTouchOptions(row)
                }
                true
            }
        }

        root.addView(title)
        root.addView(help)
        root.addView(tvStatus)
        root.addView(buttonRow)
        root.addView(btnClear)
        root.addView(tvEmpty)
        root.addView(list)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        TouchStore.listener = { refresh() }
        refresh()
    }

    override fun onPause() {
        super.onPause()
        TouchStore.listener = null
    }

    override fun onDestroy() {
        super.onDestroy()
        Shizuku.removeRequestPermissionResultListener(permissionListener)
    }

    // ── Recording ────────────────────────────────────────────────────────

    private fun startRecording() {
        if (!Shizuku.pingBinder()) {
            toast("Shizuku is not running!")
            return
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Shizuku.requestPermission(SHIZUKU_CODE)
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            toast("Please enable 'Display over other apps' and try again")
            return
        }
        ContextCompat.startForegroundService(
            this,
            Intent(this, TouchRecorderService::class.java).setAction(TouchRecorderService.ACTION_START)
        )
        toast("Recording! Use your phone normally, then tap the red REC bubble to stop.")
        moveTaskToBack(true)
    }

    // ── List ─────────────────────────────────────────────────────────────

    private fun refresh() {
        val touches = TouchStore.all()
        rows.clear()
        // Recordings in the order they were made, touches in the order they happened.
        for ((sessionId, group) in touches.groupBy { it.sessionId }) {
            rows.add(Row.Header(sessionId, group.size))
            group.forEachIndexed { i, t -> rows.add(Row.Item(t, i + 1)) }
        }
        adapter.notifyDataSetChanged()

        val recording = TouchRecorderService.isRecording
        val sessions = touches.map { it.sessionId }.distinct().size
        tvStatus.text = if (recording) "● Recording in progress…"
            else "${touches.size} touch(es) saved in $sessions recording(s)"
        tvStatus.setTextColor(if (recording) Color.parseColor("#FF3333") else tvEmpty.currentTextColor)
        btnStart.isEnabled = !recording
        btnStop.isEnabled = recording
    }

    private fun describe(t: RecordedTouch, n: Int): String {
        val what = when (t.type) {
            TouchType.TAP -> "TAP        (${t.x}, ${t.y})"
            TouchType.LONG_PRESS -> "LONG PRESS (${t.x}, ${t.y})"
            TouchType.SWIPE -> "SWIPE      (${t.x}, ${t.y}) → (${t.endX}, ${t.endY})"
            TouchType.MULTI -> "MULTI      ${t.fingers.size} fingers at once (${t.x}, ${t.y})"
        }
        val title = t.name?.let { "#$n  \"$it\"\n     $what" } ?: "#$n  $what"
        return "$title\n     wait ${fmtMs(t.gapBeforeMs)} before · held ${fmtMs(t.durationMs)}   [id ${t.id}]"
    }

    private fun showDetails(t: RecordedTouch) {
        val msg = buildString {
            appendLine("Name: ${t.name ?: "(none)"}")
            appendLine("Id: ${t.id}")
            appendLine("Type: ${t.type}")
            appendLine("Start: (${t.x}, ${t.y})")
            if (t.type == TouchType.SWIPE) {
                appendLine("End: (${t.endX}, ${t.endY})")
                appendLine("Path points: ${t.path.size}")
            }
            if (t.type == TouchType.MULTI) {
                appendLine("Fingers: ${t.fingers.size}")
                t.fingers.forEachIndexed { i, f ->
                    if (f.isEmpty()) return@forEachIndexed
                    appendLine("  ${i + 1}: (${f.first().x}, ${f.first().y}) → (${f.last().x}, ${f.last().y}), " +
                        "from ${fmtMs(f.first().t)} to ${fmtMs(f.last().t)}")
                }
            }
            appendLine("Held for: ${fmtMs(t.durationMs)}")
            appendLine("Wait before: ${fmtMs(t.gapBeforeMs)}")
            appendLine("Recorded: ${dateFmt.format(Date(t.recordedAt))}")
            append("Shell equivalent:\n${shellCommand(t)}")
        }
        AlertDialog.Builder(this)
            .setTitle(t.name ?: "Touch")
            .setMessage(msg)
            .setPositiveButton("OK", null)
            .setNeutralButton("Rename") { _, _ -> askRename(t) }
            .show()
    }

    private fun showTouchOptions(row: Row.Item) {
        AlertDialog.Builder(this)
            .setTitle(row.touch.name ?: "Touch #${row.indexInSession}")
            .setItems(arrayOf("Rename", "Delete")) { _, which ->
                if (which == 0) askRename(row.touch) else confirmDeleteTouch(row)
            }
            .show()
    }

    /** Lets the user name a touch (e.g. "Open menu"); an empty name removes it. */
    private fun askRename(t: RecordedTouch) {
        val input = EditText(this).apply {
            setText(t.name ?: "")
            hint = "e.g. Open menu"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSelectAllOnFocus(true)
        }
        val box = LinearLayout(this).apply {
            val p = (20 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, 0)
            addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle("Rename touch")
            .setMessage("Leave empty to remove the name.")
            .setView(box)
            .setPositiveButton("Save") { _, _ -> TouchStore.rename(t.id, input.text.toString()) }
            .setNegativeButton("Cancel", null)
            .show()
        input.requestFocus()
    }

    private fun shellCommand(t: RecordedTouch) = when (t.type) {
        TouchType.TAP -> "input tap ${t.x} ${t.y}"
        TouchType.LONG_PRESS -> "input swipe ${t.x} ${t.y} ${t.x} ${t.y} ${t.durationMs}"
        TouchType.SWIPE -> "input swipe ${t.x} ${t.y} ${t.endX} ${t.endY} ${t.durationMs.coerceAtLeast(1)}"
        TouchType.MULTI -> "(none: input moves one finger only; without fast mode only the first finger is played)"
    }

    private fun confirmDeleteTouch(row: Row.Item) {
        AlertDialog.Builder(this)
            .setMessage("Delete touch #${row.indexInSession} (${row.touch.type} at ${row.touch.x}, ${row.touch.y})?" +
                usedInScripts(listOf(row.touch.id)))
            .setPositiveButton("Delete") { _, _ -> TouchStore.delete(row.touch.id) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDeleteSession(row: Row.Header) {
        val ids = TouchStore.all().filter { it.sessionId == row.sessionId }.map { it.id }
        AlertDialog.Builder(this)
            .setMessage("Delete this whole recording (${row.count} touches)?" + usedInScripts(ids))
            .setPositiveButton("Delete") { _, _ -> TouchStore.deleteSession(row.sessionId) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Warning text naming the scripts that use any of [touchIds], or "" when none does. */
    private fun usedInScripts(touchIds: List<Long>): String {
        val names = touchIds.flatMap { ScriptStore.scriptsUsingTouch(it) }.map { it.name }.distinct()
        return if (names.isEmpty()) "" else
            "\n\nUsed in script(s): ${names.joinToString { "\"$it\"" }}. Those steps will be marked as missing."
    }

    private fun showDeleteMenu() {
        if (TouchStore.all().isEmpty()) {
            toast("There are no touches to delete")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Delete touches")
            .setItems(arrayOf("Select touches to delete…", "Delete all touches (${TouchStore.all().size})")) { _, which ->
                if (which == 0) selectToDelete() else confirmClearAll()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** A tick box per touch (newest recording first, like the list), with "Select all". */
    private fun selectToDelete() {
        val all = TouchStore.all()
        val labels = ScriptEditorActivity.labelTouches(all)
        val list = all.sortedWith(compareByDescending<RecordedTouch> { it.sessionId }.thenBy { it.id })
        val names = list.map { "${labels[it.id]}  ${ScriptEditorActivity.describeTouch(it)}" }
        val checked = BooleanArray(list.size)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Select touches to delete")
            .setMultiChoiceItems(names.toTypedArray(), checked) { d, which, isChecked ->
                checked[which] = isChecked
                (d as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = checked.any { it }
            }
            .setPositiveButton("Delete") { _, _ ->
                val ids = list.filterIndexed { i, _ -> checked[i] }.map { it.id }
                confirmDeleteMany(ids)
            }
            .setNeutralButton("Select all", null)
            .setNegativeButton("Cancel", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val on = !checked.all { it }
            for (i in checked.indices) { checked[i] = on; dialog.listView.setItemChecked(i, on) }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = on
            (it as Button).text = if (on) "Select none" else "Select all"
        }
    }

    private fun confirmDeleteMany(ids: List<Long>) {
        if (ids.isEmpty()) return
        AlertDialog.Builder(this)
            .setMessage("Delete ${ids.size} touch(es)? This cannot be undone." + usedInScripts(ids))
            .setPositiveButton("Delete") { _, _ ->
                TouchStore.delete(ids)
                toast("Deleted ${ids.size} touch(es)")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmClearAll() {
        if (TouchStore.all().isEmpty()) return
        AlertDialog.Builder(this)
            .setMessage("Delete ALL recorded touches? This cannot be undone." +
                usedInScripts(TouchStore.all().map { it.id }))
            .setPositiveButton("Delete all") { _, _ -> TouchStore.clear() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private companion object {
        const val SHIZUKU_CODE = 201
        val dateFmt = SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault())
        fun fmtMs(ms: Long) = if (ms < 1000) "$ms ms" else String.format(Locale.US, "%.2f s", ms / 1000.0)
    }
}
