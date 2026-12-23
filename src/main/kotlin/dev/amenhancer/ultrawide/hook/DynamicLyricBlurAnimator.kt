package dev.amenhancer.ultrawide.hook

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.TextView
import dev.amenhancer.ultrawide.ModuleConstants
import java.util.IdentityHashMap
import kotlin.math.abs

/**
 * Version-agnostic iOS-style bidirectional lyric blur & smooth focus animation for Android 12+.
 *
 * Uses only public Android framework APIs ([RenderEffect], [ViewTreeObserver], [View.OnTouchListener]),
 * making it completely resilient to Apple Music app updates.
 */
internal class DynamicLyricBlurAnimator(
    private val recycler: ViewGroup,
) : AutoCloseable, ViewTreeObserver.OnPreDrawListener {

    private data class RowAnim(
        var startRadius: Float,
        var targetRadius: Float,
        var startTimeMs: Long,
        var durationMs: Long,
        var lastQuantized: Int = -1,
    ) {
        fun currentValue(nowMs: Long): Float =
            LyricFocusBlurPolicy.interpolate(startRadius, targetRadius, nowMs - startTimeMs, durationMs)

        fun retarget(nextTarget: Float, nowMs: Long, duration: Long) {
            if (abs(nextTarget - targetRadius) < 0.25f) return
            val current = currentValue(nowMs)
            startRadius = current
            targetRadius = nextTarget
            startTimeMs = nowMs
            durationMs = duration
        }

        fun isRunning(nowMs: Long): Boolean =
            abs(targetRadius - startRadius) >= 0.25f && (nowMs - startTimeMs) < durationMs
    }

    private val rowAnims = IdentityHashMap<View, RowAnim>()
    private val savedClipChildren = IdentityHashMap<ViewGroup, Boolean>()
    private val savedClipToPadding = IdentityHashMap<ViewGroup, Boolean>()
    private val lyricTextIds: Set<Int> = listOf("song_lyrics_line", "song_lyrics_word").mapNotNull { name ->
        recycler.resources.getIdentifier(name, "id", ModuleConstants.TARGET_PACKAGE).takeIf { it != 0 }
    }.toSet()

    private var anchorY: Float = -1f
    private var pointerDown: Boolean = false
    private var lastTouchOrFlingMs: Long = 0L
    private var lastFirstRowTop: Int = Int.MIN_VALUE
    private var animScheduled: Boolean = false
    private var closed: Boolean = false

    private val frameRunnable = Runnable {
        animScheduled = false
        if (!closed) recycler.invalidate()
    }

    private val settleRunnable = Runnable {
        if (!closed) recycler.invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    private val touchObserver = View.OnTouchListener { _, event ->
        if (!closed) {
            val now = SystemClock.uptimeMillis()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    pointerDown = true
                    lastTouchOrFlingMs = now
                    recycler.removeCallbacks(settleRunnable)
                    recycler.invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    pointerDown = false
                    lastTouchOrFlingMs = now
                    recycler.removeCallbacks(settleRunnable)
                    recycler.postDelayed(settleRunnable, LyricFocusBlurPolicy.SCROLL_SETTLE_DELAY_MS + 40L)
                    recycler.invalidate()
                }
            }
        }
        false
    }

    fun start() {
        if (closed || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        recycler.setOnTouchListener(touchObserver)
        recycler.viewTreeObserver.addOnPreDrawListener(this)
        recycler.invalidate()
    }

    fun setAnchorY(offsetPx: Int) {
        if (offsetPx > 0) {
            anchorY = offsetPx.toFloat()
            if (!closed) recycler.invalidate()
        }
    }

    fun onRowDetached(row: View) {
        rowAnims.remove(row)
        clearEffect(row)
    }

    override fun onPreDraw(): Boolean {
        if (closed || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val height = recycler.height
        if (height <= 0 || recycler.childCount == 0) return true

        val now = SystemClock.uptimeMillis()
        val visibleRows = ArrayList<View>(recycler.childCount)
        for (i in 0 until recycler.childCount) {
            val child = recycler.getChildAt(i)
            if (child.visibility == View.VISIBLE && child.height > 0 && child.width > 0) {
                visibleRows += child
            }
        }
        if (visibleRows.isEmpty()) return true
        visibleRows.sortBy { it.top }

        // Detect ongoing fling scroll after finger lift so blur stays clear until list settles
        val firstTop = visibleRows.first().top
        if (!pointerDown && lastTouchOrFlingMs > 0L && lastFirstRowTop != Int.MIN_VALUE) {
            val moved = abs(firstTop - lastFirstRowTop)
            if (moved >= 4 && now - lastTouchOrFlingMs < LyricFocusBlurPolicy.SCROLL_SETTLE_DELAY_MS + 500L) {
                lastTouchOrFlingMs = now
                recycler.removeCallbacks(settleRunnable)
                recycler.postDelayed(settleRunnable, LyricFocusBlurPolicy.SCROLL_SETTLE_DELAY_MS + 40L)
            }
        }
        lastFirstRowTop = firstTop

        val userScrolling = pointerDown ||
            (lastTouchOrFlingMs > 0L && (now - lastTouchOrFlingMs) < LyricFocusBlurPolicy.SCROLL_SETTLE_DELAY_MS)

        // Build visual activity signals for visible lyric rows
        val signals = ArrayList<LyricFocusBlurPolicy.RowSignal>(visibleRows.size)
        val lyricRowIndices = HashMap<Int, Int>(visibleRows.size)
        var lyricOrdinal = 0
        for (i in visibleRows.indices) {
            val row = visibleRows[i]
            val metrics = inspectRow(row)
            if (metrics.hasLyricText) {
                val top = row.top + row.translationY
                val bottom = row.bottom + row.translationY
                signals += LyricFocusBlurPolicy.RowSignal(
                    index = lyricOrdinal,
                    topPx = top,
                    bottomPx = bottom,
                    maxScale = metrics.maxScale,
                    effectiveAlpha = metrics.effectiveAlpha,
                )
                lyricRowIndices[i] = lyricOrdinal
                lyricOrdinal++
            }
        }

        val resolvedAnchor = if (anchorY > 0f) anchorY else height * 0.28f
        val activeIndices = LyricFocusBlurPolicy.selectActiveIndices(signals, resolvedAnchor)

        // Prune detached rows
        val liveSet = visibleRows.toHashSet()
        val stale = rowAnims.keys.filterNot(liveSet::contains)
        for (old in stale) {
            rowAnims.remove(old)
            clearEffect(old)
        }

        val duration = if (userScrolling) {
            LyricFocusBlurPolicy.SCROLL_CLEAR_MS
        } else {
            LyricFocusBlurPolicy.FOCUS_TRANSITION_MS
        }
        val viewportHeight = (height - recycler.paddingTop - recycler.paddingBottom).coerceAtLeast(1).toFloat()
        var anyRunning = false
        var anyBlurred = false

        for (i in visibleRows.indices) {
            val row = visibleRows[i]
            val ordinal = lyricRowIndices[i]
            val target = if (ordinal == null) {
                0f
            } else {
                val centerY = (row.top + row.bottom) * 0.5f + row.translationY - recycler.paddingTop
                LyricFocusBlurPolicy.targetRadius(
                    rowIndex = ordinal,
                    activeIndices = activeIndices,
                    rowCenterY = centerY,
                    viewportHeight = viewportHeight,
                    userScrolling = userScrolling,
                )
            }
            val anim = rowAnims.getOrPut(row) {
                RowAnim(
                    startRadius = target,
                    targetRadius = target,
                    startTimeMs = now,
                    durationMs = 0L,
                )
            }
            anim.retarget(target, now, duration)
            val currentRadius = anim.currentValue(now)
            val quantized = LyricFocusBlurPolicy.quantize(currentRadius)
            if (quantized > 0) {
                anyBlurred = true
                disableClipping(row)
            }
            if (anim.lastQuantized != quantized) {
                anim.lastQuantized = quantized
                applyBlurEffect(row, quantized)
            }
            if (anim.isRunning(now)) anyRunning = true
        }

        if (anyBlurred) {
            disableClipping(recycler)
        }
        if (anyRunning && !animScheduled) {
            animScheduled = true
            recycler.postOnAnimation(frameRunnable)
        }
        return true
    }

    private data class RowInspection(
        val hasLyricText: Boolean,
        val maxScale: Float,
        val effectiveAlpha: Float,
    )

    private fun inspectRow(row: View): RowInspection {
        var hasText = false
        var maxScale = maxOf(row.scaleX, row.scaleY)
        var maxAlpha = 0f

        fun walk(view: View, ancestorAlpha: Float, depth: Int) {
            if (view.visibility != View.VISIBLE || depth > 5) return
            val combinedAlpha = ancestorAlpha * view.alpha
            val s = maxOf(view.scaleX, view.scaleY)
            if (s > maxScale) maxScale = s
            if (view is TextView && (lyricTextIds.isEmpty() || view.id in lyricTextIds)) {
                if (!view.text.isNullOrBlank()) {
                    hasText = true
                    val textAlpha = (Color.alpha(view.currentTextColor) / 255f) * combinedAlpha
                    if (textAlpha > maxAlpha) maxAlpha = textAlpha
                }
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    walk(view.getChildAt(i), combinedAlpha, depth + 1)
                }
            }
        }
        walk(row, 1f, 0)
        return RowInspection(
            hasLyricText = hasText,
            maxScale = maxScale,
            effectiveAlpha = if (hasText) maxAlpha else row.alpha,
        )
    }

    private fun disableClipping(view: View) {
        val group = view as? ViewGroup ?: return
        if (group.clipChildren) {
            savedClipChildren.putIfAbsent(group, true)
            group.clipChildren = false
        }
        if (group.clipToPadding) {
            savedClipToPadding.putIfAbsent(group, true)
            group.clipToPadding = false
        }
    }

    private fun applyBlurEffect(view: View, radiusPx: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (radiusPx <= 0) {
            view.setRenderEffect(null)
        } else {
            view.setRenderEffect(cachedEffect(radiusPx))
        }
    }

    private fun clearEffect(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            view.setRenderEffect(null)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        recycler.removeCallbacks(frameRunnable)
        recycler.removeCallbacks(settleRunnable)
        recycler.setOnTouchListener(null)
        val tree = recycler.viewTreeObserver
        if (tree.isAlive) tree.removeOnPreDrawListener(this)
        rowAnims.keys.toList().forEach(::clearEffect)
        rowAnims.clear()
        savedClipChildren.forEach { (group, wasClip) -> group.clipChildren = wasClip }
        savedClipToPadding.forEach { (group, wasClip) -> group.clipToPadding = wasClip }
        savedClipChildren.clear()
        savedClipToPadding.clear()
    }

    companion object {
        private val effectCache = HashMap<Int, RenderEffect>()

        private fun cachedEffect(radiusPx: Int): RenderEffect {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                error("RenderEffect requires Android 12+")
            }
            return effectCache.getOrPut(radiusPx) {
                val r = radiusPx.toFloat()
                RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP)
            }
        }
    }
}
