package com.motarjama.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure always-on-top floating caption overlay (`TYPE_APPLICATION_OVERLAY`).
 *
 * - Contains ONLY the RTL outlined 2-line Arabic caption text (`OutlinedTextView` + `TwoLineLocker`).
 * - A tiny hidden touch-lock indicator dot sits as a separate companion overlay at the
 *   bottom-right edge of the caption window (6dp visible dot inside a 22dp invisible hit target):
 *     - Red dot  = unlocked (caption can be moved/resized)
 *     - Green dot = locked (`FLAG_NOT_TOUCHABLE` on caption window so touches pass through)
 *   Because the dot is its own window, tapping the green dot always unlocks the overlay.
 * - Additional controls remain available in the persistent notification as backup.
 * - Strictly accepts incremental deltas via [setOutput].
 */
class CaptionOverlayView(
    private val context: Context,
    private val initialX: Int,
    private val initialY: Int,
    private val initialWidth: Int,
    private val initialHeight: Int,
    private val initialFontSizeSp: Float,
    private val initialOpacity: Float,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onCloseRequested()
        fun onClearRequested()
        fun onSettingsRequested()
        fun onTouchPassThroughChanged(enabled: Boolean)
        fun onBoundsChanged(x: Int, y: Int, width: Int, height: Int)
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var screenWidth = context.resources.displayMetrics.widthPixels
    private var screenHeight = context.resources.displayMetrics.heightPixels

    private val minWidthPx = dp(180)
    private val minHeightPx = dp(64)
    private var maxWidthPx = (screenWidth * 0.98f).roundToInt()
    private var maxHeightPx = (screenHeight * 0.50f).roundToInt()
    private val edgeGrabZonePx = dp(18)
    private val captionHorizontalPadPx = dp(8)
    private val captionVerticalPadPx = dp(2)
    private val lockDotTouchSizePx = dp(22)

    private var isAttached = false
    private var isLockDotAttached = false
    private var touchPassThroughEnabled = false
    private var currentOpacity = initialOpacity.coerceIn(0f, 0.9f)
    private var currentStatusColor: Int = Color.argb(90, 245, 158, 11)

    private val windowParams: WindowManager.LayoutParams
    private val lockDotParams: WindowManager.LayoutParams
    private val rootContainer: OverlayFrameContainer
    private val lockDotView: LockDotView
    private val captionView: OutlinedTextView
    private val backgroundDrawable: GradientDrawable
    private val twoLineLocker: TwoLineLocker

    init {
        val defaultWidth = (screenWidth * 0.92f).roundToInt().coerceIn(minWidthPx, maxWidthPx)
        val defaultHeight = dp(84).coerceIn(minHeightPx, maxHeightPx)

        val resolvedWidth = if (initialWidth in minWidthPx..maxWidthPx) initialWidth else defaultWidth
        val resolvedHeight = if (initialHeight in minHeightPx..maxHeightPx) initialHeight else defaultHeight
        val resolvedX = if (initialX >= 0) {
            initialX.coerceIn(0, (screenWidth - resolvedWidth).coerceAtLeast(0))
        } else {
            ((screenWidth - resolvedWidth) / 2).coerceAtLeast(0)
        }
        val resolvedY = if (initialY >= 0) {
            initialY.coerceIn(0, (screenHeight - resolvedHeight).coerceAtLeast(0))
        } else {
            (screenHeight - resolvedHeight - dp(64)).coerceAtLeast(0)
        }

        windowParams = WindowManager.LayoutParams(
            resolvedWidth,
            resolvedHeight,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resolvedX
            y = resolvedY
        }

        lockDotParams = WindowManager.LayoutParams(
            lockDotTouchSizePx,
            lockDotTouchSizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (resolvedX + resolvedWidth - lockDotTouchSizePx).coerceIn(
                0,
                (screenWidth - lockDotTouchSizePx).coerceAtLeast(0)
            )
            y = (resolvedY + resolvedHeight - lockDotTouchSizePx).coerceIn(
                0,
                (screenHeight - lockDotTouchSizePx).coerceAtLeast(0)
            )
        }

        backgroundDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(10).toFloat()
            setColor(computeBackgroundColor(currentOpacity))
            setStroke(dp(1), currentStatusColor)
        }

        rootContainer = OverlayFrameContainer(context).apply {
            background = backgroundDrawable
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }

        captionView = OutlinedTextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, initialFontSizeSp)
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.CENTER_VERTICAL
            setPadding(
                captionHorizontalPadPx,
                captionVerticalPadPx,
                captionHorizontalPadPx,
                captionVerticalPadPx
            )
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        lockDotView = LockDotView(context).apply {
            contentDescription = "قفل أو فتح اللمس للنافذة"
            setOnClickListener {
                setTouchPassThrough(!touchPassThroughEnabled)
            }
        }

        val initialInnerWidth = (resolvedWidth - captionHorizontalPadPx * 2 - captionView.getStrokeHeadroomPx())
            .coerceAtLeast(1f)
        twoLineLocker = TwoLineLocker(initialInnerWidth) { sample ->
            captionView.measureTextWidth(sample)
        }

        rootContainer.addView(captionView)

        captionView.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            val newW = right - left
            val oldW = oldRight - oldLeft
            if (newW > 0 && newW != oldW) {
                val usable = (newW - captionHorizontalPadPx * 2 - captionView.getStrokeHeadroomPx())
                    .coerceAtLeast(1f)
                twoLineLocker.updateWidth(usable)
                captionView.text = twoLineLocker.getDisplayText()
            }
        }
    }

    fun show() {
        if (!isAttached) {
            try {
                windowManager.addView(rootContainer, windowParams)
                isAttached = true
            } catch (_: Exception) {
                isAttached = false
            }
        }
        if (isAttached && !isLockDotAttached) {
            try {
                syncLockDotPosition(updateLayout = false)
                windowManager.addView(lockDotView, lockDotParams)
                isLockDotAttached = true
            } catch (_: Exception) {
                isLockDotAttached = false
            }
        }
        updateVisualMode()
    }

    fun hide() {
        if (isLockDotAttached) {
            try {
                windowManager.removeView(lockDotView)
            } catch (_: Exception) {
                // Safe cleanup if already detached.
            } finally {
                isLockDotAttached = false
            }
        }
        if (isAttached) {
            try {
                windowManager.removeView(rootContainer)
            } catch (_: Exception) {
                // Safe cleanup if already detached.
            } finally {
                isAttached = false
            }
        }
    }

    /**
     * Appends ONLY the new translated delta text to the strict two-line locker.
     * Never pass full cumulative transcripts here.
     */
    fun setOutput(delta: String) {
        if (delta.isEmpty()) return
        val usableWidth = computeCurrentTextWidthPx()
        twoLineLocker.updateWidth(usableWidth)
        twoLineLocker.appendDelta(delta)
        captionView.text = twoLineLocker.getDisplayText()
    }

    fun clearCaption() {
        twoLineLocker.clear()
        captionView.text = ""
    }

    /** Subtly tints the unlocked 1dp border; hidden completely while locked. */
    fun setStatusColor(color: Int) {
        currentStatusColor = Color.argb(110, Color.red(color), Color.green(color), Color.blue(color))
        if (!touchPassThroughEnabled) {
            backgroundDrawable.setStroke(dp(1), currentStatusColor)
            rootContainer.invalidate()
        }
    }

    fun updateAppearance(fontSizeSp: Float, opacity: Float) {
        currentOpacity = opacity.coerceIn(0f, 0.9f)
        captionView.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp)
        twoLineLocker.updateWidth(computeCurrentTextWidthPx())
        captionView.text = twoLineLocker.getDisplayText()
        updateVisualMode()
    }

    /** Keeps overlay and lock dot inside visible bounds when rotating between portrait and landscape video. */
    fun refreshBoundsForOrientation() {
        val dm = context.resources.displayMetrics
        screenWidth = dm.widthPixels
        screenHeight = dm.heightPixels
        maxWidthPx = (screenWidth * 0.98f).roundToInt()
        maxHeightPx = (screenHeight * 0.50f).roundToInt()

        windowParams.width = windowParams.width.coerceIn(minWidthPx, maxWidthPx)
        windowParams.height = windowParams.height.coerceIn(minHeightPx, maxHeightPx)
        windowParams.x = windowParams.x.coerceIn(0, (screenWidth - windowParams.width).coerceAtLeast(0))
        windowParams.y = windowParams.y.coerceIn(0, (screenHeight - windowParams.height).coerceAtLeast(0))

        if (isAttached) {
            try {
                windowManager.updateViewLayout(rootContainer, windowParams)
            } catch (_: Exception) {
            }
        }
        syncLockDotPosition(updateLayout = true)
        twoLineLocker.updateWidth(computeCurrentTextWidthPx())
        captionView.text = twoLineLocker.getDisplayText()
    }

    fun isTouchPassThroughEnabled(): Boolean = touchPassThroughEnabled

    fun setTouchPassThrough(enabled: Boolean) {
        if (touchPassThroughEnabled == enabled) return
        touchPassThroughEnabled = enabled
        if (enabled) {
            windowParams.flags = windowParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            windowParams.flags = windowParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        if (isAttached) {
            try {
                windowManager.updateViewLayout(rootContainer, windowParams)
            } catch (_: Exception) {
            }
        }
        updateVisualMode()
        callbacks.onTouchPassThroughChanged(enabled)
    }

    private fun updateVisualMode() {
        backgroundDrawable.setColor(computeBackgroundColor(currentOpacity))
        if (touchPassThroughEnabled) {
            // Pure cinema subtitles: zero border, zero resize dots; only tiny green lock dot remains.
            backgroundDrawable.setStroke(0, Color.TRANSPARENT)
            rootContainer.showHandles = false
        } else {
            backgroundDrawable.setStroke(dp(1), currentStatusColor)
            rootContainer.showHandles = true
        }
        rootContainer.invalidate()
        lockDotView.setLocked(touchPassThroughEnabled)
    }

    private fun syncLockDotPosition(updateLayout: Boolean) {
        lockDotParams.x = (windowParams.x + windowParams.width - lockDotTouchSizePx).coerceIn(
            0,
            (screenWidth - lockDotTouchSizePx).coerceAtLeast(0)
        )
        lockDotParams.y = (windowParams.y + windowParams.height - lockDotTouchSizePx).coerceIn(
            0,
            (screenHeight - lockDotTouchSizePx).coerceAtLeast(0)
        )
        if (updateLayout && isLockDotAttached) {
            try {
                windowManager.updateViewLayout(lockDotView, lockDotParams)
            } catch (_: Exception) {
            }
        }
    }

    private fun computeBackgroundColor(opacity: Float): Int {
        val alpha = (opacity.coerceIn(0f, 0.9f) * 255f).roundToInt()
        return if (alpha == 0) Color.TRANSPARENT else Color.argb(alpha, 8, 15, 22)
    }

    private fun computeCurrentTextWidthPx(): Float {
        val width = if (captionView.width > 0) captionView.width else windowParams.width
        return (width - captionHorizontalPadPx * 2 - captionView.getStrokeHeadroomPx())
            .coerceAtLeast(1f)
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).roundToInt()
    }

    private val resources get() = context.resources

    private enum class DragMode {
        NONE, MOVE, LEFT, RIGHT, TOP, BOTTOM, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT
    }

    /**
     * Separate tiny touchable window showing only a subtle 6dp circle inside a 22dp invisible hit area:
     * - Red   = unlocked
     * - Green = locked (touch pass-through enabled on main caption window)
     */
    private inner class LockDotView(context: Context) : View(context) {
        private var locked = false
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_UNLOCKED_RED
        }
        private val dotRadius = dp(3).toFloat()
        private val edgeInset = dp(6).toFloat()

        fun setLocked(isLocked: Boolean) {
            locked = isLocked
            dotPaint.color = if (locked) COLOR_LOCKED_GREEN else COLOR_UNLOCKED_RED
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = (width - edgeInset).coerceAtLeast(dotRadius)
            val cy = (height - edgeInset).coerceAtLeast(dotRadius)
            canvas.drawCircle(cx, cy, dotRadius, dotPaint)
        }
    }

    /**
     * Pure container handling drag-to-move and resize from all 4 corners and all 4 edges.
     * Subtle 2dp corner dots appear only while unlocked.
     */
    private inner class OverlayFrameContainer(context: Context) : FrameLayout(context) {
        var showHandles: Boolean = true
        private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(145, 34, 211, 238)
            style = Paint.Style.FILL
        }
        private val handleRadius = dp(2).toFloat()
        private val handleInset = dp(4).toFloat()
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

        private var dragMode = DragMode.NONE
        private var startRawX = 0f
        private var startRawY = 0f
        private var startX = 0
        private var startY = 0
        private var startW = 0
        private var startH = 0
        private var isDragging = false

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            if (showHandles) {
                val w = width.toFloat()
                val h = height.toFloat()
                canvas.drawCircle(handleInset, handleInset, handleRadius, handlePaint)
                canvas.drawCircle(w - handleInset, handleInset, handleRadius, handlePaint)
                canvas.drawCircle(handleInset, h - handleInset, handleRadius, handlePaint)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (touchPassThroughEnabled) return false
            val wp = this@CaptionOverlayView.windowParams
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    startX = wp.x
                    startY = wp.y
                    startW = wp.width
                    startH = wp.height
                    dragMode = detectDragMode(event.x, event.y)
                    isDragging = false
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - startRawX).roundToInt()
                    val dy = (event.rawY - startRawY).roundToInt()
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                    }
                    if (isDragging) {
                        applyDragDelta(dx, dy)
                    }
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isDragging) {
                        callbacks.onBoundsChanged(wp.x, wp.y, wp.width, wp.height)
                    }
                    dragMode = DragMode.NONE
                    isDragging = false
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        private fun detectDragMode(localX: Float, localY: Float): DragMode {
            val nearLeft = localX <= edgeGrabZonePx
            val nearRight = localX >= width - edgeGrabZonePx
            val nearTop = localY <= edgeGrabZonePx
            val nearBottom = localY >= height - edgeGrabZonePx

            return when {
                nearTop && nearLeft -> DragMode.TOP_LEFT
                nearTop && nearRight -> DragMode.TOP_RIGHT
                nearBottom && nearLeft -> DragMode.BOTTOM_LEFT
                nearBottom && nearRight -> DragMode.BOTTOM_RIGHT
                nearLeft -> DragMode.LEFT
                nearRight -> DragMode.RIGHT
                nearTop -> DragMode.TOP
                nearBottom -> DragMode.BOTTOM
                else -> DragMode.MOVE
            }
        }

        private fun applyDragDelta(dx: Int, dy: Int) {
            var newX = startX
            var newY = startY
            var newW = startW
            var newH = startH

            when (dragMode) {
                DragMode.MOVE -> {
                    newX = (startX + dx).coerceIn(0, (screenWidth - startW).coerceAtLeast(0))
                    newY = (startY + dy).coerceIn(0, (screenHeight - startH).coerceAtLeast(0))
                }

                DragMode.RIGHT -> {
                    newW = (startW + dx).coerceIn(minWidthPx, (screenWidth - startX).coerceAtMost(maxWidthPx))
                }

                DragMode.BOTTOM -> {
                    newH = (startH + dy).coerceIn(minHeightPx, (screenHeight - startY).coerceAtMost(maxHeightPx))
                }

                DragMode.LEFT -> {
                    val rightEdge = startX + startW
                    newW = (startW - dx).coerceIn(minWidthPx, rightEdge.coerceAtMost(maxWidthPx))
                    newX = (rightEdge - newW).coerceAtLeast(0)
                }

                DragMode.TOP -> {
                    val bottomEdge = startY + startH
                    newH = (startH - dy).coerceIn(minHeightPx, bottomEdge.coerceAtMost(maxHeightPx))
                    newY = (bottomEdge - newH).coerceAtLeast(0)
                }

                DragMode.TOP_LEFT -> {
                    val rightEdge = startX + startW
                    val bottomEdge = startY + startH
                    newW = (startW - dx).coerceIn(minWidthPx, rightEdge.coerceAtMost(maxWidthPx))
                    newX = (rightEdge - newW).coerceAtLeast(0)
                    newH = (startH - dy).coerceIn(minHeightPx, bottomEdge.coerceAtMost(maxHeightPx))
                    newY = (bottomEdge - newH).coerceAtLeast(0)
                }

                DragMode.TOP_RIGHT -> {
                    val bottomEdge = startY + startH
                    newW = (startW + dx).coerceIn(minWidthPx, (screenWidth - startX).coerceAtMost(maxWidthPx))
                    newH = (startH - dy).coerceIn(minHeightPx, bottomEdge.coerceAtMost(maxHeightPx))
                    newY = (bottomEdge - newH).coerceAtLeast(0)
                }

                DragMode.BOTTOM_LEFT -> {
                    val rightEdge = startX + startW
                    newW = (startW - dx).coerceIn(minWidthPx, rightEdge.coerceAtMost(maxWidthPx))
                    newX = (rightEdge - newW).coerceAtLeast(0)
                    newH = (startH + dy).coerceIn(minHeightPx, (screenHeight - startY).coerceAtMost(maxHeightPx))
                }

                DragMode.BOTTOM_RIGHT -> {
                    newW = (startW + dx).coerceIn(minWidthPx, (screenWidth - startX).coerceAtMost(maxWidthPx))
                    newH = (startH + dy).coerceIn(minHeightPx, (screenHeight - startY).coerceAtMost(maxHeightPx))
                }

                DragMode.NONE -> return
            }

            val wp = this@CaptionOverlayView.windowParams
            wp.x = newX
            wp.y = newY
            wp.width = newW
            wp.height = newH

            if (isAttached) {
                try {
                    windowManager.updateViewLayout(rootContainer, wp)
                } catch (_: Exception) {
                }
            }
            syncLockDotPosition(updateLayout = true)
        }
    }

    private companion object {
        val COLOR_UNLOCKED_RED: Int = Color.argb(220, 239, 68, 68)
        val COLOR_LOCKED_GREEN: Int = Color.argb(235, 34, 197, 94)
    }
}
