package dev.amenhancer.ultrawide.hook.splitscreen

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pixel bounds for the three horizontal columns in split-screen browsing mode:
 * [0, leftWidth) = Left browsing pane (stock Apple Music navigation/lists)
 * [dividerLeft, rightLeft) = Narrow draggable split gap/handle
 * [rightLeft, totalWidth) = Right Now Playing pane
 */
internal data class SplitBounds(
    val totalWidth: Int,
    val dividerWidth: Int,
    val leftWidth: Int,
    val dividerLeft: Int,
    val rightLeft: Int,
    val rightWidth: Int,
    val leftPercent: Int,
    val rightPercent: Int,
)

internal object SplitRatioPolicy {
    const val MIN_RATIO: Float = 0.28f
    const val MAX_RATIO: Float = 0.72f
    const val DEFAULT_RATIO: Float = 0.54f
    const val HALF_RATIO: Float = 0.50f
    const val MIN_LANDSCAPE_WIDTH_DP: Float = 600f
    const val COMMIT_EPSILON: Float = 0.002f

    fun clampRatio(ratio: Float): Float =
        if (!ratio.isFinite()) DEFAULT_RATIO else ratio.coerceIn(MIN_RATIO, MAX_RATIO)

    const val MIN_PROJECTION_WIDTH_PX: Int = 800

    fun shouldActivate(
        widthPx: Int,
        heightPx: Int,
        density: Float,
        projectionDisplay: Boolean = false,
    ): Boolean {
        if (widthPx <= 0 || heightPx <= 0 || density <= 0f) return false
        val ultrawide = widthPx > heightPx && widthPx >= heightPx * 2L
        if (ultrawide) return widthPx >= MIN_PROJECTION_WIDTH_PX
        if (projectionDisplay) return widthPx > heightPx && widthPx >= MIN_PROJECTION_WIDTH_PX
        return widthPx > heightPx && widthPx >= (MIN_LANDSCAPE_WIDTH_DP * density).roundToInt()
    }

    fun ratioFromTouchX(touchX: Float, totalWidth: Int): Float {
        if (totalWidth <= 0 || !touchX.isFinite()) return DEFAULT_RATIO
        return clampRatio(touchX / totalWidth.toFloat())
    }

    fun computeBounds(totalWidth: Int, dividerWidth: Int, ratio: Float): SplitBounds {
        val safeTotal = totalWidth.coerceAtLeast(1)
        val safeDivider = dividerWidth.coerceIn(0, (safeTotal / 4).coerceAtLeast(0))
        val available = (safeTotal - safeDivider).coerceAtLeast(2)
        val clamped = clampRatio(ratio)
        val leftWidth = (available * clamped).roundToInt().coerceIn(1, available - 1)
        val dividerLeft = leftWidth
        val rightLeft = dividerLeft + safeDivider
        val rightWidth = (safeTotal - rightLeft).coerceAtLeast(1)
        val leftPercent = ((leftWidth.toFloat() / available.toFloat()) * 100f).roundToInt().coerceIn(1, 99)
        val rightPercent = (100 - leftPercent).coerceIn(1, 99)
        return SplitBounds(
            totalWidth = safeTotal,
            dividerWidth = safeDivider,
            leftWidth = leftWidth,
            dividerLeft = dividerLeft,
            rightLeft = rightLeft,
            rightWidth = rightWidth,
            leftPercent = leftPercent,
            rightPercent = rightPercent,
        )
    }
}

internal class SplitDragStateMachine(initialRatio: Float = SplitRatioPolicy.DEFAULT_RATIO) {
    var committedRatio: Float = SplitRatioPolicy.clampRatio(initialRatio)
        private set

    var previewRatio: Float = committedRatio
        private set

    var isDragging: Boolean = false
        private set

    fun startDrag(touchX: Float, totalWidth: Int, dividerWidth: Int): SplitBounds {
        isDragging = true
        previewRatio = if (totalWidth > 0 && touchX.isFinite()) {
            SplitRatioPolicy.ratioFromTouchX(touchX, totalWidth)
        } else {
            committedRatio
        }
        return SplitRatioPolicy.computeBounds(totalWidth, dividerWidth, previewRatio)
    }

    fun updateDrag(touchX: Float, totalWidth: Int, dividerWidth: Int): SplitBounds {
        if (!isDragging) return startDrag(touchX, totalWidth, dividerWidth)
        previewRatio = SplitRatioPolicy.ratioFromTouchX(touchX, totalWidth)
        return SplitRatioPolicy.computeBounds(totalWidth, dividerWidth, previewRatio)
    }

    fun finishDrag(commit: Boolean): Boolean {
        if (!isDragging) return false
        isDragging = false
        if (!commit) {
            previewRatio = committedRatio
            return false
        }
        val next = SplitRatioPolicy.clampRatio(previewRatio)
        val changed = abs(next - committedRatio) >= SplitRatioPolicy.COMMIT_EPSILON
        committedRatio = next
        previewRatio = next
        return changed
    }

    fun resetToHalf(): Boolean {
        isDragging = false
        val changed = abs(SplitRatioPolicy.HALF_RATIO - committedRatio) >= SplitRatioPolicy.COMMIT_EPSILON
        committedRatio = SplitRatioPolicy.HALF_RATIO
        previewRatio = SplitRatioPolicy.HALF_RATIO
        return changed
    }
}
