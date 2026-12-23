package dev.amenhancer.ultrawide.hook

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import dev.amenhancer.ultrawide.config.PluginConfigStore
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 独立调节器 App（dev.amenhancer.ultrawide.remote）的配置桥。
 *
 * 主通道：调节器每次保存参数后发送显式广播
 * `dev.amenhancer.ultrawide.CONFIG_CHANGED`（setPackage 到 Apple Music），
 * 本桥动态注册 exported receiver 接收 —— 无需轮询、毫秒级同步；
 * 接收方是 Apple Music 自己的进程，不受 Android 11+ 包可见性限制。
 *
 * 兜底通道：Provider `content://dev.amenhancer.ultrawide.remote.layout`
 * 轻量轮询（若宿主能解析到该 Provider 则在广播丢失时兜底）。
 *
 * 调节器未安装时两者都静默失败，插件继续使用自身配置，功能不受影响。
 */
internal object CompanionBridge {
    const val ACTION_CONFIG_CHANGED = "dev.amenhancer.ultrawide.CONFIG_CHANGED"

    private val PROVIDER_URI = Uri.parse("content://dev.amenhancer.ultrawide.remote.layout")

    private val INT_KEYS = listOf(
        CarDpiHook.KEY_BROWSE, CarDpiHook.KEY_SONG, CarDpiHook.KEY_GAP, CarDpiHook.KEY_LEFT,
        CarDpiHook.KEY_TITLE_OFFSET, CarDpiHook.KEY_LYRICS_OFFSET_MS,
        CarDpiHook.KEY_CONTROLS_TOP_EDGE, CarDpiHook.KEY_CONTROLS_BOTTOM_EDGE,
        CarDpiHook.KEY_CONTROLS_GAP_PM, CarDpiHook.KEY_CONTROLS_GAP_MM, CarDpiHook.KEY_CONTROLS_GAP_MS,
        CarDpiHook.KEY_CAR_DPI_VALUE,
    )

    @Volatile private var lastSignature: Int = Int.MIN_VALUE
    @Volatile private var currentActivity: WeakReference<Activity>? = null
    @Volatile private var appContext: Application? = null
    @Volatile private var receiverRegistered: Boolean = false
    private var receiver: BroadcastReceiver? = null
    private val polling = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor()

    fun start(application: Application) {
        appContext = application
        ensureReceiverRegistered(application)
        if (!polling.compareAndSet(false, true)) return
        executor.execute {
            while (polling.get()) {
                runCatching { pollNow() }
                try { Thread.sleep(2000) } catch (_: InterruptedException) { return@execute }
            }
        }
    }

    fun stop() {
        polling.set(false)
        val context = appContext ?: return
        receiver?.let {
            runCatching { context.unregisterReceiver(it) }
            receiverRegistered = false
            receiver = null
        }
    }

    fun track(activity: Activity) {
        currentActivity = WeakReference(activity)
    }

    fun ensureReceiverRegistered(context: Context) {
        if (receiverRegistered) return
        synchronized(this) {
            if (receiverRegistered) return
            val app = appContext ?: context.applicationContext
            runCatching {
                val filter = IntentFilter(ACTION_CONFIG_CHANGED)
                val br = object : BroadcastReceiver() {
                    override fun onReceive(ctx: Context, intent: Intent) {
                        if (intent.action != ACTION_CONFIG_CHANGED) return
                        applyExtras(intent.extras)
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    app.registerReceiver(br, filter, Context.RECEIVER_EXPORTED)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    app.registerReceiver(br, filter)
                }
                receiver = br
                receiverRegistered = true
            }.onFailure {
                ModernXposedRuntime.log("config broadcast receiver registration failed", it)
            }
        }
    }

    /** 广播参数落地：写入插件配置并即时应用。 */
    private fun applyExtras(extras: Bundle?) {
        if (extras == null || !extras.containsKey(CarDpiHook.KEY_BROWSE)) return
        val editor = PluginConfigStore.preferencesOrNull()?.edit() ?: return
        var signature = extras.getInt(CarDpiHook.KEY_BROWSE)
        for (key in INT_KEYS) {
            val value = extras.getInt(key, 0)
            signature = signature * 31 + value
            editor.putInt(key, value)
        }
        val dpiEnabled = extras.getBoolean(CarDpiHook.KEY_CAR_DPI_ENABLED, true)
        val dpiValue = extras.getInt(CarDpiHook.KEY_CAR_DPI_VALUE, CarDpiHook.DEFAULT_CAR_DPI)
        signature = signature * 31 + dpiValue + (if (dpiEnabled) 1 else 0)
        editor.putBoolean(CarDpiHook.KEY_CAR_DPI_ENABLED, dpiEnabled)
        editor.putInt(CarDpiHook.KEY_CAR_DPI_VALUE, dpiValue)
        editor.apply()
        lastSignature = signature
        DiagnosticsState.setCompanion("已连接（广播通道）")
        ModernXposedRuntime.log("remote config applied via broadcast")
        applyPendingToCurrentActivity()
    }

    /** Provider 兜底查询；有变化时写入插件配置并返回 true。 */
    fun pollNow(): Boolean {
        val context = appContext ?: return false
        // Avoid repeated provider-not-found logs when package visibility hides the companion app;
        // the broadcast channel remains the primary live-update path.
        val authority = PROVIDER_URI.authority ?: return false
        val provider = runCatching { context.packageManager.resolveContentProvider(authority, 0) }.getOrNull()
        if (provider == null || !provider.exported) return false
        val bundle = runCatching {
            context.contentResolver.call(PROVIDER_URI, "readLayout", null, null)
        }.getOrNull() ?: return false
        if (bundle == null || !bundle.containsKey(CarDpiHook.KEY_BROWSE)) return false

        DiagnosticsState.setCompanion("已连接（Provider 兜底）")
        var signature = bundle.getInt(CarDpiHook.KEY_BROWSE)
        for (key in INT_KEYS) signature = signature * 31 + bundle.getInt(key, 0)
        val dpiEnabled = bundle.getInt(CarDpiHook.KEY_CAR_DPI_ENABLED, 1) == 1
        val dpiValue = bundle.getInt(CarDpiHook.KEY_CAR_DPI_VALUE, CarDpiHook.DEFAULT_CAR_DPI)
        signature = signature * 31 + dpiValue + (if (dpiEnabled) 1 else 0)
        if (signature == lastSignature) return false
        lastSignature = signature

        val editor = PluginConfigStore.preferencesOrNull()?.edit() ?: return true
        for (key in INT_KEYS) editor.putInt(key, bundle.getInt(key, 0))
        editor.putBoolean(CarDpiHook.KEY_CAR_DPI_ENABLED, dpiEnabled)
        editor.putInt(CarDpiHook.KEY_CAR_DPI_VALUE, dpiValue)
        editor.apply()
        return true
    }

    /** 读取插件配置 → 应用布局 → 触发当前 Activity 重排（投屏画面即时生效）。 */
    fun applyPendingToCurrentActivity() {
        val activity = currentActivity?.get() ?: return
        if (activity.isDestroyed || activity.isFinishing) return
        val prefs = PluginConfigStore.preferencesOrNull() ?: return
        val layout = runCatching { CarDpiHook.readLayout(prefs).normalized() }.getOrNull() ?: return
        activity.runOnUiThread {
            val alive = currentActivity?.get() ?: return@runOnUiThread
            if (alive.isDestroyed || alive.isFinishing) return@runOnUiThread
            TabletArtworkLayoutPolicy.layout = layout
            alive.window?.decorView?.requestLayout()
        }
    }
}
