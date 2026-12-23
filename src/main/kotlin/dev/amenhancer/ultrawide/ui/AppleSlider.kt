package dev.amenhancer.ultrawide.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.TypedValue
import android.view.View

/**
 * Apple Music 风格滑杆：粗圆角轨道 + 高亮填充 + 白色圆形拖块。
 * 标题/数值行由外部组装（标题居左、当前值居右），本视图只负责滑杆本体。
 * 回调仅在触摸驱动时触发：[onUserProgress] 的 [dragging] 参数为 true 表示拖动中，
 * false 表示松手（调用方通常在松手时持久化）。
 */
class AppleSlider(
    context: Context,
    private val trackColor: Int,
    private val fillColor: Int,
    private val thumbColor: Int,
    private val thumbStrokeColor: Int,
) : View(context) {

    var max = 100
        set(value) {
            field = value.coerceAtLeast(1)
            progress = progress.coerceIn(0, field)
        }

    var progress = 0
        private set

    /** (value, dragging)：dragging=true 拖动中（只更新界面），false 松手（可持久化）。 */
    var onUserProgress: ((Int, Boolean) -> Unit)? = null

    private var dragging = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackHeight = dp(10)
    private val thumbRadius = dp(12)
    private val pad = thumbRadius + dp(3)
    private val thumbStrokeWidth = dp(1.5f)

    private fun dp(v: Number): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    fun setProgressSilently(value: Int) {
        val clamped = value.coerceIn(0, max)
        if (clamped != progress) {
            progress = clamped
            invalidate()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        setMeasuredDimension(measuredWidth, thumbRadius * 2 + dp(10))
    }

    private val rectF = android.graphics.RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val centerY = height / 2f
        val left = pad.toFloat()
        val right = (width - pad).toFloat().coerceAtLeast(left + 1f)
        val halfTrack = trackHeight / 2f

        // 轨道
        paint.style = Paint.Style.FILL
        paint.color = trackColor
        rectF.set(left, centerY - halfTrack, right, centerY + halfTrack)
        canvas.drawRoundRect(rectF, halfTrack, halfTrack, paint)

        // 已填充部分
        val fraction = if (max <= 0) 0f else progress.toFloat() / max
        val fillRight = left + (right - left) * fraction
        if (fillRight > left) {
            paint.color = fillColor
            rectF.set(left, centerY - halfTrack, fillRight, centerY + halfTrack)
            canvas.drawRoundRect(rectF, halfTrack, halfTrack, paint)
        }

        // 拖块
        val thumbX = left + (right - left) * fraction
        paint.color = thumbColor
        canvas.drawCircle(thumbX, centerY, thumbRadius - thumbStrokeWidth / 2f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = thumbStrokeWidth.toFloat()
        paint.color = thumbStrokeColor
        canvas.drawCircle(thumbX, centerY, thumbRadius - thumbStrokeWidth / 2f, paint)
        paint.style = Paint.Style.FILL
    }

    private fun updateFromTouch(x: Float) {
        val usable = (width - pad * 2).coerceAtLeast(1)
        val fraction = ((x - pad) / usable).coerceIn(0f, 1f)
        val value = Math.round(fraction * max)
        if (value != progress) {
            progress = value
            invalidate()
            onUserProgress?.invoke(value, dragging)
        } else if (!dragging) {
            onUserProgress?.invoke(value, false)
        }
    }

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                updateFromTouch(event.x)
            }
            android.view.MotionEvent.ACTION_MOVE -> updateFromTouch(event.x)
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                dragging = false
                updateFromTouch(event.x)
            }
        }
        return true
    }
}
