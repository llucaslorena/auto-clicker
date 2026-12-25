package com.example.autob1.script

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.util.Log
import android.view.View
import android.view.WindowManager

/**
 * Darkens the screen while a script runs (Settings → Dark screen while running): minimum
 * brightness plus a black layer that touches pass through.
 *
 * Android 12+ blocks touches that pass through another app's layer when it is more than 80%
 * opaque (tapjacking protection), so the layer's window alpha is exactly 0.8: very dim, not black.
 * The user's brightness is saved before changing it and restored at the end, and also the next
 * time the runner starts if the app was killed in the middle of a run.
 */
class DarkScreen(private val context: Context, private val windowManager: WindowManager) {

    private var layer: View? = null

    /** Call off the main thread for the shell part; [addLayer] must run on the main thread. */
    suspend fun dimBrightness() {
        val prefs = prefs(context)
        if (!prefs.contains(KEY_BRIGHTNESS)) {
            val brightness = ShellExec.run("settings get system screen_brightness", 3000).output.trim()
            val mode = ShellExec.run("settings get system screen_brightness_mode", 3000).output.trim()
            if (brightness.toIntOrNull() == null) {
                Log.w(TAG, "Could not read the brightness; leaving it as it is")
                return
            }
            prefs.edit().putString(KEY_BRIGHTNESS, brightness).putString(KEY_MODE, mode).commit()
        }
        ShellExec.run("settings put system screen_brightness_mode 0; settings put system screen_brightness 1", 3000)
    }

    fun addLayer() {
        if (layer != null) return
        val view = View(context).apply { setBackgroundColor(Color.BLACK) }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            // The touch-occlusion rule looks at the window's alpha, so this is what keeps taps working.
            alpha = MAX_PASS_THROUGH_ALPHA
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        try {
            windowManager.addView(view, params)
            layer = view
        } catch (e: Exception) {
            Log.w(TAG, "Could not add the dark layer", e)
        }
    }

    /** Removes the layer (main thread). Brightness is restored by [restoreBrightness]. */
    fun removeLayer() {
        val v = layer ?: return
        try { if (v.isAttachedToWindow) windowManager.removeView(v) } catch (_: Exception) {}
        layer = null
    }

    companion object {
        private const val TAG = "DarkScreen"
        private const val PREFS = "dark_screen"
        private const val KEY_BRIGHTNESS = "saved_brightness"
        private const val KEY_MODE = "saved_mode"
        /** Android's default maximum obscuring opacity for touches to still pass through. */
        const val MAX_PASS_THROUGH_ALPHA = 0.8f

        private fun prefs(context: Context) =
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        /** Puts back the brightness saved by [dimBrightness], if any. Safe to call at any time. */
        suspend fun restoreBrightness(context: Context) {
            val prefs = prefs(context)
            val brightness = prefs.getString(KEY_BRIGHTNESS, null)?.toIntOrNull() ?: return
            val mode = prefs.getString(KEY_MODE, null)?.toIntOrNull()
            val cmd = "settings put system screen_brightness $brightness" +
                (if (mode != null) "; settings put system screen_brightness_mode $mode" else "")
            val r = try { ShellExec.run(cmd, 3000) } catch (e: Exception) { null }
            if (r?.exitCode == 0) prefs.edit().clear().commit()
            else Log.w(TAG, "Could not restore the brightness (will retry next run)")
        }
    }
}
