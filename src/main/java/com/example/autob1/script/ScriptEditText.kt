package com.example.autob1.script

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Editable
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import androidx.appcompat.widget.AppCompatEditText

/**
 * The text box of the text script screen: line numbers in a gutter on the left (only where a
 * real line starts, not on wrapped parts) and colors from [ScriptHighlight] ([highlight]).
 */
class ScriptEditText(context: Context) : AppCompatEditText(context) {

    private val dp = resources.displayMetrics.density
    private val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.GRAY
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.RIGHT
    }
    private val gutterLine = Paint().apply { color = Color.argb(60, 128, 128, 128); strokeWidth = dp }
    private var gutterWidth = 0
    private var basePaddingLeft = 0

    /** Our color spans, so [highlight] removes only these. */
    private class HlColor(color: Int) : ForegroundColorSpan(color)
    private class HlStyle(style: Int) : StyleSpan(style)

    init {
        basePaddingLeft = (4 * dp).toInt()
    }

    override fun setTextSize(size: Float) {
        super.setTextSize(size)
        numberPaint.textSize = textSize * 0.85f
        updateGutter()
    }

    private fun updateGutter() {
        val lines = (text?.count { it == '\n' } ?: 0) + 1
        val digits = lines.toString().length.coerceAtLeast(2)
        val width = (numberPaint.measureText("0".repeat(digits)) + 10 * dp).toInt()
        if (width != gutterWidth) {
            gutterWidth = width
            setPadding(gutterWidth + basePaddingLeft, paddingTop, paddingRight, paddingBottom)
        }
    }

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        // Called from the constructor too, before the paint exists.
        @Suppress("SENSELESS_COMPARISON")
        if (numberPaint != null) updateGutter()
    }

    override fun onDraw(canvas: Canvas) {
        val layout = layout
        if (layout != null && gutterWidth > 0) {
            val t = text ?: ""
            val top = totalPaddingTop
            val first = layout.getLineForVertical((scrollY - top).coerceAtLeast(0))
            val last = layout.getLineForVertical(scrollY + height)
            // The number of the real line that [first] belongs to (it may be a wrapped part).
            var number = 1 + t.subSequence(0, layout.getLineStart(first)).count { it == '\n' }
            val x = scrollX + gutterWidth - 6 * dp
            for (i in first..last) {
                val start = layout.getLineStart(i)
                if (start != 0 && t[start - 1] != '\n') continue // a wrapped part: no number
                if (i != first) number++
                canvas.drawText(number.toString(), x, (layout.getLineBaseline(i) + top).toFloat(), numberPaint)
            }
            val lineX = scrollX + gutterWidth - 2 * dp
            canvas.drawLine(lineX, scrollY.toFloat(), lineX, (scrollY + height).toFloat(), gutterLine)
        }
        super.onDraw(canvas)
    }

    /** Colors the text again (call after it changed; the spans of the old text are replaced). */
    fun highlight() {
        val e: Editable = text ?: return
        e.getSpans(0, e.length, HlColor::class.java).forEach { e.removeSpan(it) }
        e.getSpans(0, e.length, HlStyle::class.java).forEach { e.removeSpan(it) }
        for (s in ScriptHighlight.spans(e.toString())) {
            if (s.end > e.length || s.start >= s.end) continue
            val flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            when (s.kind) {
                ScriptHighlight.Kind.KEYWORD -> e.setSpan(HlColor(KEYWORD), s.start, s.end, flags)
                ScriptHighlight.Kind.STRING -> e.setSpan(HlColor(STRING), s.start, s.end, flags)
                ScriptHighlight.Kind.NUMBER -> e.setSpan(HlColor(NUMBER), s.start, s.end, flags)
                ScriptHighlight.Kind.COMMENT -> {
                    e.setSpan(HlColor(Color.GRAY), s.start, s.end, flags)
                    e.setSpan(HlStyle(Typeface.ITALIC), s.start, s.end, flags)
                }
                ScriptHighlight.Kind.BRACE -> e.setSpan(HlStyle(Typeface.BOLD), s.start, s.end, flags)
            }
        }
    }

    private companion object {
        val KEYWORD = Color.parseColor("#1E6FD9")
        val STRING = Color.parseColor("#2E9E44")
        val NUMBER = Color.parseColor("#D9822B")
    }
}
