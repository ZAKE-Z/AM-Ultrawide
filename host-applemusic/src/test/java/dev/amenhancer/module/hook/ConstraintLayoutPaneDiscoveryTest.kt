package dev.amenhancer.module.hook

import dev.amenhancer.module.hook.ConstraintLayoutPane.FieldWrite
import org.junit.Assert.assertEquals
import org.junit.Test

class ConstraintLayoutPaneDiscoveryTest {
    @Test
    fun resolvesShiftedR8NamesForConstraintLayout21() {
        val writes = listOf(
            FieldWrite("z0", "int"),      // guideBegin
            FieldWrite("z1", "int"),      // guideEnd
            FieldWrite("z2", "float"),    // guidePercent
            FieldWrite("z3", "boolean"),  // guidelineUseRtl (CL 2.1+)
            FieldWrite("k0", "int"),      // leftToLeft
            FieldWrite("k1", "int"),      // leftToRight
            FieldWrite("k2", "int"),      // rightToLeft
            FieldWrite("k3", "int"),      // rightToRight
            FieldWrite("k4", "int"),      // topToTop
            FieldWrite("k5", "int"),      // topToBottom
            FieldWrite("k6", "int"),      // bottomToTop
            FieldWrite("k7", "int"),      // bottomToBottom
            FieldWrite("k8", "int"),      // baselineToBaseline
            FieldWrite("k9", "int"),      // baselineToTop
            FieldWrite("k10", "int"),     // baselineToBottom
            FieldWrite("k11", "int"),     // circleConstraint
            FieldWrite("k12", "int"),     // circleRadius
            FieldWrite("k13", "float"),   // circleAngle
            FieldWrite("r0", "int"),      // startToEnd
            FieldWrite("r1", "int"),      // startToStart
            FieldWrite("r2", "int"),      // endToStart
            FieldWrite("r3", "int"),      // endToEnd
            FieldWrite("g0", "int"),
            FieldWrite("g1", "int"),
            FieldWrite("g2", "int"),
            FieldWrite("g3", "int"),
            FieldWrite("g4", "int"),
            FieldWrite("g5", "int"),
            FieldWrite("g6", "int"),
            FieldWrite("b0", "float"),    // horizontalBias
            FieldWrite("b1", "float"),    // verticalBias
            FieldWrite("s0", "java.lang.String"), // dimensionRatio
            FieldWrite("w0", "float"),    // horizontalWeight
            FieldWrite("w1", "float"),    // verticalWeight
            FieldWrite("c0", "int"),      // horizontalChainStyle
            FieldWrite("c1", "int"),      // verticalChainStyle
            FieldWrite("c2", "int"),      // matchConstraintDefaultWidth
            FieldWrite("c3", "int"),      // matchConstraintDefaultHeight
            FieldWrite("c4", "int"),      // matchConstraintMinWidth
            FieldWrite("c5", "int"),      // matchConstraintMinHeight
            FieldWrite("c6", "int"),      // matchConstraintMaxWidth
            FieldWrite("c7", "int"),      // matchConstraintMaxHeight
            FieldWrite("p0", "float"),    // matchConstraintPercentWidth
            FieldWrite("p1", "float"),    // matchConstraintPercentHeight
            FieldWrite("e0", "int"),      // editorAbsoluteX
            FieldWrite("e1", "int"),      // editorAbsoluteY
            FieldWrite("e2", "int"),      // orientation
            FieldWrite("f0", "boolean"),  // constrainedWidth
            FieldWrite("f1", "boolean"),  // constrainedHeight
        )

        val map = ConstraintLayoutPane.parseFieldMapFromOrderedWrites(writes)
        assertEquals("z0", map["guideBegin"])
        assertEquals("z1", map["guideEnd"])
        assertEquals("z2", map["guidePercent"])
        assertEquals("k0", map["leftToLeft"])
        assertEquals("k4", map["topToTop"])
        assertEquals("k7", map["bottomToBottom"])
        assertEquals("r0", map["startToEnd"])
        assertEquals("r1", map["startToStart"])
        assertEquals("r2", map["endToStart"])
        assertEquals("r3", map["endToEnd"])
        assertEquals("s0", map["dimensionRatio"])
        assertEquals("c2", map["matchConstraintDefaultWidth"])
        assertEquals("c4", map["matchConstraintMinWidth"])
        assertEquals("c6", map["matchConstraintMaxWidth"])
        assertEquals("p1", map["matchConstraintPercentHeight"])
        assertEquals("e2", map["orientation"])
        assertEquals("f0", map["constrainedWidth"])
    }

    @Test
    fun carDpiNormalizationBounds() {
        assertEquals(600, CarDpiHook.normalizeCarDpi(600))
        assertEquals(420, CarDpiHook.normalizeCarDpi(420))
        assertEquals(CarDpiHook.DEFAULT_CAR_DPI, CarDpiHook.normalizeCarDpi(50))
        assertEquals(CarDpiHook.DEFAULT_CAR_DPI, CarDpiHook.normalizeCarDpi(2000))
    }
}
