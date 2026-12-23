package dev.amenhancer.ultrawide.hook.tabletmedia

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/**
 * Pure glyph path for Apple Music's "more" (vertical 3 dots) button without the baked-in circle.
 * Uses the exact dot geometry from `ic_nowplaying_more.xml` mapped cleanly into the icon box.
 */
internal class PureMoreGlyph : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        val size = minOf(w, h)
        // Official dots span y in [6..22] (16 units) with radius 2 inside a 28x28 viewport.
        val scale = (size * 0.68f) / 16f
        val cx = bounds.left + w / 2f
        val cy = bounds.top + h / 2f
        val r = 2f * scale
        val offset = 6f * scale
        canvas.drawCircle(cx, cy - offset, r, paint)
        canvas.drawCircle(cx, cy, r, paint)
        canvas.drawCircle(cx, cy + offset, r, paint)
    }

    override fun getIntrinsicWidth(): Int = 28
    override fun getIntrinsicHeight(): Int = 28
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Pure glyph path for Apple Music's "favorite" (star) button without the baked-in circle.
 * - `filled = false`: exact hollow star outline from `ic_nowplaying_favorite.xml`
 * - `filled = true`: exact solid star silhouette from `ic_nowplaying_favorited.xml`
 */
internal class PureStarGlyph(filled: Boolean = false) : Drawable() {
    var filled: Boolean = filled
        set(value) {
            if (field != value) {
                field = value
                invalidateSelf()
            }
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val hollowPath = Path()
    private val solidPath = Path()
    private val fallbackPath = Path()
    private var parsed = false

    init {
        val okHollow = runCatching {
            val p = androidx.core.graphics.PathParser.createPathFromPathData(HOLLOW_STAR_PATH_DATA)
            p.fillType = Path.FillType.EVEN_ODD
            hollowPath.set(p)
        }.isSuccess
        val okSolid = runCatching {
            val p = androidx.core.graphics.PathParser.createPathFromPathData(SOLID_STAR_PATH_DATA)
            p.fillType = Path.FillType.WINDING
            solidPath.set(p)
        }.isSuccess
        parsed = okHollow && okSolid
    }

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        val size = minOf(w, h)
        val save = canvas.save()
        if (parsed) {
            // Official star paths span roughly [6..22] (16 units) centered at (14.075, 13.5).
            val scale = (size * 0.74f) / 16f
            canvas.translate(bounds.left + w / 2f, bounds.top + h / 2f)
            canvas.scale(scale, scale)
            canvas.translate(-14.075f, -13.5f)
            paint.style = Paint.Style.FILL
            canvas.drawPath(if (filled) solidPath else hollowPath, paint)
        } else {
            // Safe geometric fallback if PathParser is unavailable in unit-test environments.
            fallbackPath.reset()
            val scale = (size * 0.72f) / 16f
            canvas.translate(bounds.left + w / 2f, bounds.top + h / 2f)
            canvas.scale(scale, scale)
            canvas.translate(-14.075f, -13.5f)
            val pts = FALLBACK_STAR_POINTS
            fallbackPath.moveTo(pts[0], pts[1])
            for (i in 2 until pts.size step 2) fallbackPath.lineTo(pts[i], pts[i + 1])
            fallbackPath.close()
            paint.style = if (filled) Paint.Style.FILL else Paint.Style.STROKE
            paint.strokeWidth = 1.6f
            paint.strokeJoin = Paint.Join.ROUND
            paint.strokeCap = Paint.Cap.ROUND
            canvas.drawPath(fallbackPath, paint)
        }
        canvas.restoreToCount(save)
    }

    override fun getIntrinsicWidth(): Int = 28
    override fun getIntrinsicHeight(): Int = 28
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        // Exact hollow star path extracted from Apple Music `ic_nowplaying_favorite.xml` (circle stripped).
        private const val HOLLOW_STAR_PATH_DATA =
            "M9.225,20.866C9.421,21.017 9.638,21.072 9.876,21.034C10.114,20.995 10.364,20.88 10.626,20.688" +
            "L14.075,18.152L17.521,20.688C17.785,20.88 18.036,20.995 18.274,21.034C18.512,21.072 18.729,21.017 18.925,20.866" +
            "C19.119,20.72 19.236,20.529 19.277,20.292C19.318,20.055 19.286,19.785 19.182,19.482L17.818,15.435L21.294,12.94" +
            "C21.561,12.751 21.747,12.549 21.854,12.335C21.962,12.121 21.975,11.897 21.896,11.665C21.818,11.435 21.673,11.264 21.461,11.152" +
            "C21.25,11.041 20.982,10.987 20.658,10.992L16.396,11.022L15.101,6.948C15,6.636 14.865,6.397 14.694,6.23" +
            "C14.523,6.064 14.317,5.981 14.075,5.981C13.834,5.981 13.627,6.064 13.457,6.23C13.286,6.397 13.15,6.636 13.05,6.948" +
            "L11.754,11.022L7.489,10.992C7.167,10.987 6.901,11.041 6.689,11.152C6.477,11.264 6.332,11.434 6.255,11.662" +
            "C6.175,11.894 6.189,12.118 6.298,12.333C6.406,12.549 6.592,12.751 6.856,12.94L10.333,15.435L8.969,19.482" +
            "C8.864,19.785 8.833,20.055 8.875,20.292C8.917,20.529 9.034,20.72 9.225,20.866Z" +
            "M10.808,18.692C10.799,18.683 10.797,18.666 10.804,18.641L11.994,15.394C12.048,15.246 12.079,15.119 12.086,15.015" +
            "C12.093,14.91 12.066,14.815 12.006,14.729C11.945,14.644 11.844,14.554 11.703,14.461L8.832,12.53" +
            "C8.807,12.516 8.797,12.501 8.801,12.485C8.804,12.474 8.822,12.468 8.856,12.468L12.308,12.588" +
            "C12.547,12.595 12.724,12.561 12.838,12.485C12.952,12.41 13.04,12.256 13.101,12.024L14.044,8.702" +
            "C14.051,8.672 14.062,8.657 14.075,8.657C14.089,8.657 14.099,8.672 14.106,8.702L15.049,12.024" +
            "C15.111,12.256 15.199,12.41 15.314,12.485C15.429,12.561 15.606,12.595 15.846,12.588L19.301,12.468" +
            "C19.333,12.468 19.35,12.474 19.353,12.485C19.357,12.499 19.347,12.514 19.322,12.53L16.447,14.464" +
            "C16.306,14.558 16.206,14.647 16.146,14.733C16.087,14.818 16.06,14.913 16.066,15.016C16.072,15.12 16.102,15.246 16.157,15.394" +
            "L17.346,18.641C17.353,18.666 17.352,18.683 17.343,18.692C17.336,18.701 17.32,18.698 17.295,18.682L14.574,16.542" +
            "C14.383,16.394 14.216,16.32 14.075,16.32C13.934,16.32 13.768,16.394 13.576,16.542L10.855,18.682" +
            "C10.83,18.698 10.814,18.701 10.808,18.692Z"

        // Exact solid star path extracted from Apple Music `ic_nowplaying_favorited.xml` (circle stripped).
        private const val SOLID_STAR_PATH_DATA =
            "M14.077,5.797C13.66,5.797 13.66,5.797 13.367,6.077C13.074,6.358 13.074,6.358 12.909,6.875" +
            "L11.649,10.844L7.496,10.811C6.969,10.804 6.969,10.804 6.609,10.996C6.249,11.187 6.249,11.187 6.114,11.58" +
            "C5.975,11.979 5.975,11.979 6.158,12.347C6.341,12.715 6.341,12.715 6.778,13.029L10.161,15.455L8.832,19.393" +
            "C8.66,19.893 8.66,19.893 8.734,20.296C8.807,20.699 8.807,20.699 9.134,20.95C9.472,21.208 9.472,21.208 9.877,21.147" +
            "C10.283,21.085 10.283,21.085 10.718,20.765L14.077,18.295L17.428,20.765C17.868,21.085 17.868,21.085 18.273,21.147" +
            "C18.679,21.208 18.679,21.208 19.016,20.95C19.349,20.699 19.349,20.699 19.42,20.296C19.49,19.893 19.49,19.893 19.318,19.393" +
            "L17.989,15.455L21.372,13.029C21.814,12.715 21.814,12.715 21.995,12.35C22.176,11.985 22.176,11.985 22.036,11.585" +
            "C21.901,11.187 21.901,11.187 21.542,10.996C21.182,10.804 21.182,10.804 20.649,10.811L16.502,10.844L15.241,6.875" +
            "C15.076,6.358 15.076,6.358 14.783,6.077C14.49,5.797 14.49,5.797 14.077,5.797Z"

        private val FALLBACK_STAR_POINTS = floatArrayOf(
            14.075f, 5.8f,
            16.396f, 10.8f,
            21.461f, 11.5f,
            17.818f, 15.3f,
            18.925f, 20.6f,
            14.075f, 18.0f,
            9.225f, 20.6f,
            10.333f, 15.3f,
            6.689f, 11.5f,
            11.754f, 10.8f,
        )
    }
}
