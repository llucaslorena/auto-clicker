package com.example.autob1.recorder

import org.json.JSONArray
import org.json.JSONObject

/** What kind of gesture a recorded touch was. MULTI: two or more fingers together (e.g. a pinch zoom). */
enum class TouchType { TAP, LONG_PRESS, SWIPE, MULTI }

/** One sampled point of a swipe, in screen pixels, [t] ms after the finger went down. */
data class TouchPoint(val x: Int, val y: Int, val t: Long)

/**
 * A single touch captured from the real touchscreen.
 *
 * Coordinates are screen pixels in the orientation the screen had when the touch happened,
 * the same coordinate space used by `input tap x y` and by ClickerService.InputInjector.
 */
data class RecordedTouch(
    val id: Long,
    /** All touches captured in one recording share the same session id (the session's start time). */
    val sessionId: Long,
    val type: TouchType,
    val x: Int,
    val y: Int,
    val endX: Int,
    val endY: Int,
    /** How long the finger stayed on the screen. */
    val durationMs: Long,
    /** Time between the previous touch of the same recording lifting and this one going down (0 for the first). */
    val gapBeforeMs: Long,
    /** Wall-clock time (System.currentTimeMillis) when the touch was saved. */
    val recordedAt: Long,
    /** Sampled finger path, only for swipes. */
    val path: List<TouchPoint> = emptyList(),
    /** Optional name given by the user (e.g. "Open menu"); null when not named. */
    val name: String? = null,
    /**
     * Only for MULTI: one sampled path per finger, in the order the fingers went down. Times are ms
     * after the first finger went down, so fingers can start and lift at different moments.
     * [x]/[y] and [endX]/[endY] are the first finger's start and end.
     */
    val fingers: List<List<TouchPoint>> = emptyList()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("sessionId", sessionId)
        put("type", type.name)
        put("x", x); put("y", y)
        put("endX", endX); put("endY", endY)
        put("durationMs", durationMs)
        put("gapBeforeMs", gapBeforeMs)
        put("recordedAt", recordedAt)
        if (name != null) put("name", name)
        if (path.isNotEmpty()) put("path", pathToJson(path))
        if (fingers.isNotEmpty()) put("fingers", JSONArray().apply { for (f in fingers) put(pathToJson(f)) })
    }

    companion object {
        private fun pathToJson(path: List<TouchPoint>) = JSONArray().apply {
            for (p in path) put(JSONArray().put(p.x).put(p.y).put(p.t))
        }

        private fun pathFromJson(arr: JSONArray?): List<TouchPoint> =
            if (arr == null) emptyList() else List(arr.length()) { i ->
                val p = arr.getJSONArray(i)
                TouchPoint(p.getInt(0), p.getInt(1), p.getLong(2))
            }

        fun fromJson(o: JSONObject): RecordedTouch {
            val path = pathFromJson(o.optJSONArray("path"))
            val fingersArr = o.optJSONArray("fingers")
            val fingers = if (fingersArr == null) emptyList() else
                List(fingersArr.length()) { pathFromJson(fingersArr.getJSONArray(it)) }.filter { it.isNotEmpty() }
            return RecordedTouch(
                id = o.getLong("id"),
                sessionId = o.getLong("sessionId"),
                type = runCatching { TouchType.valueOf(o.getString("type")) }.getOrDefault(TouchType.TAP),
                x = o.getInt("x"), y = o.getInt("y"),
                endX = o.optInt("endX", o.getInt("x")), endY = o.optInt("endY", o.getInt("y")),
                durationMs = o.optLong("durationMs"),
                gapBeforeMs = o.optLong("gapBeforeMs"),
                recordedAt = o.optLong("recordedAt"),
                path = path,
                name = o.optString("name").ifBlank { null },
                fingers = fingers
            )
        }
    }
}
