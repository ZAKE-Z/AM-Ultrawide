package dev.amenhancer.ultrawide.hook.splitscreen

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

@SuppressLint("ViewConstructor")
internal class SplitDividerHandleView(
    context: Context,
    private val parentLocalXOfRawX: (Float) -> Float,
    private val onPreviewStart: (Float) -> Unit,
    private val onPreviewMove: (Float) -> Unit,
    private val onPreviewEnd: (commit: Boolean) -> Unit,
    private val onDoubleTapReset: () -> Unit,
) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val dragSlopPx = 3f * density
    private val lineWidthPx = 1f * density
    private val pillWidthIdlePx = 3.5f * density
    private val pillWidthActivePx = 5f * density
    private val pillHeightIdlePx = 34f * density
    private val pillHeightActivePx = 42f * density

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(85, 255, 255, 255)
        style = Paint.Style.FILL
    }
    private val pillShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 255, 255, 255)
        style = Paint.Style.FILL
    }
    private val pillRect = RectF()
    private val shadowRect = RectF()

    private var pointerDown = false
    private var dragging = false
    private var downRawX = 0f
    private var lastRawX = 0f
    private var lastTapUpTimeMs = 0L

    private val longPressPreviewRunnable = Runnable {
        if (pointerDown && !dragging) {
            dragging = true
            onPreviewStart(parentLocalXOfRawX(lastRawX))
            invalidate()
        }
    }

    init {
        isClickable = true
        isFocusable = false
        background = null
        contentDescription = "调整左右分屏比例"
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w * 0.5f
        val cy = h * 0.5f

        canvas.drawRect(cx - lineWidthPx * 0.5f, 0f, cx + lineWidthPx * 0.5f, h, linePaint)

        val active = pointerDown || dragging
        val pillW = if (active) pillWidthActivePx else pillWidthIdlePx
        val pillH = if (active) pillHeightActivePx else pillHeightIdlePx
        pillPaint.color = if (active) Color.WHITE else Color.argb(215, 255, 255, 255)

        val pad = 1.2f * density
        shadowRect.set(
            cx - pillW * 0.5f - pad,
            cy - pillH * 0.5f - pad,
            cx + pillW * 0.5f + pad,
            cy + pillH * 0.5f + pad,
        )
        canvas.drawRoundRect(shadowRect, (pillW + 2 * pad) * 0.5f, (pillW + 2 * pad) * 0.5f, pillShadowPaint)

        pillRect.set(cx - pillW * 0.5f, cy - pillH * 0.5f, cx + pillW * 0.5f, cy + pillH * 0.5f)
        canvas.drawRoundRect(pillRect, pillW * 0.5f, pillW * 0.5f, pillPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                pointerDown = true
                dragging = false
                downRawX = event.rawX
                lastRawX = event.rawX
                removeCallbacks(longPressPreviewRunnable)
                postDelayed(longPressPreviewRunnable, 120L)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!pointerDown) return false
                lastRawX = event.rawX
                if (!dragging && abs(event.rawX - downRawX) >= dragSlopPx) {
                    removeCallbacks(longPressPreviewRunnable)
                    dragging = true
                    onPreviewStart(parentLocalXOfRawX(event.rawX))
                    invalidate()
                } else if (dragging) {
                    onPreviewMove(parentLocalXOfRawX(event.rawX))
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressPreviewRunnable)
                parent?.requestDisallowInterceptTouchEvent(false)
                val wasDragging = dragging
                pointerDown = false
                dragging = false
                invalidate()
                if (wasDragging) {
                    onPreviewEnd(true)
                } else {
                    val now = SystemClock.uptimeMillis()
                    if (now - lastTapUpTimeMs <= 320L) {
                        lastTapUpTimeMs = 0L
                        onDoubleTapReset()
                    } else {
                        lastTapUpTimeMs = now
                    }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressPreviewRunnable)
                parent?.requestDisallowInterceptTouchEvent(false)
                val wasDragging = dragging
                pointerDown = false
                dragging = false
                invalidate()
                if (wasDragging) {
                    onPreviewEnd(false)
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(longPressPreviewRunnable)
        super.onDetachedFromWindow()
    }
}
