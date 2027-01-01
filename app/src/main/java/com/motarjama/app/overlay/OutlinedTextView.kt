package com.motarjama.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.widget.TextView

/**
 * RTL Arabic subtitle TextView with crisp black stroke outline and white fill for
 * effortless readability over bright or dark videos.
 *
 * Uses a two-pass `super.onDraw(canvas)` approach guarded by [isDrawing] so HarfBuzz Arabic
 * shaping and ligatures stay intact without triggering recursive invalidations.
 */
class OutlinedTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : TextView(context, attrs, defStyleAttr) {

    private var strokeColor: Int = Color.BLACK
    private var fillColor: Int = Color.WHITE
    private var strokeWidthPx: Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        3.5f,
        resources.displayMetrics
    )
    private var isDrawing = false

    init {
        layoutDirection = LAYOUT_DIRECTION_RTL
        textDirection = TEXT_DIRECTION_RTL
        gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
        maxLines = 2
        includeFontPadding = true
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        setTextColor(fillColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
        setLineSpacing(
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 2f, resources.displayMetrics),
            1.08f
        )
        setShadowLayer(
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 2f, resources.displayMetrics),
            0f,
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 1f, resources.displayMetrics),
            Color.argb(180, 0, 0, 0)
        )
    }

    fun setOutlineStyle(color: Int, widthDp: Float) {
        strokeColor = color
        strokeWidthPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            widthDp.coerceAtLeast(0f),
            resources.displayMetrics
        )
        invalidate()
    }

    fun setFillColor(color: Int) {
        fillColor = color
        super.setTextColor(color)
        invalidate()
    }

    fun getStrokeHeadroomPx(): Float = strokeWidthPx * 2f

    fun measureTextWidth(text: String): Float {
        if (text.isEmpty()) return 0f
        return paint.measureText(text)
    }

    override fun invalidate() {
        if (!isDrawing) {
            super.invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (text.isNullOrEmpty()) return

        val savedStyle = paint.style
        val savedStrokeWidth = paint.strokeWidth
        val savedStrokeJoin = paint.strokeJoin
        val savedStrokeCap = paint.strokeCap
        val savedColors = textColors

        isDrawing = true
        try {
            // Pass 1: crisp rounded stroke outline
            if (strokeWidthPx > 0f) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = strokeWidthPx
                paint.strokeJoin = Paint.Join.ROUND
                paint.strokeCap = Paint.Cap.ROUND
                super.setTextColor(strokeColor)
                super.onDraw(canvas)
            }

            // Pass 2: solid bright fill on top
            paint.style = Paint.Style.FILL
            paint.strokeWidth = 0f
            super.setTextColor(fillColor)
            super.onDraw(canvas)
        } finally {
            paint.style = savedStyle
            paint.strokeWidth = savedStrokeWidth
            paint.strokeJoin = savedStrokeJoin
            paint.strokeCap = savedStrokeCap
            if (savedColors != null) {
                super.setTextColor(savedColors)
            }
            isDrawing = false
        }
    }
}
