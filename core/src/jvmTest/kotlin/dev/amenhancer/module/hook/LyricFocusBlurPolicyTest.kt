package dev.amenhancer.module.hook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricFocusBlurPolicyTest {

    @Test
    fun selectsScaledActiveRowOverAlphaOrAnchor() {
        val rows = listOf(
            LyricFocusBlurPolicy.RowSignal(0, 0f, 80f, maxScale = 1.0f, effectiveAlpha = 1.0f),
            LyricFocusBlurPolicy.RowSignal(1, 90f, 170f, maxScale = 1.05f, effectiveAlpha = 1.0f),
            LyricFocusBlurPolicy.RowSignal(2, 180f, 260f, maxScale = 1.0f, effectiveAlpha = 1.0f),
        )
        assertEquals(setOf(1), LyricFocusBlurPolicy.selectActiveIndices(rows, anchorY = 40f))
    }

    @Test
    fun selectsBrightAlphaRowsWhenDistinct() {
        val rows = listOf(
            LyricFocusBlurPolicy.RowSignal(0, 0f, 80f, maxScale = 1.0f, effectiveAlpha = 0.45f),
            LyricFocusBlurPolicy.RowSignal(1, 90f, 170f, maxScale = 1.0f, effectiveAlpha = 1.0f),
            LyricFocusBlurPolicy.RowSignal(2, 180f, 260f, maxScale = 1.0f, effectiveAlpha = 0.96f),
            LyricFocusBlurPolicy.RowSignal(3, 270f, 350f, maxScale = 1.0f, effectiveAlpha = 0.45f),
        )
        assertEquals(setOf(1, 2), LyricFocusBlurPolicy.selectActiveIndices(rows, anchorY = 300f))
    }

    @Test
    fun fallsBackToFocalAnchorWhenUniform() {
        val rows = listOf(
            LyricFocusBlurPolicy.RowSignal(0, 0f, 80f, maxScale = 1.0f, effectiveAlpha = 1.0f),
            LyricFocusBlurPolicy.RowSignal(1, 90f, 170f, maxScale = 1.0f, effectiveAlpha = 1.0f),
            LyricFocusBlurPolicy.RowSignal(2, 180f, 260f, maxScale = 1.0f, effectiveAlpha = 1.0f),
        )
        assertEquals(setOf(1), LyricFocusBlurPolicy.selectActiveIndices(rows, anchorY = 125f))
    }

    @Test
    fun asymmetricBidirectionalRadiiAndScrollClear() {
        val active = setOf(2)
        assertEquals(0f, LyricFocusBlurPolicy.focusRadius(2, active), 0.001f)
        assertTrue(LyricFocusBlurPolicy.focusRadius(1, active) > LyricFocusBlurPolicy.focusRadius(3, active))
        assertEquals(
            0f,
            LyricFocusBlurPolicy.targetRadius(0, active, rowCenterY = 10f, viewportHeight = 720f, userScrolling = true),
            0.001f,
        )
    }

    @Test
    fun interpolationReachesTargetSmoothly() {
        val mid = LyricFocusBlurPolicy.interpolate(0f, 20f, elapsedMs = 150L, durationMs = 300L)
        assertTrue(mid > 10f && mid < 20f)
        assertEquals(20f, LyricFocusBlurPolicy.interpolate(0f, 20f, elapsedMs = 300L, durationMs = 300L), 0.001f)
    }
}
