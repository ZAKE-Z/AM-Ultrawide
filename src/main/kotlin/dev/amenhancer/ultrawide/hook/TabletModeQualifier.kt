package dev.amenhancer.ultrawide.hook

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.Build
import android.view.Display
import android.view.View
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
    fun isProjectionDisplay(context: Context): Boolean = resolveDisplayId(context) != Display.DEFAULT_DISPLAY

    fun isProjectionDisplay(view: View): Boolean {
        val viewDisplayId = runCatching { view.display?.displayId }.getOrNull()
        return (viewDisplayId ?: resolveDisplayId(view.context)) != Display.DEFAULT_DISPLAY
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

    private fun isLandscape(context: Context, viewWidth: Int = 0, viewHeight: Int = 0): Boolean {
        if (viewWidth > 0 && viewHeight > 0) return viewWidth > viewHeight
        val metrics = context.resources.displayMetrics
        if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
            return metrics.widthPixels > metrics.heightPixels
        }
        return context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    }

    fun isOfficialTabletLandscape(context: Context): Boolean =
        isProjectionLandscape(context) ||
            (context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                isOfficialTablet(context))

    fun isEligible(context: Context): Boolean =
        isOfficialTabletLandscape(context) && TargetConfigClient.currentSettings().dualPaneEnabled

    private fun resolveDisplayId(context: Context): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { context.display?.displayId }.getOrNull()?.let { return it }
        }
        var current: Context? = context
        var depth = 0
        while (current != null && depth++ < 12) {
            if (current is Activity) {
                @Suppress("DEPRECATION")
                val display = runCatching { current.windowManager.defaultDisplay }.getOrNull()
                if (display != null) return display.displayId
            }
            current = (current as? ContextWrapper)?.baseContext
        }
        return Display.DEFAULT_DISPLAY
    }
}
