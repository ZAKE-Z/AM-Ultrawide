package dev.amenhancer.ultrawide.hook.splitscreen

import android.graphics.Path
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.amenhancer.ultrawide.hook.ConstraintLayoutPane
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Formats the right split-screen pane (`player_sheet_container`) into a clean centered vertical
 * Now Playing column:
 *   Title (centered) -> Artist (centered) -> Square Cover (locked at paused scale, tap to expand)
 *   -> Progress Bar -> 3 Transport Buttons
 *
 * Cleanly restores every mutated layout/visibility/listener property on [close] so the unified
 * 3-column fullscreen player (`FragmentTabletDualPaneSession`) takes over seamlessly.
 */
internal class SplitRightPlayerLayout(
    private val sheet: View,
    private val targetPackage: String,
    private val onCoverClick: () -> Unit,
) : AutoCloseable {

    private data class SavedViewState(
        val visibility: Int,
        val alpha: Float,
        val clickable: Boolean,
        val width: Int,
        val height: Int,
        val leftMargin: Int,
        val topMargin: Int,
        val rightMargin: Int,
        val bottomMargin: Int,
        val marginStart: Int,
        val marginEnd: Int,
        val padLeft: Int,
        val padTop: Int,
        val padRight: Int,
        val padBottom: Int,
        val constraints: Map<String, Any?>,
    )

    private val idCache = HashMap<String, Int>()
    private val savedStates = IdentityHashMap<View, SavedViewState>()
    private val clickBoundViews = IdentityHashMap<View, Boolean>()
    private var lastWidth = -1
    private var lastHeight = -1
    private var lastColumnRef: ViewGroup? = null
    private var cachedSheetCornerRadius: Float? = null
    private var lastSquaredBgWidth = -1
    private var lastSquaredBgHeight = -1
    private var bgRadiusField: Field? = null
    private var bgPathField: Field? = null
    private var motionRadiusProvider: Any? = null
    private var bgDrawablesSquared = false
    private var pausedCoverScale = DEFAULT_PAUSED_COVER_SCALE
    private var pausedCoverScaleCaptured = false

    private val coverClickListener = View.OnClickListener {
        onCoverClick()
    }

    fun apply(paneWidth: Int, paneHeight: Int, force: Boolean = false) {
        if (paneWidth <= 0 || paneHeight <= 0) return

        stripTopInsetsAndRoundedCorners()
        suppressExactUnwantedControls(sheet)

        val column = findSongColumn(sheet) ?: return
        val density = sheet.resources.displayMetrics.density
        val geometry = SplitRightPlayerGeometry.compute(paneWidth, paneHeight, density) ?: return

        val needsLayout = force || paneWidth != lastWidth || paneHeight != lastHeight || column !== lastColumnRef
        lastWidth = paneWidth
        lastHeight = paneHeight
        lastColumnRef = column

        captureStateIfNeeded(column)
        column.clipChildren = false
        column.clipToPadding = false
        if (column.paddingTop != 0 || column.paddingBottom != 0 || column.paddingLeft != 0 || column.paddingRight != 0) {
            column.setPadding(0, 0, 0, 0)
        }
        (column.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
            if (lp.topMargin != 0) {
                lp.topMargin = 0
                column.layoutParams = lp
            }
        }

        val colOriginX = originXRelativeToSheet(column)
        val colOriginY = originYRelativeToSheet(column)
        val contentLeft = (geometry.contentLeft - colOriginX).coerceAtLeast(0)

        // 1. Centered Track Title (above cover)
        (find(column, "title") as? TextView)?.let { title ->
            placeInConstraintParent(
                view = title,
                x = contentLeft,
                y = (geometry.titleTop - colOriginY).coerceAtLeast(0),
                width = geometry.contentWidth,
                height = geometry.titleLineHeight,
            )
            title.visibility = View.VISIBLE
            if (title.alpha < 0.99f) title.alpha = 1f
            title.includeFontPadding = false
            title.minimumHeight = 0
            title.setPadding(0, 0, 0, 0)
            title.gravity = Gravity.CENTER
            title.textAlignment = View.TEXT_ALIGNMENT_CENTER
            title.isSingleLine = true
            title.ellipsize = TextUtils.TruncateAt.END
            title.setTextSize(TypedValue.COMPLEX_UNIT_PX, geometry.titleFontPx)
        }

        // 2. Centered Artist Subtitle (right below title, above cover)
        (find(column, "subtitle") as? TextView)?.let { subtitle ->
            placeInConstraintParent(
                view = subtitle,
                x = contentLeft,
                y = (geometry.subtitleTop - colOriginY).coerceAtLeast(0),
                width = geometry.contentWidth,
                height = geometry.subtitleLineHeight,
            )
            subtitle.visibility = View.VISIBLE
            if (subtitle.alpha < 0.99f) subtitle.alpha = 1f
            subtitle.includeFontPadding = false
            subtitle.minimumHeight = 0
            subtitle.setPadding(0, 0, 0, 0)
            subtitle.gravity = Gravity.CENTER
            subtitle.textAlignment = View.TEXT_ALIGNMENT_CENTER
            subtitle.isSingleLine = true
            subtitle.ellipsize = TextUtils.TruncateAt.END
            subtitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, geometry.subtitleFontPx)
        }

        // 3. Square Album Cover (locked at paused size, tap to slide up fullscreen player)
        find(column, "artwork_container")?.let { artwork ->
            placeInConstraintParent(
                view = artwork,
                x = (geometry.coverLeft - colOriginX).coerceAtLeast(0),
                y = (geometry.coverTop - colOriginY).coerceAtLeast(0),
                width = geometry.coverSize,
                height = geometry.coverSize,
                clearDimensionRatio = true,
            )
            artwork.visibility = View.VISIBLE
            if (artwork.alpha < 0.99f) artwork.alpha = 1f
            bindCoverClick(artwork)

            find(artwork, "fullplayerSongImage")?.let { card ->
                captureStateIfNeeded(card)
                card.animate().cancel()
                val clp = card.layoutParams
                if (clp != null &&
                    (clp.width != ViewGroup.LayoutParams.MATCH_PARENT || clp.height != ViewGroup.LayoutParams.MATCH_PARENT)
                ) {
                    clp.width = ViewGroup.LayoutParams.MATCH_PARENT
                    clp.height = ViewGroup.LayoutParams.MATCH_PARENT
                    card.layoutParams = clp
                }
                if (!pausedCoverScaleCaptured) {
                    val nativeScale = card.scaleX
                    if (nativeScale in 0.65f..0.92f) {
                        pausedCoverScale = nativeScale
                        pausedCoverScaleCaptured = true
                    }
                }
                val half = geometry.coverSize * 0.5f
                if (card.pivotX != half) card.pivotX = half
                if (card.pivotY != half) card.pivotY = half
                if (card.scaleX != pausedCoverScale) card.scaleX = pausedCoverScale
                if (card.scaleY != pausedCoverScale) card.scaleY = pausedCoverScale
                card.visibility = View.VISIBLE
                if (card.alpha < 0.99f) card.alpha = 1f
                bindCoverClick(card)
            }
            find(artwork, "artwork_image")?.let { img ->
                captureStateIfNeeded(img)
                val ilp = img.layoutParams
                if (ilp != null &&
                    (ilp.width != ViewGroup.LayoutParams.MATCH_PARENT || ilp.height != ViewGroup.LayoutParams.MATCH_PARENT)
                ) {
                    ilp.width = ViewGroup.LayoutParams.MATCH_PARENT
                    ilp.height = ViewGroup.LayoutParams.MATCH_PARENT
                    img.layoutParams = ilp
                }
                img.visibility = View.VISIBLE
                if (img.alpha < 0.99f) img.alpha = 1f
                bindCoverClick(img)
            }
        }

        // 4 & 5. Progress bar + 3 transport buttons inside player_controls (below cover)
        val controls = find(column, "player_controls") as? ViewGroup
        if (controls != null) {
            val ctrlTop = (geometry.controlsTop - colOriginY).coerceAtLeast(0)
            placeInConstraintParent(
                view = controls,
                x = contentLeft,
                y = ctrlTop,
                width = geometry.contentWidth,
                height = geometry.controlsHeight,
            )
            controls.visibility = View.VISIBLE
            if (controls.alpha < 0.99f) controls.alpha = 1f
            controls.setPadding(0, 0, 0, 0)
            controls.clipChildren = false
            controls.clipToPadding = false

            val trackHeight = (24f * density).roundToInt().coerceAtLeast(16)
            val labelGap = (4f * density).roundToInt()
            val labelHeight = (geometry.progressHeight - trackHeight - labelGap).coerceAtLeast((16f * density).roundToInt())

            listOf("seek_bar_controls", "live_radio_container")
                .mapNotNull { find(controls, it) }
                .forEach { seekRow ->
                    placeInConstraintParent(seekRow, 0, 0, geometry.contentWidth, geometry.progressHeight)
                    seekRow.setPadding(0, 0, 0, 0)
                    if (seekRow is LinearLayout) {
                        seekRow.orientation = LinearLayout.VERTICAL
                        seekRow.gravity = Gravity.TOP or Gravity.START
                    }
                    find(seekRow, "progress")?.let { track ->
                        captureStateIfNeeded(track)
                        val tlp = track.layoutParams as? ViewGroup.MarginLayoutParams
                        if (tlp != null && (tlp.width != geometry.contentWidth || tlp.height != trackHeight)) {
                            tlp.width = geometry.contentWidth
                            tlp.height = trackHeight
                            tlp.topMargin = 0
                            tlp.bottomMargin = 0
                            track.layoutParams = tlp
                        }
                        track.minimumHeight = 0
                        track.setPadding(0, 0, 0, 0)
                    }
                    val timeLabels = listOf("current_time_progress", "total_time_progress")
                        .mapNotNull { find(seekRow, it) as? TextView }
                    (timeLabels.firstOrNull()?.parent as? ViewGroup)
                        ?.takeIf { it.parent === seekRow }
                        ?.let { labelsRow ->
                            captureStateIfNeeded(labelsRow)
                            val llp = labelsRow.layoutParams as? ViewGroup.MarginLayoutParams
                            if (llp != null && (llp.width != geometry.contentWidth || llp.height != labelHeight || llp.topMargin != labelGap)) {
                                llp.width = geometry.contentWidth
                                llp.height = labelHeight
                                llp.topMargin = labelGap
                                llp.bottomMargin = 0
                                labelsRow.layoutParams = llp
                            }
                            labelsRow.setPadding(0, 0, 0, 0)
                            labelsRow.clipChildren = false
                            labelsRow.clipToPadding = false
                        }
                    timeLabels.forEach { label ->
                        label.visibility = View.VISIBLE
                        if (label.alpha < 0.99f) label.alpha = 1f
                    }
                }

            val btnSize = geometry.transportButtonSize
            val btnY = geometry.mediaTopInControls + ((geometry.mediaHeight - btnSize) / 2).coerceAtLeast(0)
            val transportNames = listOf("previous_rewind", "play_pause", "next_fast_forward")
            transportNames.forEachIndexed { idx, name ->
                find(controls, name)?.let { btn ->
                    val bx = when (idx) {
                        0 -> (geometry.contentWidth * 0.08f).roundToInt()
                        1 -> (geometry.contentWidth - btnSize) / 2
                        else -> (geometry.contentWidth * 0.92f).roundToInt() - btnSize
                    }.coerceIn(0, (geometry.contentWidth - btnSize).coerceAtLeast(0))
                    placeInConstraintParent(btn, bx, btnY, btnSize, btnSize)
                    btn.visibility = View.VISIBLE
                    if (btn.alpha < 0.99f) btn.alpha = 1f
                    val iconPad = (btnSize * 0.07f).roundToInt()
                    btn.setPadding(iconPad, iconPad, iconPad, iconPad)
                    (btn as? ImageView)?.scaleType = ImageView.ScaleType.FIT_CENTER
                }
            }
        }

        if (needsLayout) {
            column.requestLayout()
        }
    }

    private fun bindCoverClick(view: View) {
        if (clickBoundViews[view] == true) return
        clickBoundViews[view] = true
        view.isClickable = true
        view.setOnClickListener(coverClickListener)
    }

    fun currentTitleText(): String? =
        (find(sheet, "title") as? TextView)?.text?.toString()

    private fun stripTopInsetsAndRoundedCorners() {
        runCatching {
            val playerRoot = find(sheet, "player_root")
            val playerRootParent = playerRoot?.parent as? View
            val fragmentsHost = find(sheet, "player_fragments_host")

            val hosts = listOfNotNull(
                sheet,
                playerRootParent?.takeIf { it !== sheet },
                playerRoot,
                fragmentsHost,
            )
            for (host in hosts) {
                captureStateIfNeeded(host)
                if (host === fragmentsHost && host is ViewGroup) {
                    host.clipChildren = false
                    host.clipToPadding = false
                }
                if (host.paddingTop != 0) {
                    host.setPadding(host.paddingLeft, 0, host.paddingRight, host.paddingBottom)
                }
                if (host !== sheet) {
                    (host.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                        if (lp.topMargin != 0) {
                            lp.topMargin = 0
                            host.layoutParams = lp
                        }
                    }
                }
            }

            val expectedRadius = cachedSheetCornerRadius ?: run {
                val resId = sheet.resources.getIdentifier("player_sheet_corner_radius", "dimen", targetPackage)
                val px = if (resId != 0) runCatching { sheet.resources.getDimension(resId) }.getOrDefault(0f) else 0f
                cachedSheetCornerRadius = px
                px
            }
            val bg = find(sheet, "background_layers")
            if (bg != null) {
                if (bgRadiusField == null && expectedRadius > 0.5f) {
                    bgRadiusField = findFloatFieldMatching(bg, expectedRadius)
                }
                bgRadiusField?.let { f ->
                    if (f.getFloat(bg) != 0f) {
                        f.setFloat(bg, 0f)
                        lastSquaredBgWidth = -1
                    }
                }
                if (bgPathField == null) {
                    bgPathField = bg.javaClass.declaredFields.firstOrNull { f ->
                        !Modifier.isStatic(f.modifiers) && f.type == Path::class.java
                    }?.apply { isAccessible = true }
                }
                if (bg.width > 0 && bg.height > 0 && (bg.width != lastSquaredBgWidth || bg.height != lastSquaredBgHeight)) {
                    bgPathField?.let { pf ->
                        val rectPath = Path().apply {
                            addRect(0f, 0f, bg.width.toFloat(), bg.height.toFloat(), Path.Direction.CW)
                        }
                        pf.set(bg, rectPath)
                        lastSquaredBgWidth = bg.width
                        lastSquaredBgHeight = bg.height
                        bg.invalidate()
                    }
                }
            }
            if (!bgDrawablesSquared) {
                for (host in listOfNotNull(bg, playerRoot, sheet)) {
                    val d = host.background
                    if (d is GradientDrawable) {
                        (d.mutate() as? GradientDrawable)?.cornerRadius = 0f
                    }
                }
                bgDrawablesSquared = true
            }
            val motionSwitcher = find(sheet, "motion_switcher")
            val provider = motionSwitcher?.outlineProvider
            if (provider != null && provider !== motionRadiusProvider &&
                provider.javaClass.name.startsWith("com.apple.android.music.")
            ) {
                findFloatFieldMatching(provider, expectedRadius)?.let { rf ->
                    rf.setFloat(provider, 0f)
                    motionRadiusProvider = provider
                    motionSwitcher.invalidateOutline()
                }
            }
        }
    }

    private fun findFloatFieldMatching(target: Any, expected: Float): Field? {
        if (expected <= 0.5f) return null
        return target.javaClass.declaredFields.firstOrNull { f ->
            !Modifier.isStatic(f.modifiers) && f.type == Float::class.javaPrimitiveType &&
                runCatching {
                    f.isAccessible = true
                    abs(f.getFloat(target) - expected) < 0.5f
                }.getOrDefault(false)
        }
    }

    private fun suppressExactUnwantedControls(root: View) {
        for (name in EXACT_SUPPRESSED_IDS) {
            val id = resId(name)
            if (id == 0) continue
            suppressAllWithId(root, id)
        }
        fun walkVolume(view: View, depth: Int) {
            if (depth > 9 || view.id == DUAL_PANE_RIGHT_HOST_ID) return
            val name = entryNameOf(view.id)
            if (name != null && name.contains("volume", ignoreCase = true)) {
                suppressView(view)
                return
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) walkVolume(view.getChildAt(i), depth + 1)
            }
        }
        walkVolume(root, 0)
    }

    private fun suppressAllWithId(root: View, targetId: Int) {
        if (root.id == DUAL_PANE_RIGHT_HOST_ID) return
        if (root.id == targetId) {
            suppressView(root)
            return
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                suppressAllWithId(root.getChildAt(i), targetId)
            }
        }
    }

    private fun suppressView(view: View) {
        captureStateIfNeeded(view)
        if (view.visibility != View.INVISIBLE) view.visibility = View.INVISIBLE
        if (view.alpha != 0f) view.alpha = 0f
        if (view.isClickable) view.isClickable = false
    }

    private fun findSongColumn(root: View): ViewGroup? {
        val containerId = resId("player_container")
        val controlsId = resId("player_controls")
        val playPauseId = resId("play_pause")
        val artworkId = resId("artwork_container")

        var found: ViewGroup? = null
        fun walk(view: View, depth: Int) {
            if (found != null || depth > 8) return
            if (view is ViewGroup) {
                if (containerId != 0 && view.id == containerId &&
                    (artworkId == 0 || view.findViewById<View>(artworkId) != null)
                ) {
                    found = view
                    return
                }
                if (controlsId != 0 && playPauseId != 0 &&
                    view.findViewById<View>(controlsId)?.parent === view &&
                    view.findViewById<View>(playPauseId) != null
                ) {
                    found = view
                    return
                }
                for (i in 0 until view.childCount) walk(view.getChildAt(i), depth + 1)
            }
        }
        walk(root, 0)
        return found
    }

    private fun placeInConstraintParent(
        view: View,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        clearDimensionRatio: Boolean = false,
    ) {
        val lp = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        captureStateIfNeeded(view)

        var changed = false
        if (lp.width != width) {
            lp.width = width
            changed = true
        }
        if (lp.height != height) {
            lp.height = height
            changed = true
        }

        if (isConstraintParams(lp.javaClass)) {
            val startAnchor = if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) "endToEnd" else "startToStart"
            for (fieldName in ANCHOR_FIELDS) {
                val target = if (fieldName == startAnchor || fieldName == "topToTop") 0 else -1
                if (setConstraintInt(lp, fieldName, target)) changed = true
            }
            if (clearDimensionRatio) {
                if (setConstraintObject(lp, "dimensionRatio", null)) changed = true
            }
        }

        val targetStart = if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) 0 else x
        val targetEnd = if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) x else 0
        if (lp.leftMargin != x || lp.topMargin != y || lp.rightMargin != 0 || lp.bottomMargin != 0 ||
            lp.marginStart != targetStart || lp.marginEnd != targetEnd
        ) {
            lp.setMargins(x, y, 0, 0)
            lp.marginStart = targetStart
            lp.marginEnd = targetEnd
            changed = true
        }

        if (changed) {
            view.layoutParams = lp
        }
    }

    private fun captureStateIfNeeded(view: View) {
        if (savedStates.containsKey(view)) return
        val rawLp = view.layoutParams
        val lp = rawLp as? ViewGroup.MarginLayoutParams
        val constraints = HashMap<String, Any?>()
        if (lp != null && isConstraintParams(lp.javaClass)) {
            for (name in CONSTRAINT_FIELDS) {
                constraintField(lp.javaClass, name)?.let { field ->
                    constraints[name] = runCatching { field.get(lp) }.getOrNull()
                }
            }
        }
        savedStates[view] = SavedViewState(
            visibility = view.visibility,
            alpha = view.alpha,
            clickable = view.isClickable,
            width = rawLp?.width ?: ViewGroup.LayoutParams.WRAP_CONTENT,
            height = rawLp?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT,
            leftMargin = lp?.leftMargin ?: 0,
            topMargin = lp?.topMargin ?: 0,
            rightMargin = lp?.rightMargin ?: 0,
            bottomMargin = lp?.bottomMargin ?: 0,
            marginStart = lp?.marginStart ?: 0,
            marginEnd = lp?.marginEnd ?: 0,
            padLeft = view.paddingLeft,
            padTop = view.paddingTop,
            padRight = view.paddingRight,
            padBottom = view.paddingBottom,
            constraints = constraints,
        )
    }

    override fun close() {
        for (v in clickBoundViews.keys) {
            v.setOnClickListener(null)
        }
        clickBoundViews.clear()

        for ((view, state) in savedStates) {
            view.visibility = state.visibility
            view.alpha = state.alpha
            view.isClickable = state.clickable
            view.setPadding(state.padLeft, state.padTop, state.padRight, state.padBottom)
            val rawLp = view.layoutParams ?: continue
            rawLp.width = state.width
            rawLp.height = state.height
            if (rawLp is ViewGroup.MarginLayoutParams) {
                rawLp.setMargins(state.leftMargin, state.topMargin, state.rightMargin, state.bottomMargin)
                rawLp.marginStart = state.marginStart
                rawLp.marginEnd = state.marginEnd
                if (isConstraintParams(rawLp.javaClass)) {
                    for ((name, value) in state.constraints) {
                        constraintField(rawLp.javaClass, name)?.let { field ->
                            runCatching { field.set(rawLp, value) }
                        }
                    }
                }
            }
            view.layoutParams = rawLp
        }
        savedStates.clear()

        find(sheet, "fullplayerSongImage")?.let { card ->
            card.scaleX = 1f
            card.scaleY = 1f
        }

        lastWidth = -1
        lastHeight = -1
        lastColumnRef = null
        lastSquaredBgWidth = -1
        lastSquaredBgHeight = -1
    }

    private fun originXRelativeToSheet(view: View): Int {
        var x = 0
        var node: View? = view
        while (node != null && node !== sheet) {
            x += node.left
            node = node.parent as? View
        }
        return if (node === sheet) x else 0
    }

    private fun originYRelativeToSheet(view: View): Int {
        var y = 0
        var node: View? = view
        while (node != null && node !== sheet) {
            y += node.top
            node = node.parent as? View
        }
        return if (node === sheet) y else 0
    }

    private fun isConstraintParams(cls: Class<*>): Boolean =
        cls.name.startsWith("androidx.constraintlayout.widget.ConstraintLayout\$")

    private fun setConstraintInt(lp: Any, canonicalName: String, value: Int): Boolean {
        val field = constraintField(lp.javaClass, canonicalName) ?: return false
        return runCatching {
            if (field.getInt(lp) == value) return@runCatching false
            field.setInt(lp, value)
            true
        }.getOrDefault(false)
    }

    private fun setConstraintObject(lp: Any, canonicalName: String, value: Any?): Boolean {
        val field = constraintField(lp.javaClass, canonicalName) ?: return false
        return runCatching {
            if (field.get(lp) == value) return@runCatching false
            field.set(lp, value)
            true
        }.getOrDefault(false)
    }

    private fun constraintField(cls: Class<*>, canonicalName: String): Field? =
        ConstraintLayoutPane.constraintField(cls, canonicalName)

    private fun resId(name: String): Int =
        idCache.getOrPut(name) { sheet.resources.getIdentifier(name, "id", targetPackage) }

    private fun find(root: View, name: String): View? =
        resId(name).takeIf { it != 0 }?.let { root.findViewById(it) }

    private fun entryNameOf(id: Int): String? {
        // Skip View.NO_ID, 0, and synthetic runtime IDs (package byte == 0, e.g. 0x00a71606)
        // so Resources.getResourceEntryName never emits Invalid resource ID errors.
        if (id == View.NO_ID || id == 0 || (id ushr 24) == 0) return null
        return runCatching { sheet.resources.getResourceEntryName(id) }.getOrNull()
    }

    companion object {
        private const val DEFAULT_PAUSED_COVER_SCALE = 0.80f
        private const val DUAL_PANE_RIGHT_HOST_ID = 0x00a71606

        private val EXACT_SUPPRESSED_IDS = listOf(
            "player_lyrics",
            "player_queue",
            "media_route_button",
            "badge_platter",
            "shuffle_repeat_badge",
            "shareplay_badge",
            "router_name_textview",
            "translations_button",
            "list_favorite_icon",
            "list_left_icon",
            "emoji_button",
            "collaborator_pill",
            "grabber",
            "drag_handle",
            "player_grabber",
            "chevron_handle",
        )

        private val ANCHOR_FIELDS = listOf(
            "leftToLeft", "leftToRight", "rightToLeft", "rightToRight",
            "startToStart", "startToEnd", "endToStart", "endToEnd",
            "topToTop", "topToBottom", "bottomToTop", "bottomToBottom",
        )

        private val CONSTRAINT_FIELDS = ANCHOR_FIELDS + listOf("dimensionRatio")
    }
}
