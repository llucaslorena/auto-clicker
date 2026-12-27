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
import com.example.autob1.AppSettings
import com.example.autob1.ClickerService
import com.example.autob1.recorder.RecordedTouch
import com.example.autob1.recorder.TouchStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
    /** The last progress and when it arrived (uptime), so the bubble's clocks keep ticking between steps. */
    @Volatile private var lastProgress: Pair<ScriptRunner.Progress, Long>? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var dark: DarkScreen? = null
    /** Watches taps, buttons and colors for "wait for" steps; made on the first one. */
    private var watcher: ConditionWatcher? = null

    /** Why the run was cancelled, when it wasn't the Stop button. */
    @Volatile private var stopReason: String? = null
    /** Until this time (uptime ms) a screen-off is expected: the script itself pressed SLEEP or POWER. */
    @Volatile private var screenOffExpectedUntil = 0L

    /** Emergency stop: turning the screen off (power button) stops the run, like pressing Stop. */
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SCREEN_OFF || job?.isActive != true) return
            if (SystemClock.uptimeMillis() < screenOffExpectedUntil) return
            stopReason = "\"$scriptName\" stopped: the screen was turned off"
            stopNow()
        }
    }

    /**
     * Stops the run at once: cancels it, and drops the taps still queued in the shell fallback
     * (each `input` command takes a while, so a fast script can queue many that would keep going).
     */
    private fun stopNow() {
        job?.cancel()
        Thread { ClickerService.PersistentShell.close() }.start()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        TouchStore.init(this)
        ScriptStore.init(this)
        // If the app was killed during a dark run, the saved brightness is still waiting.
        scope.launch(Dispatchers.IO) { DarkScreen.restoreBrightness(this@ScriptRunnerService) }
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
                if (job?.isActive == true) stopNow() else finishService()
            }
            else -> if (job?.isActive != true) finishService()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        watcher?.close()
        dark?.removeLayer()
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
                // Start listening for the script's taps and buttons during the countdown, so the
                // first tap in an area or button press is caught even at the very first step.
                val listening = ScriptTree.conditionsUsed(script.steps) { ScriptStore.stepsOf(it) }
                    .takeIf { it.isNotEmpty() }
                    ?.let { used -> launch(Dispatchers.IO) { watcher().prepareAll(used) } }
                for (n in AppSettings.startDelaySeconds(this@ScriptRunnerService) downTo 1) {
                    setBubbleText("■ Tap to cancel\n\"$scriptName\" starts in $n…")
                    delay(1000)
                }
                setBubbleText("■ STOP  \"$scriptName\"\npreparing…")
                val fast = withContext(Dispatchers.IO) { TouchPlayer.prepare() }
                if (!fast) toast("Fast touch mode unavailable, using slower shell taps")
                if (AppSettings.darkScreen(this@ScriptRunnerService)) startDark()

                // Snapshot the saved data: edits made while running do not affect this run.
                val touches = TouchStore.all().associateBy { it.id }
                val scripts = ScriptStore.all().associateBy { it.id }
                val runner = ScriptRunner({ touches[it] }, { scripts[it] }, env)
                // With a short or no countdown, give the readers a moment more to be ready.
                listening?.let { withTimeoutOrNull(LISTEN_SETUP_MS) { it.join() } }
                lastProgress = null
                val ticker = launch {
                    while (true) {
                        delay(TICK_MS)
                        showProgress()
                    }
                }
                val result = try {
                    withContext(Dispatchers.Default) { runner.run(script) }
                } finally { ticker.cancel() }
                describe(result)
            } catch (e: CancellationException) {
                stopReason ?: "\"$scriptName\" stopped"
            } catch (e: Exception) {
                "\"$scriptName\" failed: ${e.message}"
            }
            watcher?.close()
            watcher = null
            stopDark()
            toast(message)
            finishService()
        }
    }

    // ── Dark screen (Settings) ───────────────────────────────────────────

    private suspend fun startDark() {
        val d = DarkScreen(this, windowManager)
        dark = d
        withContext(Dispatchers.IO) { d.dimBrightness() }
        d.addLayer()
        // Keep the Stop bubble above the dark layer so it stays visible and easy to find.
        bubble?.let { v ->
            val p = bubbleParams ?: return@let
            try { windowManager.removeView(v); windowManager.addView(v, p) } catch (_: Exception) {}
            v.post { updateBubbleRect() }
        }
    }

    /** Removes the dark layer and puts the brightness back (also after Stop). */
    private suspend fun stopDark() {
        val d = dark ?: return
        dark = null
        d.removeLayer()
        withContext(NonCancellable + Dispatchers.IO) { DarkScreen.restoreBrightness(this@ScriptRunnerService) }
    }

    private val env = object : ScriptRunner.Env {
        override fun nowMs() = SystemClock.uptimeMillis()
        override suspend fun sleep(ms: Long) = delay(ms)
        override suspend fun perform(touch: RecordedTouch) = TouchPlayer.perform(touch)
        override suspend fun runAction(action: Step.Action, remainingMs: Long, stopWhenFalse: Condition?): String? {
            // A script may turn the screen off on purpose; that must not count as the user stopping it.
            if (turnsScreenOff(action)) screenOffExpectedUntil = SystemClock.uptimeMillis() + remainingMs.coerceAtMost(5000)
            val problem = when (action) {
                is Step.Photo -> CameraActivity.takePhoto(this@ScriptRunnerService, action, remainingMs)
                is Step.Video -> recordVideo(action, remainingMs, stopWhenFalse)
                else -> ActionPlayer.run(action, remainingMs)
            }
            if (turnsScreenOff(action)) screenOffExpectedUntil = SystemClock.uptimeMillis() + 2000
            return problem
        }
        /** A video that follows its while stops as soon as that while's condition is no longer true. */
        private suspend fun recordVideo(video: Step.Video, remainingMs: Long, stopWhenFalse: Condition?): String? {
            if (stopWhenFalse == null) return CameraActivity.recordVideo(this@ScriptRunnerService, video, remainingMs)
            val w = watcher()
            return CameraActivity.recordVideo(this@ScriptRunnerService, video, remainingMs) {
                w.waitUntilTrue(Condition.Not(stopWhenFalse), Long.MAX_VALUE)
            }
        }

        override suspend fun waitForAny(conditions: List<Condition>, timeoutMs: Long): Int? =
            watcher().waitForAny(conditions, timeoutMs)
        override suspend fun isTrue(condition: Condition): Boolean = watcher().isTrue(condition)
        override fun events(conditions: List<Condition>): Flow<Int> = watcher().events(conditions)
        override fun onProgress(progress: ScriptRunner.Progress) {
            // Called on a background thread; refresh the bubble at most ~10 times a second
            // (the ticker shows the latest one anyway).
            val now = SystemClock.uptimeMillis()
            lastProgress = progress to now
            if (now - lastProgressPost < 100) return
            lastProgressPost = now
            scope.launch { showProgress() }
        }
    }

    /**
     * The bubble during a run: where the script is, the time left in the current step (for waits,
     * switches and videos), and the run's clock against its time limit, ticking every [TICK_MS].
     */
    private fun showProgress() {
        val (p, at) = lastProgress ?: return
        val since = SystemClock.uptimeMillis() - at
        val elapsed = (p.elapsedMs + since).coerceAtMost(timeLimitMs)
        val step = p.stepLeftMs?.takeIf { it >= MIN_STEP_TIMER_MS }?.let { left ->
            "\n⏱ this step: ${clock((left - since).coerceAtLeast(0), roundUp = true)} left"
        } ?: ""
        setBubbleText(
            "■ STOP  \"$scriptName\"\n${p.where}$step\n" +
                "${clock(elapsed)} / ${clock(timeLimitMs)} · stops in ${clock(timeLimitMs - elapsed, roundUp = true)}" +
                " · ${p.touchesDone} touches"
        )
    }

    /** "0:07", "12:30", "1:05:00". [roundUp]: for countdowns, so it shows 0:01 until the very end. */
    private fun clock(ms: Long, roundUp: Boolean = false): String {
        val s = if (roundUp) (ms + 999) / 1000 else ms / 1000
        return if (s >= 3600) String.format(java.util.Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
        else String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60)
    }

    @Synchronized
    private fun watcher(): ConditionWatcher =
        watcher ?: ConditionWatcher(this, scope) { bubbleRect }.also { watcher = it }

    private fun turnsScreenOff(action: Step.Action) = when (action) {
        is Step.Key -> action.key.equals("SLEEP", true) || action.key.equals("POWER", true)
        is Step.Shell -> SCREEN_OFF_KEYEVENT.containsMatchIn(action.command)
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
            ScriptRunner.Outcome.STOPPED_BY_SCRIPT ->
                "\"$scriptName\" stopped by its stop step after ${formatDuration(r.elapsedMs)} " +
                    "(${r.touchesDone} touches$actions)$skipped$problems"
            ScriptRunner.Outcome.TIME_LIMIT ->
                "\"$scriptName\" stopped at its time limit (${formatDuration(timeLimitMs)}) after ${r.touchesDone} touches$actions$skipped$problems"
        }
    }

    private fun finishService() {
        isRunning = false
        removeBubble()
        // Drops any taps still queued. The auto clicker shares this shell; it opens it again on its next tap.
        Thread { ClickerService.PersistentShell.close() }.start()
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
            // KEEP_SCREEN_ON: a long wait must not let the screen time out, which would stop the run.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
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
                    if (!dragging && !TouchPlayer.injectedRecentlyInside(bubbleRect)) stopNow()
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
        bubbleParams = params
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
        /** The longest a run waits for its input readers before the first step. */
        private const val LISTEN_SETUP_MS = 1500L
        /** How often the bubble's clocks are redrawn during a run. */
        private const val TICK_MS = 250L
        /** Steps shorter than this get no countdown (it would only flicker). */
        private const val MIN_STEP_TIMER_MS = 1000L

        /** A shell command that presses POWER (26) or SLEEP (223). */
        private val SCREEN_OFF_KEYEVENT = Regex("""keyevent\s+(--\S+\s+)*(KEYCODE_)?(POWER|SLEEP|26|223)\b""", RegexOption.IGNORE_CASE)

        /** True while a script is counting down or running. */
        @Volatile var isRunning = false
            private set
    }
}
