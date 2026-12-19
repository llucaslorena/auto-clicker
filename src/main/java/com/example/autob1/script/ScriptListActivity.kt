package com.example.autob1.script

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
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
        private const val MAX_IMPORT_FILES = 100
        private const val EXPORT_HEADER = "# Auto clicker script. Import it from Scripts → Import.\n" +
            "# \"touch <id>\" uses the touches recorded on the phone that made it.\n\n"
    }

    private lateinit var adapter: ArrayAdapter<Script>
    /** The script waiting for the user to pick where its file goes. */
    private var exportId = -1L

    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) exportTo(uri)
    }
    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        when {
            uris.isEmpty() -> {}
            uris.size == 1 -> importFrom(uris[0])
            else -> importMany(uris)
        }
    }
    /** The scripts waiting for the user to pick the folder they are exported to. */
    private var exportIds: List<Long> = emptyList()
    private val folderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) exportToFolder(tree, exportIds)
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
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { action() }
        }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button("+ New script") {
                askName("New script", "Script ${scripts.size + 1}") { open(ScriptStore.create(it).id) }
            })
            addView(button("✎ Write") { startActivity(Intent(this@ScriptListActivity, ScriptTextActivity::class.java)) })
        })
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button("⤓ Import") { importLauncher.launch(arrayOf("text/*", "application/octet-stream")) })
            addView(button("⤒ Export…") { showExportMenu() })
            addView(button("Delete…") { showDeleteMenu() })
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

    // ── Deleting several scripts ─────────────────────────────────────────

    private fun showDeleteMenu() {
        if (scripts.isEmpty()) {
            Toast.makeText(this, "There are no scripts to delete", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Delete scripts")
            .setItems(arrayOf("Select scripts to delete…", "Delete all scripts (${scripts.size})")) { _, which ->
                when (which) {
                    0 -> selectScripts("Select scripts to delete", "Delete") { confirmDeleteMany(it, all = false) }
                    1 -> confirmDeleteMany(scripts.map { it.id }, all = true)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** A list with a tick box per script, a "Select all" button, and [button] for the ticked ones. */
    private fun selectScripts(title: String, button: String, onDone: (List<Long>) -> Unit) {
        val list = scripts.toList()
        val checked = BooleanArray(list.size)
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMultiChoiceItems(list.map { it.name }.toTypedArray(), checked) { d, which, isChecked ->
                checked[which] = isChecked
                (d as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = checked.any { it }
            }
            .setPositiveButton(button) { _, _ -> onDone(list.filterIndexed { i, _ -> checked[i] }.map { it.id }) }
            .setNeutralButton("Select all", null)
            .setNegativeButton("Cancel", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
        // "Select all" ticks every box without closing the dialog.
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val all = !checked.all { it }
            for (i in checked.indices) {
                checked[i] = all
                dialog.listView.setItemChecked(i, all)
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = all
            (it as Button).text = if (all) "Select none" else "Select all"
        }
    }

    private fun confirmDeleteMany(ids: List<Long>, all: Boolean) {
        if (ids.isEmpty()) return
        val names = scripts.filter { it.id in ids }.map { it.name }
        val users = ScriptStore.scriptsCallingAny(ids)
        val msg = buildString {
            if (all) append("Delete all ${ids.size} scripts?")
            else {
                append("Delete ${ids.size} script(s)?\n\n")
                append(names.take(10).joinToString("\n") { "• $it" })
                if (names.size > 10) append("\n• … and ${names.size - 10} more")
            }
            if (users.isNotEmpty()) {
                append("\n\nThese scripts run some of them and will show those steps as missing: ")
                append(users.joinToString { "\"${it.name}\"" })
            }
            append("\n\nRecorded touches are kept. This can't be undone (export scripts first to keep a copy).")
        }
        AlertDialog.Builder(this)
            .setTitle(if (all) "Delete all scripts" else "Delete scripts")
            .setMessage(msg)
            .setPositiveButton("Delete") { _, _ ->
                ScriptStore.delete(ids)
                Toast.makeText(this, "Deleted ${ids.size} script(s)", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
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
        val text = try { readText(uri) } catch (e: Exception) {
            Toast.makeText(this, "Could not read the file: ${e.message}", Toast.LENGTH_LONG).show()
            return
        }
        // Not saved yet: the text screen checks it and shows any shell commands first.
        startActivity(Intent(this, ScriptTextActivity::class.java)
            .putExtra(ScriptTextActivity.EXTRA_TEXT, text)
            .putExtra(ScriptTextActivity.EXTRA_IMPORTED, true))
    }

    // ── Several files at once ────────────────────────────────────────────

    private fun showExportMenu() {
        if (scripts.isEmpty()) {
            Toast.makeText(this, "There are no scripts to export", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Export scripts")
            .setMessage("Each script is saved as its own .txt file in a folder you choose.")
            .setPositiveButton("Select scripts…") { _, _ ->
                selectScripts("Select scripts to export", "Export") { pickFolderFor(it) }
            }
            .setNeutralButton("Export all (${scripts.size})") { _, _ -> pickFolderFor(scripts.map { it.id }) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickFolderFor(ids: List<Long>) {
        if (ids.isEmpty()) return
        exportIds = ids
        Toast.makeText(this, "Choose (or create) a folder for the files", Toast.LENGTH_SHORT).show()
        folderLauncher.launch(null)
    }

    /**
     * Writes one file per script into the chosen folder. Scripts that the chosen ones run are
     * added too, so the files work on another phone.
     */
    private fun exportToFolder(tree: Uri, ids: List<Long>) {
        val chosen = ids.toSet()
        val all = LinkedHashSet<Long>()
        fun addWithCalled(id: Long) {
            if (!all.add(id)) return
            ScriptStore.stepsOf(id)?.let { steps -> ScriptTree.calledScripts(steps).forEach { addWithCalled(it) } }
        }
        ids.forEach { addWithCalled(it) }
        val list = all.mapNotNull { ScriptStore.get(it) }
        val touches = TouchStore.all().associateBy { it.id }
        var written = 0
        val failed = mutableListOf<String>()
        try {
            val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            for (s in list) {
                val text = EXPORT_HEADER + ScriptText.format(
                    s, scriptName = { ScriptStore.get(it)?.name }, touchName = { touches[it]?.name }
                )
                try {
                    // If the name is taken, the folder's app picks a free one, e.g. "Farm (1).txt".
                    val file = DocumentsContract.createDocument(contentResolver, folder, "text/plain", fileName(s.name))
                        ?: throw IllegalStateException("not created")
                    contentResolver.openOutputStream(file, "wt")!!.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                    written++
                } catch (e: Exception) {
                    failed.add(s.name)
                }
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Could not use that folder: ${e.message}", Toast.LENGTH_LONG).show()
            return
        }
        val extra = list.count { it.id !in chosen }
        val msg = buildString {
            append("Exported $written file(s)")
            if (extra > 0) append(", including $extra script(s) that the chosen ones run")
            if (failed.isNotEmpty()) append(". Failed: ${failed.joinToString()}")
        }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    /** The file's name as the user sees it (e.g. "Farm.txt"), or a fallback. */
    private fun displayName(uri: Uri): String = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Exception) { null } ?: (uri.lastPathSegment ?: "file")

    private fun readText(uri: Uri): String {
        val text = contentResolver.openInputStream(uri)!!.use { input ->
            val bytes = input.readNBytesCompat(MAX_IMPORT_BYTES + 1)
            if (bytes.size > MAX_IMPORT_BYTES) throw IllegalArgumentException("too big for a script")
            String(bytes, Charsets.UTF_8)
        }
        if (text.any { it == '\u0000' }) throw IllegalArgumentException("not a text file")
        return text.removePrefix("\uFEFF")
    }

    /**
     * Imports several files together: they are all checked first (a file may run a script from
     * another of the files), then shown in one summary with any shell commands, then saved.
     */
    private fun importMany(uris: List<Uri>) {
        if (uris.size > MAX_IMPORT_FILES) {
            Toast.makeText(this, "Choose at most $MAX_IMPORT_FILES files at a time", Toast.LENGTH_LONG).show()
            return
        }
        val sources = mutableListOf<ScriptText.Source>()
        val unreadable = mutableListOf<String>()
        for (u in uris) {
            val label = displayName(u)
            try { sources.add(ScriptText.Source(label, readText(u))) }
            catch (e: Exception) { unreadable.add("$label: ${e.message}") }
        }
        val saved = ScriptStore.all()
        val touchIds = TouchStore.all().map { it.id }.toSet()
        val result = ScriptText.parseMany(sources, object : ScriptText.Lookup {
            override fun scriptIds(name: String) = saved.filter { it.name.equals(name, ignoreCase = true) }.map { it.id }
            override fun touchExists(touchId: Long) = touchId in touchIds
        })

        val problems = unreadable.map { "Can't read $it" } + result.allErrors
        if (problems.isNotEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Nothing was imported")
                .setMessage("Fix these problems in the files, then import them again:\n\n" +
                    problems.take(30).joinToString("\n") + if (problems.size > 30) "\n…" else "")
                .setPositiveButton("OK", null)
                .show()
            return
        }

        // A name already used by a saved script gets " (imported)", so `run` stays unambiguous.
        val taken = saved.map { it.name.lowercase() }.toMutableSet()
        val finalNames = result.items.map { item ->
            var name = item.name
            if (name.lowercase() in taken) {
                name = "${item.name} (imported)"
                var n = 2
                while (name.lowercase() in taken) name = "${item.name} (imported $n)".also { n++ }
            }
            taken.add(name.lowercase())
            name
        }
        val renamed = result.items.indices.filter { finalNames[it] != result.items[it].name }
        val shell = result.shellCommands.distinct()
        val msg = buildString {
            append("${result.items.size} scripts:\n")
            append(result.items.indices.joinToString("\n") { i ->
                "• ${finalNames[i]} (${countSteps(result.items[i].parsed.steps)} steps)"
            })
            if (renamed.isNotEmpty()) append("\n\nRenamed, because a saved script has the same name: " +
                renamed.joinToString { "\"${result.items[it].name}\" → \"${finalNames[it]}\"" })
            if (result.warnings.isNotEmpty()) append("\n\nWarnings:\n" + result.warnings.take(10).joinToString("\n"))
            if (shell.isNotEmpty()) append("\n\n⚠ These scripts run shell commands with Shizuku's shell " +
                "permissions, without asking each time. Only import them if you understand every one:\n" +
                shell.joinToString("\n") { "• $it" })
        }
        AlertDialog.Builder(this)
            .setTitle("Import ${result.items.size} scripts?")
            .setMessage(msg)
            .setPositiveButton(if (shell.isEmpty()) "Import" else "Import anyway") { _, _ -> saveImported(result, finalNames) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun saveImported(result: ScriptText.ParsedMany, names: List<String>) {
        // Create them all first, so `run` steps between the files can point to the new ids.
        val created = result.items.mapIndexed { i, item -> item.tempId to ScriptStore.create(names[i]) }.toMap()
        for (item in result.items) {
            val script = created.getValue(item.tempId)
            ScriptText.remapScripts(item.parsed.steps) { id -> created[id]?.id ?: id }
            item.parsed.timeLimitMs?.let { script.timeLimitMs = it }
            script.steps.addAll(item.parsed.steps)
            ScriptStore.save(script)
        }
        Toast.makeText(this, "Imported ${created.size} scripts", Toast.LENGTH_LONG).show()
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
