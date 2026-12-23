package dev.amenhancer.ultrawide.hook

import android.annotation.SuppressLint
import dev.amenhancer.ultrawide.hook.tabletmedia.TabletPlayerComponents
import dev.amenhancer.ultrawide.hook.tabletmedia.TabletLyricsPaneMotion
import dev.amenhancer.ultrawide.hook.tabletmedia.TabletProgressContent
import dev.amenhancer.ultrawide.hook.tabletmedia.TabletSongColumnLayout
import dev.amenhancer.ultrawide.hook.tabletmedia.TabletPlaybackModes
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.IdentityHashMap
import kotlin.math.abs
import dev.amenhancer.ultrawide.hook.splitscreen.UltrawideSplitModeState
import dev.amenhancer.ultrawide.host.HostViewSessionController
import dev.amenhancer.ultrawide.host.OwnedHostProperty
import android.util.Size

/** Native fragments and media callbacks remain native; presentation composes around their layout. */
internal class FragmentTabletDualPaneSession(val controller: Any, val root: ViewGroup,
    private val native: FragmentDualPaneContract, private val songRuntime: FragmentTabletSongLayoutRuntime?,
    private val video: FragmentTabletVideoContract) : ViewTreeObserver.OnPreDrawListener,
    UltrawideSplitModeState.PlayerSessionListener {
    private val ids = HashMap<String, Int>()
    private val progressContent = TabletProgressContent(::find)
    val player = find(root, "player_root") as ViewGroup
    private val songHost = find(player, "player_fragments_host") as ViewGroup
    private val bottomDivider = find(songHost, native.hostBottomDividerResource)?.takeIf { it.parent === songHost }
    private val bottomDividerVisibility = bottomDivider?.let { view ->
        OwnedHostProperty({ view.visibility }, { view.visibility = it })
    }
    private val originalParams = songHost.layoutParams
    private var originalIndex = player.indexOfChild(songHost)
    private val wrapper = object : FrameLayout(root.context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // Restored lyric rows can bind during the first layout. Set their real
            // viewport before child measurement, not in the later onSizeChanged.
            layoutPanes(View.MeasureSpec.getSize(widthMeasureSpec))
            runCatching { prepareSongLayout() }.onFailure { FragmentTabletDualPaneCoordinator.fail(controller, it) }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }.apply { clipChildren = false; clipToPadding = false }
    // Outside resource-ID space, stable across process recreation for native fragment saved state.
    @SuppressLint("ResourceType") // Stable runtime ID, deliberately outside the resource-ID range.
    private val right = FrameLayout(root.context).apply {
        id = 0x00a71606; clipChildren = false; clipToPadding = false; alpha = 0f
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    private val nativeLyricsAvailability = native.lyricsAvailability(controller, root.context)
    private val states = native.states
    private val fragmentAccessor = native.fragmentAccessor
    private val tagAccessor = native.tagAccessor
    private val manager = checkNotNull(native.childManager.invoke(controller))
    private val paneField = native.pane
    private val switchingField = native.entering
    private val transitionField = native.transitioning
    private var pending = false
    private var closing = false
    private var destroyed = false
    private var contentAttached = false
    private var slide = 0f
    private var observer: ViewTreeObserver? = null
    private val hidden = IdentityHashMap<View, Int>()
    private val margins = IdentityHashMap<View, Int>()
    private var cover: View? = null
    private val fixedCoverScales = java.util.IdentityHashMap<View, Pair<Float, Float>>()
    private var expandedRecoveryTriggered = false
    private var cachedSheetCornerRadius: Float? = null
    private var lastSquaredBgWidth = -1
    private var lastSquaredBgHeight = -1
    private var bgRadiusField: Field? = null
    private var bgPathField: Field? = null
    private var motionRadiusField: Field? = null
    private var motionRadiusProvider: Any? = null
    private var cornersSquared = false
    private var splitDocked = false
    private var registeredSplitSheet: View? = null
    private val fullscreenCoverClickViews = IdentityHashMap<View, Boolean>()
    private val fullscreenCoverClickListener = View.OnClickListener {
        UltrawideSplitModeState.requestExitFullscreen(root)
    }
    private var mediaBrowserGetter: java.lang.reflect.Method? = null
    private var mediaBrowserGetterResolved = false
    private var mediaRefreshSucceeded = false
    private var mediaRefreshAttempts = 0
    private var lastMediaRefreshAttemptMs = 0L

    private fun resolveMediaBrowser(): Any? {
        if (!mediaBrowserGetterResolved) {
            mediaBrowserGetterResolved = true
            mediaBrowserGetter = runCatching {
                controller.javaClass.getMethod("getMediaBrowser").apply { isAccessible = true }
            }.getOrNull()
        }
        return runCatching { mediaBrowserGetter?.invoke(controller) }.getOrNull()
    }

    private fun isSongUiBound(): Boolean {
        val playPause = find(songHost, "play_pause")
        if (playPause != null && playPause.isEnabled) return true
        val title = find(songHost, "title") as? android.widget.TextView
        if (title != null && !title.text.isNullOrEmpty()) return true
        return false
    }

    /**
     * Apple Music's PlayerMainFragment.r1() returns early when getMediaBrowser() == null OR when
     * BottomSheetBehavior.state is STATE_DRAGGING (1) or STATE_SETTLING (2), leaving both
     * PlayerSongViewFragment and PlayerLyricsViewFragment permanently unregistered from playback
     * events (blank white cover, 0:00/-0:00, disabled buttons, empty lyrics).
     *
     * Retry r1() once MediaBrowser is connected and BottomSheetBehavior has settled out of 1/2.
     */
    private fun ensureMediaBound(force: Boolean = false) {
        if (destroyed || closing || !installed || !contentAttached) return
        if (isSongUiBound()) {
            mediaRefreshSucceeded = true
            if (!force) return
        }
        if (mediaRefreshSucceeded && !force) return
        val now = android.os.SystemClock.uptimeMillis()
        if (!force && now - lastMediaRefreshAttemptMs < 350L) return
        if (!force && mediaRefreshAttempts >= 12) return

        val behavior = behaviorField.get(controller) ?: return
        val state = runCatching { behaviorState.getInt(behavior) }.getOrDefault(-1)
        if (state == 1 || state == 2) return
        val browser = resolveMediaBrowser()
        if (mediaBrowserGetter != null && browser == null) return

        lastMediaRefreshAttemptMs = now
        mediaRefreshAttempts++
        runCatching {
            native.refresh.invoke(controller)
        }.onSuccess {
            if (isSongUiBound()) {
                mediaRefreshSucceeded = true
            }
            if (mediaRefreshAttempts == 1 || force) {
                ModernXposedRuntime.log("7.0 dual-pane media refresh invoked (state=$state, bound=${isSongUiBound()}, force=$force)")
            }
        }
    }

    private fun scheduleMediaBindRetries() {
        for (delayMs in longArrayOf(150L, 450L, 950L, 1800L)) {
            root.postDelayed({
                if (!destroyed && installed && contentAttached && !mediaRefreshSucceeded) {
                    ensureMediaBound(force = false)
                }
            }, delayMs)
        }
    }

    private fun ensureSplitModeRegistered() {
        val sheet = root.parent as? View ?: return
        if (registeredSplitSheet === sheet) return
        registeredSplitSheet?.let { UltrawideSplitModeState.unregisterPlayerListener(it, this) }
        registeredSplitSheet = sheet
        UltrawideSplitModeState.registerPlayerListener(sheet, this)
    }

    private fun unregisterSplitMode() {
        registeredSplitSheet?.let { UltrawideSplitModeState.unregisterPlayerListener(it, this) }
        registeredSplitSheet = null
        splitDocked = false
        clearFullscreenCoverClicks()
    }

    override fun onSplitModeChanged(mode: UltrawideSplitModeState.Mode) {
        if (destroyed) return
        when (mode) {
            UltrawideSplitModeState.Mode.SPLIT -> enterSplitDockedPresentation()
            UltrawideSplitModeState.Mode.FULLSCREEN -> exitSplitDockedPresentation(toFullscreen = true)
            UltrawideSplitModeState.Mode.INACTIVE -> exitSplitDockedPresentation(toFullscreen = false)
        }
    }

    override fun onSheetSettledExpanded() {
        if (destroyed || closing || !installed) return
        mediaRefreshAttempts = 0
        ensureMediaBound(force = !isSongUiBound())
    }

    private fun enterSplitDockedPresentation() {
        splitDocked = true
        clearFullscreenCoverClicks()
        // Drop fullscreen cover scale lease without flashing scale=1f; SplitRightPlayerLayout
        // immediately locks fullplayerSongImage at its paused scale.
        fixedCoverScales.clear()
        runCatching { songColumn?.close() }; songColumn = null
        runCatching { components?.close() }; components = null
        runCatching { artworkLease?.close() }; artworkLease = null
        releaseArtworkBaseline()
        paneMotion.close()
        right.visibility = View.GONE
        right.alpha = 0f
        if (installed) {
            setPaneLayout(songHost, ViewGroup.LayoutParams.MATCH_PARENT, 0, -1, 0)
        }
        lastSquaredBgWidth = -1
        lastSquaredBgHeight = -1
        controlsDirty = true
    }

    private fun exitSplitDockedPresentation(toFullscreen: Boolean) {
        val wasDocked = splitDocked
        splitDocked = false
        right.visibility = View.VISIBLE
        if (toFullscreen) {
            slide = 1f
        }
        lastSquaredBgWidth = -1
        lastSquaredBgHeight = -1
        controlsDirty = true
        expandedRecoveryTriggered = false
        if (installed && !destroyed && !closing && (wasDocked || toFullscreen)) {
            val targetWidth = (root.parent as? View)?.width?.takeIf { it > 0 } ?: player.width
            if (targetWidth > 0) layoutPanes(targetWidth)
            if (toFullscreen) {
                prepareControlsIfNeeded()
                styleArtwork(prepareNativeSize = true)
                ensureExpandedBackgroundAndArtwork(true)
                squareExpandedBackgroundCorners()
                bindFullscreenCoverTapToExit()
                applyTransition()
                applyPanePresentation()
                // Force one media refresh when entering fullscreen so PlayerLyricsViewFragment
                // (whose container was GONE while split-docked) populates synced lyrics immediately.
                mediaRefreshAttempts = 0
                ensureMediaBound(force = true)
                right.requestLayout()
            }
            root.requestLayout()
            root.postInvalidateOnAnimation()
        }
    }

    private fun bindFullscreenCoverTapToExit() {
        if (!UltrawideSplitModeState.isFullscreenFromSplit(root)) return
        val targets = listOfNotNull(
            artworkContainer ?: find(songHost, "artwork_container"),
            cover ?: find(songHost, "fullplayerSongImage"),
            find(songHost, video.imageName),
        )
        for (target in targets) {
            if (fullscreenCoverClickViews[target] != true) {
                fullscreenCoverClickViews[target] = true
                target.isClickable = true
                target.setOnClickListener(fullscreenCoverClickListener)
            }
        }
    }

    private fun clearFullscreenCoverClicks() {
        for (v in fullscreenCoverClickViews.keys) {
            v.setOnClickListener(null)
        }
        fullscreenCoverClickViews.clear()
    }

    private fun keepExpandedCoverSize(enabled: Boolean) {
        if (!enabled) {
            fixedCoverScales.forEach { (view, scale) ->
                view.scaleX = scale.first
                view.scaleY = scale.second
            }
            fixedCoverScales.clear()
            return
        }
        val view = nativeCoverView() ?: return
        val previous = fixedCoverScales[view] ?: (view.scaleX to view.scaleY)
        // Preserve the latest native pause scale for returning to the native player.
        fixedCoverScales[view] = (if (view.scaleX != 1f) view.scaleX else previous.first) to
            (if (view.scaleY != 1f) view.scaleY else previous.second)
        view.scaleX = 1f
        view.scaleY = 1f
    }
    private val nativeCallback = checkNotNull(native.callback.get(controller))
    private val nativeCoverGetter = native.nativeCover
    private fun nativeCoverView(): View? = if (Modifier.isStatic(nativeCoverGetter.modifiers)) {
        nativeCoverGetter.invoke(null, controller) as? View
    } else {
        nativeCoverGetter.invoke(controller) as? View
    }
    private val behaviorField = native.behavior
    private val behaviorState = native.behaviorState
    private val expandedSheetTop = native.expandedSheetTop
    private var artworkContainer: View? = null
    private var artworkLease: TabletArtworkLayoutLease? = null
    private var artworkBase: Size? = null
    private var baselineOwner: Any? = null
    private var baselineLease: OwnedHostProperty<Size>? = null
    private var preparingNativeSize = false
    private var artworkLayoutPending = false
    private var songFragment: Any? = null
    private val songLayoutSessions = songRuntime?.let { runtime ->
        HostViewSessionController<ViewGroup, FragmentTabletSongLayoutSession> { view, _ -> runtime.bind(view) }
    }
    private var songBaselineLease: FragmentTabletSongLayoutSession? = null
    private var components: TabletPlayerComponents? = null
    private var songColumn: TabletSongColumnLayout? = null
    private var componentsFailed = false
    private var controlsDirty = true
    private var controlsWidth = 0
    private var controlsHeight = 0
    private var controlsDensity = 0f
    private var controlsInsets: android.view.WindowInsets? = null
    private var lyricsExpanded = true
    private var rightPaneShowsQueue = false
    private var rightPaneSwapBusy = false
    private var rightPaneAnimating = false
    private fun rightShowsLyrics(): Boolean =
        if (DualPaneLayoutVariant.switcher) songColumn?.rightPaneIsQueue != true else lyricsExpanded
    private val paneMotion = TabletLyricsPaneMotion(wrapper, songHost, right,
        invalidate = { root.postInvalidateOnAnimation() },
        artwork = { nativeCoverView() },
        contentSpan = { components?.restingContentSpan() ?: progressContent.restingSpan(songHost) },
        centerWhenCollapsed = !DualPaneLayoutVariant.switcher)
    private val artworkLayoutBounds = Rect()
    private val coordinatorLocation = IntArray(2)
    private val rootLocation = IntArray(2)
    private var rightRoot: View? = null
    private var chrome: List<View> = emptyList()
    private val artworkListener = View.OnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
        if (l != oldL || t != oldT || r != oldR || b != oldB) controlsDirty = true
        root.postInvalidateOnAnimation()
    }
    var installed = false
        private set

    private fun saved() = native.stateSaved.invoke(manager) == true
    private fun fragment(name: String): Any? = native.findFragment.invoke(manager, tag(name))
    private fun tag(name: String) = tagAccessor.invoke(states.getValue(name)) as String
    private fun transaction(): Any = native.transactionConstructor.newInstance(manager)

    fun prepare() {
        if (destroyed || installed) return
        originalIndex = player.indexOfChild(songHost)
        check(originalIndex >= 0)
        player.removeView(songHost)
        player.addView(wrapper, originalIndex, originalParams)
        // Use MATCH_PARENT instead of 1px so cold-start landscape inflation never measures artwork at 1px.
        wrapper.addView(songHost, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        wrapper.addView(right, FrameLayout.LayoutParams(1, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.RIGHT))
        installed = true
        if (FragmentTabletDualPaneCoordinator.eligible(root.context)) suppressHostBottomDivider()
        slide = currentSlide()
        ensureSplitModeRegistered()
        layoutPanes(player.width)
    }

    fun install() {
        if (destroyed || contentAttached || pending || closing || saved()) return
        prepare()
        ensureSplitModeRegistered()
        contentAttached = true
        observer = root.viewTreeObserver.also { it.addOnPreDrawListener(this) }
        songHost.addOnLayoutChangeListener(artworkListener)
        prepareComponents(songHost)
        forceSong()
        val tx = transaction()
        val currentSong = fragment("SONG")
        native.replace.invoke(tx, songHost.id, currentSong ?: fragmentAccessor.invoke(states.getValue("SONG")), tag("SONG"))
        currentSong?.let { native.show.invoke(tx, it) }
        // Initial native lyrics/queue may already occupy the left host if enabled after startup.
        // Discard the former right-hand queue on saved-state restoration from v4-v8.
        native.findFragment.invoke(manager, tag("LYRICS") + FragmentDualPanePolicy.RIGHT_TAG_SUFFIX)?.let {
            native.remove.invoke(tx, it)
        }
        val restoredLyrics = fragment("LYRICS")?.takeIf { native.fragmentId.invoke(it) == right.id }
        fragment("QUEUE")?.let { native.remove.invoke(tx, it) }
        if (restoredLyrics == null) {
            fragment("LYRICS")?.let { native.remove.invoke(tx, it) }
            val lyrics = fragmentAccessor.invoke(states.getValue("LYRICS"))!!
            native.replace.invoke(tx, right.id, lyrics, tag("LYRICS"))
        }
        commit(tx) {
            mediaRefreshSucceeded = false
            mediaRefreshAttempts = 0
            ensureMediaBound(force = true)
            if (!mediaRefreshSucceeded) {
                scheduleMediaBindRetries()
            }
        }
        root.invalidate()
        ModernXposedRuntime.log("7.0 tablet dual pane: native song/lyrics hosts attached")
    }

    private fun forceSong() {
        val song = states.getValue("SONG")
        paneField.set(controller, song)
        val live = checkNotNull(native.paneLiveData.get(controller))
        native.setPane.invoke(live, song)
        native.lyricsVisibility.invoke(controller, false)
    }

    private fun currentSlide(): Float {
        FragmentTabletDualPaneCoordinator.progress(controller)?.let { return it }
        val behavior = behaviorField.get(controller) ?: return 0f
        return if (behaviorState.getInt(behavior) == 3) 1f else 0f
    }

    private fun layoutPanes(width: Int) {
        if (!installed || width <= 0) return
        if (splitDocked) {
            setPaneLayout(songHost, ViewGroup.LayoutParams.MATCH_PARENT, 0, -1, 0)
            if (right.visibility != View.GONE) right.visibility = View.GONE
            if (right.alpha != 0f) right.alpha = 0f
            return
        }
        val dualPane = FragmentTabletDualPaneCoordinator.eligible(root.context)
        val density = root.resources.displayMetrics.density
        val sideGap = if (DualPaneLayoutVariant.switcher) 0
            else (TabletDualPaneLayoutPolicy.SONG_HOST_SIDE_MARGIN_DP * density).toInt()
        val lyricsInset = (TabletDualPaneLayoutPolicy.LYRICS_TEXT_START_INSET_DP * density).toInt()
        val songWidth = if (dualPane)
            TabletDualPaneLayoutPolicy.songHostWidth(width, sideGap, lyricsInset, DualPaneLayoutVariant.current)
            else (width - 2 * sideGap).coerceAtLeast(1)
        if (DualPaneLayoutVariant.switcher) {
            if (songHost.paddingLeft != 0 || songHost.paddingRight != 0) {
                songHost.setPadding(0, songHost.paddingTop, 0, songHost.paddingBottom)
            }
            if (right.paddingLeft != 0 || right.paddingRight != 0) {
                right.setPadding(0, right.paddingTop, 0, right.paddingBottom)
            }
            val outerGap = kotlin.math.round(width * TabletArtworkLayoutPolicy.OUTER_EDGE_GAP_FRACTION).toInt()
            val rightStart = TabletDualPaneLayoutPolicy.songColumnWidth(width, DualPaneLayoutVariant.current)
            val rightWidth = if (dualPane) (width - rightStart - outerGap).coerceAtLeast(1) else (width - 2 * outerGap).coerceAtLeast(1)
            setPaneLayout(songHost, songWidth, 0, -1, 0)
            setPaneLayout(right, rightWidth, 0, Gravity.RIGHT, outerGap)
            return
        }
        val rightGap = (16 * density).toInt()
        setPaneLayout(songHost, songWidth, sideGap, -1)
        // Android restores the saved right Fragment before the queued removal commits.
        // Keep a real viewport during that hand-off instead of collapsing it to 1px.
        setPaneLayout(right, FragmentDualPanePolicy.rightPaneWidth(width, dualPane, rightGap, DualPaneLayoutVariant.current), rightGap, Gravity.RIGHT)
    }

    private fun setPaneLayout(view: View, width: Int, gap: Int, gravity: Int, rightGap: Int = gap) {
        val current = view.layoutParams as? FrameLayout.LayoutParams
        if (current?.width == width && current.height == ViewGroup.LayoutParams.MATCH_PARENT &&
            current.leftMargin == gap && current.rightMargin == rightGap && current.gravity == gravity) return
        view.layoutParams = FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.MATCH_PARENT, gravity).apply {
            leftMargin = gap; rightMargin = rightGap
        }
    }

    private fun commit(tx: Any, action: () -> Unit) {
        pending = true
        try {
            native.onCommit.invoke(tx, Runnable {
                pending = false
                if (!destroyed) runCatching(action).onFailure { FragmentTabletDualPaneCoordinator.fail(controller, it) }
                if (!destroyed && !FragmentTabletDualPaneCoordinator.eligible(root.context)) root.post { restore() }
            })
            native.commit.invoke(tx, false)
        } catch (error: Throwable) { pending = false; closing = false; throw error }
    }

    private var appliedLayout: WideLayout? = null

    override fun onPreDraw(): Boolean {
        if (destroyed || !installed || closing) return true
        try {
            ensureSplitModeRegistered()
            if (!mediaRefreshSucceeded) {
                ensureMediaBound(force = false)
            }
            if (splitDocked) {
                if (right.visibility != View.GONE) right.visibility = View.GONE
                if (right.alpha != 0f) right.alpha = 0f
                squareExpandedBackgroundCorners()
                return true
            }
            if (!FragmentTabletDualPaneCoordinator.eligible(root.context)) {
                keepExpandedCoverSize(false)
                songColumn?.fullscreen(false)
                root.post { restore() }
                return true
            }
            val requested = TabletArtworkLayoutPolicy.layout
            if (appliedLayout != requested && player.width > 0) {
                appliedLayout = requested
                layoutPanes(player.width)
                player.requestLayout()
            }
            if (UltrawideSplitModeState.isFullscreenFromSplit(root)) {
                slide = 1f
                if (right.visibility != View.VISIBLE) right.visibility = View.VISIBLE
            }
            suppressHostBottomDivider()
            keepExpandedCoverSize(slide >= .999f)
            ensureExpandedBackgroundAndArtwork(slide >= .999f)
            if (slide >= .999f) {
                squareExpandedBackgroundCorners()
                bindFullscreenCoverTapToExit()
            }
            // Do not replace ancestor outlines or clear sheet/player backgrounds here:
            // motion_switcher's outlineProvider is cast to PlayerMainFragment$j by Apple Music.
            if (artworkLayoutPending) {
                if (artworkContainer?.isLayoutRequested == true) {
                    root.requestLayout(); root.postInvalidateOnAnimation()
                    return false
                }
                artworkLayoutPending = false
            }
            // A completed rebound can omit the last slide(1) or slide(0); trust the native settled state.
            val currentBehaviorState = behaviorField.get(controller)?.let { behaviorState.getInt(it) }
            if (currentBehaviorState == 3) slide = 1f
            else if (currentBehaviorState == 4) slide = 0f
            // Native lyrics chrome can be re-shown by asynchronous media updates.
            val child = if (right.childCount > 0) right.getChildAt(0) else null
            if (rightRoot !== child) {
                rightRoot = child
                chrome = listOf(
                    "current_player_item",
                    "controls",
                    "controls_tap_target",
                    "player_controls",
                    "player_container",
                ).mapNotNull { find(right, it) }
            }
            for (view in chrome) view.let {
                hidden.putIfAbsent(it, it.visibility)
                if (it.visibility != View.GONE) it.visibility = View.GONE
            }
            // Hide translations button in right pane so it doesn't duplicate with the switcher
            find(right, "translations_button")?.let {
                if (it.visibility != View.INVISIBLE) it.visibility = View.INVISIBLE
            }
            // Clean up queue pane whenever shown on the right
            if (right.childCount > 0 && rightPaneShowsQueue) {
                RightQueuePaneLayout.apply(right.getChildAt(0))
            }
            if (right.childCount > 0) right.getChildAt(0).let { child ->
                (child.layoutParams as? ViewGroup.MarginLayoutParams)?.let { params ->
                    margins.putIfAbsent(child, params.topMargin)
                    if (params.topMargin != 0) { params.topMargin = 0; child.layoutParams = params }
                }
            }
            // Ensure bottom mini-player is completely hidden when the full player is expanded
            find(root, "mini_player")?.let { mini ->
                if (slide >= 0.99f && mini.visibility != View.GONE) mini.visibility = View.GONE
                else if (slide < 0.01f && mini.visibility != View.VISIBLE) mini.visibility = View.VISIBLE
            }
            applyTransition()
            wrapper.z = songHost.z
            syncRightPaneFragment()
            if (!componentsFailed && prepareControlsIfNeeded()) {
                root.requestLayout(); root.postInvalidateOnAnimation()
                return false
            }
            // Only artwork sizing waits for a resting native cover. Control layout
            // has already been prepared for this frame, including the first slide.
            if ((slide <= .001f || slide >= .999f) && styleArtwork()) {
                // Pre-draw runs after measurement. A native metadata/layout update
                // must not paint the old rectangle before our corrected params settle.
                root.requestLayout()
                root.postInvalidateOnAnimation()
                return false
            }
            applyPanePresentation()
            if (!rightPaneAnimating && right.translationX != 0f) right.translationX = 0f
            if (!componentsFailed) runCatching {
                ensureComponents()
                components?.update(slide, switchingField.getBoolean(controller) || transitionField.getBoolean(controller))
                songColumn?.present(slide, switchingField.getBoolean(controller) || transitionField.getBoolean(controller),
                    (paneField.get(controller) as? Enum<*>)?.name == "SONG",
                    queueVisible = (paneField.get(controller) as? Enum<*>)?.name == "QUEUE")
            }.onFailure { error ->
                disableComponents("Tablet media components failed; retaining native dual pane", error)
            }
        } catch (error: Throwable) { FragmentTabletDualPaneCoordinator.fail(controller, error) }
        return true
    }

    fun onSlide(progress: Float) {
        if (!installed || closing || !progress.isFinite()) return
        if (progress != slide && (progress <= .001f || progress >= .999f)) controlsDirty = true
        slide = progress.coerceIn(0f, 1f)
        ensureExpandedBackgroundAndArtwork(slide >= .999f)
        songColumn?.fullscreenForProgress(slide)
        applyTransition()
        applyPanePresentation()
    }

    fun prepareNativeCoverFrame() {
        if (installed && !closing && !destroyed && prepareControlsIfNeeded()) {
            root.requestLayout(); root.postInvalidateOnAnimation()
        }
        paneMotion.prepareNativeCoverFrame()
    }

    /** Same current SONG/QUEUE cover that the native animator selects; measurement only. */
    fun nativeCoverReady(): Boolean {
        val artwork = nativeCoverView() ?: return false
        return artwork.isAttachedToWindow && artwork.width > 0 && artwork.height > 0
    }

    private fun trackArtworkLayout(): View? {
        val artwork = nativeCoverView() ?: return null
        if (cover !== artwork) {
            if (artworkContainer !== artwork.parent) {
                artworkLease?.close(); artworkLease = null
                releaseArtworkBaseline()
                artworkContainer?.removeOnLayoutChangeListener(artworkListener)
                (artworkContainer?.parent as? View)?.removeOnLayoutChangeListener(artworkListener)
                artworkContainer = null; songFragment = null
            }
            cover = artwork
        }
        return artwork
    }

    private fun applyTransition() {
        if (!rightPaneAnimating) {
            right.alpha = FragmentPlayerSurfaceMotion.tabletFrame(slide).expansion
        }
        right.importantForAccessibility = if (slide >= .6f) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    private fun toggleLyrics() {
        if (DualPaneLayoutVariant.switcher) {
            // V2: the bottom switch row swaps the right pane between lyrics and playlist.
            songColumn?.setRightPaneQueue(songColumn?.rightPaneIsQueue == false)
            root.invalidate()
            return
        }
        if ((paneField.get(controller) as? Enum<*>)?.name == "SONG") lyricsExpanded = !lyricsExpanded
        else {
            lyricsExpanded = true
            native.selectPane.invoke(controller, states.getValue("SONG"), null)
        }
        applyPanePresentation(animate = true, lyricsAvailable = true)
        root.invalidate()
    }

    /** Native pane selection routed through the switch row: QUEUE fills the right pane in V2. */
    fun onPaneSelection(requested: String) {
        if (!installed || destroyed || closing) return
        songColumn?.setRightPaneQueue(requested == "QUEUE")
    }

    private fun applyPanePresentation(animate: Boolean = false, lyricsAvailable: Boolean? = components?.lyricsAvailable()) {
        val pane = (paneField.get(controller) as? Enum<*>)?.name
        // SONG and QUEUE share this host, including their native shared-element transition.
        // Keep its presentation offset; the native artwork/child geometry stays native.
        // V2 never collapses the right pane: it swaps lyrics for the playlist instead.
        val collapsed = if (DualPaneLayoutVariant.switcher) false else !lyricsExpanded
        paneMotion.apply(collapsed, pane, slide,
            FragmentPlayerSurfaceMotion.tabletFrame(slide).expansion, animate,
            available = lyricsAvailable != false)
    }

    /** V2: keep the right host's fragment in sync with the switch row (lyrics or playlist). */
    private fun syncRightPaneFragment() {
        if (!DualPaneLayoutVariant.switcher || destroyed || closing || pending || saved()) return
        if (rightPaneSwapBusy) return
        val wantQueue = songColumn?.rightPaneIsQueue == true
        if (wantQueue == rightPaneShowsQueue) return
        val name = if (wantQueue) "QUEUE" else "LYRICS"
        val target = fragment(name) ?: fragmentAccessor.invoke(states.getValue(name)) ?: return
        val slideDirection = if (wantQueue) 1f else -1f
        val shiftPx = 24f * root.resources.displayMetrics.density
        right.animate().cancel()
        rightPaneAnimating = true
        right.alpha = 0f
        right.translationX = shiftPx * slideDirection

        val tx = transaction()
        for (other in listOf("LYRICS", "QUEUE")) fragment(other)?.takeIf {
            native.fragmentId.invoke(it) == right.id
        }?.let { native.remove.invoke(tx, it) }
        native.replace.invoke(tx, right.id, target, tag(name))
        rightPaneShowsQueue = wantQueue
        rightPaneSwapBusy = true
        commit(tx) {
            rightPaneSwapBusy = false
            native.refresh.invoke(controller)
            if (destroyed || closing || splitDocked) {
                rightPaneAnimating = false
                right.translationX = 0f
                return@commit
            }
            val targetAlpha = FragmentPlayerSurfaceMotion.tabletFrame(slide).expansion
            right.animate()
                .alpha(targetAlpha)
                .translationX(0f)
                .setDuration(240L)
                .setInterpolator(android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f))
                .withEndAction {
                    rightPaneAnimating = false
                    right.translationX = 0f
                    right.alpha = FragmentPlayerSurfaceMotion.tabletFrame(slide).expansion
                }
                .start()
            root.invalidate()
        }
    }

    private fun ensureComponents() {
        if (songColumn == null) {
            val declaredModes = native.profile.document.optJSONObject("indexed")?.optJSONObject("methodContracts")
                ?.has("tablet-playback-media-browser") == true
            val modes = if (declaredModes) runCatching { TabletPlaybackModes(controller, native.profile) }
                .onFailure { ModernXposedRuntime.log("Tablet playback-mode contract unavailable; retaining native mode actions", it) }
                .getOrNull() else null
            songColumn = TabletSongColumnLayout(player, songHost,
                {
                    if (!UltrawideSplitModeState.requestExitFullscreen(root)) {
                        TabletSongColumnLayout.collapsePlayer(player)
                    }
                }, modes,
                variant = DualPaneLayoutVariant.current,
                onRightPaneChanged = {
                    root.postInvalidateOnAnimation()
                },
                isTranslationActive = {
                    find(right, "translations_button")?.isSelected == true
                },
                onTranslateClick = {
                    find(right, "translations_button")?.performClick()
                    root.postInvalidateOnAnimation()
                })
        }
        if (components == null) components = TabletPlayerComponents(root, songHost, right,
            { (paneField.get(controller) as? Enum<*>)?.name == "SONG" },
            { rightShowsLyrics() && components?.lyricsAvailable() != false }, ::toggleLyrics,
            currentLyricsAvailability = { nativeLyricsAvailability.available() },
            referenceControls = { songColumn?.readyForPane((paneField.get(controller) as? Enum<*>)?.name == "SONG") == true },
            showPaneButtons = !DualPaneLayoutVariant.switcher)
    }

    fun prepareComponents(pane: View, fragment: Any? = null): Boolean {
        if (fragment != null && video.song.isInstance(fragment)) songFragment = fragment
        if (splitDocked) return false
        controlsDirty = true
        if (fragment != null) root.post {
            // onViewCreated may precede attachment to the left host. Retry once
            // after the native transaction, rather than rescanning on every slide.
            if (installed && !closing && !destroyed) { controlsDirty = true; root.postInvalidateOnAnimation() }
        }
        return prepareControlsIfNeeded(pane)
    }

    private fun prepareControlsIfNeeded(pane: View = songHost): Boolean {
        if (!installed || closing || destroyed || componentsFailed || splitDocked) return false
        val insets = root.rootWindowInsets
        val density = root.resources.displayMetrics.density
        val song = (paneField.get(controller) as? Enum<*>)?.name == "SONG"
        if (!controlsDirty && player.width == controlsWidth && player.height == controlsHeight &&
            density == controlsDensity && insets == controlsInsets && songColumn?.readyForPane(song) == true) return false
        if (!FragmentTabletDualPaneCoordinator.eligible(root.context)) return false
        return runCatching {
            ensureComponents()
            // Capture native right-tool baselines before taking ownership of bounds,
            // then prepare all retained left panes before measurement/capture/draw.
            val nativeChanged = components?.prepare(pane) == true
            val columnChanged = prepareColumnLayout()
            controlsWidth = player.width; controlsHeight = player.height
            controlsDensity = density; controlsInsets = insets
            controlsDirty = songColumn?.readyForPane(song) != true
            nativeChanged || columnChanged
        }.onFailure {
            disableComponents("Tablet component preparation failed", it)
        }.getOrDefault(false)
    }

    private fun disableComponents(message: String, error: Throwable) {
        componentsFailed = true
        runCatching { songColumn?.close() }; songColumn = null
        runCatching { components?.close() }; components = null
        runCatching { artworkLease?.close() }; artworkLease = null
        releaseArtworkBaseline()
        lyricsExpanded = true
        applyPanePresentation()
        root.requestLayout(); root.postInvalidateOnAnimation()
        root.post {
            if (installed && !destroyed && !closing && componentsFailed) runCatching { resetArtwork() }
                .onFailure { ModernXposedRuntime.log("Tablet native cover reset failed", it) }
        }
        ModernXposedRuntime.log(message, error)
    }

    /** Complete native binding writes before the next player measurement. */
    fun onNativeBinding(view: View) {
        if (!installed || closing || destroyed || splitDocked) return
        var candidate: View? = view
        while (candidate != null && candidate !== songHost) candidate = candidate.parent as? View
        if (candidate !== songHost || !FragmentTabletDualPaneCoordinator.eligible(root.context)) return
        val group = view.parent as? View ?: view
        if (prepareComponents(group)) { root.requestLayout(); root.postInvalidateOnAnimation() }
    }

    private fun prepareSongLayout() {
        if (!installed || destroyed || closing || !FragmentTabletDualPaneCoordinator.eligible(root.context)) return
        val layout = songRuntime?.contract ?: return
        val container = find(songHost, layout.containerResource) as? ViewGroup ?: return
        val session = checkNotNull(songLayoutSessions).bind(container, root.resources.configuration.hashCode().toLong())
        if (songBaselineLease === session) return
        songBaselineLease = session
    }

    private fun restoreSongLayout() {
        songLayoutSessions?.close()
        songBaselineLease = null
    }

    /** Match native child sizes to the slot without changing video aspect, scale or fade. */
    fun prepareNativeArtworkSize(fragment: Any): Size? {
        if (!installed || closing || destroyed || splitDocked || !canTransformSong()) return null
        val view = video.getView.invoke(fragment) as? View ?: return null
        val container = find(view, "artwork_container") ?: return null
        if (container.parent == null || video.getParent.invoke(fragment) !== controller) return null
        if (container !== find(songHost, "artwork_container")) return null
        songFragment = fragment
        if (!preparingNativeSize && (slide <= .001f || slide >= .999f)) {
            preparingNativeSize = true
            try {
                if (styleArtwork(prepareNativeSize = true)) {
                    root.requestLayout(); root.postInvalidateOnAnimation()
                }
            } finally { preparingNativeSize = false }
        }
        return artworkBase?.takeIf { baselineOwner === fragment }
    }

    fun artworkSize(view: View): Size? = artworkBase?.takeIf {
        installed && !closing && !destroyed && !splitDocked && canTransformSong() && view === cover && view.parent === artworkContainer
    }

    private fun releaseArtworkBaseline() {
        baselineLease?.close(); baselineLease = null
        baselineOwner = null; artworkBase = null
        artworkLayoutPending = false
    }

    /** Shared controls are prepared even when native artwork belongs to QUEUE. */
    private fun prepareColumnLayout(): Boolean {
        val sheet = root.parent as? ViewGroup ?: return false
        val coordinator = sheet.parent as? View ?: return false
        val behavior = behaviorField.get(controller) ?: return false
        coordinator.getLocationInWindow(coordinatorLocation)
        root.rootView.getLocationInWindow(rootLocation)
        @Suppress("DEPRECATION")
        val topInset = if (android.os.Build.VERSION.SDK_INT >= 30)
            root.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.statusBars())?.top ?: 0
        else root.rootWindowInsets?.systemWindowInsetTop ?: 0
        // Insets belong to the expanded viewport even while the hidden player is below
        // the screen. Reading its live window Y here drops the inset while collapsed.
        val expandedPlayerTop = coordinatorLocation[1] + (expandedSheetTop.invoke(behavior) as Int) + layoutTop(sheet, player)
        val localInset = (rootLocation[1] + topInset - expandedPlayerTop).coerceAtLeast(0)
        @Suppress("DEPRECATION")
        val bottomInset = if (android.os.Build.VERSION.SDK_INT >= 30)
            root.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.navigationBars())?.bottom ?: 0
        else root.rootWindowInsets?.systemWindowInsetBottom ?: 0
        ensureComponents()
        return checkNotNull(songColumn).prepare(localInset, bottomInset)
    }

    private fun styleArtwork(prepareNativeSize: Boolean = false): Boolean {
        if (componentsFailed || !canTransformSong()) return false
        trackArtworkLayout() ?: return false
        val artwork = artworkContainer ?: find(songHost, "artwork_container")?.also { view ->
            artworkContainer = view
            view.addOnLayoutChangeListener(artworkListener)
            (view.parent as? View)?.addOnLayoutChangeListener(artworkListener)
        } ?: return false
        val song = songFragment?.takeIf { fragment ->
            (video.getView.invoke(fragment) as? View)?.let { find(it, "artwork_container") === artwork } == true
        } ?: fragment("SONG")?.takeIf { fragment -> video.song.isInstance(fragment) &&
            (video.getView.invoke(fragment) as? View)?.let { find(it, "artwork_container") === artwork } == true
        }?.also { songFragment = it } ?: return false
        // The outer slot remains stable across static/video mode. Only the native
        // image/TextureView compositor owns video aspect and its resize animation.
        if (!prepareNativeSize && (video.sizeAnimation.get(song) as? android.animation.Animator)?.isRunning == true) return false
        val artworkParent = artwork.parent as? ViewGroup ?: return false
        if (artworkParent.width <= 0 || songHost.height <= 0) return false
        val parentTop = layoutTop(player, artworkParent)
        val columnChanged = prepareControlsIfNeeded()
        val column = checkNotNull(songColumn)
        val layout = column.currentGeometry ?: run {
            val restored = artworkLease != null
            artworkLease?.close(); artworkLease = null
            releaseArtworkBaseline()
            return columnChanged || restored
        }
        val size = layout.coverSize
        // geometry cancels the inset for mapping back into player layout space.
        val topMargin = column.topInset + layout.coverTop - parentTop
        val parentLeft = column.origin(artworkParent).first
        // The cover-left variants place the cover at the column's inner-left edge;
        // never hand the native constraints a negative start margin.
        val left = (layout.coverLeft - parentLeft).coerceAtLeast(0)
        // Native i.d uses layout rectangles, which exclude ancestor translations. Put the
        // resting cover position in its constraints so the native mini endpoint includes it.
        val lease = artworkLease ?: ConstraintLayoutPane.artworkLayoutLease(artwork).also { artworkLease = it }
        val changed = lease.apply(size, topMargin, left, artworkParent.width - left - size) || columnChanged
        val base = Size(size, size)
        val baseChanged = artworkBase != base || baselineOwner !== song
        if (baselineOwner !== song) {
            releaseArtworkBaseline()
            baselineOwner = song
            baselineLease = OwnedHostProperty({ video.staticBaseline.get(song) as Size }, { video.staticBaseline.set(song, it) })
        }
        artworkBase = base
        if (baseChanged || video.staticBaseline.get(song) != base) checkNotNull(baselineLease).set(base)
        if (changed) artworkLayoutPending = true
        if (baseChanged && !prepareNativeSize && video.videoMode.getBoolean(song)) {
            (video.targetSize.get(song) as? Size)?.takeIf { it.width > 0 && it.height > 0 }?.let {
                video.resize.invoke(song, true, tabletVideoSize(base, it))
            }
        }
        return changed
    }

    private fun layoutTop(ancestor: ViewGroup, view: View): Int {
        view.getDrawingRect(artworkLayoutBounds)
        ancestor.offsetDescendantRectToMyCoords(view, artworkLayoutBounds)
        return artworkLayoutBounds.top
    }

    private fun resetArtwork() {
        native.resetCover.invoke(nativeCallback)
        native.coverFrame.invoke(nativeCallback, slide)
    }

    private fun canTransformSong(): Boolean = FragmentTabletArtworkPolicy.canTransformSong(
        (paneField.get(controller) as? Enum<*>)?.name,
        switchingField.getBoolean(controller), transitionField.getBoolean(controller))

    fun restore() {
        songColumn?.fullscreen(false)
        if (!installed || closing || destroyed || pending || saved()) return
        closing = true
        val tx = transaction()
        for (name in listOf("LYRICS", "QUEUE")) fragment(name)?.takeIf {
            native.fragmentId.invoke(it) == right.id
        }?.let { native.remove.invoke(tx, it) }
        commit(tx) {
            stopObserver()
            restoreDecorations()
            val index = player.indexOfChild(wrapper).coerceAtLeast(0)
            wrapper.removeView(songHost)
            wrapper.removeView(right)
            player.removeView(wrapper)
            player.addView(songHost, index.coerceAtMost(player.childCount), originalParams)
            installed = false; closing = false
            // Keep the native left state (including QUEUE) consistent with its attached fragment.
            contentAttached = false
            native.refresh.invoke(controller)
            root.invalidate()
            root.post {
                if (!destroyed) {
                    resetArtwork()
                    FragmentTabletDualPaneCoordinator.onRestored(controller)
                }
            }
        }
    }

    /** Keep the native Snackbar anchor and layout slot; only suppress its painted seam. */
    private fun suppressHostBottomDivider() {
        val divider = bottomDivider ?: return
        if (divider.parent === songHost && divider.visibility == View.VISIBLE) {
            bottomDividerVisibility?.set(View.INVISIBLE)
        }
    }

    /**
     * Fixes cold-landscape / Carlink black background & black cover where the player expands
     * without ever having rendered in portrait first: rebuilds missing background_layers shader
     * and reconciles artwork sizing/visibility ONLY when expanded (never touching collapsed mini alpha).
     */
    private fun ensureExpandedBackgroundAndArtwork(settledExpanded: Boolean) {
        if (!settledExpanded) {
            expandedRecoveryTriggered = false
            // When fully collapsed on the main menu, ensure fullscreen background_layers stays
            // transparent so it never bleeds behind the bottom floating mini-player bar.
            if (slide < 0.01f) {
                runCatching {
                    find(root, "background_layers")?.let { bg ->
                        if (bg.alpha > 0f) bg.alpha = 0f
                    }
                }
            }
            return
        }
        runCatching {
            val bgLayers = find(root, "background_layers")
            if (bgLayers != null) {
                if (bgLayers.visibility != View.VISIBLE) bgLayers.visibility = View.VISIBLE
                if (bgLayers.alpha < 0.99f) bgLayers.alpha = 1f
            }
            if (songHost.visibility != View.VISIBLE) songHost.visibility = View.VISIBLE
            if (songHost.alpha < 0.99f) songHost.alpha = 1f

            // Apple Music's PlayerMainFragment$i.d() skips its D0() fade-in loop when
            // e == true && slide >= 1.0f on cold-landscape / Carlink expansion, leaving
            // title, player_controls, list_favorite_icon, and list_left_icon stuck at alpha 0f
            // (invisible yet clickable). Restore them whenever settled expanded.
            for (name in listOf("title", "player_controls", "list_favorite_icon", "list_left_icon")) {
                find(songHost, name)?.let { v ->
                    if (v.visibility != View.VISIBLE) v.visibility = View.VISIBLE
                    if (v.alpha < 0.99f) v.alpha = 1f
                }
            }

            val songFrag = songFragment
            val inVideoMode = songFrag != null && runCatching { video.videoMode.getBoolean(songFrag) }.getOrDefault(false)
            if (!inVideoMode) {
                val ac = artworkContainer ?: find(songHost, "artwork_container")
                ac?.let { container ->
                    if (container.visibility != View.VISIBLE) container.visibility = View.VISIBLE
                    if (container.alpha < 0.99f) container.alpha = 1f
                    if (container.width <= 1 || container.height <= 1) {
                        if (styleArtwork(prepareNativeSize = true)) {
                            container.requestLayout()
                            root.requestLayout()
                        }
                    }
                }
                cover?.let { c ->
                    if (c.visibility != View.VISIBLE) c.visibility = View.VISIBLE
                    if (c.alpha < 0.99f) c.alpha = 1f
                }
                find(songHost, video.imageName)?.let { img ->
                    if (img.visibility != View.VISIBLE) img.visibility = View.VISIBLE
                    if (img.alpha < 0.99f) img.alpha = 1f
                }
            }

            if (!expandedRecoveryTriggered) {
                expandedRecoveryTriggered = true
                val kick = {
                    if (!destroyed && installed && slide >= .999f) {
                        runCatching {
                            FragmentPlayerBackgroundRecovery.requestRestore(root)
                            FragmentPlayerArtworkRecovery.requestReconcile(controller, root)
                            val ac = artworkContainer ?: find(songHost, "artwork_container")
                            val c = cover
                            if ((ac != null && (ac.width <= 1 || ac.height <= 1)) ||
                                (c != null && (c.width <= 1 || c.height <= 1))
                            ) {
                                styleArtwork(prepareNativeSize = true)
                                ac?.requestLayout()
                                root.requestLayout()
                            }
                            find(root, "background_layers")?.let { bg ->
                                if (slide >= .999f && bg.alpha < 0.99f) bg.alpha = 1f
                                bg.invalidate()
                            }
                        }
                    }
                }
                kick()
                root.postDelayed({ kick() }, 150L)
                root.postDelayed({ kick() }, 500L)
            }
        }
    }

    private fun sheetCornerRadiusPx(): Float {
        cachedSheetCornerRadius?.let { return it }
        val resId = root.resources.getIdentifier(
            "player_sheet_corner_radius", "dimen", dev.amenhancer.ultrawide.ModuleConstants.TARGET_PACKAGE,
        )
        val px = if (resId != 0) runCatching { root.resources.getDimension(resId) }.getOrDefault(0f) else 0f
        cachedSheetCornerRadius = px
        return px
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

    /**
     * Remove top rounded corners in ultrawide fullscreen WITHOUT replacing ViewOutlineProvider
     * (Apple Music casts motion_switcher.outlineProvider to PlayerMainFragment$j) and WITHOUT
     * clearing sheet/player backgrounds.
     *
     * LyricsBackgroundLayerView draws its dynamic shader through an internal Path built with
     * `player_sheet_corner_radius`, plus a GradientDrawable background (`bg_lyrics_page_default`).
     */
    private fun squareExpandedBackgroundCorners() {
        runCatching {
            val expectedRadius = sheetCornerRadiusPx()
            val bg = find(root, "background_layers")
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

            if (!cornersSquared) {
                val sheet = root.parent as? View
                for (host in listOfNotNull(bg, player, sheet)) {
                    val drawable = host.background
                    if (drawable is GradientDrawable) {
                        (drawable.mutate() as? GradientDrawable)?.cornerRadius = 0f
                    }
                }
                cornersSquared = true
            }

            val motionSwitcher = find(root, "motion_switcher")
            val provider = motionSwitcher?.outlineProvider
            if (provider != null && provider !== motionRadiusProvider &&
                provider.javaClass.name.startsWith("com.apple.android.music.")
            ) {
                val rf = findFloatFieldMatching(provider, expectedRadius)
                if (rf != null) {
                    rf.setFloat(provider, 0f)
                    motionRadiusField = rf
                    motionRadiusProvider = provider
                    motionSwitcher.invalidateOutline()
                }
            }
        }
    }

    private fun restoreBackgroundCorners() {
        runCatching {
            val expectedRadius = sheetCornerRadiusPx()
            if (expectedRadius > 0.5f) {
                find(root, "background_layers")?.let { bg ->
                    bgRadiusField?.let { f -> f.setFloat(bg, expectedRadius) }
                    if (bg.width > 0 && bg.height > 0) {
                        bgPathField?.let { pf ->
                            val r = expectedRadius
                            val rounded = Path().apply {
                                addRoundRect(
                                    0f, 0f, bg.width.toFloat(), bg.height.toFloat(),
                                    floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f),
                                    Path.Direction.CW,
                                )
                            }
                            pf.set(bg, rounded)
                            bg.invalidate()
                        }
                    }
                }
                val provider = motionRadiusProvider
                val rf = motionRadiusField
                if (provider != null && rf != null) {
                    rf.setFloat(provider, expectedRadius)
                    find(root, "motion_switcher")?.invalidateOutline()
                }
            }
        }
        lastSquaredBgWidth = -1
        lastSquaredBgHeight = -1
        cornersSquared = false
        motionRadiusProvider = null
        motionRadiusField = null
    }

    private fun restoreDecorations() {
        expandedRecoveryTriggered = false
        unregisterSplitMode()
        restoreBackgroundCorners()
        keepExpandedCoverSize(false)
        right.translationX = 0f
        bottomDividerVisibility?.close()
        songColumn?.close(); songColumn = null
        components?.close(); components = null
        componentsFailed = false
        controlsDirty = true; controlsInsets = null
        paneMotion.close()
        right.visibility = View.VISIBLE
        hidden.forEach { (view, visibility) -> view.visibility = visibility }; hidden.clear()
        margins.forEach { (view, top) -> (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let { it.topMargin = top; view.layoutParams = it } }; margins.clear()
        artworkLease?.close(); artworkLease = null
        releaseArtworkBaseline()
        restoreSongLayout()
        cover = null; artworkContainer = null
        songFragment = null; rightRoot = null; chrome = emptyList()
    }

    private fun stopObserver() {
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this); observer = null
        songHost.removeOnLayoutChangeListener(artworkListener)
        artworkContainer?.removeOnLayoutChangeListener(artworkListener)
        (artworkContainer?.parent as? View)?.removeOnLayoutChangeListener(artworkListener)
    }
    fun destroy() {
        destroyed = true; stopObserver()
        expandedRecoveryTriggered = false
        unregisterSplitMode()
        bottomDividerVisibility?.close()
        songColumn?.close(); songColumn = null
        components?.close(); components = null
        paneMotion.close()
        artworkLease?.close(); artworkLease = null; songFragment = null
        releaseArtworkBaseline()
        restoreSongLayout()
        hidden.clear(); margins.clear(); cover = null
    }
    private fun find(parent: View, name: String): View? = ids.getOrPut(name) { parent.resources.getIdentifier(name, "id", dev.amenhancer.ultrawide.ModuleConstants.TARGET_PACKAGE) }
        .takeIf { it != 0 }?.let { parent.findViewById(it) }
}
