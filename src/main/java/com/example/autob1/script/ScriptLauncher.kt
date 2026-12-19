package com.example.autob1.script

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.ContextCompat
import rikka.shizuku.Shizuku

/** Starts a script run from a screen, after checking Shizuku and the overlay permission. */
object ScriptLauncher {
    private const val SHIZUKU_CODE = 301

    fun run(activity: Activity, scriptId: Long) {
        val script = ScriptStore.get(scriptId) ?: return
        if (!ScriptTree.hasRunnableSteps(script.steps, { ScriptStore.stepsOf(it) }, setOf(script.id))) {
            toast(activity, "\"${script.name}\" has nothing to run yet: add touches, actions, or scripts that have them.")
            return
        }
        if (ScriptRunnerService.isRunning) {
            toast(activity, "A script is already running. Stop it first.")
            return
        }
        if (!Shizuku.pingBinder()) {
            toast(activity, "Shizuku is not running!")
            return
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Shizuku.requestPermission(SHIZUKU_CODE)
            toast(activity, "Allow Shizuku, then press Run again.")
            return
        }
        if (!Settings.canDrawOverlays(activity)) {
            activity.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity.packageName}"))
            )
            toast(activity, "Please enable 'Display over other apps' and try again")
            return
        }
        ContextCompat.startForegroundService(
            activity,
            Intent(activity, ScriptRunnerService::class.java)
                .setAction(ScriptRunnerService.ACTION_RUN)
                .putExtra(ScriptRunnerService.EXTRA_SCRIPT_ID, scriptId)
        )
        toast(activity, "Starting \"${script.name}\" in 3 seconds. Open the screen it should run on.")
        activity.moveTaskToBack(true)
    }

    private fun toast(activity: Activity, msg: String) = Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
}
