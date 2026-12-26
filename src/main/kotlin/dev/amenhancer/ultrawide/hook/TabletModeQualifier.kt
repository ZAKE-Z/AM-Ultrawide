package dev.amenhancer.ultrawide.hook

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.Build
import android.view.Display
import android.view.View
import android.view.WindowManager
import dev.amenhancer.ultrawide.ModuleConstants
import dev.amenhancer.ultrawide.config.TargetConfigClient

object TabletModeQualifier {
    fun isOfficialTablet(context: Context): Boolean {
        val tabletId = context.resources.getIdentifier(
            "is_tablet",
            "bool",
            ModuleConstants.TARGET_PACKAGE,
        )
        if (tabletId == 0) return false
        return runCatching { context.resources.getBoolean(tabletId) }.getOrDefault(false)
    }

    /**
     * True when the activity/view runs on a secondary display (Car+ / Carlink projection).
     * Context.display is preferred; older releases fall back to the attached Activity's display.
     */
    fun isProjectionDisplay(context: Context): Boolean = displayId(context) != Display.DEFAULT_DISPLAY

    fun isProjectionDisplay(view: View): Boolean {
        val viewDisplayId = runCatching { view.display?.displayId }.getOrNull()
        return (viewDisplayId ?: displayId(view.context)) != Display.DEFAULT_DISPLAY
    }

    /** A secondary display in landscape orientation (the car projection target). */
    fun isProjectionLandscape(context: Context): Boolean {
        if (!isProjectionDisplay(context)) return false
        return isLandscape(context)
    }

    fun isProjectionLandscape(view: View): Boolean {
        if (!isProjectionDisplay(view)) return false
        return isLandscape(view.context, view.width, view.height)
    }

    /**
     * Ultrawide car-like landscape window shape. Some projection paths move an existing task to
     * a secondary display without the context exposing a new display immediately, so eligibility
     * also recognizes the physical 1920x720-style window shape (aspect >= 2.0).
     */
    fun isWideLandscape(context: Context): Boolean {
        val metrics = context.resources.displayMetrics
        if (isUltrawideShape(metrics.widthPixels, metrics.heightPixels)) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val wm = context.getSystemService(WindowManager::class.java)
                val bounds = wm?.currentWindowMetrics?.bounds
                if (bounds != null && isUltrawideShape(bounds.width(), bounds.height())) return true
            }
        }
        return false
    }

    fun isWideLayoutTarget(context: Context): Boolean =
        isProjectionLandscape(context) || isWideLandscape(context)

    fun isUltrawideShape(widthPx: Int, heightPx: Int): Boolean {
        if (widthPx <= 0 || heightPx <= 0 || widthPx <= heightPx) return false
        return widthPx >= heightPx * 2L
    }

    private fun isLandscape(context: Context, viewWidth: Int = 0, viewHeight: Int = 0): Boolean {
        if (viewWidth > 0 && viewHeight > 0) return viewWidth > viewHeight
        val metrics = context.resources.displayMetrics
        if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
            return metrics.widthPixels > metrics.heightPixels
        }
        return context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    }

    fun isOfficialTabletLandscape(context: Context): Boolean =
        isWideLayoutTarget(context) ||
            (context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                isOfficialTablet(context))

    fun isEligible(context: Context): Boolean =
        isOfficialTabletLandscape(context) && TargetConfigClient.currentSettings().dualPaneEnabled

    fun displayId(context: Context): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { context.display?.displayId }.getOrNull()?.let { return it }
        }
        activityOf(context)?.let { activity ->
            @Suppress("DEPRECATION")
            runCatching { activity.windowManager.defaultDisplay?.displayId }.getOrNull()?.let { return it }
        }
        return Display.DEFAULT_DISPLAY
    }

    fun activityOf(context: Context?): Activity? {
        var current = context
        var depth = 0
        while (current != null && depth++ < 16) {
            if (current is Activity) return current
            current = (current as? ContextWrapper)?.baseContext
        }
        return null
    }
}
