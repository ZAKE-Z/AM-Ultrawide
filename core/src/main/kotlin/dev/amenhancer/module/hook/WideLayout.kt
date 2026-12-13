package dev.amenhancer.module.hook

data class WideLayout(
    val browsePercent: Int = 0,
    val songPercent: Int = 58,
    val gapPercent: Int = 2,
    val leftPercent: Int = 3,
) {
    val leftFraction: Float
        get() = if (leftPercent == 3) TabletArtworkLayoutPolicy.OUTER_EDGE_GAP_FRACTION else leftPercent / 100f

    val songFraction: Float
        get() = if (songPercent == 58) 1036f / 1800f else songPercent / 100f

    fun normalized() = WideLayout(
        browsePercent.takeIf { it in 50..72 } ?: 0,
        songPercent.coerceIn(50, 68),
        gapPercent.coerceIn(0, 8),
        leftPercent.coerceIn(0, 10),
    )
}
