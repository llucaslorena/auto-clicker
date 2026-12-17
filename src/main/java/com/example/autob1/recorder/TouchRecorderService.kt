package com.example.autob1.recorder

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.IBinder
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Phase 1: listens to every real touch on the screen (in any app) and saves it to [TouchStore].
 *
 * Touches are read from the kernel input device through Shizuku, so they are NOT intercepted:
 * the app under your finger still receives them normally. While recording, a small red
 * "REC" bubble floats on screen; tap it to stop, drag it to move it. Touches on the bubble
 * itself are not recorded.
 */
class TouchRecorderService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var windowManager: WindowManager

    private var reader: RawTouchReader? = null
    private var bubble: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    /** Bubble bounds on screen; touches starting or ending inside it are ignored. */
    private var bubbleRect = Rect()

    private var sessionId = 0L
    private var sessionCount = 0
    /** Kernel time when the previous touch lifted, to compute the wait before the next one. */
    private var lastLiftMs: Long? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        TouchStore.init(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                startAsForeground()
                if (!isRecording) begin()
            }
            ACTION_STOP -> finish(openList = intent.getBooleanExtra(EXTRA_OPEN_LIST, false))
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isRecording = false
        reader?.stop()
        reader = null
        removeBubble()
        scope.cancel()
        super.onDestroy()
    }

    // ── Recording lifecycle ──────────────────────────────────────────────

    private fun begin() {
        isRecording = true
        sessionId = System.currentTimeMillis()
        sessionCount = 0
        lastLiftMs = null
        showBubble()
        TouchStore.listener?.invoke()

        scope.launch {
            val info = withContext(Dispatchers.IO) { runCatching { TouchscreenProbe.find() }.getOrNull() }
            if (!isRecording) return@launch
            if (info == null) {
                toast("Could not find the touchscreen. Is Shizuku running?")
                finish(openList = false)
                return@launch
            }
            val r = RawTouchReader(info) { gesture ->
                // Called on the reader thread; handle in order on the main thread.
                scope.launch { onGesture(info, gesture) }
            }
            reader = r
            val error = withContext(Dispatchers.IO) { r.run() }
            if (isRecording) {
                toast("Stopped listening to touches: ${error?.message ?: "stream ended"}")
                finish(openList = false)
            }
        }
    }

    private fun finish(openList: Boolean) {
        val wasRecording = isRecording
        isRecording = false
        reader?.stop()
        reader = null
        removeBubble()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
        TouchStore.listener?.invoke()

        if (wasRecording) toast("Recording stopped: $sessionCount touch(es) saved")
        if (openList) {
            try {
                startActivity(Intent(this, TouchRecorderActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                ))
            } catch (_: Exception) { /* background start blocked; the list is still saved */ }
        }
    }

    // ── Gesture → RecordedTouch ──────────────────────────────────────────

    private fun onGesture(info: TouchscreenInfo, raw: List<RawPoint>) {
        if (!isRecording || raw.isEmpty()) return
        val screen = ScreenMapper.current(this, info)
        val pts = raw.map { screen.map(it) }
        val first = pts.first()
        val last = pts.last()

        // Taps and drags on the REC bubble are controls, not part of the recording.
        val margin = (8 * resources.displayMetrics.density).toInt()
        val zone = Rect(bubbleRect).apply { inset(-margin, -margin) }
        if (!bubbleRect.isEmpty && (zone.contains(first.x, first.y) || zone.contains(last.x, last.y))) return

        val startMs = raw.first().timeMs
        val durationMs = (raw.last().timeMs - startMs).coerceAtLeast(0)
        val gap = lastLiftMs?.let { (startMs - it).coerceAtLeast(0) } ?: 0L
        lastLiftMs = raw.last().timeMs

        val slop = 12 * resources.displayMetrics.density
        val maxDist = pts.maxOf { hypot((it.x - first.x).toFloat(), (it.y - first.y).toFloat()) }
        val type = when {
            maxDist > slop -> TouchType.SWIPE
            durationMs >= LONG_PRESS_MS -> TouchType.LONG_PRESS
            else -> TouchType.TAP
        }
        val path = if (type == TouchType.SWIPE) samplePath(pts, raw, startMs) else emptyList()

        TouchStore.add(
            RecordedTouch(
                id = 0, sessionId = sessionId, type = type,
                x = first.x, y = first.y,
                endX = if (type == TouchType.SWIPE) last.x else first.x,
                endY = if (type == TouchType.SWIPE) last.y else first.y,
                durationMs = durationMs, gapBeforeMs = gap,
                recordedAt = System.currentTimeMillis(), path = path
            )
        )
        sessionCount++
        updateBubbleText()
    }

    /** Keeps at most one point every 10 ms and at most [MAX_PATH_POINTS] points, always keeping the last one. */
    private fun samplePath(pts: List<Point>, raw: List<RawPoint>, startMs: Long): List<TouchPoint> {
        val kept = ArrayList<TouchPoint>()
        for (i in pts.indices) {
            val t = raw[i].timeMs - startMs
            if (i == 0 || i == pts.lastIndex || t - kept.last().t >= 10) kept.add(TouchPoint(pts[i].x, pts[i].y, t))
        }
        if (kept.size <= MAX_PATH_POINTS) return kept
        val step = kept.size.toFloat() / (MAX_PATH_POINTS - 1)
        return List(MAX_PATH_POINTS - 1) { kept[(it * step).toInt()] } + kept.last()
    }

    // ── Floating REC bubble ──────────────────────────────────────────────

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        if (bubble != null) return
        val dp = resources.displayMetrics.density
        val view = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 24 * dp
                setColor(Color.parseColor("#E61A0D0D"))
                setStroke((2 * dp).toInt(), Color.parseColor("#FF3333"))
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

        val touchSlop = 8 * dp
        var startX = 0; var startY = 0; var downRawX = 0f; var downRawY = 0f; var dragging = false
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x; startY = params.y
                    downRawX = e.rawX; downRawY = e.rawY
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downRawX; val dy = e.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) dragging = true
                    if (dragging) {
                        params.x = startX + dx.toInt(); params.y = startY + dy.toInt()
                        windowManager.updateViewLayout(v, params)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) v.post { updateBubbleRect() } else finish(openList = true)
                }
            }
            true
        }

        try {
            windowManager.addView(view, params)
        } catch (e: Exception) {
            toast("Cannot show the REC button: allow 'Display over other apps'")
            return
        }
        bubble = view
        bubbleParams = params
        updateBubbleText()
        view.post { updateBubbleRect() }
    }

    private fun updateBubbleText() {
        val n = sessionCount
        bubble?.text = "● REC  $n touch${if (n == 1) "" else "es"}   ■ stop"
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
        bubbleParams = null
        bubbleRect = Rect()
    }

    // ── Notification ─────────────────────────────────────────────────────

    private fun startAsForeground() {
        val channelId = "TouchRecorderChannel"
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(channelId, "Touch Recorder", NotificationManager.IMPORTANCE_LOW)
        )
        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, TouchRecorderService::class.java)
                .setAction(ACTION_STOP).putExtra(EXTRA_OPEN_LIST, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Recording touches")
            .setContentText("Every touch on the screen is being saved.")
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
        const val ACTION_START = "com.example.autob1.recorder.START"
        const val ACTION_STOP = "com.example.autob1.recorder.STOP"
        const val EXTRA_OPEN_LIST = "open_list"
        private const val NOTIFICATION_ID = 2
        private const val LONG_PRESS_MS = 500L
        private const val MAX_PATH_POINTS = 100

        /** True while a recording is in progress (read by the activity). */
        @Volatile var isRecording = false
            private set
    }
}

/**
 * Converts raw touchscreen units into screen pixels for the current rotation.
 * The touchscreen always reports in the display's natural (usually portrait) orientation.
 */
private class ScreenMapper(
    private val info: TouchscreenInfo,
    private val naturalW: Int,
    private val naturalH: Int,
    private val rotation: Int
) {
    fun map(p: RawPoint): Point {
        val nx = ((p.x - info.minX).toFloat() / (info.maxX - info.minX + 1) * naturalW).toInt()
            .coerceIn(0, naturalW - 1)
        val ny = ((p.y - info.minY).toFloat() / (info.maxY - info.minY + 1) * naturalH).toInt()
            .coerceIn(0, naturalH - 1)
        return when (rotation) {
            Surface.ROTATION_90 -> Point(ny, naturalW - 1 - nx)
            Surface.ROTATION_180 -> Point(naturalW - 1 - nx, naturalH - 1 - ny)
            Surface.ROTATION_270 -> Point(naturalH - 1 - ny, nx)
            else -> Point(nx, ny)
        }
    }

    companion object {
        @Suppress("DEPRECATION")
        fun current(service: Service, info: TouchscreenInfo): ScreenMapper {
            val display = service.getSystemService(DisplayManager::class.java)
                .getDisplay(Display.DEFAULT_DISPLAY)
            val size = Point()
            display.getRealSize(size)  // logical size, same space `input tap` uses
            val rotation = display.rotation
            val sideways = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
            val w = if (sideways) size.y else size.x
            val h = if (sideways) size.x else size.y
            return ScreenMapper(info, w, h, rotation)
        }
    }
}
