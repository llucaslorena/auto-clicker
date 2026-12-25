package com.example.autob1.recorder

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * The saved list of recorded touches, kept in memory and persisted to
 * `files/recorded_touches.json` so it survives app restarts.
 *
 * Changes are applied in memory immediately and written to disk on a single background thread,
 * in order. [listener] is called on the main thread after every change.
 */
object TouchStore {
    private const val FILE_NAME = "recorded_touches.json"
    private const val TAG = "TouchStore"

    private val touches = mutableListOf<RecordedTouch>()
    private var nextId = 1L
    private var file: File? = null

    private val diskWriter = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Called on the main thread whenever the list changes. */
    var listener: (() -> Unit)? = null

    /** Loads the saved list the first time it is called; later calls do nothing. */
    @Synchronized
    fun init(context: Context) {
        if (file != null) return
        val f = File(context.applicationContext.filesDir, FILE_NAME)
        file = f
        if (!f.exists()) return
        try {
            val arr = JSONObject(f.readText()).getJSONArray("touches")
            for (i in 0 until arr.length()) touches.add(RecordedTouch.fromJson(arr.getJSONObject(i)))
            nextId = (touches.maxOfOrNull { it.id } ?: 0L) + 1
        } catch (e: Exception) {
            Log.e(TAG, "Could not read $FILE_NAME, starting with an empty list", e)
        }
    }

    @Synchronized
    fun all(): List<RecordedTouch> = touches.toList()

    /** Adds [touch] with a fresh id and returns the stored copy. */
    @Synchronized
    fun add(touch: RecordedTouch): RecordedTouch {
        val stored = touch.copy(id = nextId++)
        touches.add(stored)
        changed()
        return stored
    }

    /** Gives touch [id] a name; a blank [name] removes it. */
    @Synchronized
    fun rename(id: Long, name: String?) {
        val i = touches.indexOfFirst { it.id == id }
        if (i < 0) return
        touches[i] = touches[i].copy(name = name?.trim()?.ifEmpty { null })
        changed()
    }

    @Synchronized
    fun delete(id: Long) {
        if (touches.removeAll { it.id == id }) changed()
    }

    /** Deletes several touches with one save. */
    @Synchronized
    fun delete(ids: Collection<Long>) {
        val set = ids.toSet()
        if (touches.removeAll { it.id in set }) changed()
    }

    @Synchronized
    fun deleteSession(sessionId: Long) {
        if (touches.removeAll { it.sessionId == sessionId }) changed()
    }

    @Synchronized
    fun clear() {
        touches.clear()
        changed()
    }

    /** Must be called while holding the lock. */
    private fun changed() {
        val f = file ?: return
        val json = JSONObject()
            .put("version", 1)
            .put("touches", JSONArray().apply { touches.forEach { put(it.toJson()) } })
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
}
