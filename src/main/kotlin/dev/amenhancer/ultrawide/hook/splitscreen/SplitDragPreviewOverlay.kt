package dev.amenhancer.ultrawide.hook.splitscreen

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View

internal class SplitDragPreviewOverlay(context: Context) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val outerInsetPx = 12f * density
    private val centerGapPx = 6f * density
    private val cornerRadiusPx = 18f * density
    private val pillHalfWidthPx = 3f * density
    private val pillHalfHeightPx = 34f * density

    private val backdropPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(115, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val leftFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(56, 255, 255, 255)
        style = Paint.Style.FILL
    }
    private val leftStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }
    private val rightFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(64, 250, 35, 59)
        style = Paint.Style.FILL
    }
    private val rightStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(245, 250, 35, 59)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }
    private val handlePillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val percentTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 30f * density
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
        setShadowLayer(8f * density, 0f, 2f * density, Color.argb(180, 0, 0, 0))
    }
    private val subtitleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 255, 255, 255)
        textSize = 14f * density
        typeface = Typeface.DEFAULT
        textAlign = Paint.Align.CENTER
        setShadowLayer(6f * density, 0f, 1f * density, Color.argb(160, 0, 0, 0))
    }

    private val leftBox = RectF()
    private val rightBox = RectF()
    private val pillRect = RectF()
    private var bounds: SplitBounds? = null

    init {
        visibility = GONE
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun showPreview(previewBounds: SplitBounds) {
        bounds = previewBounds
        if (visibility != VISIBLE) visibility = VISIBLE
        invalidate()
    }

    fun hidePreview() {
        bounds = null
        if (visibility != GONE) visibility = GONE
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val current = bounds ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawRect(0f, 0f, w, h, backdropPaint)

        val top = outerInsetPx
        val bottom = (h - outerInsetPx).coerceAtLeast(top + 1f)

        val leftBoxRight = (current.leftWidth.toFloat() - centerGapPx).coerceAtLeast(outerInsetPx + 1f)
        leftBox.set(outerInsetPx, top, leftBoxRight, bottom)
        canvas.drawRoundRect(leftBox, cornerRadiusPx, cornerRadiusPx, leftFillPaint)
        canvas.drawRoundRect(leftBox, cornerRadiusPx, cornerRadiusPx, leftStrokePaint)

        val rightBoxLeft = (current.rightLeft.toFloat() + centerGapPx).coerceAtMost(w - outerInsetPx - 1f)
        rightBox.set(rightBoxLeft, top, (w - outerInsetPx).coerceAtLeast(rightBoxLeft + 1f), bottom)
        canvas.drawRoundRect(rightBox, cornerRadiusPx, cornerRadiusPx, rightFillPaint)
        canvas.drawRoundRect(rightBox, cornerRadiusPx, cornerRadiusPx, rightStrokePaint)

        val dividerCenterX = current.dividerLeft.toFloat() + current.dividerWidth.toFloat() * 0.5f
        val centerY = h * 0.5f
        pillRect.set(
            dividerCenterX - pillHalfWidthPx,
            centerY - pillHalfHeightPx,
            dividerCenterX + pillHalfWidthPx,
            centerY + pillHalfHeightPx,
        )
        canvas.drawRoundRect(pillRect, pillHalfWidthPx, pillHalfWidthPx, handlePillPaint)

        drawBoxLabels(canvas, leftBox, "${current.leftPercent}%", "浏览 · 主界面")
        drawBoxLabels(canvas, rightBox, "${current.rightPercent}%", "正在播放")
    }

    private fun drawBoxLabels(canvas: Canvas, box: RectF, percent: String, subtitle: String) {
        val cx = box.centerX()
        val cy = box.centerY()
        canvas.drawText(percent, cx, cy - 4f * density, percentTextPaint)
        canvas.drawText(subtitle, cx, cy + 22f * density, subtitleTextPaint)
    }
}
