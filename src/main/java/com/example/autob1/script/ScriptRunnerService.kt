package com.example.autob1.script

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.autob1.ClickerService
import com.example.autob1.recorder.RecordedTouch
import com.example.autob1.recorder.TouchStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Phase 3: runs one script on the screen.
 *
 * After a 3-second countdown (to get the target screen ready), the script's steps are played by
 * [ScriptRunner] with touches performed by [TouchPlayer]. A floating bubble shows the progress;
 * tapping it (or Stop in the notification) ends the run. The run also ends by itself at the
 * script's time limit. Only one script runs at a time.
 */
class ScriptRunnerService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var windowManager: WindowManager
    private var job: Job? = null
    private var scriptName = ""
    private var timeLimitMs = 0L

    private var bubble: TextView? = null
    private var bubbleRect = Rect()
    private var lastProgressPost = 0L

    /** Why the run was cancelled, when it wasn't the Stop button. */
    @Volatile private var stopReason: String? = null
    /** Until this time (uptime ms) a screen-off is expected: the script itself pressed SLEEP or POWER. */
    @Volatile private var screenOffExpectedUntil = 0L

    /** Turning the screen off (power button) stops the run, like pressing Stop. */
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SCREEN_OFF || job?.isActive != true) return
            if (SystemClock.uptimeMillis() < screenOffExpectedUntil) return
            stopReason = "\"$scriptName\" stopped: the screen was turned off"
            job?.cancel()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        TouchStore.init(this)
        ScriptStore.init(this)
        // A system broadcast: it still arrives with NOT_EXPORTED, and other apps can't fake it.
        ContextCompat.registerReceiver(this, screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RUN -> {
                startAsForeground()
                if (job?.isActive == true) toast("A script is already running. Stop it first.")
                else start(intent.getLongExtra(EXTRA_SCRIPT_ID, -1))
            }
            ACTION_STOP -> {
                if (job?.isActive == true) job?.cancel() else finishService()
            }
            else -> if (job?.isActive != true) finishService()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        try { unregisterReceiver(screenOffReceiver) } catch (_: Exception) {}
        isRunning = false
        job?.cancel()
        removeBubble()
        scope.cancel()
        super.onDestroy()
    }

    // ── Run ──────────────────────────────────────────────────────────────

    private fun start(scriptId: Long) {
        val script = ScriptStore.get(scriptId)
        if (script == null) {
            toast("That script no longer exists.")
            finishService()
            return
        }
        scriptName = script.name
        stopReason = null
        screenOffExpectedUntil = 0L
        timeLimitMs = script.timeLimitMs
        isRunning = true
        showBubble()

        job = scope.launch {
            val message = try {
                for (n in COUNTDOWN_SECONDS downTo 1) {
                    setBubbleText("■ Tap to cancel\n\"$scriptName\" starts in $n…")
                    delay(1000)
                }
                setBubbleText("■ STOP  \"$scriptName\"\npreparing…")
                val fast = withContext(Dispatchers.IO) { TouchPlayer.prepare() }
                if (!fast) toast("Fast touch mode unavailable, using slower shell taps")

                // Snapshot the saved data: edits made while running do not affect this run.
                val touches = TouchStore.all().associateBy { it.id }
                val scripts = ScriptStore.all().associateBy { it.id }
                val runner = ScriptRunner({ touches[it] }, { scripts[it] }, env)
                val result = withContext(Dispatchers.Default) { runner.run(script) }
                describe(result)
            } catch (e: CancellationException) {
                stopReason ?: "\"$scriptName\" stopped"
            } catch (e: Exception) {
                "\"$scriptName\" failed: ${e.message}"
            }
            toast(message)
            finishService()
        }
    }

    private val env = object : ScriptRunner.Env {
        override fun nowMs() = SystemClock.uptimeMillis()
        override suspend fun sleep(ms: Long) = delay(ms)
        override suspend fun perform(touch: RecordedTouch) = TouchPlayer.perform(touch)
        override suspend fun runAction(action: Step.Action, remainingMs: Long): String? {
            // A script may turn the screen off on purpose; that must not count as the user stopping it.
            if (turnsScreenOff(action)) screenOffExpectedUntil = SystemClock.uptimeMillis() + remainingMs.coerceAtMost(5000)
            val problem = ActionPlayer.run(action, remainingMs)
            if (turnsScreenOff(action)) screenOffExpectedUntil = SystemClock.uptimeMillis() + 2000
            return problem
        }
        override fun onProgress(progress: ScriptRunner.Progress) {
            // Called on a background thread; refresh the bubble at most ~10 times a second.
            val now = SystemClock.uptimeMillis()
            if (now - lastProgressPost < 100) return
            lastProgressPost = now
            scope.launch {
                setBubbleText(
                    "■ STOP  \"$scriptName\"\n${progress.where}\n" +
                        "${formatDuration(progress.elapsedMs)} of ${formatDuration(timeLimitMs)} · ${progress.touchesDone} touches"
                )
            }
        }
    }

    private fun turnsScreenOff(action: Step.Action) = when (action) {
        is Step.Key -> action.key.equals("SLEEP", true) || action.key.equals("POWER", true)
        is Step.Shell -> action.command.contains("keyevent", ignoreCase = true)
        else -> false
    }

    private fun describe(r: ScriptRunner.Result): String {
        val skipped = if (r.stepsSkipped > 0) " · ${r.stepsSkipped} missing step(s) skipped" else ""
        val actions = if (r.actionsDone > 0) ", ${r.actionsDone} actions" else ""
        val problems = if (r.problems.isEmpty()) "" else
            "\nProblem${if (r.problems.size > 1) "s" else ""}: ${r.problems.joinToString("; ")}"
        return when (r.outcome) {
            ScriptRunner.Outcome.FINISHED ->
                "\"$scriptName\" finished in ${formatDuration(r.elapsedMs)} (${r.touchesDone} touches$actions)$skipped$problems"
            ScriptRunner.Outcome.TIME_LIMIT ->
                "\"$scriptName\" stopped at its time limit (${formatDuration(timeLimitMs)}) after ${r.touchesDone} touches$actions$skipped$problems"
        }
    }

    private fun finishService() {
        isRunning = false
        removeBubble()
        // The shell fallback is shared with the clicker; close it only if no clicker is using it.
        if (ClickerService.activeInstances.isEmpty()) ClickerService.PersistentShell.close()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // ── Floating Stop bubble ─────────────────────────────────────────────

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        if (bubble != null) return
        val dp = resources.displayMetrics.density
        val view = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            maxWidth = (260 * dp).toInt()
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.START
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 18 * dp
                setColor(Color.parseColor("#E60D0D1A"))
                setStroke((2 * dp).toInt(), Color.parseColor("#3399FF"))
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (16 * dp).toInt()
            y = (140 * dp).toInt()
        }

        val slop = 8 * dp
        var startX = 0; var startY = 0; var downX = 0f; var downY = 0f; var dragging = false
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x; startY = params.y; downX = e.rawX; downY = e.rawY; dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                    if (dragging) {
                        params.x = startX + dx.toInt(); params.y = startY + dy.toInt()
                        windowManager.updateViewLayout(v, params)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    v.post { updateBubbleRect() }
                    // A script touch that lands on the bubble must not stop the run.
                    if (!dragging && !TouchPlayer.injectedRecentlyInside(bubbleRect)) job?.cancel()
                }
            }
            true
        }
        try {
            windowManager.addView(view, params)
        } catch (e: Exception) {
            toast("Cannot show the Stop button: allow 'Display over other apps'")
            return
        }
        bubble = view
        view.post { updateBubbleRect() }
    }

    private fun setBubbleText(text: String) {
        bubble?.text = text
        bubble?.post { updateBubbleRect() }
    }

    private fun updateBubbleRect() {
        val v = bubble ?: return
        if (!v.isAttachedToWindow) return
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        bubbleRect = Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
    }

    private fun removeBubble() {
        val v = bubble ?: return
        try { if (v.isAttachedToWindow) windowManager.removeView(v) } catch (_: Exception) {}
        bubble = null
        bubbleRect = Rect()
    }

    // ── Notification ─────────────────────────────────────────────────────

    private fun startAsForeground() {
        val channelId = "ScriptRunnerChannel"
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(channelId, "Script runner", NotificationManager.IMPORTANCE_LOW)
        )
        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, ScriptRunnerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Running a script")
            .setContentText("Tap Stop, or the floating button, to end it.")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .addAction(0, "Stop", stopIntent)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    companion object {
        const val ACTION_RUN = "com.example.autob1.script.RUN"
        const val ACTION_STOP = "com.example.autob1.script.STOP"
        const val EXTRA_SCRIPT_ID = "script_id"
        private const val NOTIFICATION_ID = 3
        private const val COUNTDOWN_SECONDS = 3

        /** True while a script is counting down or running. */
        @Volatile var isRunning = false
            private set
    }
}
