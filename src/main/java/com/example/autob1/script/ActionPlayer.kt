package com.example.autob1.script

import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import com.example.autob1.ClickerService.InputInjector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

/**
 * Performs script actions (phase 4). Keys and typing are injected directly through Shizuku when
 * fast injection is ready (like taps); everything else, and the fallback, runs as a shell command
 * through Shizuku, waiting for it to finish but never longer than the time left in the script.
 */
object ActionPlayer {
    private const val TAG = "ActionPlayer"

    /** Returns null when the action worked, else a short description of the problem. */
    suspend fun run(action: Step.Action, remainingMs: Long): String? {
        when (action) {
            is Step.Key -> {
                val key = ActionCatalog.keyByName(action.key) ?: return "unknown key ${action.key}"
                val code = KeyEvent.keyCodeFromString(key.code)
                if (code != KeyEvent.KEYCODE_UNKNOWN && InputInjector.isReady) {
                    val ok = injectKey(code)
                    Log.d(TAG, "key ${key.code} injected=$ok")
                    if (ok) return null
                }
            }
            is Step.TypeText -> {
                if (!ActionCatalog.isTypeable(action.text)) return "can't type \"${action.text.take(20)}\" (only keyboard characters)"
                if (InputInjector.isReady) {
                    val ok = injectText(action.text)
                    Log.d(TAG, "text injected=$ok")
                    if (ok) return null
                }
            }
            else -> {}
        }

        val command = ActionCatalog.shellCommand(action) ?: return "invalid ${ActionCatalog.describe(action).take(40)}"
        val r = try { ShellExec.run(command, remainingMs) } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "shell failed", e)
            return "${ActionCatalog.describe(action).take(40)} failed: ${e.message ?: e.javaClass.simpleName}"
        }
        return when {
            r.timedOut -> null // the runner reports the time limit itself
            action is Step.OpenApp && r.output.contains("No activities found") -> "app not found: ${action.packageName}"
            r.exitCode != 0 -> "${ActionCatalog.describe(action).take(40)} failed (exit ${r.exitCode})" +
                r.output.trim().takeIf { it.isNotEmpty() }?.let { ": ${it.take(80)}" }.orEmpty()
            else -> null
        }
    }

    private fun injectKey(code: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        val up = KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        return InputInjector.injectEvent(down) && InputInjector.injectEvent(up)
    }

    /** Types like `input text` does: turns the text into key presses of the virtual keyboard. */
    private fun injectText(text: String): Boolean {
        val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray())
            ?: return false
        for (e in events) {
            val ev = KeyEvent.changeTimeRepeat(e, SystemClock.uptimeMillis(), 0)
            ev.source = InputDevice.SOURCE_KEYBOARD
            if (!InputInjector.injectEvent(ev)) return false
        }
        return true
    }
}

/** Runs one shell command through Shizuku and collects its output. */
object ShellExec {
    data class Result(val exitCode: Int?, val output: String, val timedOut: Boolean)

    private const val MAX_OUTPUT = 2000
    private const val TAG = "ShellExec"

    /** Waits for the command, at most [timeoutMs]; cancelling the coroutine kills the command. */
    suspend fun run(command: String, timeoutMs: Long): Result = withContext(Dispatchers.IO) {
        // Only the program name is logged: the rest may be typed text (e.g. a password).
        Log.d(TAG, "run: ${command.trimStart().substringBefore(' ')} …")
        @Suppress("DEPRECATION")
        val p = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
        val out = StringBuilder()
        fun drain(stream: java.io.InputStream) = Thread {
            try {
                stream.bufferedReader().forEachLine { line ->
                    synchronized(out) { if (out.length < MAX_OUTPUT) out.appendLine(line) }
                }
            } catch (_: Exception) {}
        }.apply { isDaemon = true; start() }
        val readers = listOf(drain(p.inputStream), drain(p.errorStream))
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        try {
            while (true) {
                // Ask alive() rather than relying on exitValue() throwing: across Shizuku's binder a
                // running process's IllegalThreadStateException arrives as another exception type.
                val alive = try { p.alive() } catch (e: Exception) {
                    Log.e(TAG, "alive() failed", e); false
                }
                if (!alive) {
                    val code = try { p.exitValue() } catch (e: Exception) {
                        Log.e(TAG, "exitValue() failed", e); null
                    }
                    readers.forEach { it.join(500) }
                    val output = synchronized(out) { out.toString() }
                    Log.d(TAG, "exit $code (${output.length} chars of output)")
                    return@withContext Result(code, output, false)
                }
                if (SystemClock.uptimeMillis() >= deadline) {
                    Log.d(TAG, "timed out after ${timeoutMs} ms")
                    return@withContext Result(null, synchronized(out) { out.toString() }, true)
                }
                delay(20)
            }
            @Suppress("UNREACHABLE_CODE")
            Result(null, "", false)
        } finally {
            // Kills the command if it is still running (timeout or Stop).
            try { p.destroy() } catch (_: Exception) {}
        }
    }
}
