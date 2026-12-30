package dev.amenhancer.ultrawide.hook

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
    const val KEY_TITLE_OFFSET = "wide_title_offset_percent"
    const val KEY_LYRICS_OFFSET_MS = "wide_lyrics_offset_ms"
    const val KEY_CONTROLS_TOP_EDGE = "wide_controls_top_edge_steps"
    const val KEY_CONTROLS_BOTTOM_EDGE = "wide_controls_bottom_edge_steps"
    const val KEY_CONTROLS_GAP_PM = "wide_controls_gap_pm_steps"
    const val KEY_CONTROLS_GAP_MM = "wide_controls_gap_mm_steps"
    const val KEY_CONTROLS_GAP_MS = "wide_controls_gap_ms_steps"

    fun readLayout(prefs: SharedPreferences): WideLayout = WideLayout(
        browsePercent = prefs.getInt(KEY_BROWSE, 0),
        songPercent = prefs.getInt(KEY_SONG, 58),
        gapPercent = prefs.getInt(KEY_GAP, 4),
        leftPercent = prefs.getInt(KEY_LEFT, 3),
        titleOffsetPercent = prefs.getInt(KEY_TITLE_OFFSET, 4),
        lyricsOffsetMs = prefs.getInt(KEY_LYRICS_OFFSET_MS, 0),
        controlsTopEdgeSteps = prefs.getInt(KEY_CONTROLS_TOP_EDGE, 0),
        controlsBottomEdgeSteps = prefs.getInt(KEY_CONTROLS_BOTTOM_EDGE, 0),
        controlsGapProgressMediaSteps = prefs.getInt(KEY_CONTROLS_GAP_PM, 0),
        controlsGapMediaModeSteps = prefs.getInt(KEY_CONTROLS_GAP_MM, 0),
        controlsGapModeSwitchSteps = prefs.getInt(KEY_CONTROLS_GAP_MS, 0),
    ).normalized()
    const val DEFAULT_CAR_DPI = 490
    const val MIN_CAR_DPI = 200
    const val MAX_CAR_DPI = 960

    private val installed = AtomicBoolean(false)
    private val carConfigLogged = AtomicBoolean(false)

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

    /**
     * Keep Configuration's dp dimensions consistent with the forced density. Changing only
     * densityDpi leaves screenWidthDp at the old density, which hides Apple Music's w600dp
     * resources on car projection displays even though the pixel width is unchanged.
     */
    private fun applyConfigurationDpi(
        config: Configuration?,
        dm: DisplayMetrics?,
        targetDpi: Int,
    ) {
        if (config == null) {
            applyDpi(dm, targetDpi)
            return
        }
        val sourceDpi = config.densityDpi.takeIf { it > 0 }
            ?: dm?.densityDpi?.takeIf { it > 0 }
            ?: DisplayMetrics.DENSITY_DEFAULT
        val fontScale = config.fontScale.takeIf { it.isFinite() && it > 0f } ?: 1f
        if (sourceDpi != targetDpi) {
            val width = AppleMusicDpiOverridePolicy.scaleDp(config.screenWidthDp, sourceDpi, targetDpi)
            val height = AppleMusicDpiOverridePolicy.scaleDp(config.screenHeightDp, sourceDpi, targetDpi)
            val smallest = AppleMusicDpiOverridePolicy.scaleDp(
                config.smallestScreenWidthDp, sourceDpi, targetDpi,
            )
            config.screenWidthDp = width
            config.screenHeightDp = height
            config.smallestScreenWidthDp = smallest
            config.screenLayout = AppleMusicDpiOverridePolicy.recomputeScreenLayout(
                config.screenLayout, width, height,
            )
        } else if (config.screenWidthDp > 0 && config.screenHeightDp > 0) {
            config.screenLayout = AppleMusicDpiOverridePolicy.recomputeScreenLayout(
                config.screenLayout, config.screenWidthDp, config.screenHeightDp,
            )
        }
        config.densityDpi = targetDpi
        if (dm != null) {
            val newDensity = targetDpi / DisplayMetrics.DENSITY_DEFAULT.toFloat()
            dm.densityDpi = targetDpi
            dm.density = newDensity
            dm.scaledDensity = newDensity * fontScale
        }
    }

    fun install() {
        if (!installed.compareAndSet(false, true)) return

        runCatching {
            val attachBaseContext = findDeclaredMethod(Activity::class.java, "attachBaseContext", Context::class.java)
            if (attachBaseContext != null) {
                ModernXposedRuntime.hookMethod(attachBaseContext, object : ModernMethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        (param.thisObject as? Activity)?.let(ActivityRegistry::record)
                        val base = param.args.getOrNull(0) as? Context ?: return
                        val isVirtual = isVirtualDisplay(base)
                        inCarDisplay = isVirtual
                        if (!isVirtual || !carDpiEnabled) return

                        val targetDpi = carDpi
                        val baseConfig = base.resources.configuration
                        val baseMetrics = base.resources.displayMetrics
                        val newConfig = Configuration(baseConfig)
                        val metrics = DisplayMetrics().also { it.setTo(baseMetrics) }
                        applyConfigurationDpi(newConfig, metrics, targetDpi)
                        if (carConfigLogged.compareAndSet(false, true)) {
                            ModernXposedRuntime.log(
                                "CarDpiHook projection display config: px=${baseMetrics.widthPixels}x${baseMetrics.heightPixels} " +
                                    "from=${baseConfig.screenWidthDp}x${baseConfig.screenHeightDp}@${baseConfig.densityDpi} " +
                                    "to=${newConfig.screenWidthDp}x${newConfig.screenHeightDp}@${newConfig.densityDpi}",
                            )
                        }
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
                        ActivityRegistry.record(activity)
                        val isVirtual = isVirtualDisplay(activity)
                        inCarDisplay = isVirtual
                        if (!isVirtual || !carDpiEnabled) return

                        val config = param.args.getOrNull(0) as? Configuration ?: return
                        applyConfigurationDpi(config, null, carDpi)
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
                        applyConfigurationDpi(
                            param.args.getOrNull(0) as? Configuration,
                            param.args.getOrNull(1) as? DisplayMetrics,
                            targetDpi,
                        )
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
