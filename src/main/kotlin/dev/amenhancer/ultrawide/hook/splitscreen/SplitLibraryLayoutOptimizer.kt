package dev.amenhancer.ultrawide.hook.splitscreen

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * Landscape / Carlink split-screen optimizer for Apple Music's Library pages
 * (`library_details_page_fragment.xml`):
 *
 * 1. Hides the cramped, redundant Library in-page search bars (`library_details_search_bar`,
 *    `artist_library_details_search_bar`, `library_search_view_main_container`) without touching
 *    the dedicated global Search tab.
 * 2. Eliminates the hard top cut-off caused by `details_page_container` stacking
 *    `floating_app_bar_container` above `blur_target` in a vertical LinearLayout, so Library lists
 *    and Artist pages span 100% viewport height and scroll smoothly behind `top_nav_tabs` +
 *    floating app bar pills (matching the Home / Listen Now experience).
 * 3. Converts the pinned Library Artist header (`library_artist_detail_page_header` inside
 *    `AppBarLayout` / `CollapsingToolbarLayout`) into a scrolling header (`SCROLL_FLAG_SCROLL`)
 *    so the artist photo and name scroll smoothly off-screen with the albums/songs below.
 *
 * 100% version-agnostic: locates the sole `int`/`boolean` fields on Material's
 * `AppBarLayout.LayoutParams`, `CollapsingToolbarLayout.LayoutParams`, and
 * `ScrollConfigurableAppBarLayoutBehavior` by type without hardcoded R8 letters.
 */
internal class SplitLibraryLayoutOptimizer(
    private val context: Context,
) {
    private data class SavedPadding(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val clipToPadding: Boolean?,
        val clipChildren: Boolean?,
    )

    private data class SavedLayoutDims(
        val height: Int,
        val topMargin: Int,
    )

    private val pkg = context.packageName
    private val density = context.resources.displayMetrics.density
    private val idCache = HashMap<String, Int>()
    private val savedVisibilities = WeakHashMap<View, Int>()
    private val savedPaddings = WeakHashMap<View, SavedPadding>()
    private val savedDims = WeakHashMap<View, SavedLayoutDims>()
    private val savedTranslationZ = WeakHashMap<View, Float>()
    private val savedMinHeights = WeakHashMap<View, Int>()
    private val savedScrollFlags = WeakHashMap<View, Int>()
    private val savedCollapseModes = WeakHashMap<View, Int>()
    private val intFieldCache = HashMap<Class<*>, Field?>()
    private val boolFieldCache = HashMap<Class<*>, Field?>()
    private val behaviorFieldCache = HashMap<Class<*>, Field?>()

    fun apply(leftRoot: View, minTopClearancePx: Int = 0) {
        val detailsContainerId = resId("details_page_container")
        if (detailsContainerId == 0) return

        val containers = ArrayList<ViewGroup>(2)
        collectById(leftRoot, detailsContainerId, containers, 0)
        for (container in containers) {
            if (container.visibility != View.VISIBLE || !container.isShown) continue
            optimizeDetailsPage(container, minTopClearancePx)
        }
    }

    private fun optimizeDetailsPage(container: ViewGroup, minTopClearancePx: Int) {
        val containerHeight = container.height
        if (containerHeight <= 0) return

        // 1. Hide Library in-page search bars (never touches the dedicated Search tab).
        for (searchName in LIBRARY_SEARCH_BAR_IDS) {
            find(container, searchName)?.let { bar ->
                savedVisibilities.putIfAbsent(bar, bar.visibility)
                if (bar.visibility != View.GONE) {
                    bar.visibility = View.GONE
                }
            }
        }

        val topBar = find(container, "floating_app_bar_container")
        val innerBlurTarget = findDirectChildById(container, resId("blur_target"))
            ?: find(container, "blur_target")?.takeIf { it.parent === container }
        val appBar = find(container, "app_bar") as? ViewGroup
        val toolbarLayout = find(container, "toolbar_layout") as? ViewGroup
        val artistHeader = find(container, "library_artist_detail_page_header")
        val refreshLayout = find(container, "library_refresh_layout") as? ViewGroup
        val detailsList = find(container, "library_details_list") as? ViewGroup

        val topBarHeight = topBar?.takeIf { it.visibility == View.VISIBLE }?.height?.takeIf { it > 0 } ?: 0
        val effectiveTopClearance = maxOf(topBarHeight, minTopClearancePx)
        val extraTopGap = (8f * density).roundToInt()

        // 2. Float floating_app_bar_container OVER innerBlurTarget so the list/header starts at y=0
        //    and scrolls smoothly behind top_nav_tabs + back/sort buttons (matching Listen Now).
        if (container is LinearLayout && topBar != null && innerBlurTarget != null && topBarHeight > 0) {
            savePaddingIfNeeded(container)
            if (container.clipChildren) container.clipChildren = false
            if (container.clipToPadding) container.clipToPadding = false

            savedTranslationZ.putIfAbsent(topBar, topBar.translationZ)
            val targetZ = 8f * density
            if (topBar.translationZ < targetZ) {
                topBar.translationZ = targetZ
            }

            savePaddingIfNeeded(innerBlurTarget)
            if (innerBlurTarget is ViewGroup) {
                if (innerBlurTarget.clipChildren) innerBlurTarget.clipChildren = false
                if (innerBlurTarget.clipToPadding) innerBlurTarget.clipToPadding = false
            }

            val lp = innerBlurTarget.layoutParams as? ViewGroup.MarginLayoutParams
            if (lp != null) {
                savedDims.putIfAbsent(innerBlurTarget, SavedLayoutDims(lp.height, lp.topMargin))
                var changed = false
                if (lp.height != containerHeight) {
                    lp.height = containerHeight
                    changed = true
                }
                if (lp.topMargin != -topBarHeight) {
                    lp.topMargin = -topBarHeight
                    changed = true
                }
                if (changed) {
                    innerBlurTarget.layoutParams = lp
                }
            }
        }

        // Ensure SwipeRefreshLayout fills its parent ConstraintLayout instead of wrap_content.
        if (refreshLayout != null) {
            savePaddingIfNeeded(refreshLayout)
            if (refreshLayout.clipChildren) refreshLayout.clipChildren = false
            if (refreshLayout.clipToPadding) refreshLayout.clipToPadding = false
            val rlp = refreshLayout.layoutParams as? ViewGroup.MarginLayoutParams
            if (rlp != null && rlp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                savedDims.putIfAbsent(refreshLayout, SavedLayoutDims(rlp.height, rlp.topMargin))
                rlp.height = ViewGroup.LayoutParams.MATCH_PARENT
                refreshLayout.layoutParams = rlp
            }
        }

        val hasVisibleArtistHeader = artistHeader != null && artistHeader.visibility == View.VISIBLE

        if (hasVisibleArtistHeader) {
            // 3A. Library Artist page: make AppBarLayout + CollapsingToolbarLayout + Artist photo/name
            //     scroll smoothly off the top with the albums/songs list below!
            //     Note: AppBarLayout.getTotalScrollRange() sums child measured heights and excludes
            //     AppBarLayout's own paddingTop. Putting the top clearance on toolbar_layout and
            //     zeroing app_bar.paddingTop lets AppBarLayout scroll all the way to bottom = 0
            //     so both the artist header and the album list glide behind top_nav_tabs.
            val desiredHeaderTopPad = effectiveTopClearance + extraTopGap
            if (appBar != null) {
                if (appBar.visibility != View.VISIBLE) {
                    appBar.visibility = View.VISIBLE
                }
                savePaddingIfNeeded(appBar)
                savedMinHeights.putIfAbsent(appBar, appBar.minimumHeight)
                if (appBar.minimumHeight != 0) appBar.minimumHeight = 0
                if (appBar.clipChildren) appBar.clipChildren = false
                if (appBar.clipToPadding) appBar.clipToPadding = false
                if (appBar.paddingTop != 0) {
                    appBar.setPadding(appBar.paddingLeft, 0, appBar.paddingRight, appBar.paddingBottom)
                }
                ensureAppBarBehaviorScrollEnabled(appBar)
            }

            if (toolbarLayout != null) {
                savePaddingIfNeeded(toolbarLayout)
                savedMinHeights.putIfAbsent(toolbarLayout, toolbarLayout.minimumHeight)
                if (toolbarLayout.minimumHeight != 0) toolbarLayout.minimumHeight = 0
                if (toolbarLayout.clipChildren) toolbarLayout.clipChildren = false
                if (toolbarLayout.clipToPadding) toolbarLayout.clipToPadding = false
                if (toolbarLayout.paddingTop != desiredHeaderTopPad) {
                    toolbarLayout.setPadding(
                        toolbarLayout.paddingLeft,
                        desiredHeaderTopPad,
                        toolbarLayout.paddingRight,
                        toolbarLayout.paddingBottom,
                    )
                }
                if (enableAppBarChildScrollFlags(toolbarLayout)) {
                    appBar?.requestLayout()
                }
                for (i in 0 until toolbarLayout.childCount) {
                    clearCollapsingMode(toolbarLayout.getChildAt(i))
                }
            }

            if (artistHeader != null) {
                clearCollapsingMode(artistHeader)
            }

            if (detailsList != null) {
                savePaddingIfNeeded(detailsList)
                if (detailsList.clipToPadding) detailsList.clipToPadding = false
                if (!detailsList.isNestedScrollingEnabled) detailsList.isNestedScrollingEnabled = true
                // Avoid double top padding when AppBarLayout already provides top clearance.
                val origPadTop = savedPaddings[detailsList]?.top ?: 0
                if (detailsList.paddingTop != origPadTop) {
                    detailsList.setPadding(
                        detailsList.paddingLeft,
                        origPadTop,
                        detailsList.paddingRight,
                        detailsList.paddingBottom,
                    )
                }
            }
        } else {
            // 3B. Normal Library list (Playlists / Albums / Songs / Artists):
            //     Search bars are gone -> collapse empty AppBarLayout completely and give RecyclerView
            //     top padding = effectiveTopClearance + 8dp with clipToPadding=false for full-height scrolling!
            if (appBar != null) {
                savedVisibilities.putIfAbsent(appBar, appBar.visibility)
                if (appBar.visibility != View.GONE) {
                    appBar.visibility = View.GONE
                }
            }
            if (detailsList != null) {
                savePaddingIfNeeded(detailsList)
                val targetTopPad = if (effectiveTopClearance > 0) effectiveTopClearance + extraTopGap else extraTopGap
                if (detailsList.clipToPadding) detailsList.clipToPadding = false
                if (detailsList.paddingTop != targetTopPad) {
                    detailsList.setPadding(
                        detailsList.paddingLeft,
                        targetTopPad,
                        detailsList.paddingRight,
                        detailsList.paddingBottom,
                    )
                }
            }
        }
    }

    private fun enableAppBarChildScrollFlags(child: View): Boolean {
        val lp = child.layoutParams ?: return false
        val field = soleIntField(lp.javaClass) ?: return false
        return runCatching {
            val current = field.getInt(lp)
            savedScrollFlags.putIfAbsent(child, current)
            // SCROLL_FLAG_SCROLL (0x1): scroll entire artist header off-screen smoothly with list.
            if ((current and SCROLL_FLAG_SCROLL) == 0 || current != SCROLL_FLAG_SCROLL) {
                field.setInt(lp, SCROLL_FLAG_SCROLL)
                child.layoutParams = lp
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    private fun clearCollapsingMode(child: View) {
        val lp = child.layoutParams ?: return
        val field = soleIntField(lp.javaClass) ?: return
        runCatching {
            val current = field.getInt(lp)
            savedCollapseModes.putIfAbsent(child, current)
            if (current != 0) {
                field.setInt(lp, 0)
                child.layoutParams = lp
            }
        }
    }

    private fun ensureAppBarBehaviorScrollEnabled(appBar: View) {
        val lp = appBar.layoutParams ?: return
        val behaviorField = behaviorFieldCache.getOrPut(lp.javaClass) {
            lp.javaClass.declaredFields.firstOrNull { f ->
                !Modifier.isStatic(f.modifiers) &&
                    f.type.name.startsWith("androidx.coordinatorlayout.widget.CoordinatorLayout\$Behavior")
            }?.apply { isAccessible = true }
        } ?: return
        val behavior = runCatching { behaviorField.get(lp) }.getOrNull() ?: return
        if (!behavior.javaClass.name.contains("ScrollConfigurable", ignoreCase = true)) return
        val flagField = boolFieldCache.getOrPut(behavior.javaClass) {
            behavior.javaClass.declaredFields.firstOrNull { f ->
                !Modifier.isStatic(f.modifiers) && f.type == java.lang.Boolean.TYPE
            }?.apply { isAccessible = true }
        } ?: return
        runCatching {
            if (!flagField.getBoolean(behavior)) {
                flagField.setBoolean(behavior, true)
            }
        }
    }

    fun restoreAll() {
        for ((view, vis) in savedVisibilities) {
            view.visibility = vis
        }
        savedVisibilities.clear()

        for ((view, dims) in savedDims) {
            val lp = view.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
            lp.height = dims.height
            lp.topMargin = dims.topMargin
            view.layoutParams = lp
        }
        savedDims.clear()

        for ((view, pad) in savedPaddings) {
            view.setPadding(pad.left, pad.top, pad.right, pad.bottom)
            if (view is ViewGroup) {
                pad.clipToPadding?.let { view.clipToPadding = it }
                pad.clipChildren?.let { view.clipChildren = it }
            }
        }
        savedPaddings.clear()

        for ((view, tz) in savedTranslationZ) {
            view.translationZ = tz
        }
        savedTranslationZ.clear()

        for ((view, minH) in savedMinHeights) {
            view.minimumHeight = minH
        }
        savedMinHeights.clear()

        for ((view, flags) in savedScrollFlags) {
            val lp = view.layoutParams ?: continue
            soleIntField(lp.javaClass)?.let { f ->
                runCatching {
                    f.setInt(lp, flags)
                    view.layoutParams = lp
                }
            }
        }
        savedScrollFlags.clear()

        for ((view, mode) in savedCollapseModes) {
            val lp = view.layoutParams ?: continue
            soleIntField(lp.javaClass)?.let { f ->
                runCatching {
                    f.setInt(lp, mode)
                    view.layoutParams = lp
                }
            }
        }
        savedCollapseModes.clear()
    }

    private fun savePaddingIfNeeded(view: View) {
        if (savedPaddings.containsKey(view)) return
        val vg = view as? ViewGroup
        savedPaddings[view] = SavedPadding(
            left = view.paddingLeft,
            top = view.paddingTop,
            right = view.paddingRight,
            bottom = view.paddingBottom,
            clipToPadding = vg?.clipToPadding,
            clipChildren = vg?.clipChildren,
        )
    }

    private fun soleIntField(cls: Class<*>): Field? =
        intFieldCache.getOrPut(cls) {
            val ints = cls.declaredFields.filter { f ->
                !Modifier.isStatic(f.modifiers) && f.type == Integer.TYPE
            }
            if (ints.size == 1) ints[0].apply { isAccessible = true } else null
        }

    private fun collectById(view: View, targetId: Int, out: MutableList<ViewGroup>, depth: Int) {
        if (depth > 14) return
        if (view.id == targetId && view is ViewGroup) {
            out.add(view)
            return
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                collectById(view.getChildAt(i), targetId, out, depth + 1)
            }
        }
    }

    private fun findDirectChildById(parent: ViewGroup, targetId: Int): View? {
        if (targetId == 0) return null
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child.id == targetId) return child
        }
        return null
    }

    private fun find(root: View, name: String): View? =
        resId(name).takeIf { it != 0 }?.let { root.findViewById(it) }

    private fun resId(name: String): Int =
        idCache.getOrPut(name) { context.resources.getIdentifier(name, "id", pkg) }

    companion object {
        private const val SCROLL_FLAG_SCROLL = 0x1

        private val LIBRARY_SEARCH_BAR_IDS = listOf(
            "library_details_search_bar",
            "artist_library_details_search_bar",
            "library_search_view_main_container",
        )
    }
}
