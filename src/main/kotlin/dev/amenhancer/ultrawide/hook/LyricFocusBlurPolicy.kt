package dev.amenhancer.ultrawide.hook

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure version-agnostic policy for iOS-style bidirectional lyric depth-of-field blur animation.
 *
 * Operates strictly on visible RecyclerView row metrics (visual scale/alpha and focal anchor Y),
 * requiring zero obfuscated Apple Music TTML or adapter symbols so Apple Music upgrades cannot break it.
 */
object LyricFocusBlurPolicy {
    const val MAX_BLUR_RADIUS_PX: Float = 20f
    const val FOCUS_TRANSITION_MS: Long = 300L
    const val SCROLL_CLEAR_MS: Long = 160L
    const val SCROLL_SETTLE_DELAY_MS: Long = 1200L

    private val PAST_RADII = floatArrayOf(0f, 11f, 16f, MAX_BLUR_RADIUS_PX)
    private val FUTURE_RADII = floatArrayOf(0f, 7f, 12f, 16f, MAX_BLUR_RADIUS_PX)

    data class RowSignal(
        val index: Int,
        val topPx: Float,
        val bottomPx: Float,
        val maxScale: Float,
        val effectiveAlpha: Float,
    ) {
        val centerY: Float get() = (topPx + bottomPx) * 0.5f
    }

    /**
     * Selects active (sharp) row indices from visible lyric rows using a three-tier signal:
     * 1. Native active scale expansion (`scaleX > 1.008f`)
     * 2. Clear alpha/brightness separation (`maxAlpha - minAlpha >= 0.16f`)
     * 3. Closest row to Apple Music's native focal highlight anchor Y
     */
    fun selectActiveIndices(rows: List<RowSignal>, anchorY: Float): Set<Int> {
        if (rows.isEmpty()) return emptySet()

        val scaled = rows.filter { it.maxScale > 1.008f }
        if (scaled.isNotEmpty() && scaled.size < rows.size) {
            return scaled.mapTo(LinkedHashSet()) { it.index }
        }

        val maxAlpha = rows.maxOf { it.effectiveAlpha }
        val minAlpha = rows.minOf { it.effectiveAlpha }
        if (maxAlpha - minAlpha >= 0.16f && maxAlpha >= 0.72f) {
            val threshold = max(maxAlpha - 0.10f, 0.72f)
            val bright = rows.filter { it.effectiveAlpha >= threshold }
            if (bright.isNotEmpty() && bright.size < rows.size) {
                return bright.mapTo(LinkedHashSet()) { it.index }
            }
        }

        val closest = rows.minByOrNull { row ->
            val distanceToSpan = when {
                anchorY < row.topPx -> row.topPx - anchorY
                anchorY > row.bottomPx -> anchorY - row.bottomPx
                else -> 0f
            }
            distanceToSpan * 2f + abs(row.centerY - anchorY) * 0.25f
        } ?: return emptySet()
        return setOf(closest.index)
    }

    /** Asymmetric directional radius: past lines blur slightly faster than upcoming lines. */
    fun focusRadius(rowIndex: Int, activeIndices: Set<Int>): Float {
        if (activeIndices.isEmpty()) return 0f
        if (rowIndex in activeIndices) return 0f
        return activeIndices.minOf { active ->
            val offset = rowIndex - active
            val radii = if (offset < 0) PAST_RADII else FUTURE_RADII
            radii.getOrElse(abs(offset)) { MAX_BLUR_RADIUS_PX }
        }
    }

    fun targetRadius(
        rowIndex: Int,
        activeIndices: Set<Int>,
        rowCenterY: Float,
        viewportHeight: Float,
        userScrolling: Boolean,
    ): Float {
        if (userScrolling) return 0f
        val isActive = rowIndex in activeIndices
        if (isActive) return 0f
        val focus = focusRadius(rowIndex, activeIndices)
        val edge = TabletLyricVisualPolicy.edgeBlurRadius(rowCenterY, viewportHeight)
        return max(focus, edge).coerceIn(0f, MAX_BLUR_RADIUS_PX)
    }

    /** Smooth cubic ease-out interpolation for natural Apple Music-like blur transitions. */
    fun interpolate(start: Float, target: Float, elapsedMs: Long, durationMs: Long): Float {
        if (durationMs <= 0L || elapsedMs >= durationMs) return target
        if (elapsedMs <= 0L) return start
        val t = (elapsedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        val eased = 1f - (1f - t) * (1f - t) * (1f - t)
        return start + (target - start) * eased
    }

    fun quantize(radius: Float): Int = radius.coerceIn(0f, MAX_BLUR_RADIUS_PX).roundToInt()
}
