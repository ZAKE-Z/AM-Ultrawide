package dev.amenhancer.module.hook

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Forces a configurable fixed DPI (default 600) ONLY on non-default displays
 * (`displayId != Display.DEFAULT_DISPLAY`), such as Carlink / external car virtual displays,
 * leaving the phone's default display untouched.
 *
 * Syncs live from libxposed remote preferences (`REMOTE_PREFS_GROUP`) configured via the
 * standalone AM++ Ultrawide settings activity.
 */
object CarDpiHook {
    const val REMOTE_PREFS_GROUP = "ampp_car_display_prefs"
    const val KEY_CAR_DPI_ENABLED = "car_dpi_enabled"
    const val KEY_CAR_DPI_VALUE = "car_dpi_value"
    const val KEY_BROWSE = "wide_browse_percent"
    const val KEY_SONG = "wide_song_percent"
    const val KEY_GAP = "wide_gap_percent"
    const val KEY_LEFT = "wide_left_percent"

    fun readLayout(prefs: SharedPreferences): WideLayout = WideLayout(
        prefs.getInt(KEY_BROWSE, 0), prefs.getInt(KEY_SONG, 58), prefs.getInt(KEY_GAP, 2),
        prefs.getInt(KEY_LEFT, 3),
    ).normalized()
    const val DEFAULT_CAR_DPI = DisplayMetrics.DENSITY_600
    const val MIN_CAR_DPI = 200
    const val MAX_CAR_DPI = 960

    private val installed = AtomicBoolean(false)

    @Volatile
    private var inCarDisplay = false

    @Volatile
    private var carDpiEnabled = true

    @Volatile
    private var carDpi = DEFAULT_CAR_DPI

    @Volatile
    private var boundPrefs: SharedPreferences? = null

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        reloadFromPrefs(prefs, key != KEY_CAR_DPI_ENABLED && key != KEY_CAR_DPI_VALUE)
    }

    fun normalizeCarDpi(value: Int): Int =
        if (value in MIN_CAR_DPI..MAX_CAR_DPI) value else DEFAULT_CAR_DPI

    fun bindRemotePreferences(prefs: SharedPreferences?) {
        if (prefs == null) return
        val previous = boundPrefs
        if (previous === prefs) {
            reloadFromPrefs(prefs)
            return
        }
        runCatching { previous?.unregisterOnSharedPreferenceChangeListener(prefsListener) }
        boundPrefs = prefs
        reloadFromPrefs(prefs)
        runCatching { prefs.registerOnSharedPreferenceChangeListener(prefsListener) }
    }

    private fun reloadFromPrefs(prefs: SharedPreferences, includeLayout: Boolean = true) {
        if (includeLayout) runCatching { TabletArtworkLayoutPolicy.layout = readLayout(prefs) }
            .onFailure { ModernXposedRuntime.log("Cannot read remote layout", it) }
        runCatching {
            carDpiEnabled = prefs.getBoolean(KEY_CAR_DPI_ENABLED, true)
            carDpi = normalizeCarDpi(prefs.getInt(KEY_CAR_DPI_VALUE, DEFAULT_CAR_DPI))
            ModernXposedRuntime.log("CarDpiHook config loaded: enabled=$carDpiEnabled, dpi=$carDpi")
        }
    }

    private fun isVirtualDisplay(context: Context?): Boolean {
        if (context == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val display = runCatching { context.display }.getOrNull() ?: return false
        return display.displayId != Display.DEFAULT_DISPLAY
    }

    @Suppress("DEPRECATION")
    @SuppressLint("WrongConstant")
    private fun applyDpi(dm: DisplayMetrics?, targetDpi: Int) {
        if (dm == null) return
        val oldDensity = if (dm.density > 0f) dm.density else 1f
        val fontScale = if (dm.scaledDensity > 0f) dm.scaledDensity / oldDensity else 1f
        val newDensity = targetDpi / 160f
        dm.densityDpi = targetDpi
        dm.density = newDensity
        dm.scaledDensity = newDensity * fontScale
    }

    fun install() {
        if (!installed.compareAndSet(false, true)) return

        runCatching {
            val attachBaseContext = findDeclaredMethod(Activity::class.java, "attachBaseContext", Context::class.java)
            if (attachBaseContext != null) {
                ModernXposedRuntime.hookMethod(attachBaseContext, object : ModernMethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val base = param.args.getOrNull(0) as? Context ?: return
                        val isVirtual = isVirtualDisplay(base)
                        inCarDisplay = isVirtual
                        if (!isVirtual || !carDpiEnabled) return

                        val targetDpi = carDpi
                        val newConfig = Configuration(base.resources.configuration)
                        newConfig.densityDpi = targetDpi
                        param.args[0] = base.createConfigurationContext(newConfig)
                    }
                })
            }
        }.onFailure { ModernXposedRuntime.log("CarDpiHook attachBaseContext hook failed", it) }

        runCatching {
            val onConfigChanged = findDeclaredMethod(Activity::class.java, "onConfigurationChanged", Configuration::class.java)
            if (onConfigChanged != null) {
                ModernXposedRuntime.hookMethod(onConfigChanged, object : ModernMethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        val isVirtual = isVirtualDisplay(activity)
                        inCarDisplay = isVirtual
                        if (!isVirtual || !carDpiEnabled) return

                        (param.args.getOrNull(0) as? Configuration)?.densityDpi = carDpi
                    }
                })
            }
        }.onFailure { ModernXposedRuntime.log("CarDpiHook onConfigurationChanged hook failed", it) }

        runCatching {
            val compatInfoClass = Class.forName("android.content.res.CompatibilityInfo")
            val updateConfig = findDeclaredMethod(
                Resources::class.java,
                "updateConfiguration",
                Configuration::class.java,
                DisplayMetrics::class.java,
                compatInfoClass,
            )
            if (updateConfig != null) {
                ModernXposedRuntime.hookMethod(updateConfig, object : ModernMethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!inCarDisplay || !carDpiEnabled) return
                        val targetDpi = carDpi
                        (param.args.getOrNull(0) as? Configuration)?.densityDpi = targetDpi
                        applyDpi(param.args.getOrNull(1) as? DisplayMetrics, targetDpi)
                    }
                })
            }
        }.onFailure { ModernXposedRuntime.log("CarDpiHook updateConfiguration hook failed", it) }

        ModernXposedRuntime.log("CarDpiHook installed (non-default display enabled=$carDpiEnabled, DPI=$carDpi)")
    }

    private fun findDeclaredMethod(start: Class<*>, name: String, vararg params: Class<*>): Method? {
        var cursor: Class<*>? = start
        while (cursor != null && cursor != Any::class.java) {
            val found = runCatching { cursor.getDeclaredMethod(name, *params).apply { isAccessible = true } }.getOrNull()
            if (found != null) return found
            cursor = cursor.superclass
        }
        return null
    }
}
