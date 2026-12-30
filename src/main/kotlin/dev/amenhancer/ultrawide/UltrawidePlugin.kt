package dev.amenhancer.ultrawide

import android.app.Application
import android.content.Context
import dev.amenhancer.plugin.api.AmppPlugin
import dev.amenhancer.plugin.api.PluginContext
import dev.amenhancer.plugin.api.PluginSettingsSession
import dev.amenhancer.plugin.api.PluginUnsupportedException
import dev.amenhancer.ultrawide.config.ConfigurationReader
import dev.amenhancer.ultrawide.config.PluginConfigStore
import dev.amenhancer.ultrawide.config.TargetConfigClient
import dev.amenhancer.ultrawide.hook.AppleMusicHostFactory
import dev.amenhancer.ultrawide.hook.CarDpiHook
import dev.amenhancer.ultrawide.hook.CompanionBridge
import dev.amenhancer.ultrawide.hook.DiagnosticsState
import dev.amenhancer.ultrawide.hook.DexKitSupport
import dev.amenhancer.ultrawide.hook.FeatureInstallation
import dev.amenhancer.ultrawide.hook.HookReadyGate
import dev.amenhancer.ultrawide.hook.LyricsTimingOffsetHook
import dev.amenhancer.ultrawide.hook.ModernXposedRuntime
import dev.amenhancer.ultrawide.hook.PluginConflictQuiet
import dev.amenhancer.ultrawide.hook.RetroactiveAttach
import dev.amenhancer.ultrawide.hook.StandalonePlayerInterop
import dev.amenhancer.ultrawide.hook.TabletArtworkLayoutPolicy
import dev.amenhancer.ultrawide.hook.LayoutRefresh
import dev.amenhancer.ultrawide.ui.UltrawideSettingsSession
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** 插件构建信息（独立模块版由 AGP BuildConfig 生成，插件形态改为常量）。 */
object UltrawideBuild {
    const val VERSION_NAME = "2.0.7"
    const val APPLICATION_ID = "dev.amenhancer.ultrawide"
}

/**
 * AM++ Ultrawide 宽屏适配插件入口。
 *
 * AM++ 负责宿主（Apple Music）版本适配与竖屏/平板功能；本插件只负责超宽屏 / 车机横屏：
 * 可拖拽记忆比例的分屏、三栏播放器几何、投屏副屏 DPI、横屏歌词偏移与全屏手势。
 *
 * 生命周期：onLoad 在后台线程调用（注册 Hook），onStart 在主线程调用（挂 UI 侧回调）。
 */
class UltrawidePlugin : AmppPlugin() {

    override fun onLoad(context: PluginContext) {
        if (context.hostPackageName != ModuleConstants.TARGET_PACKAGE) {
            throw PluginUnsupportedException(
                "AM++ Ultrawide only adapts ${ModuleConstants.TARGET_PACKAGE}, got ${context.hostPackageName}",
            )
        }
        ModernXposedRuntime.attach(context)
        HookReadyGate.install()
        try {
            DexKitSupport.attachPlugin(context)
            // 尽早通过 AM++ 模块运行时装载 libdexkit（JNI 绑定正确），
            // 之后任何路径的 DexKitBridge.create 都能工作。
            val hostVersion = "${context.hostVersionName} (${context.hostVersionCode})"
            runCatching { DexKitSupport.ensureLoaded() }
                .onSuccess { DiagnosticsState.recordHealth("dexkit", "READY", "libdexkit 已绑到模块类加载器", hostVersion) }
                .onFailure { error ->
                    ModernXposedRuntime.log("early dexkit warm-up failed: ${error.message}")
                    DiagnosticsState.recordHealth("dexkit", "DEGRADED", error.message.orEmpty(), hostVersion)
                }
            val settingsPrefs = PluginConfigStore.initialize(File(context.dataDirectory, "config.json"))
            attachEntryContext(context)

            val application = context.application
            val classLoader = context.hostClassLoader

            if (!isMainProcess(application)) {
                ModernXposedRuntime.log("skip non-main process ${currentProcessName(application)}")
                return
            }

            ModernXposedRuntime.log(
                "AM++ Ultrawide v${UltrawideBuild.VERSION_NAME} loading for Apple Music " +
                    "${context.hostVersionName} (${context.hostVersionCode})",
            )
            DiagnosticsState.setHost("Apple Music ${context.hostVersionName} (${context.hostVersionCode})")
            runCatching {
                val cl = UltrawidePlugin::class.java.classLoader
                val detected = cl.loadClass("dev.amenhancer.module.hook.FragmentTabletDualPaneSession") != null
                DiagnosticsState.setUpstreamDualPaneDetected(detected)
                if (detected) {
                    ModernXposedRuntime.log("upstream AM++ dual-pane module detected on the same classloader")
                }
            }

            if (!AppleMusicHostFactory.isSupportedHost(classLoader)) {
                throw PluginUnsupportedException(
                    "Apple Music ${context.hostVersionName} does not expose the 7.0+ Fragment player; " +
                        "update AM++ (upstream provides the version contracts) and retry",
                )
            }

            val reader = object : ConfigurationReader {
                override fun values(): Map<String, *> = PluginConfigStore.values()
            }
            val config = TargetConfigClient(reader) { health ->
                ModernXposedRuntime.log("${health.feature}: ${health.state} - ${health.message} [${health.targetVersion}]")
                DiagnosticsState.recordHealth(health.feature, health.state.toString(), health.message, health.targetVersion)
            }

            CarDpiHook.bindRemotePreferences(settingsPrefs)
            runCatching {
                AppleMusicHostFactory.installDensity(application, config.settings().appleMusicDpiOverrideDpi)
            }.onFailure { ModernXposedRuntime.log("installDensity failed open", it) }

            runCatching { FeatureInstallation.registerResources(config) }
                .onFailure { ModernXposedRuntime.log("registerResources failed open", it) }

            runCatching { CarDpiHook.install() }
                .onFailure { ModernXposedRuntime.log("CarDpiHook install failed open", it) }

            runCatching { LyricsTimingOffsetHook.install(classLoader) }
                .onFailure { ModernXposedRuntime.log("LyricsTimingOffsetHook install failed open", it) }

            runCatching {
                FeatureInstallation.installEmbedded(
                    config = config,
                    application = application,
                    targetClassLoader = classLoader,
                )
            }.onFailure { ModernXposedRuntime.log("installEmbedded failed open", it) }
            runCatching { StandalonePlayerInterop.install(classLoader) }
                .onFailure { ModernXposedRuntime.log("StandalonePlayerInterop install failed open", it) }
            runCatching { RetroactiveAttach.schedule() }
                .onFailure { ModernXposedRuntime.log("RetroactiveAttach schedule failed", it) }
            PluginConflictQuiet.markOwnRegistrationsObserved()

            initialized.set(true)
        } finally {
            HookReadyGate.release()
        }
    }

    override fun onStart() {
        val application = pluginContext?.application ?: return
        // 主线程挂 Activity 生命周期回调：每次 Activity resume 按最新配置刷新布局。
        runCatching {
            application.registerActivityLifecycleCallbacks(LayoutRefresh)
        }.onFailure { ModernXposedRuntime.log("registerActivityLifecycleCallbacks failed", it) }
        runCatching { RetroactiveAttach.attachExistingAll() }
            .onFailure { ModernXposedRuntime.log("RetroactiveAttach initial scan failed", it) }
        // 独立调节器 App 实时桥：投屏中在调节器里改动，600ms 内同步到画面。
        runCatching { CompanionBridge.start(application) }
            .onFailure { ModernXposedRuntime.log("CompanionBridge start failed", it) }
        runCatching {
            TabletArtworkLayoutPolicy.layout = CarDpiHook.readLayout(
                PluginConfigStore.preferencesOrNull() ?: return,
            ).normalized()
        }.onFailure { ModernXposedRuntime.log("initial layout sync failed", it) }
        ModernXposedRuntime.log("AM++ Ultrawide started (ultrawide features active)")
    }

    override fun onStop() {
        initialized.set(false)
        CompanionBridge.stop()
        ModernXposedRuntime.log("AM++ Ultrawide stopped")
    }

    override fun createSettings(context: Context): PluginSettingsSession =
        UltrawideSettingsSession(context)

    private fun isMainProcess(application: Application): Boolean =
        currentProcessName(application) ==
            (application.applicationInfo.processName?.takeIf(String::isNotBlank) ?: application.packageName)

    private fun currentProcessName(application: Application): String? {
        val applicationProcessName = runCatching {
            Application::class.java.getDeclaredMethod("getProcessName").invoke(null) as? String
        }.getOrNull()
        val activityThreadProcessName = runCatching {
            Class.forName("android.app.ActivityThread")
                .getDeclaredMethod("currentProcessName")
                .invoke(null) as? String
        }.getOrNull()
        return applicationProcessName
            ?: activityThreadProcessName
            ?: application.applicationInfo.processName?.takeIf(String::isNotBlank)
            ?: application.packageName
    }

    companion object {
        private val initialized = AtomicBoolean(false)

        @Volatile
        private var pluginContext: PluginContext? = null

        fun attachEntryContext(context: PluginContext) {
            pluginContext = context
        }

        fun entryContext(): PluginContext? = pluginContext
    }
}
