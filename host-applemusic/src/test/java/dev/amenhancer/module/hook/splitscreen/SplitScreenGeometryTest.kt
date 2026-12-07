package dev.amenhancer.module.hook.splitscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitScreenGeometryTest {
    @Test
    fun ratioClampingAndBoundsStayWithinScreen() {
        val bounds = SplitRatioPolicy.computeBounds(totalWidth = 4008, dividerWidth = 6, ratio = 0.54f)
        assertEquals(4008, bounds.leftWidth + bounds.dividerWidth + bounds.rightWidth)
        assertEquals(bounds.leftWidth, bounds.dividerLeft)
        assertEquals(bounds.leftWidth + bounds.dividerWidth, bounds.rightLeft)
        assertEquals(100, bounds.leftPercent + bounds.rightPercent)
    }

    @Test
    fun dragStateMachineDecouplesPreviewFromCommittedRatio() {
        val sm = SplitDragStateMachine(0.54f)
        val preview = sm.startDrag(touchX = 2800f, totalWidth = 4000, dividerWidth = 6)
        assertTrue(sm.isDragging)
        assertEquals(0.54f, sm.committedRatio, 0.0001f)
        assertTrue(preview.leftPercent > 65)

        assertFalse(sm.finishDrag(commit = false))
        assertEquals(0.54f, sm.committedRatio, 0.0001f)

        sm.startDrag(touchX = 1600f, totalWidth = 4000, dividerWidth = 6)
        assertTrue(sm.finishDrag(commit = true))
        assertEquals(0.40f, sm.committedRatio, 0.001f)

        assertTrue(sm.resetToHalf())
        assertEquals(0.50f, sm.committedRatio, 0.0001f)
    }

    @Test
    fun rightPlayerGeometryStacksTopToBottomWithoutOverlap() {
        val col = SplitRightPlayerGeometry.compute(paneWidth = 1800, paneHeight = 1600, density = 3.75f)
        assertNotNull(col)
        col!!
        assertTrue(col.titleTop >= 0)
        assertTrue(col.subtitleTop >= col.titleTop + col.titleLineHeight)
        assertTrue(col.coverTop >= col.subtitleTop + col.subtitleLineHeight)
        assertTrue(col.controlsTop >= col.coverTop + col.coverSize)
        assertTrue(col.controlsTop + col.controlsHeight <= col.paneHeight)
    }
}
