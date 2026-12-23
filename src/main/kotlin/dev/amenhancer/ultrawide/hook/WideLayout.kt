package dev.amenhancer.ultrawide.hook

data class WideLayout(
    val browsePercent: Int = 0,
    val songPercent: Int = 58,
    val gapPercent: Int = 4,
    val leftPercent: Int = 3,
    val titleOffsetPercent: Int = 4,
    /** Lyrics sync offset in milliseconds: negative = delay lyrics, positive = advance lyrics. */
    val lyricsOffsetMs: Int = 0,
    /** Half-percent (-16..+16 => -8.0%..+8.0% of height) offsets relative to the tuned baseline (0 = default). */
    val controlsTopEdgeSteps: Int = 0,
    val controlsBottomEdgeSteps: Int = 0,
    val controlsGapProgressMediaSteps: Int = 0,
    val controlsGapMediaModeSteps: Int = 0,
    val controlsGapModeSwitchSteps: Int = 0,
) {
    val leftFraction: Float
        get() = if (leftPercent == 3) TabletArtworkLayoutPolicy.OUTER_EDGE_GAP_FRACTION else leftPercent / 100f

    val songFraction: Float
        get() = if (songPercent == 58) 1036f / 1800f else songPercent / 100f

    fun normalized() = WideLayout(
        browsePercent = browsePercent.takeIf { it in 50..72 } ?: 0,
        songPercent = songPercent.coerceIn(50, 68),
        gapPercent = gapPercent.coerceIn(0, 8),
        leftPercent = leftPercent.coerceIn(0, 10),
        titleOffsetPercent = titleOffsetPercent.coerceIn(0, 12),
        lyricsOffsetMs = lyricsOffsetMs.coerceIn(MIN_LYRICS_OFFSET_MS, MAX_LYRICS_OFFSET_MS),
        controlsTopEdgeSteps = controlsTopEdgeSteps.coerceIn(MIN_VERTICAL_STEPS, MAX_VERTICAL_STEPS),
        controlsBottomEdgeSteps = controlsBottomEdgeSteps.coerceIn(MIN_VERTICAL_STEPS, MAX_VERTICAL_STEPS),
        controlsGapProgressMediaSteps = controlsGapProgressMediaSteps.coerceIn(MIN_VERTICAL_STEPS, MAX_VERTICAL_STEPS),
        controlsGapMediaModeSteps = controlsGapMediaModeSteps.coerceIn(MIN_VERTICAL_STEPS, MAX_VERTICAL_STEPS),
        controlsGapModeSwitchSteps = controlsGapModeSwitchSteps.coerceIn(MIN_VERTICAL_STEPS, MAX_VERTICAL_STEPS),
    )

    companion object {
        const val MIN_LYRICS_OFFSET_MS = -3000
        const val MAX_LYRICS_OFFSET_MS = 3000
        const val LYRICS_OFFSET_STEP_MS = 50
        const val MIN_VERTICAL_STEPS = -16
        const val MAX_VERTICAL_STEPS = 16
        /** Each step equals 0.5% of viewport height. */
        const val VERTICAL_STEP_FRACTION = 0.005f
    }
}
