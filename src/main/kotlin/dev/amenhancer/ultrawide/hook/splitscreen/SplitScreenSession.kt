package dev.amenhancer.ultrawide.hook.splitscreen

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import dev.amenhancer.ultrawide.hook.FragmentPlayerBackgroundRecovery
import dev.amenhancer.ultrawide.hook.ModernXposedRuntime
import dev.amenhancer.ultrawide.hook.TabletArtworkLayoutPolicy
import dev.amenhancer.ultrawide.hook.TabletModeQualifier
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Unified landscape/ultrawide session inside Apple Music 7.0+'s `MusicContentFragment`:
 *
 * - Default browsing state (`Mode.SPLIT`):
 *   - Left pane: stock Apple Music browsing UI (`blur_target` + aligned `top_nav_tabs`), mini-player hidden.
 *   - Center seam: thin 1dp hairline + compact draggable slider pill (double-tap resets 50/50).
 *   - Right pane: clean vertical Now Playing card (Title -> Artist -> Paused-scale Cover -> Progress -> 3 Buttons).
 *   - Tapping the right cover smoothly slides the full 3-column ultrawide player UP from the bottom over both panes.
 *
 * - Fullscreen playback state (`Mode.FULLSCREEN`):
 *   - `player_sheet_container` spans full screen with `FragmentTabletDualPaneSession`'s 3-column ultrawide layout.
 *   - Tapping the fullscreen cover (or pressing Back) smoothly slides the fullscreen player DOWN back to split-screen.
 *
 * Keeps immersive fullscreen continuously active across both states so system bars never toggle and
 * the main screen never jumps down with a white top strip.
 */
internal class SplitScreenSession(
    private val root: ViewGroup,
    private val sheet: View,
    private val coordinator: ViewGroup,
    private val bridge: BottomSheetBridge,
) : ViewTreeObserver.OnPreDrawListener, View.OnLayoutChangeListener {

    private data class SavedLayout(
        val width: Int,
        val height: Int,
        val leftMargin: Int,
        val topMargin: Int,
        val rightMargin: Int,
        val bottomMargin: Int,
    )

    private data class SavedPresentation(
        val visibility: Int,
        val alpha: Float,
        val scaleX: Float,
        val scaleY: Float,
        val translationX: Float,
        val translationY: Float,
        val background: Drawable?,
        val foreground: Drawable?,
    )

    private val context: Context = coordinator.context
    private val appContext: Context = context.applicationContext ?: context
    private val density: Float = context.resources.displayMetrics.density
    private val projectionDisplay: Boolean = TabletModeQualifier.isProjectionDisplay(coordinator)
    private val dividerWidthPx: Int = (2f * density).roundToInt().coerceAtLeast(2)
    private val handleHitWidthPx: Int = (20f * density).roundToInt().coerceAtLeast(18)
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private var browsePercent = TabletArtworkLayoutPolicy.layout.browsePercent
    private var dragState = SplitDragStateMachine(loadPersistedRatio())

    private val savedLayouts = IdentityHashMap<View, SavedLayout>()
    private val savedPresentations = IdentityHashMap<View, SavedPresentation>()
    private val hiddenMiniIds: Set<Int> = MINI_VIEW_NAMES.mapNotNull { resId(it) }.toSet()
    private val disabledBlurIds: Set<Int> = LEFT_BLUR_VIEW_NAMES.mapNotNull { resId(it) }.toSet()
    private val knownLeftNavIds: Set<Int> = KNOWN_LEFT_NAV_NAMES.mapNotNull { resId(it) }.toSet()
    private val topNavId: Int? = resId("top_nav_tabs")
    private val blurTargetId: Int? = resId("blur_target")
    private val tabNavHostId: Int? = resId("tab_navigation_host")

    private val guardedLeftViews: MutableSet<View> = Collections.newSetFromMap(IdentityHashMap())
    private val suppressedScrimViews: MutableSet<View> = Collections.newSetFromMap(IdentityHashMap())

    private val rightPlayerLayout = SplitRightPlayerLayout(sheet, context.packageName) {
        enterFullscreen()
    }
    private val libraryLayoutOptimizer = SplitLibraryLayoutOptimizer(context)

    private val parentScreenLocation = IntArray(2)
    private val navLoc = IntArray(2)
    private val candLoc = IntArray(2)
    private val rootLoc = IntArray(2)
    private val dividerHandle: SplitDividerHandleView
    private val previewOverlay: SplitDragPreviewOverlay
    private val rightBackdropOverlay: ImageView

    private var savedSheetElevation: Float = sheet.elevation
    private var savedSheetTranslationZ: Float = sheet.translationZ
    private var fullscreenWindow: Window? = null
    private var savedCutoutMode: Int = 0
    private var mode: UltrawideSplitModeState.Mode = UltrawideSplitModeState.Mode.INACTIVE
    private var transitioning: Boolean = false
    private var transitionAnimator: ValueAnimator? = null
    private var cachedRightSnapshot: Bitmap? = null
    private var cachedSnapshotTitle: String? = null
    private var lastAppliedBounds: SplitBounds? = null
    private var lastRootChildCount: Int = -1
    private var lastCoordChildCount: Int = -1
    private var lastExpandAttemptMs: Long = 0L
    private var lastNavAlignMs: Long = 0L
    private var lastBlurScanMs: Long = 0L
    private var lastLibraryOptMs: Long = 0L
    private var wasSheetExpanded: Boolean = false
    private var coldStartRecoveryScheduled: Boolean = false
    private var closed: Boolean = false
    private var backInvokedRegisteredActivity: Activity? = null
    private var backInvokedCallback: Any? = null

    // Interactive fullscreen swipe-down gesture state.
    private val touchSlopPx: Int = ViewConfiguration.get(context).scaledTouchSlop
    private var swipePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var swipeDownRawX: Float = 0f
    private var swipeDownRawY: Float = 0f
    private var swipeEligible: Boolean = false
    private var interactiveDragging: Boolean = false
    private var swipeScrollableTarget: View? = null
    private var swipeVelocityTracker: VelocityTracker? = null
    private val hitTestLocation = IntArray(2)

    val isManagedActive: Boolean get() = !closed && mode != UltrawideSplitModeState.Mode.INACTIVE

    init {
        UltrawideSplitModeState.registerSplitSession(sheet, this)

        rightBackdropOverlay = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            visibility = View.GONE
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            elevation = 0f
            translationZ = Z_BACKDROP_DP * density
        }
        previewOverlay = SplitDragPreviewOverlay(context).apply {
            elevation = 0f
            translationZ = Z_PREVIEW_DP * density
        }
        dividerHandle = SplitDividerHandleView(
            context = context,
            parentLocalXOfRawX = { rawX ->
                coordinator.getLocationOnScreen(parentScreenLocation)
                rawX - parentScreenLocation[0].toFloat()
            },
            onPreviewStart = { localX ->
                val bounds = dragState.startDrag(localX, coordinator.width, dividerWidthPx)
                previewOverlay.bringToFront()
                previewOverlay.showPreview(bounds)
            },
            onPreviewMove = { localX ->
                val bounds = dragState.updateDrag(localX, coordinator.width, dividerWidthPx)
                previewOverlay.showPreview(bounds)
            },
            onPreviewEnd = { commit ->
                previewOverlay.hidePreview()
                if (dragState.finishDrag(commit)) {
                    recycleRightSnapshot()
                    persistRatio(dragState.committedRatio)
                    applySplitLayout(forceRequestLayout = true)
                    coordinator.post {
                        if (!closed && mode == UltrawideSplitModeState.Mode.SPLIT) {
                            applySplitLayout(forceRequestLayout = false)
                        }
                    }
                }
            },
            onDoubleTapReset = {
                previewOverlay.hidePreview()
                if (dragState.resetToHalf()) {
                    recycleRightSnapshot()
                    persistRatio(dragState.committedRatio)
                    applySplitLayout(forceRequestLayout = true)
                }
            },
        ).apply {
            elevation = 0f
            translationZ = Z_DIVIDER_DP * density
            visibility = View.GONE
        }

        mountSplitChrome()
        coordinator.addOnLayoutChangeListener(this)
        coordinator.viewTreeObserver.addOnPreDrawListener(this)
        coordinator.post {
            if (!closed) {
                evaluateModeAndApply(forceRequestLayout = true)
            }
        }
        ModernXposedRuntime.log("Unified SplitScreenSession attached (root=${root.javaClass.simpleName}, coordinator=${coordinator.javaClass.simpleName})")
    }

    fun ownsBehavior(behavior: Any, candidateSheet: View?): Boolean {
        if (!isManagedActive) return false
        if (candidateSheet != null && candidateSheet !== sheet) return false
        return bridge.behaviorOf(sheet) === behavior
    }

    fun guardsLeftView(view: View): Boolean = isManagedActive && guardedLeftViews.contains(view)

    fun suppressesScrimView(view: View): Boolean = isManagedActive && suppressedScrimViews.contains(view)

    /**
     * Smoothly slides the full 3-column ultrawide player UP from the bottom over both split panes.
     */
    fun enterFullscreen(): Boolean {
        if (closed || transitioning || mode != UltrawideSplitModeState.Mode.SPLIT) return false
        val totalWidth = coordinator.width
        val totalHeight = coordinator.height
        if (totalWidth <= 0 || totalHeight <= 0) return false
        val bounds = SplitRatioPolicy.computeBounds(totalWidth, dividerWidthPx, dragState.committedRatio)

        // 1. Snapshot the current right split-screen pane so both split panes stay visible underneath during slide-up.
        captureRightPaneSnapshot(bounds, totalHeight)
        showRightBackdrop(bounds, totalHeight)

        // 2. Switch cleanly from SPLIT -> FULLSCREEN before starting the upward slide.
        transitioning = true
        previewOverlay.hidePreview()
        rightPlayerLayout.close()

        // Expand sheet to full screen BEFORE waking up FragmentTabletDualPaneSession so player.width
        // is already totalWidth when 3-column geometry, controls, and artwork compute their first frame.
        savedSheetElevation = sheet.elevation
        savedSheetTranslationZ = sheet.translationZ
        elevateSheetAboveSplitChrome()
        applyFullscreenSheetBounds(totalWidth)

        val wSpec = View.MeasureSpec.makeMeasureSpec(totalWidth, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(totalHeight, View.MeasureSpec.EXACTLY)
        sheet.measure(wSpec, hSpec)
        sheet.layout(0, 0, totalWidth, totalHeight)

        mode = UltrawideSplitModeState.Mode.FULLSCREEN
        UltrawideSplitModeState.setMode(sheet, mode)
        setFullscreenBackInvokedCallback(true)

        // Second synchronous measure/layout pass after 3-column controls & artwork constraints are applied.
        sheet.measure(wSpec, hSpec)
        sheet.layout(0, 0, totalWidth, totalHeight)
        sheet.translationY = totalHeight.toFloat()
        sheet.visibility = View.VISIBLE
        sheet.alpha = 1f

        transitionAnimator?.cancel()
        transitionAnimator = ValueAnimator.ofFloat(totalHeight.toFloat(), 0f).apply {
            duration = ENTER_FULLSCREEN_DURATION_MS
            interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
            addUpdateListener { anim ->
                if (!closed) {
                    sheet.translationY = anim.animatedValue as Float
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (closed) return
                    transitioning = false
                    sheet.translationY = 0f
                    dividerHandle.visibility = View.GONE
                    rightBackdropOverlay.visibility = View.GONE
                    coordinator.requestLayout()
                }
            })
            start()
        }
        return true
    }

    /**
     * Smoothly slides the fullscreen 3-column player DOWN off the bottom edge, revealing both
     * the left browsing screen and the right split-screen player underneath.
     */
    fun exitFullscreen(): Boolean {
        if (closed || transitioning || mode != UltrawideSplitModeState.Mode.FULLSCREEN) return false
        val totalWidth = coordinator.width
        val totalHeight = coordinator.height
        if (totalWidth <= 0 || totalHeight <= 0) return false
        val bounds = SplitRatioPolicy.computeBounds(totalWidth, dividerWidthPx, dragState.committedRatio)

        cancelInteractiveSwipeState()
        setFullscreenBackInvokedCallback(false)
        transitioning = true

        // Reveal live left pane + center divider + right backdrop underneath the sliding fullscreen sheet.
        hideMiniAndScrimViews()
        enforceLeftPaneVisibility()
        positionDividerHandle(bounds)
        dividerHandle.visibility = View.VISIBLE
        prepareExitBackdrop(bounds, totalHeight)
        showRightBackdrop(bounds, totalHeight)

        // Ensure sheet stays strictly above left pane, divider, and backdrop while sliding down.
        elevateSheetAboveSplitChrome()
        val startY = sheet.translationY.coerceIn(0f, totalHeight.toFloat())
        val remainingFraction = ((totalHeight - startY) / totalHeight.toFloat()).coerceIn(0.25f, 1f)
        val durationMs = (EXIT_FULLSCREEN_DURATION_MS * remainingFraction).roundToInt().toLong().coerceAtLeast(110L)

        transitionAnimator?.cancel()
        transitionAnimator = ValueAnimator.ofFloat(startY, totalHeight.toFloat()).apply {
            duration = durationMs
            interpolator = PathInterpolator(0.32f, 0.72f, 0f, 1f)
            addUpdateListener { anim ->
                if (!closed) {
                    sheet.translationY = anim.animatedValue as Float
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (closed) return
                    transitioning = false
                    mode = UltrawideSplitModeState.Mode.SPLIT
                    UltrawideSplitModeState.setMode(sheet, mode)

                    // Restore sheet Z BEHIND rightBackdropOverlay while synchronously measuring & laying
                    // out the docked right split pane, so cover & background settle cleanly with zero jump.
                    restoreSheetElevation()
                    sheet.translationY = 0f
                    applySplitLayout(forceRequestLayout = true)
                    val wSpec = View.MeasureSpec.makeMeasureSpec(bounds.rightWidth, View.MeasureSpec.EXACTLY)
                    val hSpec = View.MeasureSpec.makeMeasureSpec(totalHeight, View.MeasureSpec.EXACTLY)
                    sheet.measure(wSpec, hSpec)
                    sheet.layout(bounds.rightLeft, 0, bounds.rightLeft + bounds.rightWidth, totalHeight)
                    rightPlayerLayout.apply(bounds.rightWidth, totalHeight, force = true)
                    sheet.measure(wSpec, hSpec)
                    sheet.layout(bounds.rightLeft, 0, bounds.rightLeft + bounds.rightWidth, totalHeight)
                    sheet.invalidate()

                    // Wait two vsync frames so background_layers shader and cover finish rendering at
                    // split width underneath, then cross-fade rightBackdropOverlay smoothly away.
                    coordinator.postOnAnimation {
                        if (closed || mode != UltrawideSplitModeState.Mode.SPLIT) return@postOnAnimation
                        rightPlayerLayout.apply(bounds.rightWidth, coordinator.height, force = true)
                        coordinator.postOnAnimation {
                            if (closed || mode != UltrawideSplitModeState.Mode.SPLIT) return@postOnAnimation
                            rightBackdropOverlay.animate().cancel()
                            rightBackdropOverlay.animate()
                                .alpha(0f)
                                .setDuration(180L)
                                .setInterpolator(PathInterpolator(0.25f, 0.1f, 0.25f, 1f))
                                .withEndAction {
                                    if (!closed && mode == UltrawideSplitModeState.Mode.SPLIT) {
                                        rightBackdropOverlay.visibility = View.GONE
                                        rightBackdropOverlay.alpha = 1f
                                    }
                                }
                                .start()
                        }
                    }
                }
            })
            start()
        }
        return true
    }

    fun exitFullscreenIfActive(): Boolean {
        if (closed || mode != UltrawideSplitModeState.Mode.FULLSCREEN) return false
        return exitFullscreen()
    }

    /**
     * Called when Apple Music natively requests collapsing the player sheet (e.g., tapping
     * artist/album/title or "Go to Artist/Album" in the 3-dot menu). While in fullscreen,
     * smoothly slide down to split-screen so the navigated page on the left pane is revealed.
     */
    fun onHostCollapseRequested(behavior: Any? = null) {
        if (closed) return
        val pendingNavActions = behavior?.let { bridge.drainPendingCollapseActions(it) }.orEmpty()
        val shouldExitFullscreen = !transitioning && mode == UltrawideSplitModeState.Mode.FULLSCREEN
        if (!shouldExitFullscreen && pendingNavActions.isEmpty()) return
        coordinator.post {
            if (closed) return@post
            if (shouldExitFullscreen && !transitioning && mode == UltrawideSplitModeState.Mode.FULLSCREEN) {
                exitFullscreen()
            }
            for (action in pendingNavActions) {
                runCatching { action.run() }
                    .onFailure { ModernXposedRuntime.log("Pending collapse navigation failed", it) }
            }
        }
    }

    /**
     * Handles interactive downward swipe-to-dismiss in fullscreen mode while preserving normal
     * taps (cover/controls), horizontal scrubbing (seekbar/volume), and vertical lyrics scrolling.
     *
     * Returns true ONLY when the touch event has been consumed by an active swipe-down drag.
     */
    fun onFullscreenTouchEvent(event: MotionEvent): Boolean {
        if (closed || transitioning || mode != UltrawideSplitModeState.Mode.FULLSCREEN) {
            if (interactiveDragging) cancelInteractiveSwipeState()
            return false
        }
        val totalWidth = coordinator.width
        val totalHeight = coordinator.height
        if (totalWidth <= 0 || totalHeight <= 0) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelInteractiveSwipeState()
                val rawX = event.rawX
                val rawY = event.rawY
                if (!isPointInsideView(sheet, rawX, rawY)) {
                    swipeEligible = false
                    return false
                }
                swipePointerId = event.getPointerId(0)
                swipeDownRawX = rawX
                swipeDownRawY = rawY
                swipeEligible = !isInsideHorizontalScrubber(sheet, rawX, rawY)
                swipeScrollableTarget = if (swipeEligible) {
                    findVerticallyScrollableUnder(sheet, rawX, rawY)
                } else {
                    null
                }
                if (swipeEligible) {
                    swipeVelocityTracker = VelocityTracker.obtain().also { it.addMovement(event) }
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (!swipeEligible && !interactiveDragging) return false
                val idx = event.findPointerIndex(swipePointerId)
                if (idx < 0) return interactiveDragging
                swipeVelocityTracker?.addMovement(event)
                val dx = event.rawX - swipeDownRawX
                val dy = event.rawY - swipeDownRawY

                if (!interactiveDragging) {
                    if (abs(dx) > touchSlopPx && abs(dx) > abs(dy)) {
                        // Horizontal gesture (e.g. seekbar / swipe): release eligibility.
                        cancelInteractiveSwipeState()
                        return false
                    }
                    if (dy < -touchSlopPx) {
                        // Upward gesture (e.g. scrolling lyrics down): release eligibility.
                        cancelInteractiveSwipeState()
                        return false
                    }
                    if (dy > touchSlopPx * 1.25f && dy > abs(dx) * 1.35f) {
                        val scrollable = swipeScrollableTarget
                        if (scrollable != null && scrollable.canScrollVertically(-1)) {
                            // User is scrolling lyrics/queue back upward; do not hijack.
                            cancelInteractiveSwipeState()
                            return false
                        }
                        beginInteractiveSwipeDown(totalWidth, totalHeight, event)
                        sheet.translationY = (dy - touchSlopPx).coerceAtLeast(0f)
                        return true
                    }
                    return false
                }

                sheet.translationY = (dy - touchSlopPx).coerceAtLeast(0f)
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!interactiveDragging) {
                    cancelInteractiveSwipeState()
                    return false
                }
                swipeVelocityTracker?.addMovement(event)
                swipeVelocityTracker?.computeCurrentVelocity(1000)
                val velocityY = swipeVelocityTracker?.yVelocity ?: 0f
                val dragY = sheet.translationY
                val dismiss = event.actionMasked == MotionEvent.ACTION_UP &&
                    (dragY >= totalHeight * 0.14f || (dragY >= touchSlopPx * 2f && velocityY >= 750f * density))
                cancelInteractiveSwipeState()
                if (dismiss) {
                    exitFullscreen()
                } else {
                    snapBackFullscreenFromDrag()
                }
                return true
            }
        }
        return interactiveDragging
    }

    private fun beginInteractiveSwipeDown(totalWidth: Int, totalHeight: Int, triggerEvent: MotionEvent) {
        interactiveDragging = true
        val bounds = SplitRatioPolicy.computeBounds(totalWidth, dividerWidthPx, dragState.committedRatio)
        hideMiniAndScrimViews()
        enforceLeftPaneVisibility()
        positionDividerHandle(bounds)
        dividerHandle.visibility = View.VISIBLE
        prepareExitBackdrop(bounds, totalHeight)
        showRightBackdrop(bounds, totalHeight)
        elevateSheetAboveSplitChrome()

        // Cancel any in-progress child touch (cover/buttons) so releasing the drag never fires a click.
        val cancel = MotionEvent.obtain(triggerEvent).apply {
            action = MotionEvent.ACTION_CANCEL
        }
        runCatching { sheet.dispatchTouchEvent(cancel) }
        cancel.recycle()
    }

    private fun snapBackFullscreenFromDrag() {
        if (closed || mode != UltrawideSplitModeState.Mode.FULLSCREEN) return
        val startY = sheet.translationY
        if (startY <= 0.5f) {
            sheet.translationY = 0f
            dividerHandle.visibility = View.GONE
            rightBackdropOverlay.visibility = View.GONE
            return
        }
        transitioning = true
        transitionAnimator?.cancel()
        transitionAnimator = ValueAnimator.ofFloat(startY, 0f).apply {
            duration = 180L
            interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
            addUpdateListener { anim ->
                if (!closed) sheet.translationY = anim.animatedValue as Float
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (closed) return
                    transitioning = false
                    sheet.translationY = 0f
                    dividerHandle.visibility = View.GONE
                    rightBackdropOverlay.visibility = View.GONE
                }
            })
            start()
        }
    }

    private fun cancelInteractiveSwipeState() {
        interactiveDragging = false
        swipeEligible = false
        swipePointerId = MotionEvent.INVALID_POINTER_ID
        swipeScrollableTarget = null
        swipeVelocityTracker?.recycle()
        swipeVelocityTracker = null
    }

    private fun isPointInsideView(view: View, rawX: Float, rawY: Float): Boolean {
        if (view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) return false
        view.getLocationOnScreen(hitTestLocation)
        val x = hitTestLocation[0]
        val y = hitTestLocation[1]
        return rawX >= x && rawX <= x + view.width && rawY >= y && rawY <= y + view.height
    }

    private fun isInsideHorizontalScrubber(rootView: View, rawX: Float, rawY: Float): Boolean {
        var matched = false
        fun walk(v: View, depth: Int) {
            if (matched || depth > 12 || v.visibility != View.VISIBLE || !v.isShown) return
            if (!isPointInsideView(v, rawX, rawY)) return
            val clsName = v.javaClass.name
            if (v is SeekBar ||
                clsName.contains("SeekBar", ignoreCase = true) ||
                clsName.contains("VolumeSlider", ignoreCase = true) ||
                clsName.contains("Slider", ignoreCase = true)
            ) {
                matched = true
                return
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i), depth + 1)
            }
        }
        walk(rootView, 0)
        return matched
    }

    private fun findVerticallyScrollableUnder(rootView: View, rawX: Float, rawY: Float): View? {
        var found: View? = null
        fun walk(v: View, depth: Int) {
            if (depth > 14 || v.visibility != View.VISIBLE || !v.isShown) return
            if (!isPointInsideView(v, rawX, rawY)) return
            if (v.canScrollVertically(-1) || v.canScrollVertically(1)) {
                found = v
            }
            if (v is ViewGroup) {
                for (i in v.childCount - 1 downTo 0) {
                    walk(v.getChildAt(i), depth + 1)
                }
            }
        }
        walk(rootView, 0)
        return found
    }

    private fun setFullscreenBackInvokedCallback(register: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (!register) {
            val act = backInvokedRegisteredActivity
            val cb = backInvokedCallback as? OnBackInvokedCallback
            if (act != null && cb != null) {
                runCatching { act.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb) }
            }
            backInvokedRegisteredActivity = null
            backInvokedCallback = null
            return
        }
        val act = findActivity(context) ?: return
        if (backInvokedRegisteredActivity === act && backInvokedCallback != null) return
        setFullscreenBackInvokedCallback(false)
        val cb = OnBackInvokedCallback {
            exitFullscreenIfActive()
        }
        runCatching {
            act.onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_OVERLAY,
                cb,
            )
            backInvokedRegisteredActivity = act
            backInvokedCallback = cb
        }
    }

    override fun onLayoutChange(
        v: View,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        oldLeft: Int,
        oldTop: Int,
        oldRight: Int,
        oldBottom: Int,
    ) {
        if (closed || transitioning) return
        val newW = right - left
        val newH = bottom - top
        val oldW = oldRight - oldLeft
        val oldH = oldBottom - oldTop
        if (newW != oldW || newH != oldH || mode == UltrawideSplitModeState.Mode.INACTIVE) {
            evaluateModeAndApply(forceRequestLayout = true)
        }
    }

    override fun onPreDraw(): Boolean {
        if (closed) return true
        val width = coordinator.width
        val height = coordinator.height
        if (width <= 0 || height <= 0) return true

        val shouldManage = SplitRatioPolicy.shouldActivate(width, height, density, projectionDisplay)
        if (!shouldManage) {
            if (mode != UltrawideSplitModeState.Mode.INACTIVE) {
                evaluateModeAndApply(forceRequestLayout = true)
            }
            return true
        }
        if (mode == UltrawideSplitModeState.Mode.INACTIVE) {
            evaluateModeAndApply(forceRequestLayout = true)
            return true
        }

        val requested = TabletArtworkLayoutPolicy.layout.browsePercent
        if (requested != browsePercent && !dragState.isDragging && !transitioning) {
            browsePercent = requested
            inMemoryRatio = null
            dragState = SplitDragStateMachine(loadPersistedRatio())
        }
        val bounds = SplitRatioPolicy.computeBounds(width, dividerWidthPx, dragState.committedRatio)

        // Always keep coordinator background clear & mini/scrim views suppressed so left pane never turns black.
        if (coordinator !== root && coordinator.background != null) {
            savePresentationIfNeeded(coordinator)
            coordinator.background = null
        }

        // Detect late-inflated children or left-pane width drift (fixes cold-start black left screen).
        val blurTarget = blurTargetId?.let { root.findViewById<View>(it) }
        val hierarchyChanged = root.childCount != lastRootChildCount ||
            coordinator.childCount != lastCoordChildCount ||
            (blurTarget != null && blurTarget.width > 0 && blurTarget.width != bounds.leftWidth && !transitioning)

        if (mode == UltrawideSplitModeState.Mode.SPLIT) {
            if (!transitioning && (lastAppliedBounds != bounds || hierarchyChanged)) {
                applySplitLayout(forceRequestLayout = true)
                return true
            }
            hideMiniAndScrimViews()
            enforceLeftPaneVisibility()
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastBlurScanMs >= 300L) {
                lastBlurScanMs = now
                disableLeftBlurViews()
            }
            if (now - lastLibraryOptMs >= 120L) {
                lastLibraryOptMs = now
                optimizeLeftLibraryPages()
            }
            if (!transitioning) {
                enforceRightPlayerExpanded(bounds)
                rightPlayerLayout.apply(bounds.rightWidth, height, force = false)
                if (dividerHandle.visibility != View.VISIBLE) dividerHandle.visibility = View.VISIBLE
                val targetHandleLeft = handleLeftFor(bounds)
                if (dividerHandle.left != targetHandleLeft) {
                    dividerHandle.offsetLeftAndRight(targetHandleLeft - dividerHandle.left)
                }
            }
            return true
        }

        // Mode.FULLSCREEN
        hideMiniAndScrimViews()
        enforceLeftPaneVisibility()
        if (!transitioning && !interactiveDragging) {
            if (lastAppliedBounds != bounds || hierarchyChanged) {
                applyLeftPaneOnlyBounds(bounds)
                applyFullscreenSheetBounds(width)
            }
            enforceFullscreenSheet(width)
            if (dividerHandle.visibility != View.GONE) dividerHandle.visibility = View.GONE
        }
        return true
    }

    fun close() {
        if (closed) return
        closed = true
        cancelInteractiveSwipeState()
        setFullscreenBackInvokedCallback(false)
        transitionAnimator?.cancel()
        transitionAnimator = null
        transitioning = false
        UltrawideSplitModeState.setMode(sheet, UltrawideSplitModeState.Mode.INACTIVE)
        UltrawideSplitModeState.unregisterSplitSession(sheet, this)
        setImmersiveFullscreen(false)
        coordinator.removeOnLayoutChangeListener(this)
        val tree = coordinator.viewTreeObserver
        if (tree.isAlive) {
            tree.removeOnPreDrawListener(this)
        }
        rightPlayerLayout.close()
        libraryLayoutOptimizer.restoreAll()
        recycleRightSnapshot()
        restoreOriginalLayout()
        restoreSheetElevation()
        runCatching { coordinator.removeView(rightBackdropOverlay) }
        runCatching { coordinator.removeView(dividerHandle) }
        runCatching { coordinator.removeView(previewOverlay) }
        guardedLeftViews.clear()
        suppressedScrimViews.clear()
        savedLayouts.clear()
        savedPresentations.clear()
    }

    private fun mountSplitChrome() {
        val backdropParams = createMarginParams(1, ViewGroup.LayoutParams.MATCH_PARENT)
        coordinator.addView(rightBackdropOverlay, backdropParams)

        val handleParams = createMarginParams(handleHitWidthPx, ViewGroup.LayoutParams.MATCH_PARENT)
        coordinator.addView(dividerHandle, handleParams)

        val overlayParams = createMarginParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        coordinator.addView(previewOverlay, overlayParams)
    }

    private fun evaluateModeAndApply(forceRequestLayout: Boolean) {
        val width = coordinator.width
        val height = coordinator.height
        if (width <= 0 || height <= 0) return

        val shouldManage = SplitRatioPolicy.shouldActivate(width, height, density, projectionDisplay)
        if (shouldManage) {
            if (mode == UltrawideSplitModeState.Mode.INACTIVE) {
                mode = UltrawideSplitModeState.Mode.SPLIT
                setImmersiveFullscreen(true)
                UltrawideSplitModeState.setMode(sheet, mode)
                ModernXposedRuntime.log(
                    "Unified SplitScreenSession activated (${width}x$height, density=$density, " +
                        "projection=$projectionDisplay, ratio=${dragState.committedRatio})",
                )
                scheduleColdStartRelayoutKicks()
            }
            if (mode == UltrawideSplitModeState.Mode.SPLIT) {
                applySplitLayout(forceRequestLayout)
            } else {
                val bounds = SplitRatioPolicy.computeBounds(width, dividerWidthPx, dragState.committedRatio)
                applyLeftPaneOnlyBounds(bounds)
                applyFullscreenSheetBounds(width)
            }
        } else if (mode != UltrawideSplitModeState.Mode.INACTIVE) {
            cancelInteractiveSwipeState()
            setFullscreenBackInvokedCallback(false)
            transitionAnimator?.cancel()
            transitioning = false
            mode = UltrawideSplitModeState.Mode.INACTIVE
            UltrawideSplitModeState.setMode(sheet, mode)
            setImmersiveFullscreen(false)
            lastAppliedBounds = null
            previewOverlay.hidePreview()
            dividerHandle.visibility = View.GONE
            rightBackdropOverlay.visibility = View.GONE
            rightPlayerLayout.close()
            libraryLayoutOptimizer.restoreAll()
            recycleRightSnapshot()
            guardedLeftViews.clear()
            suppressedScrimViews.clear()
            restoreSheetElevation()
            restoreOriginalLayout()
            ModernXposedRuntime.log(
                "Unified SplitScreenSession deactivated (${width}x$height, density=$density, projection=$projectionDisplay)",
            )
        }
    }

    private fun scheduleColdStartRelayoutKicks() {
        if (coldStartRecoveryScheduled) return
        coldStartRecoveryScheduled = true
        for (delayMs in longArrayOf(120L, 350L, 750L)) {
            coordinator.postDelayed({
                if (!closed && mode == UltrawideSplitModeState.Mode.SPLIT && !transitioning) {
                    applySplitLayout(forceRequestLayout = true)
                    UltrawideSplitModeState.notifySheetSettledExpanded(sheet)
                    // Also trigger cold-landscape shader recovery for the right split pane background.
                    runCatching { FragmentPlayerBackgroundRecovery.requestRestore(sheet) }
                }
            }, delayMs)
        }
    }

    private fun applySplitLayout(forceRequestLayout: Boolean) {
        val totalWidth = coordinator.width
        val totalHeight = coordinator.height
        if (totalWidth <= 0 || totalHeight <= 0 || mode != UltrawideSplitModeState.Mode.SPLIT) return

        val bounds = SplitRatioPolicy.computeBounds(totalWidth, dividerWidthPx, dragState.committedRatio)
        lastAppliedBounds = bounds

        var anyLayoutChanged = applyLeftPaneOnlyBounds(bounds)
        if (applySheetBounds(sheet, bounds)) anyLayoutChanged = true
        if (positionDividerHandle(bounds)) anyLayoutChanged = true
        if (dividerHandle.visibility != View.VISIBLE) {
            dividerHandle.visibility = View.VISIBLE
        }

        disableLeftBlurViews()
        hideMiniAndScrimViews()
        enforceLeftPaneVisibility()
        optimizeLeftLibraryPages()
        enforceRightPlayerExpanded(bounds)
        rightPlayerLayout.apply(bounds.rightWidth, totalHeight, force = true)

        if (anyLayoutChanged || forceRequestLayout) {
            root.requestLayout()
            coordinator.requestLayout()
            sheet.requestLayout()
            coordinator.invalidate()
        }
    }

    private fun applyLeftPaneOnlyBounds(bounds: SplitBounds): Boolean {
        val totalWidth = bounds.totalWidth
        val leftReserveRightMargin = totalWidth - bounds.leftWidth
        var anyLayoutChanged = false
        guardedLeftViews.clear()
        suppressedScrimViews.clear()
        lastRootChildCount = root.childCount
        lastCoordChildCount = coordinator.childCount

        if (coordinator !== root) {
            savePresentationIfNeeded(coordinator)
            if (coordinator.background != null) coordinator.background = null
        }

        val containers = if (root === coordinator) listOf(coordinator) else listOf(root, coordinator)
        val blurTarget = blurTargetId?.let { root.findViewById<View>(it) }

        for (container in containers) {
            for (i in 0 until container.childCount) {
                val child = container.getChildAt(i)
                if (child === dividerHandle || child === previewOverlay || child === rightBackdropOverlay ||
                    child === coordinator || child === sheet
                ) {
                    continue
                }
                if (isAncestorOf(child, sheet)) continue
                if (isScrimOrMiniOverlay(child, blurTarget)) {
                    suppressOverlayView(child)
                    continue
                }
                registerKnownLeftViews(child, blurTarget)
                if (applyLeftChildBounds(child, bounds, leftReserveRightMargin)) {
                    anyLayoutChanged = true
                }
            }
        }

        if (blurTarget != null) {
            registerKnownLeftViews(blurTarget, blurTarget)
            if (applyLeftChildBounds(blurTarget, bounds, leftReserveRightMargin)) {
                anyLayoutChanged = true
            }
            if (blurTarget.foreground != null) {
                savePresentationIfNeeded(blurTarget)
                blurTarget.foreground = null
            }
        }
        return anyLayoutChanged
    }

    private fun positionDividerHandle(bounds: SplitBounds): Boolean {
        val handleLp = dividerHandle.layoutParams as? ViewGroup.MarginLayoutParams ?: return false
        val targetHandleLeft = handleLeftFor(bounds)
        var changed = false
        if (handleLp.width != handleHitWidthPx) {
            handleLp.width = handleHitWidthPx
            changed = true
        }
        if (handleLp.leftMargin != targetHandleLeft) {
            handleLp.leftMargin = targetHandleLeft
            changed = true
        }
        if (handleLp.rightMargin != 0) {
            handleLp.rightMargin = 0
            changed = true
        }
        if (changed) {
            dividerHandle.layoutParams = handleLp
        }
        return changed
    }

    private fun applyLeftChildBounds(child: View, bounds: SplitBounds, leftReserveRightMargin: Int): Boolean {
        val lp = child.layoutParams as? ViewGroup.MarginLayoutParams ?: return false
        val orig = saveLayoutIfNeeded(child, lp)
        var changed = false
        if (orig.width == ViewGroup.LayoutParams.MATCH_PARENT) {
            if (lp.width != bounds.leftWidth) {
                lp.width = bounds.leftWidth
                changed = true
            }
            if (lp.leftMargin != orig.leftMargin) {
                lp.leftMargin = orig.leftMargin
                changed = true
            }
            if (lp.rightMargin != 0) {
                lp.rightMargin = 0
                changed = true
            }
        } else {
            val targetRightMargin = orig.rightMargin + leftReserveRightMargin
            if (lp.rightMargin != targetRightMargin) {
                lp.rightMargin = targetRightMargin
                changed = true
            }
            if (lp.leftMargin != orig.leftMargin) {
                lp.leftMargin = orig.leftMargin
                changed = true
            }
            if (orig.width > 0 && orig.width > bounds.leftWidth && lp.width != bounds.leftWidth) {
                lp.width = bounds.leftWidth
                changed = true
            } else if (orig.width > 0 && orig.width <= bounds.leftWidth && lp.width != orig.width) {
                lp.width = orig.width
                changed = true
            }
        }
        if (changed) {
            child.layoutParams = lp
        }
        if (child is ViewGroup && !child.clipChildren) {
            child.clipChildren = true
        }
        return changed
    }

    private fun isScrimOrMiniOverlay(view: View, blurTarget: View?): Boolean {
        if (view === blurTarget) return false
        if (view.id in hiddenMiniIds || view.id in disabledBlurIds) return true
        if (view.javaClass.name == BLUR_VIEW_CLASS) return true
        if (view.id in knownLeftNavIds) return false
        if (blurTarget != null && isAncestorOf(view, blurTarget)) return false
        val entryName = entryNameOf(view.id)?.lowercase()
        if (entryName != null) {
            if (entryName == "blur_target" || entryName == "tab_navigation_host") return false
            if (entryName.contains("mini_player") ||
                entryName.contains("scrim") ||
                entryName.contains("dim") ||
                entryName.contains("shadow") ||
                entryName.contains("overlay") ||
                entryName.contains("fade") ||
                entryName.contains("mask") ||
                entryName.contains("touch_outside") ||
                entryName.contains("backdrop")
            ) {
                return true
            }
        }
        return view !is ViewGroup
    }

    private fun suppressOverlayView(view: View) {
        suppressedScrimViews.add(view)
        savePresentationIfNeeded(view)
        if (view.visibility != View.GONE) view.visibility = View.GONE
        if (view.alpha != 0f) view.alpha = 0f
    }

    private fun registerKnownLeftViews(child: View, blurTarget: View?) {
        val isBlurTarget = child === blurTarget ||
            (blurTargetId != null && child.id == blurTargetId) ||
            child.javaClass.simpleName == "BlurTarget"
        if (isBlurTarget) {
            guardedLeftViews.add(child)
            if (child is ViewGroup) {
                for (i in 0 until child.childCount) {
                    val kid = child.getChildAt(i)
                    if (kid is ViewGroup && !isScrimOrMiniOverlay(kid, blurTarget)) {
                        guardedLeftViews.add(kid)
                    }
                }
            }
            return
        }
        if (child.id in knownLeftNavIds || (tabNavHostId != null && child.id == tabNavHostId)) {
            guardedLeftViews.add(child)
        }
    }

    private fun applySheetBounds(sheetView: View, bounds: SplitBounds): Boolean {
        val lp = sheetView.layoutParams as? ViewGroup.MarginLayoutParams ?: return false
        saveLayoutIfNeeded(sheetView, lp)
        savePresentationIfNeeded(sheetView)
        var changed = false
        if (lp.width != bounds.rightWidth) {
            lp.width = bounds.rightWidth
            changed = true
        }
        if (lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT
            changed = true
        }
        if (lp.leftMargin != bounds.rightLeft) {
            lp.leftMargin = bounds.rightLeft
            changed = true
        }
        if (lp.rightMargin != 0) {
            lp.rightMargin = 0
            changed = true
        }
        if (lp.topMargin != 0) {
            lp.topMargin = 0
            changed = true
        }
        if (lp.bottomMargin != 0) {
            lp.bottomMargin = 0
            changed = true
        }
        if (changed) {
            sheetView.layoutParams = lp
        }
        if (sheetView is ViewGroup) {
            if (!sheetView.clipChildren) sheetView.clipChildren = true
            if (!sheetView.clipToPadding) sheetView.clipToPadding = true
        }
        return changed
    }

    private fun applyFullscreenSheetBounds(totalWidth: Int): Boolean {
        val lp = sheet.layoutParams as? ViewGroup.MarginLayoutParams ?: return false
        saveLayoutIfNeeded(sheet, lp)
        savePresentationIfNeeded(sheet)
        var changed = false
        if (lp.width != totalWidth) {
            lp.width = totalWidth
            changed = true
        }
        if (lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT
            changed = true
        }
        if (lp.leftMargin != 0) {
            lp.leftMargin = 0
            changed = true
        }
        if (lp.rightMargin != 0) {
            lp.rightMargin = 0
            changed = true
        }
        if (lp.topMargin != 0) {
            lp.topMargin = 0
            changed = true
        }
        if (lp.bottomMargin != 0) {
            lp.bottomMargin = 0
            changed = true
        }
        if (changed) {
            sheet.layoutParams = lp
        }
        return changed
    }

    private fun enforceFullscreenSheet(totalWidth: Int) {
        if (sheet.visibility != View.VISIBLE) sheet.visibility = View.VISIBLE
        if (sheet.alpha != 1f) sheet.alpha = 1f
        if (sheet.translationX != 0f) sheet.translationX = 0f
        if (sheet.translationY != 0f) sheet.translationY = 0f
        if (sheet.scaleX != 1f) sheet.scaleX = 1f
        if (sheet.scaleY != 1f) sheet.scaleY = 1f
        if (sheet.left != 0) sheet.offsetLeftAndRight(-sheet.left)
        if (sheet.top != 0) sheet.offsetTopAndBottom(-sheet.top)
        if (sheet.width != totalWidth) {
            applyFullscreenSheetBounds(totalWidth)
            sheet.requestLayout()
        }
        val behavior = bridge.behaviorOf(sheet)
        if (behavior != null) {
            val state = bridge.currentState(behavior)
            val now = android.os.SystemClock.uptimeMillis()
            if ((state != BottomSheetBridge.STATE_EXPANDED || sheet.top != 0) && now - lastExpandAttemptMs > 80L) {
                lastExpandAttemptMs = now
                bridge.forceExpanded(behavior, sheet)
            }
        }
    }

    private fun enforceRightPlayerExpanded(bounds: SplitBounds) {
        if (sheet.visibility != View.VISIBLE) sheet.visibility = View.VISIBLE
        if (sheet.alpha != 1f) sheet.alpha = 1f
        if (sheet.translationX != 0f) sheet.translationX = 0f
        if (sheet.translationY != 0f) sheet.translationY = 0f
        if (sheet.scaleX != 1f) sheet.scaleX = 1f
        if (sheet.scaleY != 1f) sheet.scaleY = 1f

        val behavior = bridge.behaviorOf(sheet)
        if (behavior != null) {
            val state = bridge.currentState(behavior)
            val now = android.os.SystemClock.uptimeMillis()
            if ((state != BottomSheetBridge.STATE_EXPANDED || sheet.top != 0) && now - lastExpandAttemptMs > 80L) {
                lastExpandAttemptMs = now
                bridge.forceExpanded(behavior, sheet)
            }
            val nowExpanded = state == BottomSheetBridge.STATE_EXPANDED
            if (nowExpanded && !wasSheetExpanded) {
                wasSheetExpanded = true
                // Immediately notify FragmentTabletDualPaneSession so PlayerMainFragment.r1() binds
                // song/lyrics fragments now that BottomSheetBehavior is settled at STATE_EXPANDED.
                UltrawideSplitModeState.notifySheetSettledExpanded(sheet)
                // Immediately relayout left pane after BottomSheetBehavior settles into STATE_EXPANDED
                // so any scrim/alpha mutation triggered during initial expansion is cleared immediately.
                coordinator.post {
                    if (!closed && mode == UltrawideSplitModeState.Mode.SPLIT && !transitioning) {
                        applySplitLayout(forceRequestLayout = true)
                        UltrawideSplitModeState.notifySheetSettledExpanded(sheet)
                    }
                }
            }
            if (nowExpanded && sheet.top != 0) {
                sheet.offsetTopAndBottom(-sheet.top)
            }
        } else if (sheet.top != 0) {
            sheet.offsetTopAndBottom(-sheet.top)
        }

        if (sheet.left != bounds.rightLeft) {
            sheet.offsetLeftAndRight(bounds.rightLeft - sheet.left)
        }

        for (name in EXPANDED_PLAYER_LAYERS) {
            val id = resId(name) ?: continue
            val layer = sheet.findViewById<View>(id) ?: continue
            if (layer.visibility != View.VISIBLE) layer.visibility = View.VISIBLE
            if (layer.alpha < 0.99f) layer.alpha = 1f
        }
    }

    private fun captureRightPaneSnapshot(bounds: SplitBounds, height: Int) {
        runCatching {
            val w = sheet.width.takeIf { it > 0 } ?: bounds.rightWidth
            val h = sheet.height.takeIf { it > 0 } ?: height
            if (w <= 0 || h <= 0) return
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            sheet.draw(canvas)
            recycleRightSnapshot()
            cachedRightSnapshot = bmp
            cachedSnapshotTitle = rightPlayerLayout.currentTitleText()
        }.onFailure {
            recycleRightSnapshot()
        }
    }

    private fun prepareExitBackdrop(bounds: SplitBounds, height: Int) {
        val currentTitle = (resId("title")?.let { sheet.findViewById<View>(it) } as? TextView)?.text?.toString()
        val snap = cachedRightSnapshot
        if (snap != null && !snap.isRecycled &&
            snap.width == bounds.rightWidth && snap.height == height &&
            (cachedSnapshotTitle == null || currentTitle == null || cachedSnapshotTitle == currentTitle)
        ) {
            rightBackdropOverlay.setImageBitmap(snap)
            rightBackdropOverlay.setBackgroundColor(Color.TRANSPARENT)
            return
        }
        // Track changed or ratio changed while in fullscreen: draw a clean color-matched backdrop
        // from background_layers so the slide-down never flashes a stale album cover.
        val bgView = resId("background_layers")?.let { sheet.findViewById<View>(it) }
        val fallbackBmp = runCatching {
            if (bgView != null && bgView.width > 0 && bgView.height > 0) {
                val sample = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                val c = Canvas(sample)
                c.scale(64f / bgView.width.toFloat(), 64f / bgView.height.toFloat())
                bgView.draw(c)
                sample
            } else {
                null
            }
        }.getOrNull()
        if (fallbackBmp != null) {
            recycleRightSnapshot()
            cachedRightSnapshot = fallbackBmp
            cachedSnapshotTitle = null
            rightBackdropOverlay.setImageBitmap(fallbackBmp)
            rightBackdropOverlay.setBackgroundColor(Color.TRANSPARENT)
        } else {
            rightBackdropOverlay.setImageDrawable(null)
            rightBackdropOverlay.setBackgroundColor(Color.rgb(28, 28, 30))
        }
    }

    private fun elevateSheetAboveSplitChrome() {
        sheet.elevation = 0f
        sheet.translationZ = Z_SHEET_FULLSCREEN_DP * density
    }

    private fun restoreSheetElevation() {
        sheet.elevation = savedSheetElevation
        sheet.translationZ = savedSheetTranslationZ
    }

    private fun showRightBackdrop(bounds: SplitBounds, height: Int) {
        rightBackdropOverlay.animate().cancel()
        rightBackdropOverlay.alpha = 1f
        rightBackdropOverlay.elevation = 0f
        rightBackdropOverlay.translationZ = Z_BACKDROP_DP * density
        val lp = rightBackdropOverlay.layoutParams as? ViewGroup.MarginLayoutParams
        if (lp != null) {
            lp.width = bounds.rightWidth
            lp.height = height
            lp.leftMargin = bounds.rightLeft
            lp.topMargin = 0
            lp.rightMargin = 0
            lp.bottomMargin = 0
            rightBackdropOverlay.layoutParams = lp
        }
        val wSpec = View.MeasureSpec.makeMeasureSpec(bounds.rightWidth, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        rightBackdropOverlay.measure(wSpec, hSpec)
        rightBackdropOverlay.layout(bounds.rightLeft, 0, bounds.rightLeft + bounds.rightWidth, height)
        rightBackdropOverlay.visibility = View.VISIBLE
        cachedRightSnapshot?.takeIf { !it.isRecycled }?.let { rightBackdropOverlay.setImageBitmap(it) }
    }

    private fun recycleRightSnapshot() {
        rightBackdropOverlay.setImageDrawable(null)
        cachedRightSnapshot?.let { if (!it.isRecycled) it.recycle() }
        cachedRightSnapshot = null
        cachedSnapshotTitle = null
    }

    private fun handleLeftFor(bounds: SplitBounds): Int {
        val seamCenter = bounds.dividerLeft + bounds.dividerWidth / 2
        return (seamCenter - handleHitWidthPx / 2).coerceIn(0, (bounds.totalWidth - handleHitWidthPx).coerceAtLeast(0))
    }

    private fun disableLeftBlurViews() {
        for (id in disabledBlurIds) {
            root.findViewById<View>(id)?.let { suppressOverlayView(it) }
        }
        fun walk(view: View, depth: Int) {
            if (depth > 6 || view === sheet || view === dividerHandle ||
                view === previewOverlay || view === rightBackdropOverlay
            ) {
                return
            }
            if (view.javaClass.name == BLUR_VIEW_CLASS) {
                suppressOverlayView(view)
                return
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) walk(view.getChildAt(i), depth + 1)
            }
        }
        walk(root, 0)
    }

    private fun hideMiniAndScrimViews() {
        for (id in hiddenMiniIds) {
            root.findViewById<View>(id)?.let { mini ->
                suppressOverlayView(mini)
            }
        }
        for (scrim in suppressedScrimViews) {
            if (scrim.visibility != View.GONE) scrim.visibility = View.GONE
            if (scrim.alpha != 0f) scrim.alpha = 0f
        }
    }

    private fun enforceLeftPaneVisibility() {
        val topNav = topNavId?.let { root.findViewById<View>(it) }
        for (view in guardedLeftViews) {
            savePresentationIfNeeded(view)
            if (view.visibility != View.VISIBLE) view.visibility = View.VISIBLE
            if (view.alpha < 0.99f) view.alpha = 1f
            if (view.scaleX != 1f) view.scaleX = 1f
            if (view.scaleY != 1f) view.scaleY = 1f
            if (view.translationX != 0f) view.translationX = 0f
            if (view !== topNav && view.translationY != 0f) view.translationY = 0f
            if (view.foreground != null && (view.id == blurTargetId || view.javaClass.simpleName == "BlurTarget")) {
                view.foreground = null
            }
            if (view.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) {
                view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            }
        }
        if (topNav != null && topNav.visibility == View.VISIBLE && topNav.height > 0 && topNav.isAttachedToWindow) {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastNavAlignMs >= 250L) {
                lastNavAlignMs = now
                runCatching { alignTopNavWithPageToolbar(topNav) }
            }
        }
    }

    private fun optimizeLeftLibraryPages() {
        val leftHost = tabNavHostId?.let { root.findViewById<View>(it) }
            ?: blurTargetId?.let { root.findViewById<View>(it) }
            ?: return
        val topNav = topNavId?.let { root.findViewById<View>(it) }
        val topNavClearance = if (topNav != null && topNav.visibility == View.VISIBLE && topNav.height > 0) {
            (topNav.bottom + topNav.translationY).roundToInt().coerceAtLeast(0)
        } else {
            0
        }
        runCatching { libraryLayoutOptimizer.apply(leftHost, topNavClearance) }
    }

    private fun alignTopNavWithPageToolbar(topNav: View) {
        val blurTarget = blurTargetId?.let { root.findViewById<View>(it) } as? ViewGroup ?: return
        val maxY = (92f * density).roundToInt()
        val minSize = (24f * density).roundToInt()
        val maxSize = (64f * density).roundToInt()
        val rightEdgeStart = (blurTarget.width * 0.60f).roundToInt()
        coordinator.getLocationInWindow(rootLoc)
        topNav.getLocationInWindow(navLoc)
        val navUnshiftedCenterY = (navLoc[1] - rootLoc[1] - topNav.translationY) + topNav.height * 0.5f

        var bestCenterY: Float? = null
        var bestRight = -1
        fun findOverflowButton(v: View, depth: Int) {
            if (depth > 10 || v.visibility != View.VISIBLE || !v.isShown) return
            if (v.width in minSize..maxSize && v.height in minSize..maxSize && v.isClickable) {
                v.getLocationInWindow(candLoc)
                val localX = candLoc[0] - rootLoc[0]
                val localY = candLoc[1] - rootLoc[1]
                if (localY in 0..maxY && localX >= rightEdgeStart) {
                    val rightEdge = localX + v.width
                    if (rightEdge > bestRight) {
                        bestRight = rightEdge
                        bestCenterY = localY + v.height * 0.5f
                    }
                }
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) findOverflowButton(v.getChildAt(i), depth + 1)
            }
        }
        findOverflowButton(blurTarget, 0)

        val targetTranslationY = if (bestCenterY != null) {
            (bestCenterY!! - navUnshiftedCenterY).coerceIn(0f, 36f * density)
        } else if (topNav.top < (6f * density).roundToInt()) {
            14f * density
        } else {
            0f
        }
        if (kotlin.math.abs(topNav.translationY - targetTranslationY) > 0.5f) {
            topNav.translationY = targetTranslationY
        }
    }

    @Suppress("DEPRECATION")
    private fun setImmersiveFullscreen(enable: Boolean) {
        if (!enable) {
            val win = fullscreenWindow ?: return
            if (Build.VERSION.SDK_INT >= 30) {
                win.insetsController?.show(WindowInsets.Type.systemBars())
            } else {
                win.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            }
            if (Build.VERSION.SDK_INT >= 28) {
                win.attributes = win.attributes.apply { layoutInDisplayCutoutMode = savedCutoutMode }
            }
            fullscreenWindow = null
            return
        }
        if (fullscreenWindow != null) return
        val win = findActivity(context)?.window ?: return
        if (Build.VERSION.SDK_INT >= 28) {
            savedCutoutMode = win.attributes.layoutInDisplayCutoutMode
            win.attributes = win.attributes.apply {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            win.insetsController?.let { controller ->
                controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsets.Type.systemBars())
            }
        } else {
            win.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        }
        fullscreenWindow = win
    }

    private fun findActivity(ctx: Context): Activity? {
        var cur: Context? = ctx
        while (cur is ContextWrapper) {
            if (cur is Activity) return cur
            val next = cur.baseContext
            if (next === cur) break
            cur = next
        }
        return null
    }

    private fun isAncestorOf(candidateAncestor: View, descendant: View): Boolean {
        var parent = descendant.parent
        while (parent is View) {
            if (parent === candidateAncestor) return true
            parent = parent.parent
        }
        return false
    }

    private fun restoreOriginalLayout() {
        for ((view, saved) in savedLayouts) {
            val lp = view.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
            lp.width = saved.width
            lp.height = saved.height
            lp.leftMargin = saved.leftMargin
            lp.topMargin = saved.topMargin
            lp.rightMargin = saved.rightMargin
            lp.bottomMargin = saved.bottomMargin
            view.layoutParams = lp
        }
        for ((view, saved) in savedPresentations) {
            view.visibility = saved.visibility
            view.alpha = saved.alpha
            view.scaleX = saved.scaleX
            view.scaleY = saved.scaleY
            view.translationX = saved.translationX
            view.translationY = saved.translationY
            view.background = saved.background
            view.foreground = saved.foreground
        }
        root.requestLayout()
        coordinator.requestLayout()
    }

    private fun saveLayoutIfNeeded(view: View, lp: ViewGroup.MarginLayoutParams): SavedLayout =
        savedLayouts.getOrPut(view) {
            SavedLayout(
                width = lp.width,
                height = lp.height,
                leftMargin = lp.leftMargin,
                topMargin = lp.topMargin,
                rightMargin = lp.rightMargin,
                bottomMargin = lp.bottomMargin,
            )
        }

    private fun savePresentationIfNeeded(view: View) {
        savedPresentations.putIfAbsent(
            view,
            SavedPresentation(
                visibility = view.visibility,
                alpha = view.alpha,
                scaleX = view.scaleX,
                scaleY = view.scaleY,
                translationX = view.translationX,
                translationY = view.translationY,
                background = view.background,
                foreground = view.foreground,
            ),
        )
    }

    private fun createMarginParams(width: Int, height: Int): ViewGroup.MarginLayoutParams {
        val sample = sheet.layoutParams
        if (sample != null) {
            val lp = runCatching {
                sample.javaClass.getConstructor(Integer.TYPE, Integer.TYPE).newInstance(width, height)
            }.getOrNull() as? ViewGroup.MarginLayoutParams
            if (lp != null) return lp
        }
        return android.widget.FrameLayout.LayoutParams(width, height, Gravity.TOP or Gravity.START)
    }

    private fun loadPersistedRatio(): Float {
        inMemoryRatio?.let { return SplitRatioPolicy.clampRatio(it) }
        if (browsePercent != 0) return browsePercent / 100f
        if (prefs.contains(KEY_RATIO)) {
            val saved = SplitRatioPolicy.clampRatio(prefs.getFloat(KEY_RATIO, SplitRatioPolicy.DEFAULT_RATIO))
            inMemoryRatio = saved
            return saved
        }
        // Migrate saved ratio seamlessly from standalone split-screen test preferences if present.
        val legacyPrefs = appContext.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        if (legacyPrefs.contains(KEY_RATIO)) {
            val migrated = SplitRatioPolicy.clampRatio(legacyPrefs.getFloat(KEY_RATIO, SplitRatioPolicy.DEFAULT_RATIO))
            persistRatio(migrated)
            return migrated
        }
        return SplitRatioPolicy.DEFAULT_RATIO
    }

    @android.annotation.SuppressLint("ApplySharedPref")
    private fun persistRatio(ratio: Float) {
        val clamped = SplitRatioPolicy.clampRatio(ratio)
        inMemoryRatio = clamped
        prefs.edit().putFloat(KEY_RATIO, clamped).commit()
    }

    private fun resId(name: String): Int? =
        root.resources.getIdentifier(name, "id", context.packageName).takeIf { it != 0 }

    private fun entryNameOf(id: Int): String? {
        if (id == View.NO_ID || id == 0) return null
        return runCatching { root.resources.getResourceEntryName(id) }.getOrNull()
    }

    companion object {
        private const val PREFS_NAME = "ampp_ultrawide_split_prefs"
        private const val LEGACY_PREFS_NAME = "ampp_split_screen_prefs"
        private const val KEY_RATIO = "split_ratio"
        private const val ENTER_FULLSCREEN_DURATION_MS = 320L
        private const val EXIT_FULLSCREEN_DURATION_MS = 280L

        // Strict, non-compounding translationZ hierarchy (elevation stays 0f on chrome/transitioning sheet).
        private const val Z_BACKDROP_DP = 40f
        private const val Z_DIVIDER_DP = 60f
        private const val Z_SHEET_FULLSCREEN_DP = 120f
        private const val Z_PREVIEW_DP = 200f

        @Volatile
        private var inMemoryRatio: Float? = null

        private const val BLUR_VIEW_CLASS = "eightbitlab.com.blurview.BlurView"

        private val MINI_VIEW_NAMES = listOf(
            "mini_player",
            "mini_player_content",
            "mini_player_touch_panel",
            "mini_player_blur",
        )

        private val LEFT_BLUR_VIEW_NAMES = listOf(
            "top_nav_blur",
            "bottom_nav_blur",
        )

        private val KNOWN_LEFT_NAV_NAMES = listOf(
            "top_nav_tabs",
            "bottom_nav_view",
            "nav_bar_divider",
        )

        private val EXPANDED_PLAYER_LAYERS = listOf(
            "player_root",
            "background_layers",
            "player_fragments_host",
        )
    }
}
