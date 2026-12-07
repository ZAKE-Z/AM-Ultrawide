package dev.amenhancer.module.hook.splitscreen

import kotlin.math.min
import kotlin.math.roundToInt

internal data class SplitRightPlayerColumn(
    val paneWidth: Int,
    val paneHeight: Int,
    val contentLeft: Int,
    val contentWidth: Int,
    val titleTop: Int,
    val subtitleTop: Int,
    val titleLineHeight: Int,
    val subtitleLineHeight: Int,
    val titleFontPx: Float,
    val subtitleFontPx: Float,
    val coverLeft: Int,
    val coverTop: Int,
    val coverSize: Int,
    val controlsTop: Int,
    val controlsHeight: Int,
    val progressHeight: Int,
    val mediaTopInControls: Int,
    val mediaHeight: Int,
    val transportButtonSize: Int,
)

internal object SplitRightPlayerGeometry {

    fun compute(paneWidth: Int, paneHeight: Int, density: Float): SplitRightPlayerColumn? {
        if (paneWidth <= 0 || paneHeight <= 0 || !density.isFinite() || density <= 0f) return null

        val dp = { v: Float -> v * density }
        val hPad = (paneWidth * 0.08f).coerceIn(dp(16f), dp(40f))
        val vPad = (paneHeight * 0.04f).coerceIn(dp(12f), dp(28f))

        val maxContentWidth = (paneWidth - 2f * hPad).coerceAtLeast(dp(140f))
        val contentWidth = min(maxContentWidth, paneHeight * 0.68f).coerceAtLeast(1f)
        val contentLeft = ((paneWidth - contentWidth) * 0.5f).coerceAtLeast(0f)

        val titleFontPx = (paneHeight * 0.036f).coerceIn(dp(17f), dp(28f))
        val subtitleFontPx = (titleFontPx * 0.78f).coerceAtLeast(dp(13f))
        val titleLineHeight = (titleFontPx * 1.28f).roundToInt().coerceAtLeast(1)
        val subtitleLineHeight = (subtitleFontPx * 1.28f).roundToInt().coerceAtLeast(1)
        val titleToSubtitleGap = dp(2f).roundToInt()
        val metadataBlockHeight = titleLineHeight + titleToSubtitleGap + subtitleLineHeight

        val rowGap = (paneHeight * 0.028f).coerceIn(dp(10f), dp(22f)).roundToInt()
        val progressHeight = (paneHeight * 0.105f).coerceIn(dp(44f), dp(68f)).roundToInt()
        val mediaHeight = (paneHeight * 0.120f).coerceIn(dp(48f), dp(80f)).roundToInt()
        val transportButtonSize = min(mediaHeight.toFloat(), contentWidth * 0.24f)
            .coerceAtLeast(dp(36f))
            .roundToInt()

        val fixedStackHeight = metadataBlockHeight + progressHeight + mediaHeight + rowGap * 3
        val availableForCover = (paneHeight - 2f * vPad - fixedStackHeight).coerceAtLeast(dp(110f))
        val coverSize = min(contentWidth, availableForCover).roundToInt().coerceAtLeast(1)

        val totalStackHeight = metadataBlockHeight + coverSize + progressHeight + mediaHeight + rowGap * 3
        val stackTop = ((paneHeight - totalStackHeight) / 2).coerceAtLeast(vPad.roundToInt())

        val titleTop = stackTop
        val subtitleTop = titleTop + titleLineHeight + titleToSubtitleGap
        val coverTop = subtitleTop + subtitleLineHeight + rowGap
        val coverLeft = ((paneWidth - coverSize) * 0.5f).roundToInt().coerceAtLeast(0)
        val controlsTop = coverTop + coverSize + rowGap
        val mediaTopInControls = progressHeight + rowGap
        val rippleBottomPad = dp(24f).roundToInt()
        val maxControlsHeight = (paneHeight - controlsTop).coerceAtLeast(mediaTopInControls + mediaHeight)
        val controlsHeight = min(mediaTopInControls + mediaHeight + rippleBottomPad, maxControlsHeight)

        return SplitRightPlayerColumn(
            paneWidth = paneWidth,
            paneHeight = paneHeight,
            contentLeft = contentLeft.roundToInt(),
            contentWidth = contentWidth.roundToInt(),
            titleTop = titleTop,
            subtitleTop = subtitleTop,
            titleLineHeight = titleLineHeight,
            subtitleLineHeight = subtitleLineHeight,
            titleFontPx = titleFontPx,
            subtitleFontPx = subtitleFontPx,
            coverLeft = coverLeft,
            coverTop = coverTop,
            coverSize = coverSize,
            controlsTop = controlsTop,
            controlsHeight = controlsHeight,
            progressHeight = progressHeight,
            mediaTopInControls = mediaTopInControls,
            mediaHeight = mediaHeight,
            transportButtonSize = transportButtonSize,
        )
    }
}
