package com.example.autob1.script

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.autob1.recorder.TouchStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The saved scripts, kept in memory and persisted to `files/scripts.json`.
 *
 * Callers always get deep copies: edit a copy, then hand it back with [save].
 * Disk writes happen in order on one background thread; [listener] runs on the main thread.
 */
object ScriptStore {
    private const val FILE_NAME = "scripts.json"
    private const val TAG = "ScriptStore"

    private val scripts = mutableListOf<Script>()
    private var nextId = 1L
    private var file: File? = null

    private val diskWriter = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Called on the main thread whenever a script is created, changed or deleted. */
    var listener: (() -> Unit)? = null

    @Synchronized
    fun init(context: Context) {
        if (file != null) return
        val f = File(context.applicationContext.filesDir, FILE_NAME)
        file = f
        if (!f.exists()) return
        try {
            val arr = JSONObject(f.readText()).getJSONArray("scripts")
            for (i in 0 until arr.length()) scripts.add(scriptFromJson(arr.getJSONObject(i)))
            nextId = (scripts.maxOfOrNull { it.id } ?: 0L) + 1
        } catch (e: Exception) {
            Log.e(TAG, "Could not read $FILE_NAME, starting with no scripts", e)
        }
    }

    @Synchronized fun all(): List<Script> = scripts.map { it.deepCopy() }

    @Synchronized fun get(id: Long): Script? = scripts.firstOrNull { it.id == id }?.deepCopy()

    /** Steps of script [id] (a copy), for analysis. */
    @Synchronized fun stepsOf(id: Long): List<Step>? = scripts.firstOrNull { it.id == id }?.steps?.map { it.deepCopy() }

    @Synchronized
    fun create(name: String): Script {
        val s = Script(nextId++, name)
        scripts.add(s)
        changed()
        return s.deepCopy()
    }

    @Synchronized
    fun duplicate(id: Long): Script? {
        val src = scripts.firstOrNull { it.id == id } ?: return null
        val copy = Script(nextId++, "${src.name} (copy)", src.timeLimitMs, src.deepCopy().steps)
        scripts.add(copy)
        changed()
        return copy.deepCopy()
    }

    /** Replaces the stored script with the same id by a copy of [script]. */
    @Synchronized
    fun save(script: Script) {
        val i = scripts.indexOfFirst { it.id == script.id }
        if (i < 0) return
        scripts[i] = script.deepCopy()
        changed()
    }

    @Synchronized
    fun delete(id: Long) {
        if (scripts.removeAll { it.id == id }) changed()
    }

    /** Deletes several scripts with one save. */
    @Synchronized
    fun delete(ids: Collection<Long>) {
        val set = ids.toSet()
        if (scripts.removeAll { it.id in set }) changed()
    }

    /** Scripts outside [ids] that run any of [ids]: their steps become missing if [ids] are deleted. */
    @Synchronized
    fun scriptsCallingAny(ids: Collection<Long>): List<Script> {
        val set = ids.toSet()
        return scripts.filter { it.id !in set && ScriptTree.calledScripts(it.steps).any { c -> c in set } }
            .map { it.deepCopy() }
    }

    /** Scripts (other than [id]) that run script [id]. */
    @Synchronized
    fun scriptsCalling(id: Long): List<Script> =
        scripts.filter { it.id != id && id in ScriptTree.calledScripts(it.steps) }.map { it.deepCopy() }

    /** Scripts that use recorded touch [touchId]. */
    @Synchronized
    fun scriptsUsingTouch(touchId: Long): List<Script> =
        scripts.filter { s -> usesTouch(s.steps, touchId) }.map { it.deepCopy() }

    private fun usesTouch(steps: List<Step>, touchId: Long): Boolean =
        ScriptTree.all(steps).any { it is Step.Touch && it.touchId == touchId }

    /** Estimated run time of [script] as given (e.g. the copy being edited), using saved touches and scripts. */
    fun estimateMs(script: Script): Long {
        val durations = TouchStore.all().associate { it.id to it.durationMs }
        return ScriptTree.estimateMs(script.steps, { durations[it] }, { stepsOf(it) }, setOf(script.id))
    }

    /** Must be called while holding the lock. */
    private fun changed() {
        val f = file ?: return
        val json = JSONObject()
            .put("version", 1)
            .put("scripts", JSONArray().apply { scripts.forEach { put(scriptToJson(it)) } })
            .toString()
        diskWriter.execute {
            try {
                val tmp = File(f.parentFile, "$FILE_NAME.tmp")
                tmp.writeText(json)
                if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            } catch (e: Exception) {
                Log.e(TAG, "Could not save $FILE_NAME", e)
            }
        }
        mainHandler.post { listener?.invoke() }
    }

    // ── JSON ─────────────────────────────────────────────────────────────

    private fun scriptToJson(s: Script) = JSONObject()
        .put("id", s.id)
        .put("name", s.name)
        .put("timeLimitMs", s.timeLimitMs)
        .put("steps", stepsToJson(s.steps))

    private fun scriptFromJson(o: JSONObject) = Script(
        id = o.getLong("id"),
        name = o.optString("name", "Script"),
        timeLimitMs = o.optLong("timeLimitMs", Script.DEFAULT_TIME_LIMIT_MS)
            .coerceIn(Script.MIN_TIME_LIMIT_MS, Script.MAX_TIME_LIMIT_MS),
        steps = stepsFromJson(o.optJSONArray("steps"))
    )

    private fun stepsToJson(steps: List<Step>): JSONArray = JSONArray().apply {
        for (s in steps) put(when (s) {
            is Step.Touch -> JSONObject().put("type", "touch").put("touchId", s.touchId)
            is Step.Loop -> JSONObject().put("type", "loop").put("times", s.times).put("steps", stepsToJson(s.steps))
            is Step.Switch -> JSONObject().put("type", "switch").apply {
                s.withinMs?.let { put("withinMs", it) }
                put("branches", JSONArray().apply {
                    for (b in s.branches) put(JSONObject().apply {
                        b.condition?.let { put("condition", conditionToJson(it)) }
                        put("steps", stepsToJson(b.steps))
                    })
                })
            }
            is Step.Branch -> JSONObject().put("type", "branch") // never at list level; skipped on load
            is Step.While -> JSONObject().put("type", "while").put("condition", conditionToJson(s.condition))
                .put("steps", stepsToJson(s.steps)).apply { s.forMs?.let { put("forMs", it) } }
            is Step.On -> JSONObject().put("type", "on").put("condition", conditionToJson(s.condition))
                .put("steps", stepsToJson(s.steps))
            is Step.Comment -> JSONObject().put("type", "comment").put("text", s.text)
            is Step.Stop -> JSONObject().put("type", "stop")
            is Step.Break -> JSONObject().put("type", "break")
            is Step.RunScript -> JSONObject().put("type", "script").put("scriptId", s.scriptId)
            is Step.Key -> JSONObject().put("type", "key").put("key", s.key)
            is Step.TypeText -> JSONObject().put("type", "text").put("text", s.text)
            is Step.OpenApp -> JSONObject().put("type", "open").put("package", s.packageName)
            is Step.CloseApp -> JSONObject().put("type", "close").put("package", s.packageName)
            is Step.Shell -> JSONObject().put("type", "shell").put("command", s.command)
            is Step.Photo -> JSONObject().put("type", "photo").put("camera", s.camera).put("flash", s.flash.name)
                .put("zoom", s.zoom.toDouble())
            is Step.Video -> JSONObject().put("type", "video").put("camera", s.camera).put("durationMs", s.durationMs)
                .put("zoom", s.zoom.toDouble()).put("light", s.light).put("sound", s.sound).put("follow", s.follow)
        })
    }

    private fun conditionToJson(c: Condition): JSONObject = when (c) {
        Condition.Tap -> JSONObject().put("kind", "tap")
        is Condition.TapIn -> JSONObject().put("kind", "tapIn").put("left", c.left).put("top", c.top)
            .put("right", c.right).put("bottom", c.bottom)
        is Condition.Button -> JSONObject().put("kind", "button").put("key", c.key)
        is Condition.Color -> JSONObject().put("kind", "color").put("x", c.x).put("y", c.y)
            .put("rgb", c.rgb).put("tolerance", c.tolerance)
        Condition.Always -> JSONObject().put("kind", "always")
        is Condition.Not -> JSONObject().put("kind", "not").put("inner", conditionToJson(c.inner))
        is Condition.All -> JSONObject().put("kind", "all")
            .put("parts", JSONArray().also { a -> c.parts.forEach { a.put(conditionToJson(it)) } })
    }

    /** Reads a condition whose kind is under [kindKey] ("trigger" in files from before phase 8). */
    private fun conditionFromJson(o: JSONObject?, kindKey: String = "kind"): Condition? {
        if (o == null) return null
        return when (o.optString(kindKey)) {
            "tap" -> Condition.Tap
            "tapIn" -> Condition.TapIn(o.getInt("left"), o.getInt("top"), o.getInt("right"), o.getInt("bottom"))
            "button" -> Condition.Button(o.getString("key"))
            "color" -> Condition.Color(o.getInt("x"), o.getInt("y"), o.getInt("rgb"),
                o.optInt("tolerance", Condition.Color.DEFAULT_TOLERANCE))
            "always" -> Condition.Always
            "not" -> conditionFromJson(o.optJSONObject("inner"))?.let { Condition.Not(it) }
            "all" -> o.optJSONArray("parts")?.let { a ->
                val parts = (0 until a.length()).map { conditionFromJson(a.optJSONObject(it)) ?: return null }
                if (parts.isEmpty()) null else Condition.all(parts)
            }
            else -> null
        }
    }

    /**
     * A phase 6 "wait for" step, as a switch: one empty branch, and else stop unless it had
     * "else continue". No max: as long as the time limit allows.
     */
    private fun oldWaitForFromJson(o: JSONObject): Step.Switch? {
        val c = conditionFromJson(o, "trigger") ?: return null
        val max = if (o.has("maxMs")) o.getLong("maxMs") else null
        val branches = mutableListOf(Step.Branch(c))
        if (!o.optBoolean("elseContinue", false)) branches.add(Step.Branch(null, mutableListOf(Step.Stop())))
        return Step.Switch(max, branches)
    }

    private fun stepsFromJson(arr: JSONArray?): MutableList<Step> {
        val out = mutableListOf<Step>()
        if (arr == null) return out
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            when (o.optString("type")) {
                "touch" -> out.add(Step.Touch(o.getLong("touchId")))
                "wait" -> out.add(Step.pause(o.getLong("ms")))   // before phase 8
                "waitFor" -> oldWaitForFromJson(o)?.let { out.add(it) }
                "switch" -> {
                    val within = if (o.has("withinMs")) o.getLong("withinMs") else null
                    val branches = mutableListOf<Step.Branch>()
                    val arr2 = o.optJSONArray("branches")
                    for (k in 0 until (arr2?.length() ?: 0)) {
                        val b = arr2!!.getJSONObject(k)
                        val c = if (b.has("condition")) conditionFromJson(b.optJSONObject("condition")) ?: continue else null
                        branches.add(Step.Branch(c, stepsFromJson(b.optJSONArray("steps"))))
                    }
                    out.add(Step.Switch(within, branches))
                }
                "while" -> conditionFromJson(o.optJSONObject("condition"))?.let {
                    val forMs = if (o.has("forMs")) o.getLong("forMs").coerceIn(1L, Script.MAX_TIME_LIMIT_MS) else null
                    out.add(Step.While(it, stepsFromJson(o.optJSONArray("steps")), forMs))
                }
                "on" -> conditionFromJson(o.optJSONObject("condition"))?.let {
                    out.add(Step.On(it, stepsFromJson(o.optJSONArray("steps"))))
                }
                "stop" -> out.add(Step.Stop())
                "break" -> out.add(Step.Break())
                "loop" -> out.add(Step.Loop(o.optInt("times", 1), stepsFromJson(o.optJSONArray("steps"))))
                "script" -> out.add(Step.RunScript(o.getLong("scriptId")))
                "key" -> out.add(Step.Key(o.getString("key")))
                "text" -> out.add(Step.TypeText(o.getString("text")))
                "open" -> out.add(Step.OpenApp(o.getString("package")))
                "close" -> out.add(Step.CloseApp(o.getString("package")))
                "shell" -> out.add(Step.Shell(o.getString("command")))
                "photo" -> out.add(Step.Photo(o.getString("camera"),
                    runCatching { Step.Flash.valueOf(o.optString("flash")) }.getOrDefault(Step.Flash.OFF),
                    o.optDouble("zoom", 1.0).toFloat().coerceIn(Script.MIN_ZOOM, Script.MAX_ZOOM)))
                "video" -> {
                    val video = Step.Video(o.getString("camera"),
                        o.optLong("durationMs", 10_000L).coerceIn(Script.MIN_VIDEO_MS, Script.MAX_VIDEO_MS),
                        o.optDouble("zoom", 1.0).toFloat().coerceIn(Script.MIN_ZOOM, Script.MAX_ZOOM),
                        o.optBoolean("light", false), o.optBoolean("sound", true), o.optBoolean("follow", false))
                    // Before videos followed their while, a video could hold its own condition.
                    val hold = conditionFromJson(o.optJSONObject("hold"))
                    if (hold == null) out.add(video)
                    else out.addAll(Step.oldHeldVideo(video, hold, o.optBoolean("waitForHold", false)))
                }
                "comment" -> out.add(Step.Comment(o.optString("text")))
                else -> Log.w(TAG, "Skipping unknown step type '${o.optString("type")}'")
            }
        }
        return out
    }
}

/** "850 ms", "12.4 s", "2 min 05 s", "1 h 03 min". */
fun formatDuration(ms: Long): String = when {
    ms == Long.MAX_VALUE -> "too long to count"
    ms < 1000 -> "$ms ms"
    ms < 60_000 -> String.format(Locale.US, "%.1f s", ms / 1000.0)
    ms < 3_600_000 -> String.format(Locale.US, "%d min %02d s", ms / 60_000, (ms / 1000) % 60)
    else -> String.format(Locale.US, "%d h %02d min", ms / 3_600_000, (ms / 60_000) % 60)
}
