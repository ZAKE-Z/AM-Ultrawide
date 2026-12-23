package dev.amenhancer.ultrawide.hook

import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import dev.amenhancer.ultrawide.ModuleConstants
import dev.amenhancer.ultrawide.hook.ModernMethodHook as XC_MethodHook
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

internal object DualPaneResourceHook {
    fun install() {
        LayoutInflationRegistry.register("fragment_player_queue_sheet") { view ->
            RightQueuePaneLayout.apply(view)
        }
        TranslationsPopupOffsetHook.install()
    }
}

/**
 * Cleans up fragment_player_queue_sheet when placed in the dedicated right pane:
 * hides the redundant fixed current_player_item on top and the bottom 35% controls
 * slot, stretching the queue list from top to bottom with zero cutoff.
 */
internal object RightQueuePaneLayout {
    private const val CURRENT_PLAYER_ITEM = "current_player_item"
    private const val STICKY_HEADER_CLIP = "sticky_header_clip_container"
    private const val ACTION_BUTTONS = "player_action_buttons"
    private const val RECYCLER_VIEW_GRADIENTS = "recycler_view_gradients"
    private const val CONTROLS = "controls"
    private const val QUEUE_MAIN_CONTENT = "queue_main_content"

    fun apply(root: View) {
        val resources = root.resources
        val gradients = root.findViewById<View>(targetId(resources, RECYCLER_VIEW_GRADIENTS)) ?: return
        val rootParams = root.layoutParams as? ViewGroup.MarginLayoutParams
        if (rootParams != null) {
            rootParams.topMargin = 0
            root.layoutParams = rootParams
        }
        hide(root, resources, CURRENT_PLAYER_ITEM)
        hide(root, resources, STICKY_HEADER_CLIP)
        hide(root, resources, ACTION_BUTTONS)
        hide(root, resources, CONTROLS)

        ConstraintLayoutPane.anchorTopToParent(gradients, RECYCLER_VIEW_GRADIENTS)
        val params = gradients.layoutParams
        if (params != null) {
            runCatching {
                val b2b = ConstraintLayoutPane.constraintField(params.javaClass, "bottomToBottom")
                b2b?.setInt(params, 0)
                ConstraintLayoutPane.constraintField(params.javaClass, "bottomToTop")?.setInt(params, -1)
                params.height = 0
                gradients.layoutParams = params
            }
        }
        gradients.background = null
        root.background = null
        (gradients as? ViewGroup)?.clipChildren = false
        runCatching {
            AlphaGradientContract.resolve(gradients.javaClass)?.setFadeSizes?.invoke(gradients, 0, 0)
        }
        (root.findViewById<View>(targetId(resources, QUEUE_MAIN_CONTENT)) as? ViewGroup)?.let { rv ->
            rv.setPadding(rv.paddingLeft, 0, rv.paddingRight, 0)
            rv.clipToPadding = false
            rv.background = null
            val historyIds = listOf(
                "history_item_container",
                "history_item_padding_top",
                "history_item_padding_bottom",
                "header_history_container",
            ).map { resources.getIdentifier(it, "id", ModuleConstants.TARGET_PACKAGE) }
                .filter { it != 0 }.toSet()
            fun clearHistoryBackground(view: View) {
                if (view.id in historyIds && view.background != null) view.background = null
                if (view is ViewGroup) {
                    for (index in 0 until view.childCount) {
                        clearHistoryBackground(view.getChildAt(index))
                    }
                }
            }
            clearHistoryBackground(rv)
        }
        root.requestLayout()
    }

    private fun targetId(resources: android.content.res.Resources, name: String): Int =
        resources.getIdentifier(name, "id", ModuleConstants.TARGET_PACKAGE)
            .takeIf { it != 0 }
            ?: error("id/$name resource ID was unavailable")

    private fun hide(root: View, resources: android.content.res.Resources, name: String) {
        val id = resources.getIdentifier(name, "id", ModuleConstants.TARGET_PACKAGE)
        if (id != 0) root.findViewById<View>(id)?.visibility = View.GONE
    }
}

internal object RightLyricsPaneLayout {
    private const val CURRENT_PLAYER_ITEM = "current_player_item"
    private const val RECYCLER_VIEW_GRADIENTS = "recycler_view_gradients"
    private const val CONTROLS = "controls"
    private const val CONTROLS_TAP_TARGET = "controls_tap_target"
    private const val TOP_EDGE_FRACTION = 0.15f
    private const val TOP_CLEAR_WITHIN_FADE_FRACTION = 0.25f
    private const val BOTTOM_EDGE_FRACTION = 0.15f

    fun apply(root: View) {
        if (!TabletModeQualifier.isEligible(root.context)) return
        val resources = root.resources
        val gradients = root.findViewById<View>(targetId(resources, RECYCLER_VIEW_GRADIENTS))
            ?: return

        val rootParams = root.layoutParams as? ViewGroup.MarginLayoutParams
        if (rootParams != null) {
            rootParams.topMargin = 0
            root.layoutParams = rootParams
        }
        hide(root, resources, CURRENT_PLAYER_ITEM)
        hide(root, resources, CONTROLS)
        hide(root, resources, CONTROLS_TAP_TARGET)
        ConstraintLayoutPane.anchorTopToParent(gradients, RECYCLER_VIEW_GRADIENTS)
        configureVerticalGradientEdges(gradients)
        root.requestLayout()
        dualPaneDebug(
            "right lyrics pane landscape resource installed root=" + System.identityHashCode(root) +
                " gradients=" + gradients.id,
        )
    }

    private fun targetId(resources: android.content.res.Resources, name: String): Int =
        resources.getIdentifier(name, "id", ModuleConstants.TARGET_PACKAGE)
            .takeIf { it != 0 }
            ?: error("id/$name resource ID was unavailable")

    private fun hide(root: View, resources: android.content.res.Resources, name: String) {
        root.findViewById<View>(targetId(resources, name))?.visibility = View.GONE
    }

    /** Uses the target view's single DST_IN layer so scrolling rows fade continuously. */
    private fun configureVerticalGradientEdges(gradients: View) {
        if (gradients.javaClass.name != AlphaGradientContract.CLASS_NAME) return
        gradients.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) applyVerticalGradientEdges(gradients)
        }
        gradients.post { applyVerticalGradientEdges(gradients) }
    }

    fun reapplyVerticalGradientEdges(gradients: View) {
        applyVerticalGradientEdges(gradients)
    }

    private fun applyVerticalGradientEdges(gradients: View) {
        if (gradients.javaClass.name != AlphaGradientContract.CLASS_NAME || gradients.height <= 0) return
        runCatching {
            val contract = AlphaGradientContract.resolve(gradients.javaClass)
                ?: error("AlphaGradientFrameLayout contract was unavailable")
            contract.verticalEdges.forEach { it.setBoolean(gradients, true) }
            contract.horizontalEdges.forEach { it.setBoolean(gradients, false) }

            contract.topFadeColors.set(gradients, intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.BLACK))
            contract.topFadePositions.set(gradients, floatArrayOf(0f, TOP_CLEAR_WITHIN_FADE_FRACTION, 1f))
            contract.bottomFadeColors.set(gradients, intArrayOf(Color.BLACK, Color.TRANSPARENT, Color.TRANSPARENT))
            contract.bottomFadePositions.set(gradients, floatArrayOf(0f, 1f - TOP_CLEAR_WITHIN_FADE_FRACTION, 1f))

            val topEdgeSize = (gradients.height * TOP_EDGE_FRACTION).roundToInt().coerceAtLeast(1)
            val bottomEdgeSize = (gradients.height * BOTTOM_EDGE_FRACTION).roundToInt().coerceAtLeast(1)
            contract.setFadeSizes.invoke(gradients, topEdgeSize, bottomEdgeSize)
            gradients.invalidate()
        }.onFailure {
            dualPaneDebug("right lyrics pane vertical gradient setup failed: $it")
        }
    }
}

/**
 * Anchors the translations popup cleanly above the ultrawide/landscape translation button.
 */
internal object TranslationsPopupOffsetHook {
    private const val TRANSLATIONS_POPUP_MENU = "translations_popup_menu"
    private const val CONTROLS = "controls"
    private const val RECYCLER_VIEW_GRADIENTS = "recycler_view_gradients"
    private const val SPARSE_DEBUG_INTERVAL_MS = 60_000L

    private val installed = AtomicBoolean(false)
    @Volatile
    private var lastDebugUptime = 0L

    /** Injected from the song column so the popup anchors to the middle translation button. */
    @Volatile
    var customAnchorProvider: (() -> View?)? = null

    fun install() {
        if (!installed.compareAndSet(false, true)) return
        runCatching {
            val popupClass = android.widget.PopupWindow::class.java
            val showAsDropDown = popupClass.getDeclaredMethod(
                "showAsDropDown",
                View::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
            ModernXposedRuntime.hookMethod(showAsDropDown, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: XC_MethodHook.MethodHookParam) {
                    shiftTranslationsPopupOffset(param)
                }
            })
            listOfNotNull(
                runCatching { popupClass.getDeclaredMethod("showAsDropDown", View::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) }.getOrNull(),
                runCatching { popupClass.getDeclaredMethod("showAsDropDown", View::class.java) }.getOrNull(),
            ).forEach { method ->
                ModernXposedRuntime.hookMethod(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: XC_MethodHook.MethodHookParam) {
                        shiftTranslationsPopupOffset(param)
                    }
                })
            }
            dualPaneDebug("translations popup offset hook installed")
        }.onFailure {
            dualPaneDebug("translations popup offset hook registration failed: $it")
        }
    }

    private fun shiftTranslationsPopupOffset(param: XC_MethodHook.MethodHookParam) {
        val popup = param.thisObject as? android.widget.PopupWindow ?: return
        var anchor = param.args.firstOrNull() as? View ?: return
        if (!TabletModeQualifier.isEligible(anchor.context)) return
        val custom = customAnchorProvider?.invoke()?.takeIf { it.isShown }
        if (custom != null) {
            param.args[0] = custom
            anchor = custom
        }
        val resources = anchor.resources
        val popupMenuId = resources.getIdentifier(
            TRANSLATIONS_POPUP_MENU,
            "id",
            ModuleConstants.TARGET_PACKAGE,
        ).takeIf { it != 0 } ?: return
        val contentView = runCatching { popup.contentView }.getOrNull() ?: return
        if (contentView.id != popupMenuId) return
        if (custom == null && findLyricsSheetRoot(anchor, resources) == null) {
            return
        }
        val measureResult = runCatching {
            contentView.measure(
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
        }
        if (measureResult.isFailure) {
            sparseDebug("translations popup offset skipped: contentView measure failed")
            return
        }
        val popupHeight = contentView.measuredHeight
        if (popupHeight <= 0 || anchor.height <= 0) {
            sparseDebug("translations popup offset skipped: popupHeight=$popupHeight anchorHeight=${anchor.height}")
            return
        }
        val originalYOffset = param.args.getOrNull(2) as? Int ?: 0
        if (custom != null) {
            val density = anchor.resources.displayMetrics.density
            if (param.args.size >= 3) {
                param.args[2] = -(popupHeight + (4 * density).toInt())
            }
        } else {
            val overlapAnchor = runCatching { popup.overlapAnchor }.getOrDefault(false)
            val shiftAmount = popupHeight + if (overlapAnchor) 0 else anchor.height + (8 * anchor.resources.displayMetrics.density).toInt()
            val shiftedYOffset = originalYOffset - shiftAmount
            if (param.args.size >= 3) param.args[2] = shiftedYOffset
        }
    }

    private fun findLyricsSheetRoot(anchor: View, resources: android.content.res.Resources): View? {
        val controlsId = resources.getIdentifier(CONTROLS, "id", ModuleConstants.TARGET_PACKAGE)
            .takeIf { it != 0 } ?: return null
        val gradientsId = resources.getIdentifier(RECYCLER_VIEW_GRADIENTS, "id", ModuleConstants.TARGET_PACKAGE)
            .takeIf { it != 0 } ?: return null
        var candidate = anchor.parent as? View
        while (candidate != null) {
            if (
                candidate.findViewById<View>(controlsId) != null &&
                candidate.findViewById<View>(gradientsId) != null
            ) {
                return candidate
            }
            candidate = candidate.parent as? View
        }
        return null
    }

    private fun sparseDebug(message: String) {
        val now = SystemClock.uptimeMillis()
        if (now - lastDebugUptime < SPARSE_DEBUG_INTERVAL_MS) return
        lastDebugUptime = now
        dualPaneDebug(message)
    }
}
