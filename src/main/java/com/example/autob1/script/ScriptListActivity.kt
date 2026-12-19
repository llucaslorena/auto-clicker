package com.example.autob1.script

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.autob1.recorder.TouchStore

/** Phase 2 entry screen: the saved scripts. Tap one to edit it; long-press for rename / duplicate / delete. */
class ScriptListActivity : AppCompatActivity() {

    companion object {
        private const val MAX_IMPORT_BYTES = 200_000
        private const val EXPORT_HEADER = "# Auto clicker script. Import it from Scripts → Import.\n" +
            "# \"touch <id>\" uses the touches recorded on the phone that made it.\n\n"
    }

    private lateinit var adapter: ArrayAdapter<Script>
    /** The script waiting for the user to pick where its file goes. */
    private var exportId = -1L

    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) exportTo(uri)
    }
    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importFrom(uri)
    }
    private val scripts = mutableListOf<Script>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TouchStore.init(this)
        ScriptStore.init(this)

        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom)
            insets
        }

        root.addView(TextView(this).apply {
            text = "Scripts"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = "A script is a list of steps: recorded touches, waits, loops and other scripts. " +
                "Every script has a time limit. Tap a script to edit it; long-press it to run it or for more options."
            textSize = 13f
            setPadding(0, (4 * dp).toInt(), 0, (12 * dp).toInt())
        })
        fun button(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { action() }
        }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button("+ New script") {
                askName("New script", "Script ${scripts.size + 1}") { open(ScriptStore.create(it).id) }
            })
            addView(button("✎ Write") { startActivity(Intent(this@ScriptListActivity, ScriptTextActivity::class.java)) })
            addView(button("⤓ Import") { importLauncher.launch(arrayOf("text/*", "application/octet-stream")) })
        })

        val empty = TextView(this).apply {
            text = "No scripts yet. Record some touches first, then create a script."
            gravity = Gravity.CENTER
            setPadding(0, (32 * dp).toInt(), 0, 0)
        }
        root.addView(empty)

        adapter = object : ArrayAdapter<Script>(this, android.R.layout.simple_list_item_1, scripts) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getView(position, convertView, parent) as TextView
                val s = scripts[position]
                val est = ScriptStore.estimateMs(s)
                val over = est > s.timeLimitMs
                tv.text = "${s.name}\n" +
                    "${countSteps(s.steps)} step(s) · about ${formatDuration(est)} · limit ${formatDuration(s.timeLimitMs)}" +
                    if (over) "  ⚠ longer than its limit" else ""
                tv.setTextColor(if (over) Color.parseColor("#D32F2F") else empty.currentTextColor)
                return tv
            }
        }
        root.addView(ListView(this).apply {
            adapter = this@ScriptListActivity.adapter
            emptyView = empty
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setOnItemClickListener { _, _, pos, _ -> open(scripts[pos].id) }
            setOnItemLongClickListener { _, _, pos, _ -> showOptions(scripts[pos]); true }
        })
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        ScriptStore.listener = { refresh() }
        refresh()
    }

    override fun onPause() {
        super.onPause()
        ScriptStore.listener = null
    }

    private fun refresh() {
        scripts.clear()
        scripts.addAll(ScriptStore.all())
        adapter.notifyDataSetChanged()
    }

    private fun open(id: Long) {
        startActivity(Intent(this, ScriptEditorActivity::class.java).putExtra(ScriptEditorActivity.EXTRA_SCRIPT_ID, id))
    }

    private fun showOptions(s: Script) {
        AlertDialog.Builder(this)
            .setTitle(s.name)
            .setItems(arrayOf("▶ Run", "Edit as text", "Export file", "Rename", "Duplicate", "Delete")) { _, which ->
                when (which) {
                    0 -> ScriptLauncher.run(this, s.id)
                    1 -> startActivity(Intent(this, ScriptTextActivity::class.java)
                        .putExtra(ScriptTextActivity.EXTRA_SCRIPT_ID, s.id))
                    2 -> {
                        exportId = s.id
                        exportLauncher.launch(fileName(s.name))
                    }
                    3 -> askName("Rename script", s.name) { name ->
                        ScriptStore.get(s.id)?.let { it.name = name; ScriptStore.save(it) }
                    }
                    4 -> ScriptStore.duplicate(s.id)
                    5 -> confirmDelete(s)
                }
            }
            .show()
    }

    private fun confirmDelete(s: Script) {
        val users = ScriptStore.scriptsCalling(s.id)
        val msg = "Delete \"${s.name}\"?" + if (users.isEmpty()) "" else
            "\n\nIt is run by: ${users.joinToString { "\"${it.name}\"" }}. Those steps will be marked as missing."
        AlertDialog.Builder(this)
            .setMessage(msg)
            .setPositiveButton("Delete") { _, _ -> ScriptStore.delete(s.id) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askName(title: String, initial: String, onOk: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(initial)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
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
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) onOk(name)
            }
            .setNegativeButton("Cancel", null)
            .show()
        input.requestFocus()
    }

    // ── Export / import (phase 5) ────────────────────────────────────────

    private fun fileName(name: String) =
        name.replace(Regex("""[^A-Za-z0-9 ._-]"""), "_").trim().ifEmpty { "script" }.take(60) + ".txt"

    private fun exportTo(uri: Uri) {
        val s = ScriptStore.get(exportId) ?: return
        val touches = TouchStore.all().associateBy { it.id }
        val text = EXPORT_HEADER + ScriptText.format(
            s,
            scriptName = { ScriptStore.get(it)?.name },
            touchName = { touches[it]?.name }
        )
        val calledRuns = ScriptTree.calledScripts(s.steps)
        try {
            contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            val note = if (calledRuns.isEmpty()) "" else
                " It runs other scripts by name: export those too."
            Toast.makeText(this, "Exported \"${s.name}\".$note", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not write the file: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun importFrom(uri: Uri) {
        val text = try {
            contentResolver.openInputStream(uri)!!.use { input ->
                val bytes = input.readNBytesCompat(MAX_IMPORT_BYTES + 1)
                if (bytes.size > MAX_IMPORT_BYTES) throw IllegalArgumentException("the file is too big for a script")
                String(bytes, Charsets.UTF_8)
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Could not read the file: ${e.message}", Toast.LENGTH_LONG).show()
            return
        }
        if (text.any { it == '\u0000' }) {
            Toast.makeText(this, "That is not a text file", Toast.LENGTH_LONG).show()
            return
        }
        // Not saved yet: the text screen checks it and shows any shell commands first.
        startActivity(Intent(this, ScriptTextActivity::class.java)
            .putExtra(ScriptTextActivity.EXTRA_TEXT, text.removePrefix("\uFEFF"))
            .putExtra(ScriptTextActivity.EXTRA_IMPORTED, true))
    }

    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < max) {
            val n = read(buf, 0, minOf(buf.size, max - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun countSteps(steps: List<Step>): Int = ScriptTree.flatten(steps).size
}
