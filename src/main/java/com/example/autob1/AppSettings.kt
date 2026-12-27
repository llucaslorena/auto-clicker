package com.example.autob1

import android.content.Context

/** App-wide settings, kept in SharedPreferences (Menu → Settings). */
object AppSettings {
    private const val PREFS = "settings"
    private const val KEY_START_DELAY = "start_delay_s"
    private const val KEY_DARK = "dark_screen"
    private const val KEY_CAMERA_FULL = "camera_full_screen"

    const val DEFAULT_START_DELAY_S = 3
    const val MAX_START_DELAY_S = 60

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Seconds of countdown before a script starts (0 = start at once). */
    fun startDelaySeconds(context: Context): Int =
        prefs(context).getInt(KEY_START_DELAY, DEFAULT_START_DELAY_S).coerceIn(0, MAX_START_DELAY_S)

    fun setStartDelaySeconds(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_START_DELAY, seconds.coerceIn(0, MAX_START_DELAY_S)).apply()
    }

    /** Darken the screen (minimum brightness + dark layer) while a script runs. */
    fun darkScreen(context: Context): Boolean = prefs(context).getBoolean(KEY_DARK, false)

    fun setDarkScreen(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_DARK, on).apply()
    }

    /** Photo and video steps show the camera full screen (true) or in a small corner window (false). */
    fun cameraFullScreen(context: Context): Boolean = prefs(context).getBoolean(KEY_CAMERA_FULL, false)

    fun setCameraFullScreen(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_CAMERA_FULL, on).apply()
    }
}
