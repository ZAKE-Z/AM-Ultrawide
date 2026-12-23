package dev.amenhancer.ultrawide.hook

import android.content.Context
import android.content.res.Configuration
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

    fun isOfficialTabletLandscape(context: Context): Boolean =
        context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
            isOfficialTablet(context)

    fun isEligible(context: Context): Boolean =
        isOfficialTabletLandscape(context) && TargetConfigClient.currentSettings().dualPaneEnabled
}
