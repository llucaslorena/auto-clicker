package com.example.autob1.script

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Lets the user pick a point (and its color) or an area on the real screen, for conditions.
 *
 * The editor goes to the background; a floating button waits while the user opens the screen
 * they want. Tapping it takes a screenshot (kept in memory only) and shows it full screen:
 * - point: a crosshair to drag like a trackpad, with a magnifier showing the pixels and the color;
 * - area: a rectangle to draw, with corner handles to hold and resize and its inside to move it.
 * Coordinates are screen pixels, the same space as recorded touches.
 */
object ScreenPicker {

    enum class Mode { POINT, AREA }

    sealed class Result {
        /**
         * [color] is 0xRRGGBB, or null when the screen couldn't be read. [nearby] are the colors of
         * the [NEARBY] × [NEARBY] pixels around it, row by row (empty without a screenshot).
         */
        data class Point(val x: Int, val y: Int, val color: Int?, val nearby: List<Int> = emptyList()) : Result()
        data class Area(val rect: Rect) : Result()
        object Cancelled : Result()
    }

    /** Side of the square of colors around a picked point. */
    const val NEARBY = 5

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var views = mutableListOf<View>()

    /**
     * Shows the floating button. [initialPoint] / [initialArea] are shown to start from (e.g. the
     * values already in the step). [onDone] runs on the main thread, once. Needs "draw over other apps".
     */
    fun start(
        context: Context, mode: Mode,
        initialPoint: android.graphics.Point? = null, initialArea: Rect? = null,
        onDone: (Result) -> Unit
    ) {
        val app = context.applicationContext
        val wm = app.getSystemService(WindowManager::class.java)
        removeAll(wm)
        var finished = false
        fun finish(r: Result) {
            if (finished) return
            finished = true
            removeAll(wm)
            onDone(r)
        }
        val dp = app.resources.displayMetrics.density

        // 1. The floating button.
        val pill = LinearLayout(app).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 22 * dp
                setColor(Color.parseColor("#EE102030"))
                setStroke((2 * dp).toInt(), Color.parseColor("#3399FF"))
            }
            val pad = (12 * dp).toInt()
            setPadding(pad, pad / 2, pad / 2, pad / 2)
        }
        val label = TextView(app).apply {
            text = if (mode == Mode.POINT) "◎ Open the screen you want,\nthen tap here to pick a point"
                else "▭ Open the screen you want,\nthen tap here to choose an area"
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
        }
        val cancel = TextView(app).apply {
            text = "  ✕  "
            setTextColor(Color.parseColor("#FF8080"))
            textSize = 18f
            setOnClickListener { finish(Result.Cancelled) }
        }
        pill.addView(label)
        pill.addView(cancel)
        label.setOnClickListener {
            pill.visibility = View.GONE
            scope.launch {
                delay(200) // let the button disappear before the screenshot
                val shot = ScreenColor.capture()
                showLayer(app, wm, mode, shot, initialPoint, initialArea, onPicked = { r -> finish(r) },
                    onCancel = { finish(Result.Cancelled) })
            }
        }
        val pillParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = (80 * dp).toInt() }
        try {
            wm.addView(pill, pillParams)
            views.add(pill)
        } catch (e: Exception) {
            finish(Result.Cancelled)
        }
    }

    /** The full-screen picking layer: the screenshot (if any), the marker or rectangle, and buttons. */
    @SuppressLint("ClickableViewAccessibility", "ViewConstructor")
    private class PickView(
        context: Context, val mode: Mode, val shot: Bitmap?,
        initialPoint: android.graphics.Point?, initialArea: Rect?
    ) : View(context) {
        val dp = context.resources.displayMetrics.density
        /** Where this view starts on the screen, so screen pixels can be drawn and touched. */
        private val loc = IntArray(2)
        var px = -1; var py = -1                      // the point, screen pixels
        var area: Rect? = initialArea?.let { Rect(it) }
        var onChange: () -> Unit = {}

        init {
            if (initialPoint != null && (initialPoint.x > 0 || initialPoint.y > 0)) { px = initialPoint.x; py = initialPoint.y }
            if (area?.let { it.width() < 1 || it.height() < 1 } == true) area = null
        }

        private val dim = Paint().apply { color = Color.parseColor("#33000000") }
        private val fill = Paint().apply { color = Color.parseColor("#443399FF") }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#3399FF"); style = Paint.Style.STROKE; strokeWidth = 3 * dp }
        private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val handleRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#3399FF"); style = Paint.Style.STROKE; strokeWidth = 3 * dp }
        private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeWidth = 2 * dp; style = Paint.Style.STROKE }
        private val crossShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; strokeWidth = 4 * dp; style = Paint.Style.STROKE }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 14 * dp; typeface = Typeface.DEFAULT_BOLD }
        private val textBg = Paint().apply { color = Color.parseColor("#CC000000") }
        private val grid = Paint().apply { color = Color.parseColor("#55000000"); strokeWidth = 1f }
        private val swatch = Paint()

        fun screenW() = shot?.width ?: rootView.width
        fun screenH() = shot?.height ?: rootView.height

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            getLocationOnScreen(loc)
            if (mode == Mode.POINT && px < 0) { px = screenW() / 2; py = screenH() / 2 }
        }

        fun colorAt(x: Int, y: Int): Int? = shot?.takeIf { x in 0 until it.width && y in 0 until it.height }
            ?.getPixel(x, y)?.and(0xFFFFFF)

        override fun onDraw(canvas: Canvas) {
            canvas.save()
            canvas.translate(-loc[0].toFloat(), -loc[1].toFloat()) // draw in screen pixels
            if (shot != null) canvas.drawBitmap(shot, 0f, 0f, null)
            canvas.drawRect(0f, 0f, screenW().toFloat(), screenH().toFloat(), dim)
            if (mode == Mode.AREA) drawArea(canvas) else drawPoint(canvas)
            canvas.restore()
        }

        private fun drawArea(canvas: Canvas) {
            val r = area
            if (r == null) {
                label(canvas, "Drag to draw the area", screenW() / 2f, screenH() / 3f)
                return
            }
            canvas.drawRect(r, fill)
            canvas.drawRect(r, stroke)
            for ((cx, cy) in corners(r)) {
                canvas.drawCircle(cx.toFloat(), cy.toFloat(), 13 * dp, handle)
                canvas.drawCircle(cx.toFloat(), cy.toFloat(), 13 * dp, handleRing)
            }
            val info = "${r.left} ${r.top} ${r.right} ${r.bottom}   (${r.width()} × ${r.height()})"
            val above = r.top - 30 * dp > 60 * dp
            label(canvas, info, r.exactCenterX(), if (above) r.top - 24 * dp else r.bottom + 40 * dp)
        }

        private fun drawPoint(canvas: Canvas) {
            if (px < 0) return
            val x = px.toFloat(); val y = py.toFloat()
            val gap = 8 * dp; val len = 30 * dp
            for (p in listOf(crossShadow, cross)) {
                canvas.drawLine(x - len, y, x - gap, y, p); canvas.drawLine(x + gap, y, x + len, y, p)
                canvas.drawLine(x, y - len, x, y - gap, p); canvas.drawLine(x, y + gap, x, y + len, p)
                canvas.drawCircle(x, y, gap, p)
            }
            // Magnifier: 11 × 11 pixels around the point, away from the finger.
            val cells = 11
            val cell = 12 * dp
            val size = cells * cell
            val top = if (py > screenH() / 2) 90 * dp else screenH() - size - 170 * dp
            val left = (screenW() - size) / 2f
            val shotNow = shot
            if (shotNow != null) {
                for (i in 0 until cells) for (j in 0 until cells) {
                    val sx = px - cells / 2 + i; val sy = py - cells / 2 + j
                    swatch.color = colorAt(sx, sy)?.let { it or 0xFF000000.toInt() } ?: Color.DKGRAY
                    canvas.drawRect(left + i * cell, top + j * cell, left + (i + 1) * cell, top + (j + 1) * cell, swatch)
                }
                for (k in 0..cells) {
                    canvas.drawLine(left + k * cell, top, left + k * cell, top + size, grid)
                    canvas.drawLine(left, top + k * cell, left + size, top + k * cell, grid)
                }
                val c = cells / 2
                canvas.drawRect(left + c * cell, top + c * cell, left + (c + 1) * cell, top + (c + 1) * cell, crossShadow)
                canvas.drawRect(left + c * cell, top + c * cell, left + (c + 1) * cell, top + (c + 1) * cell, cross)
                canvas.drawRect(left, top, left + size, top + size, stroke)
            }
            val color = colorAt(px, py)
            val info = "x $px  y $py" + (color?.let { "   #${ActionCatalog.hex(it)}" } ?: "")
            label(canvas, info, screenW() / 2f, if (shotNow != null) top + size + 30 * dp else top + 30 * dp, color)
        }

        private fun label(canvas: Canvas, s: String, cx: Float, baseline: Float, color: Int? = null) {
            val w = text.measureText(s) + (if (color != null) 34 * dp else 0f)
            val left = (cx - w / 2).coerceIn(8 * dp, screenW() - w - 8 * dp)
            canvas.drawRoundRect(RectF(left - 10 * dp, baseline - 22 * dp, left + w + 10 * dp, baseline + 10 * dp), 8 * dp, 8 * dp, textBg)
            var tx = left
            if (color != null) {
                swatch.color = color or 0xFF000000.toInt()
                canvas.drawRect(left, baseline - 16 * dp, left + 24 * dp, baseline + 4 * dp, swatch)
                canvas.drawRect(left, baseline - 16 * dp, left + 24 * dp, baseline + 4 * dp, cross)
                tx += 34 * dp
            }
            canvas.drawText(s, tx, baseline, text)
        }

        private fun corners(r: Rect) = listOf(r.left to r.top, r.right to r.top, r.left to r.bottom, r.right to r.bottom)

        // ── Touch ──
        private enum class Drag { NONE, NEW, MOVE, CORNER, POINT }
        private var drag = Drag.NONE
        private var corner = 0
        private var startX = 0f; private var startY = 0f
        private var startRect = Rect()
        private var startPx = 0; private var startPy = 0

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val x = e.rawX; val y = e.rawY
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = x; startY = y
                    if (mode == Mode.POINT) {
                        // Far from the crosshair: jump there first. Then the drag moves it like a trackpad,
                        // so the finger never hides the point.
                        if (hypot(x - px, y - py) > 60 * dp) { px = x.toInt(); py = y.toInt() }
                        startPx = px; startPy = py
                        drag = Drag.POINT
                    } else {
                        val r = area
                        val hit = r?.let { rr -> corners(rr).indexOfFirst { (cx, cy) -> hypot(x - cx, y - cy) < 36 * dp } } ?: -1
                        drag = when {
                            hit >= 0 -> { corner = hit; Drag.CORNER }
                            r != null && r.contains(x.toInt(), y.toInt()) -> Drag.MOVE
                            else -> Drag.NEW
                        }
                        startRect = Rect(r ?: Rect())
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (x - startX).toInt(); val dy = (y - startY).toInt()
                    val w = screenW(); val h = screenH()
                    when (drag) {
                        Drag.POINT -> { px = (startPx + dx).coerceIn(0, w - 1); py = (startPy + dy).coerceIn(0, h - 1) }
                        Drag.NEW -> area = Rect(min(startX, x).toInt(), min(startY, y).toInt(), max(startX, x).toInt(), max(startY, y).toInt())
                        Drag.MOVE -> {
                            val ox = dx.coerceIn(-startRect.left, w - startRect.right)
                            val oy = dy.coerceIn(-startRect.top, h - startRect.bottom)
                            area = Rect(startRect).apply { offset(ox, oy) }
                        }
                        Drag.CORNER -> {
                            val r = Rect(startRect)
                            val cx = x.toInt().coerceIn(0, w); val cy = y.toInt().coerceIn(0, h)
                            if (corner == 0 || corner == 2) r.left = cx else r.right = cx
                            if (corner == 0 || corner == 1) r.top = cy else r.bottom = cy
                            area = Rect(min(r.left, r.right), min(r.top, r.bottom), max(r.left, r.right), max(r.top, r.bottom))
                        }
                        Drag.NONE -> {}
                    }
                    invalidate(); onChange()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (drag == Drag.NEW && area?.let { it.width() < 20 || it.height() < 20 } == true) area = null
                    drag = Drag.NONE
                    invalidate(); onChange()
                }
            }
            return true
        }

        fun nearby(): List<Int> {
            if (shot == null) return emptyList()
            val out = ArrayList<Int>()
            for (j in 0 until NEARBY) for (i in 0 until NEARBY) {
                out.add(colorAt(px - NEARBY / 2 + i, py - NEARBY / 2 + j) ?: continue)
            }
            return out
        }
    }

    private fun showLayer(
        app: Context, wm: WindowManager, mode: Mode, shot: Bitmap?,
        initialPoint: android.graphics.Point?, initialArea: Rect?,
        onPicked: (Result) -> Unit, onCancel: () -> Unit
    ) {
        val dp = app.resources.displayMetrics.density
        val frame = FrameLayout(app)
        val pick = PickView(app, mode, shot, initialPoint, initialArea)
        frame.addView(pick, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val bar = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = 16 * dp; setColor(Color.parseColor("#EE102030")) }
            val p = (10 * dp).toInt()
            setPadding(p, p, p, p)
        }
        bar.addView(TextView(app).apply {
            text = if (mode == Mode.POINT) "Drag anywhere to move the crosshair (the magnifier shows the exact pixel)."
                else "Drag to draw. Hold a corner to resize, or the inside to move it."
            setTextColor(Color.WHITE)
            textSize = 12f
        })
        val use = Button(app).apply { text = if (mode == Mode.POINT) "✓ Use this point" else "✓ Use this area"; isAllCaps = false }
        val cancel = Button(app).apply { text = "✕ Cancel"; isAllCaps = false }
        bar.addView(LinearLayout(app).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(cancel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(use, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
        val barParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM).apply { val m = (12 * dp).toInt(); setMargins(m, m, m, (32 * dp).toInt()) }
        frame.addView(bar, barParams)

        fun update() {
            use.isEnabled = mode == Mode.POINT || pick.area != null
            // Keep the buttons away from what is being picked.
            val bottomThird = when (mode) {
                Mode.POINT -> pick.py > pick.screenH() * 2 / 3
                Mode.AREA -> (pick.area?.bottom ?: 0) > pick.screenH() * 2 / 3 && (pick.area?.top ?: 0) > pick.screenH() / 3
            }
            val g = if (bottomThird) Gravity.TOP else Gravity.BOTTOM
            if (barParams.gravity != g) {
                barParams.gravity = g
                barParams.topMargin = if (g == Gravity.TOP) (48 * dp).toInt() else (12 * dp).toInt()
                bar.layoutParams = barParams
            }
        }
        pick.onChange = ::update
        pick.post { update() }

        cancel.setOnClickListener { onCancel() }
        use.setOnClickListener {
            if (mode == Mode.AREA) {
                val r = pick.area ?: return@setOnClickListener
                removeView(wm, frame)
                onPicked(Result.Area(Rect(r)))
                return@setOnClickListener
            }
            val x = pick.px; val y = pick.py
            val fromShot = pick.colorAt(x, y)
            if (fromShot != null) {
                val near = pick.nearby()
                removeView(wm, frame)
                onPicked(Result.Point(x, y, fromShot, near))
            } else {
                removeView(wm, frame)
                // No screenshot: let the layer disappear, then read the pixel under it.
                scope.launch {
                    delay(300)
                    val color = try { ScreenColor.read(x, y, fresh = true) } catch (_: Exception) { null }
                    onPicked(Result.Point(x, y, color))
                }
            }
        }

        // Back cancels.
        frame.isFocusableInTouchMode = true
        frame.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) { onCancel(); true } else false
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        try {
            wm.addView(frame, params)
            views.add(frame)
            frame.requestFocus()
        } catch (e: Exception) {
            onCancel()
        }
    }

    private fun removeView(wm: WindowManager, v: View) {
        try { if (v.isAttachedToWindow) wm.removeView(v) } catch (_: Exception) {}
        views.remove(v)
    }

    private fun removeAll(wm: WindowManager) {
        views.toList().forEach { removeView(wm, it) }
        views.clear()
    }
}
