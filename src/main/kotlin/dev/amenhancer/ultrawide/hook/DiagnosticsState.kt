package dev.amenhancer.ultrawide.hook

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 插件运行状态聚合，供插件设置页的「运行状态」面板展示：
 * - 宿主信息
 * - 各功能安装结果（FeatureHealth）
 * - 独立调节器连接状态
 * - 最近日志（环形缓冲）
 */
internal object DiagnosticsState {
    private const val LOG_CAPACITY = 120

    private val lock = Any()
    private val health = LinkedHashMap<String, String>()
    private val logs = ArrayDeque<String>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Volatile var hostSummary: String = "未知"
        private set
    @Volatile var companionSummary: String = "未检测"
    @Volatile var upstreamDualPaneDetected: Boolean = false
        private set

    fun setHost(summary: String) {
        hostSummary = summary
    }

    fun setUpstreamDualPaneDetected(detected: Boolean) {
        synchronized(lock) {
            upstreamDualPaneDetected = detected
        }
    }

    fun recordHealth(feature: String, state: String, message: String, targetVersion: String) {
        synchronized(lock) {
            health[feature] = buildString {
                append(state)
                if (message.isNotBlank()) append(" · ").append(message)
                if (targetVersion.isNotBlank()) append("  [").append(targetVersion).append("]")
            }
        }
    }

    fun setCompanion(summary: String) {
        companionSummary = summary
    }

    fun appendLog(line: String) {
        val stamped = "${timeFormat.format(Date())}  $line"
        synchronized(lock) {
            logs.addLast(stamped)
            while (logs.size > LOG_CAPACITY) logs.removeFirst()
        }
    }

    fun snapshotHealth(): List<Pair<String, String>> = synchronized(lock) {
        health.map { it.key to it.value }
    }

    fun snapshotLogs(): String = synchronized(lock) {
        logs.joinToString("\n")
    }

    fun snapshotFlags(): String = synchronized(lock) {
        buildString {
            append(if (upstreamDualPaneDetected) "上游 AM++ 双栏已加载（存在冲突风险）" else "未检测到上游双栏")
        }
    }
}
