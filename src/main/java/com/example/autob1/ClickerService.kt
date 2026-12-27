package com.example.autob1

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.graphics.*
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.InputDevice
import android.view.InputEvent
import org.lsposed.hiddenapibypass.HiddenApiBypass
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.io.BufferedWriter
import java.io.OutputStreamWriter
import java.lang.reflect.Method

class ClickerService : Service() {

    private lateinit var windowManager: WindowManager
    private val serviceScope = CoroutineScope(Dispatchers.Main + Job())
    private val instances = mutableMapOf<Int, FloatingWidget>()
    private var recordingOverlay: GestureRecordOverlayView? = null

    private var squareSizePx   = 0
    private var circleRadiusPx = 0
    private var circleDiamPx   = 0
    private var circleOffsetPx = 0

    override fun onBind(intent: Intent?): IBinder? = null

    /** Emergency stop: turning the screen off stops every tap and swipe loop (the widgets stay). */
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SCREEN_OFF) return
            val wasRunning = instances.values.count { it.isRunning }
            instances.values.forEach { it.stop() }
            // Drop the taps still queued in the shell fallback, so nothing more is tapped.
            Thread { PersistentShell.close() }.start()
            if (wasRunning > 0) Toast.makeText(this@ClickerService,
                "Auto clicker stopped: the screen was turned off", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        // A system broadcast: it still arrives with NOT_EXPORTED, and other apps can't fake it.
        ContextCompat.registerReceiver(this, screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED)

        val dp = resources.displayMetrics.density
        squareSizePx   = (160 * dp).toInt()
        circleRadiusPx = (46  * dp).toInt()
        circleDiamPx   = circleRadiusPx * 2
        circleOffsetPx = (squareSizePx - circleDiamPx) / 2

        // Initialize fast input injection engines in background
        serviceScope.launch(Dispatchers.IO) {
            // Hidden API access comes from HiddenApiBypass inside InputInjector.init(), for this
            // app only. (Changing the global hidden_api_policy setting would weaken it for every app.)
            // Pre-warm the ultra-fast Binder injector
            val binderOk = InputInjector.init()
            withContext(Dispatchers.Main) {
                val modeStr = if (binderOk) "Ultra-Fast Binder Mode" else "Streaming Shell Mode"
                Toast.makeText(
                    this@ClickerService,
                    "AutoClicker Ready ($modeStr)",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_ADD -> {
                val colorName = intent.getStringExtra(EXTRA_COLOR_NAME) ?: "blue"
                val interval  = intent.getLongExtra(EXTRA_INTERVAL_MS, 1000L)
                val id = nextId++
                val theme = THEMES[colorName] ?: THEMES["blue"]!!
                val instance = ClickerInstance(id, theme, interval)

                val offset = instances.size
                val sx = 200 + (offset % 4) * 70
                val sy = 350 + (offset % 3) * 100

                instance.setup(sx, sy)
                instances[id] = instance
                activeInstances[id] = colorName
                updateNotification()
            }
            ACTION_RECORD_SWIPE -> {
                val colorName = intent.getStringExtra(EXTRA_COLOR_NAME) ?: "blue"
                val interval  = intent.getLongExtra(EXTRA_INTERVAL_MS, 1000L)
                val theme = THEMES[colorName] ?: THEMES["blue"]!!
                startSwipeRecording(theme, interval)
            }
            ACTION_REMOVE -> {
                val id = intent.getIntExtra(EXTRA_INSTANCE_ID, -1)
                instances[id]?.removeViews()
                instances.remove(id)
                activeInstances.remove(id)
                updateNotification()
                if (instances.isEmpty()) stopSelf()
            }
            ACTION_REMOVE_ALL -> {
                removeRecordingOverlay()
                for ((_, inst) in instances) inst.removeViews()
                instances.clear()
                activeInstances.clear()
                stopSelf()
            }
        }
        return START_STICKY
    }

    // ── Swipe Recording ───────────────────────────────────────────────────

    private fun startSwipeRecording(theme: ColorTheme, intervalMs: Long) {
        removeRecordingOverlay()

        val overlay = GestureRecordOverlayView(
            this@ClickerService,
            theme,
            onSwipeRecorded = { points ->
                removeRecordingOverlay()
                if (points.size >= 2) {
                    val id = nextId++
                    val swipeInstance = SwipeInstance(id, theme, intervalMs, points)
                    val offset = instances.size
                    swipeInstance.setup(60 + (offset % 3) * 60, 200 + (offset % 3) * 90)
                    instances[id] = swipeInstance
                    activeInstances[id] = theme.name
                    updateNotification()
                } else {
                    Toast.makeText(this@ClickerService, "Swipe too short, try again", Toast.LENGTH_SHORT).show()
                }
            },
            onCancel = { removeRecordingOverlay() }
        )

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_PHONE

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }

        windowManager.addView(overlay, params)
        recordingOverlay = overlay
    }

    private fun removeRecordingOverlay() {
        val ov = recordingOverlay ?: return
        try { if (ov.isAttachedToWindow) windowManager.removeView(ov) } catch (_: Exception) {}
        recordingOverlay = null
    }

    // ── Notification ─────────────────────────────────────────────────────

    private fun startForegroundNotification() {
        val channelId = "ClickerServiceChannel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId, "Auto Clicker Service", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Auto Clicker Active")
            .setContentText("Managing floating clickers.")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()
        startForeground(1, notification)
    }

    private fun updateNotification() {
        val channelId = "ClickerServiceChannel"
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Auto Clicker Active")
            .setContentText("${instances.size} clicker(s) on screen.")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()
        getSystemService(NotificationManager::class.java)?.notify(1, notification)
    }

    // ── Helpers ──────────────────────────────────────────────────────────

    private fun wlp(w: Int, h: Int, type: Int, flags: Int, x: Int, y: Int) =
        WindowManager.LayoutParams(w, h, type, flags, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x; this.y = y
        }

    override fun onDestroy() {
        super.onDestroy()
        try { unregisterReceiver(screenOffReceiver) } catch (_: Exception) {}
        removeRecordingOverlay()
        for ((_, inst) in instances) inst.removeViews()
        instances.clear()
        activeInstances.clear()
        PersistentShell.close()
        serviceScope.cancel()
    }

    // ── Ultra-Fast Input Engines ─────────────────────────────────────────

    /**
     * Injects touch events directly via Android's internal IInputManager service
     * wrapped through Shizuku's privileged shell Binder (UID 2000).
     *
     * Why this works without root and has ~0 ms latency:
     *  - Shizuku runs as Android `shell` (UID 2000), which holds `INJECT_EVENTS` permission.
     *  - Calling IInputManager via Binder is an in-memory IPC transaction (< 1ms).
     *  - Does NOT spawn new Linux processes (`sh` or `app_process`).
     *  - Does NOT write to `/dev/input/event*` nodes (which SELinux blocks without root).
     *  - Uses standard screen pixel coordinates directly (no raw coordinate scaling needed).
     */
    object InputInjector {
        private var inputManager: Any? = null
        private var injectMethod: Method? = null
        @Volatile var isReady: Boolean = false

        fun init(): Boolean {
            if (isReady && inputManager != null && injectMethod != null) return true
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    try {
                        // Lets this process (only) use hidden APIs such as IInputManager.
                        val ok = HiddenApiBypass.addHiddenApiExemptions("L")
                        if (!ok) Log.w("ClickerService", "HiddenApiBypass refused the exemption")
                    } catch (e: Throwable) {
                        Log.w("ClickerService", "HiddenApiBypass failed: ${e.message}")
                    }
                }

                val rawBinder = SystemServiceHelper.getSystemService("input")
                if (rawBinder == null) {
                    Log.e("ClickerService", "Raw input binder is null")
                    return false
                }

                val wrappedBinder = ShizukuBinderWrapper(rawBinder)
                val stubClass = Class.forName("android.hardware.input.IInputManager\$Stub")
                val asInterfaceMethod = stubClass.getMethod("asInterface", IBinder::class.java)
                val im = asInterfaceMethod.invoke(null, wrappedBinder) ?: return false

                val method = im.javaClass.methods.firstOrNull {
                    it.name == "injectInputEvent" && it.parameterTypes.size == 2
                } ?: stubClass.methods.firstOrNull {
                    it.name == "injectInputEvent" && it.parameterTypes.size == 2
                }

                if (method != null) {
                    method.isAccessible = true
                    inputManager = im
                    injectMethod = method
                    isReady = true
                    Log.d("ClickerService", "InputInjector initialized successfully!")
                    true
                } else {
                    Log.e("ClickerService", "injectInputEvent method not found on IInputManager")
                    false
                }
            } catch (e: Throwable) {
                Log.e("ClickerService", "InputInjector init failed: ${e.message}")
                false
            }
        }

        /** Injects a single input event: a MotionEvent (swipe replay) or a KeyEvent (script key/text actions). */
        fun injectEvent(event: InputEvent): Boolean {
            if (!isReady && !init()) return false
            val im = inputManager ?: return false
            val method = injectMethod ?: return false
            return try {
                (method.invoke(im, event, 0) as? Boolean) ?: false
            } catch (e: Throwable) {
                Log.e("ClickerService", "injectEvent error", e)
                false
            }
        }

        fun injectTap(x: Float, y: Float): Boolean {
            if (!isReady && !init()) return false
            val im = inputManager ?: return false
            val method = injectMethod ?: return false

            return try {
                val now = SystemClock.uptimeMillis()
                val down = MotionEvent.obtain(
                    now, now, MotionEvent.ACTION_DOWN, x, y, 0
                ).apply {
                    source = InputDevice.SOURCE_TOUCHSCREEN
                }
                val up = MotionEvent.obtain(
                    now, now + 15, MotionEvent.ACTION_UP, x, y, 0
                ).apply {
                    source = InputDevice.SOURCE_TOUCHSCREEN
                }

                val rDown = method.invoke(im, down, 0) as? Boolean ?: false
                val rUp = method.invoke(im, up, 0) as? Boolean ?: false

                down.recycle()
                up.recycle()

                rDown && rUp
            } catch (e: Throwable) {
                Log.e("ClickerService", "injectTap invocation error", e)
                false
            }
        }
    }

    /**
     * Fallback high-speed streaming shell: keeps one persistent `sh` process
     * alive and streams `input tap x y` commands to its stdin pipe without
     * waiting, preventing process spawn lag and loop blocking.
     */
    object PersistentShell {
        private var process: Process? = null
        private var writer: BufferedWriter? = null

        @Synchronized
        fun tap(x: Int, y: Int) {
            try {
                ensureProcess()
                writer?.write("input tap $x $y\n")
                writer?.flush()
                Log.d("ClickerService", "PersistentShell tap at ($x, $y)")
            } catch (e: Exception) {
                Log.e("ClickerService", "PersistentShell tap error", e)
                close()
                try {
                    Shizuku.newProcess(arrayOf("sh", "-c", "input tap $x $y"), null, null)
                } catch (t: Throwable) {
                    Log.e("ClickerService", "One-shot fallback error", t)
                }
            }
        }

        @Synchronized
        fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) {
            try {
                ensureProcess()
                writer?.write("input swipe $x1 $y1 $x2 $y2 $durationMs\n")
                writer?.flush()
            } catch (e: Exception) {
                Log.e("ClickerService", "PersistentShell swipe error", e)
                close()
            }
        }

        @Synchronized
        private fun ensureProcess() {
            if (process == null || !isAlive(process)) {
                close()
                process = Shizuku.newProcess(arrayOf("sh"), null, null)
                writer = BufferedWriter(OutputStreamWriter(process!!.outputStream))
                Log.d("ClickerService", "PersistentShell opened")
            }
        }

        private fun isAlive(p: Process?): Boolean {
            if (p == null) return false
            return try {
                p.exitValue()
                false
            } catch (e: IllegalThreadStateException) {
                true
            }
        }

        @Synchronized
        fun close() {
            try { writer?.close() } catch (_: Exception) {}
            try { process?.destroy() } catch (_: Exception) {}
            writer = null
            process = null
        }
    }

    // ── Companion (constants, themes, shared state) ──────────────────────

    companion object {
        const val ACTION_ADD           = "ACTION_ADD"
        const val ACTION_RECORD_SWIPE  = "ACTION_RECORD_SWIPE"
        const val ACTION_REMOVE        = "ACTION_REMOVE"
        const val ACTION_REMOVE_ALL    = "ACTION_REMOVE_ALL"
        const val EXTRA_INTERVAL_MS    = "EXTRA_INTERVAL_MS"
        const val EXTRA_COLOR_NAME     = "EXTRA_COLOR_NAME"
        const val EXTRA_INSTANCE_ID    = "EXTRA_INSTANCE_ID"

        /** Tracks active widget IDs → color names so the Activity can display them. */
        val activeInstances = mutableMapOf<Int, String>()
        private var nextId = 1

        val THEMES = linkedMapOf(
            "blue"   to ColorTheme("blue",
                Color.parseColor("#CC0D0D1A"), Color.parseColor("#553399FF"),
                Color.parseColor("#883399FF"), Color.parseColor("#663399FF"),
                Color.parseColor("#EE0D0D1A"), Color.parseColor("#3399FF")),
            "red"    to ColorTheme("red",
                Color.parseColor("#CC1A0D0D"), Color.parseColor("#55FF3333"),
                Color.parseColor("#88FF3333"), Color.parseColor("#66FF3333"),
                Color.parseColor("#EE1A0D0D"), Color.parseColor("#FF3333")),
            "green"  to ColorTheme("green",
                Color.parseColor("#CC0D1A0D"), Color.parseColor("#5533CC66"),
                Color.parseColor("#8833CC66"), Color.parseColor("#6633CC66"),
                Color.parseColor("#EE0D1A0D"), Color.parseColor("#33CC66")),
            "yellow" to ColorTheme("yellow",
                Color.parseColor("#CC1A190D"), Color.parseColor("#55FFD633"),
                Color.parseColor("#88FFD633"), Color.parseColor("#66FFD633"),
                Color.parseColor("#EE1A190D"), Color.parseColor("#FFD633")),
            "orange" to ColorTheme("orange",
                Color.parseColor("#CC1A120D"), Color.parseColor("#55FF8C33"),
                Color.parseColor("#88FF8C33"), Color.parseColor("#66FF8C33"),
                Color.parseColor("#EE1A120D"), Color.parseColor("#FF8C33")),
            "purple" to ColorTheme("purple",
                Color.parseColor("#CC120D1A"), Color.parseColor("#55AA44FF"),
                Color.parseColor("#88AA44FF"), Color.parseColor("#66AA44FF"),
                Color.parseColor("#EE120D1A"), Color.parseColor("#AA44FF")),
            "white"  to ColorTheme("white",
                Color.parseColor("#CC1A1A1A"), Color.parseColor("#55DDDDDD"),
                Color.parseColor("#88DDDDDD"), Color.parseColor("#66DDDDDD"),
                Color.parseColor("#EE1A1A1A"), Color.parseColor("#DDDDDD")),
            "black"  to ColorTheme("black",
                Color.parseColor("#CC050505"), Color.parseColor("#55555555"),
                Color.parseColor("#88555555"), Color.parseColor("#66555555"),
                Color.parseColor("#EE080808"), Color.parseColor("#555555"))
        )
    }

    data class ColorTheme(
        val name: String,
        val bgColor: Int,       // dark tinted square background
        val borderColor: Int,   // square border
        val rimColor: Int,      // circle rim
        val dividerColor: Int,  // horizontal divider
        val semiBgColor: Int,   // semi-circle fill
        val dotColor: Int       // pure accent for the UI list
    )

    /** A single recorded touch point with its timing offset from gesture start (ms). */
    data class SwipePoint(val x: Float, val y: Float, val timeOffsetMs: Long)

    /** Common interface for all floating overlay widgets managed by this service. */
    interface FloatingWidget {
        /** True while it is tapping or swiping. */
        val isRunning: Boolean
        /** Stops tapping or swiping; the widget stays on screen. */
        fun stop()
        fun removeViews()
    }

    // ─────────────────────────────────────────────────────────────────────
    // GESTURE RECORD OVERLAY VIEW
    // ─────────────────────────────────────────────────────────────────────

    @SuppressLint("ClickableViewAccessibility", "DrawAllocation")
    inner class GestureRecordOverlayView(
        context: Context,
        private val theme: ColorTheme,
        private val onSwipeRecorded: (List<SwipePoint>) -> Unit,
        private val onCancel: () -> Unit
    ) : View(context) {

        private val recordedPoints = mutableListOf<SwipePoint>()
        private val pathPts = mutableListOf<PointF>()
        private var gestureStartMs = 0L
        private var isRecording = false

        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.dotColor; style = Paint.Style.STROKE
            strokeWidth = 28f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; alpha = 70
        }
        private val pathPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.dotColor; style = Paint.Style.STROKE
            strokeWidth = 7f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
            setShadowLayer(18f, 0f, 0f, theme.dotColor)
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.dotColor; setShadowLayer(16f, 0f, 0f, theme.dotColor)
        }
        private val overlayPaint = Paint().apply { color = Color.parseColor("#88000000") }
        private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#EE0A0A14") }
        private val cardBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.dotColor; style = Paint.Style.STROKE; strokeWidth = 2f
        }
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
        }
        private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#AAFFFFFF"); textAlign = Paint.Align.CENTER
        }
        private val cancelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#99FF2222") }
        private val cancelBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFFF4444"); style = Paint.Style.STROKE; strokeWidth = 2f
        }
        private val cancelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
        }

        private val drawPath = Path()
        private var cancelRect = RectF()

        init {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
            setOnTouchListener { _, ev -> handleTouch(ev); true }
        }

        private fun handleTouch(ev: MotionEvent) {
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    if (cancelRect.contains(ev.x, ev.y)) { onCancel(); return }
                    isRecording = true
                    gestureStartMs = SystemClock.uptimeMillis()
                    recordedPoints.clear(); pathPts.clear()
                    recordedPoints.add(SwipePoint(ev.x, ev.y, 0L))
                    pathPts.add(PointF(ev.x, ev.y))
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!isRecording) return
                    val t = SystemClock.uptimeMillis() - gestureStartMs
                    recordedPoints.add(SwipePoint(ev.x, ev.y, t))
                    pathPts.add(PointF(ev.x, ev.y))
                    invalidate()
                }
                MotionEvent.ACTION_UP -> {
                    if (!isRecording) return
                    isRecording = false
                    val t = SystemClock.uptimeMillis() - gestureStartMs
                    recordedPoints.add(SwipePoint(ev.x, ev.y, t))
                    pathPts.add(PointF(ev.x, ev.y))
                    val dx = recordedPoints.last().x - recordedPoints.first().x
                    val dy = recordedPoints.last().y - recordedPoints.first().y
                    val dist = Math.sqrt((dx * dx + dy * dy).toDouble()).toFloat()
                    if (dist < 40f) {
                        Toast.makeText(context, "Swipe too short, try again", Toast.LENGTH_SHORT).show()
                        recordedPoints.clear(); pathPts.clear(); invalidate()
                    } else {
                        onSwipeRecorded(recordedPoints.toList())
                    }
                }
            }
        }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            val dp = resources.displayMetrics.density
            titlePaint.textSize  = 18f * dp
            subPaint.textSize    = 13f * dp
            cancelTextPaint.textSize = 15f * dp
            val cardH = 116f * dp
            val margin = 20f * dp
            val btnW = 110f * dp; val btnH = 44f * dp
            cancelRect = RectF(w - margin - btnW, margin + cardH / 2f - btnH / 2f,
                               w - margin, margin + cardH / 2f + btnH / 2f)
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val dp = resources.displayMetrics.density
            canvas.drawRect(0f, 0f, w, h, overlayPaint)

            // Instruction card
            val cardW = (w * 0.72f).coerceAtMost(400f * dp)
            val cardH = 116f * dp
            val cardX = (w - cardW) / 2f; val cardY = 24f * dp
            val cr = 16f * dp
            val cardRect = RectF(cardX, cardY, cardX + cardW, cardY + cardH)
            canvas.drawRoundRect(cardRect, cr, cr, cardPaint)
            canvas.drawRoundRect(cardRect, cr, cr, cardBorderPaint)
            canvas.drawText("Draw Your Swipe Gesture", w / 2f, cardY + 38f * dp, titlePaint)
            if (isRecording)
                canvas.drawText("Recording — lift finger to confirm", w / 2f, cardY + 68f * dp, subPaint)
            else {
                canvas.drawText("Touch and drag the path you want repeated", w / 2f, cardY + 66f * dp, subPaint)
                canvas.drawText("Minimum 40 px distance", w / 2f, cardY + 88f * dp, subPaint)
            }

            // Cancel button
            val bcr = 12f * dp
            canvas.drawRoundRect(cancelRect, bcr, bcr, cancelBgPaint)
            canvas.drawRoundRect(cancelRect, bcr, bcr, cancelBorderPaint)
            canvas.drawText("✕ Cancel", cancelRect.centerX(),
                cancelRect.centerY() + cancelTextPaint.textSize / 3f, cancelTextPaint)

            // Neon gesture path
            if (pathPts.size >= 2) {
                drawPath.reset()
                drawPath.moveTo(pathPts[0].x, pathPts[0].y)
                for (i in 1 until pathPts.size) drawPath.lineTo(pathPts[i].x, pathPts[i].y)
                canvas.drawPath(drawPath, glowPaint)
                canvas.drawPath(drawPath, pathPaint)
                canvas.drawCircle(pathPts.first().x, pathPts.first().y, 14f, dotPaint)
                if (!isRecording) canvas.drawCircle(pathPts.last().x, pathPts.last().y, 10f, dotPaint)
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // SWIPE INSTANCE — compact floating pill widget
    // ─────────────────────────────────────────────────────────────────────

    @SuppressLint("ClickableViewAccessibility")
    inner class SwipeInstance(
        val id: Int,
        val theme: ColorTheme,
        val intervalMs: Long,
        val points: List<SwipePoint>
    ) : FloatingWidget {

        private lateinit var pillView: SwipePillView
        private lateinit var pillParams: WindowManager.LayoutParams
        private var swipeJob: Job? = null
        override var isRunning = false
            private set

        fun setup(sx: Int, sy: Int) {
            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE

            val dp = resources.displayMetrics.density
            val pillW = (148 * dp).toInt(); val pillH = (76 * dp).toInt()

            pillView = SwipePillView(
                this@ClickerService, theme,
                onStartStop = { if (isRunning) stopSwipeLoop() else startSwipeLoop() },
                onRemove    = {
                    startService(Intent(this@ClickerService, ClickerService::class.java).apply {
                        action = ACTION_REMOVE; putExtra(EXTRA_INSTANCE_ID, id)
                    })
                }
            )
            pillParams = wlp(pillW, pillH, overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, sx, sy)

            var ix = 0; var iy = 0; var itx = 0f; var ity = 0f; var dragged = false
            pillView.setOnTouchListener { _, ev ->
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> {
                        ix = pillParams.x; iy = pillParams.y
                        itx = ev.rawX;     ity = ev.rawY
                        dragged = false; false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (ev.rawX - itx).toInt(); val dy = (ev.rawY - ity).toInt()
                        if (Math.abs(dx) > 8 || Math.abs(dy) > 8) {
                            dragged = true
                            pillParams.x = ix + dx; pillParams.y = iy + dy
                            windowManager.updateViewLayout(pillView, pillParams)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> dragged
                    else -> false
                }
            }
            windowManager.addView(pillView, pillParams)
        }

        private fun startSwipeLoop() {
            isRunning = true; pillView.setRunning(true)
            swipeJob = serviceScope.launch(Dispatchers.IO) {
                while (isActive) { replaySwipe(points); delay(intervalMs) }
            }
        }

        private fun stopSwipeLoop() {
            isRunning = false; pillView.setRunning(false); swipeJob?.cancel()
        }

        private suspend fun replaySwipe(pts: List<SwipePoint>) {
            if (pts.isEmpty()) return
            val gestureStart = pts.first().timeOffsetMs
            val totalDuration = pts.last().timeOffsetMs - gestureStart

            if (InputInjector.isReady || InputInjector.init()) {
                val baseTime = SystemClock.uptimeMillis()
                // DOWN
                val first = pts.first()
                val downEvt = MotionEvent.obtain(baseTime, baseTime,
                    MotionEvent.ACTION_DOWN, first.x, first.y, 0).apply {
                    source = InputDevice.SOURCE_TOUCHSCREEN }
                InputInjector.injectEvent(downEvt); downEvt.recycle()
                // MOVE
                for (i in 1 until pts.size - 1) {
                    val pt = pts[i]
                    val eventTime = baseTime + (pt.timeOffsetMs - gestureStart)
                    val moveEvt = MotionEvent.obtain(baseTime, eventTime,
                        MotionEvent.ACTION_MOVE, pt.x, pt.y, 0).apply {
                        source = InputDevice.SOURCE_TOUCHSCREEN }
                    InputInjector.injectEvent(moveEvt); moveEvt.recycle()
                    if (i < pts.size - 2) {
                        val diff = (pts[i + 1].timeOffsetMs - pt.timeOffsetMs)
                        if (diff > 0L) delay(diff)
                    }
                }
                // UP
                val last = pts.last()
                val upEvt = MotionEvent.obtain(baseTime, baseTime + totalDuration,
                    MotionEvent.ACTION_UP, last.x, last.y, 0).apply {
                    source = InputDevice.SOURCE_TOUCHSCREEN }
                InputInjector.injectEvent(upEvt); upEvt.recycle()
            } else {
                // Shell fallback
                val first = pts.first(); val last = pts.last()
                val dur = totalDuration.coerceAtLeast(50L)
                PersistentShell.swipe(first.x.toInt(), first.y.toInt(),
                    last.x.toInt(), last.y.toInt(), dur)
                delay(dur + 30L)
            }
        }

        override fun stop() { if (isRunning) stopSwipeLoop() }

        override fun removeViews() {
            stopSwipeLoop()
            try { if (pillView.isAttachedToWindow) windowManager.removeView(pillView) }
            catch (e: Exception) { e.printStackTrace() }
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // SWIPE PILL VIEW
    // ─────────────────────────────────────────────────────────────────────

    inner class SwipePillView(
        context: Context,
        private val theme: ColorTheme,
        private val onStartStop: () -> Unit,
        private val onRemove: () -> Unit
    ) : View(context) {

        private var running = false
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = theme.bgColor }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.borderColor; style = Paint.Style.STROKE; strokeWidth = 2.5f }
        private val divPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.dividerColor; strokeWidth = 1.5f }
        private val btnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = theme.semiBgColor }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
        private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.dotColor; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(10f, 0f, 0f, theme.dotColor) }
        private var topRect = RectF(); private var botRect = RectF()

        init {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
            setOnClickListener { /* resolved in touch listener of SwipeInstance */ }
            // Tap to start/stop top half, long-press bottom to remove
            setOnClickListener { onStartStop(); invalidate() }
            setOnLongClickListener { onRemove(); true }
        }

        fun setRunning(r: Boolean) { running = r; invalidate() }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            val dp = resources.displayMetrics.density
            textPaint.textSize  = 13f * dp
            accentPaint.textSize = 11f * dp
            topRect = RectF(0f, 0f, w.toFloat(), h / 2f)
            botRect = RectF(0f, h / 2f, w.toFloat(), h.toFloat())
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val dp = resources.displayMetrics.density
            val corner = 16f * dp
            val outer = RectF(2f, 2f, w - 2f, h - 2f)
            canvas.drawRoundRect(outer, corner, corner, bgPaint)

            val topPath = Path().apply {
                addRoundRect(RectF(4f, 4f, w - 4f, h / 2f - 2f),
                    floatArrayOf(corner, corner, corner, corner, 0f, 0f, 0f, 0f), Path.Direction.CW) }
            canvas.drawPath(topPath, btnPaint)
            canvas.drawRoundRect(outer, corner, corner, borderPaint)
            canvas.drawLine(8f, h / 2f, w - 8f, h / 2f, divPaint)

            val label = if (running) "■ STOP" else "▶ START"
            canvas.drawText(label, w / 2f, h * 0.30f + textPaint.textSize / 3f, textPaint)

            accentPaint.alpha = if (running) 255 else 180
            canvas.drawText("⇄ SWIPE", w / 2f, h * 0.74f + accentPaint.textSize / 3f, accentPaint)
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // CLICKER INSTANCE — one independent overlay widget
    // ─────────────────────────────────────────────────────────────────────

    @SuppressLint("ClickableViewAccessibility")
    inner class ClickerInstance(
        val id: Int,
        val theme: ColorTheme,
        val intervalMs: Long
    ) : FloatingWidget {
        private lateinit var bgView: View
        private lateinit var bgParams: WindowManager.LayoutParams
        private lateinit var topStrip: View
        private lateinit var topStripParams: WindowManager.LayoutParams
        private lateinit var botStrip: View
        private lateinit var botStripParams: WindowManager.LayoutParams
        private lateinit var leftStrip: View
        private lateinit var leftStripParams: WindowManager.LayoutParams
        private lateinit var rightStrip: View
        private lateinit var rightStripParams: WindowManager.LayoutParams
        private lateinit var topHalf: ThemedTopSemiView
        private lateinit var topHalfParams: WindowManager.LayoutParams

        private var clickJob: Job? = null
        override var isRunning = false
            private set

        fun setup(sx: Int, sy: Int) {
            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE

            val TOUCH    = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            val NO_TOUCH = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                           WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE

            bgView   = ThemedBgSquareView(this@ClickerService, circleRadiusPx.toFloat(), theme)
            bgParams = wlp(squareSizePx, squareSizePx, overlayType, NO_TOUCH, sx, sy)

            topStrip       = View(this@ClickerService)
            topStripParams = wlp(squareSizePx, circleOffsetPx, overlayType, TOUCH, sx, sy)

            botStrip       = View(this@ClickerService)
            botStripParams = wlp(squareSizePx, circleOffsetPx, overlayType, TOUCH,
                sx, sy + circleOffsetPx + circleDiamPx)

            leftStrip       = View(this@ClickerService)
            leftStripParams = wlp(circleOffsetPx, circleDiamPx, overlayType, TOUCH,
                sx, sy + circleOffsetPx)

            rightStrip       = View(this@ClickerService)
            rightStripParams = wlp(circleOffsetPx, circleDiamPx, overlayType, TOUCH,
                sx + circleOffsetPx + circleDiamPx, sy + circleOffsetPx)

            topHalf = ThemedTopSemiView(
                this@ClickerService, 
                theme, 
                onClick = {
                    if (isRunning) stopClickLoop() else startClickLoop()
                },
                onLongClick = {
                    val removeIntent = Intent(this@ClickerService, ClickerService::class.java).apply {
                        action = ACTION_REMOVE
                        putExtra(EXTRA_INSTANCE_ID, id)
                    }
                    startService(removeIntent)
                }
            )
            topHalfParams = wlp(circleDiamPx, circleRadiusPx, overlayType, TOUCH,
                sx + circleOffsetPx, sy + circleOffsetPx)

            val drag = makeDragListener()
            topStrip.setOnTouchListener(drag)
            botStrip.setOnTouchListener(drag)
            leftStrip.setOnTouchListener(drag)
            rightStrip.setOnTouchListener(drag)

            windowManager.addView(bgView,     bgParams)
            windowManager.addView(topStrip,   topStripParams)
            windowManager.addView(botStrip,   botStripParams)
            windowManager.addView(leftStrip,  leftStripParams)
            windowManager.addView(rightStrip, rightStripParams)
            windowManager.addView(topHalf,    topHalfParams)
        }

        private fun makeDragListener(): View.OnTouchListener {
            var initX = 0;   var initY = 0
            var initTX = 0f; var initTY = 0f

            return View.OnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initX = bgParams.x;  initY = bgParams.y
                        initTX = event.rawX; initTY = event.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        moveAll(
                            initX + (event.rawX - initTX).toInt(),
                            initY + (event.rawY - initTY).toInt()
                        )
                        true
                    }
                    else -> false
                }
            }
        }

        private fun moveAll(nx: Int, ny: Int) {
            bgParams.x        = nx;                                bgParams.y        = ny
            topStripParams.x  = nx;                                topStripParams.y  = ny
            botStripParams.x  = nx;                                botStripParams.y  = ny + circleOffsetPx + circleDiamPx
            leftStripParams.x = nx;                                leftStripParams.y = ny + circleOffsetPx
            rightStripParams.x = nx + circleOffsetPx + circleDiamPx
            rightStripParams.y = ny + circleOffsetPx
            topHalfParams.x   = nx + circleOffsetPx;              topHalfParams.y   = ny + circleOffsetPx

            windowManager.updateViewLayout(bgView,     bgParams)
            windowManager.updateViewLayout(topStrip,   topStripParams)
            windowManager.updateViewLayout(botStrip,   botStripParams)
            windowManager.updateViewLayout(leftStrip,  leftStripParams)
            windowManager.updateViewLayout(rightStrip, rightStripParams)
            windowManager.updateViewLayout(topHalf,    topHalfParams)
        }

        fun startClickLoop() {
            isRunning = true
            topHalf.setLabel("stop")

            clickJob = serviceScope.launch(Dispatchers.IO) {
                while (isActive) {
                    var targetX = 0
                    var targetY = 0
                    withContext(Dispatchers.Main) {
                        val location = IntArray(2)
                        bgView.getLocationOnScreen(location)
                        targetX = location[0] + (squareSizePx / 2)
                        targetY = location[1] + (squareSizePx / 2)
                    }
                    sendTap(targetX, targetY)
                    delay(intervalMs)
                }
            }
        }

        fun stopClickLoop() {
            isRunning = false
            topHalf.setLabel("start")
            clickJob?.cancel()
        }

        /**
         * Fires a single tap.
         * Priority 1: Ultra-fast direct Binder injection (< 1ms, works on non-root with Shizuku).
         * Priority 2: Streaming persistent shell pipe (fast non-blocking input tap fallback).
         */
        private fun sendTap(screenX: Int, screenY: Int) {
            val success = InputInjector.injectTap(screenX.toFloat(), screenY.toFloat())
            if (success) {
                Log.d("ClickerService", "Tap injected via InputInjector at ($screenX, $screenY)")
                return
            }

            Log.w("ClickerService", "InputInjector not available, using PersistentShell fallback")
            PersistentShell.tap(screenX, screenY)
        }

        override fun stop() { if (isRunning) stopClickLoop() }

        override fun removeViews() {
            stopClickLoop()
            try {
                if (bgView.isAttachedToWindow)     windowManager.removeView(bgView)
                if (topStrip.isAttachedToWindow)   windowManager.removeView(topStrip)
                if (botStrip.isAttachedToWindow)   windowManager.removeView(botStrip)
                if (leftStrip.isAttachedToWindow)  windowManager.removeView(leftStrip)
                if (rightStrip.isAttachedToWindow) windowManager.removeView(rightStrip)
                if (topHalf.isAttachedToWindow)    windowManager.removeView(topHalf)
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // THEMED CUSTOM VIEWS
    // ─────────────────────────────────────────────────────────────────────

    /**
     * Draws the dark square background with a circle hole punched out,
     * plus borders and a horizontal divider. Always FLAG_NOT_TOUCHABLE.
     */
    inner class ThemedBgSquareView(
        context: Context,
        private val radius: Float,
        private val theme: ColorTheme
    ) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = theme.bgColor }
        private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        private val squareBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.borderColor; style = Paint.Style.STROKE; strokeWidth = 3f
        }
        private val circleBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.rimColor; style = Paint.Style.STROKE; strokeWidth = 2.5f
        }
        private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.dividerColor; strokeWidth = 2f
        }

        init { setLayerType(LAYER_TYPE_SOFTWARE, null) }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val inset = 3f; val corner = 12f
            val rect = RectF(inset, inset, w - inset, h - inset)
            val cx = w / 2f; val cy = h / 2f

            canvas.drawRoundRect(rect, corner, corner, bgPaint)
            canvas.drawCircle(cx, cy, radius, clearPaint)
            canvas.drawRoundRect(rect, corner, corner, squareBorderPaint)
            canvas.drawCircle(cx, cy, radius, circleBorderPaint)
            canvas.drawLine(cx - radius, cy, cx + radius, cy, dividerPaint)
        }
    }

    /** Top semi-circle — start / stop button. */
    inner class ThemedTopSemiView(
        context: Context,
        private val theme: ColorTheme,
        private val onClick: () -> Unit,
        private val onLongClick: () -> Unit
    ) : View(context) {
        private var label = "start"
        private val bgPaint  = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = theme.semiBgColor }
        private val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
        }
        private val path = Path()


        init {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
            setOnClickListener { onClick() }
            setOnLongClickListener { 
                onLongClick()
                true
            }
        }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            txtPaint.textSize = h * 0.42f
        }

        fun setLabel(text: String) { label = text; invalidate() }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            path.reset()
            path.addArc(RectF(0f, 0f, w, h * 2f), 180f, 180f)
            path.close()
            canvas.drawPath(path, bgPaint)
            canvas.drawText(label, w / 2f, h * 0.72f, txtPaint)
        }
    }

}