package dev.amenhancer.module.ui

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import dev.amenhancer.module.BuildConfig
import dev.amenhancer.module.ModuleConstants
import dev.amenhancer.module.hook.CarDpiHook
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper

/**
 * Standalone launcher & Xposed module settings screen for configuring non-default display
 * (Carlink / external screen) DPI without depending on Apple Music's internal settings UI.
 */
class SettingsActivity : Activity() {
    private lateinit var localPrefs: SharedPreferences
    private var remotePrefs: SharedPreferences? = null
    private var xposedService: XposedService? = null

    private lateinit var statusBadge: TextView
    private lateinit var enabledSwitch: Switch
    private lateinit var dpiReadout: TextView
    private lateinit var dpiSeekBar: SeekBar
    private lateinit var dpiInput: EditText
    private val presetButtons = LinkedHashMap<Int, Button>()

    private var currentEnabled: Boolean = true
    private var currentDpi: Int = CarDpiHook.DEFAULT_CAR_DPI
    private var syncingUi: Boolean = false
    private var isDark: Boolean = false

    private val serviceListener = object : XposedServiceHelper.OnServiceListener {
        override fun onServiceBind(service: XposedService) {
            xposedService = service
            val remote = runCatching {
                service.getRemotePreferences(CarDpiHook.REMOTE_PREFS_GROUP)
            }.getOrNull()
            remotePrefs = remote
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (remote != null) {
                    if (remote.contains(CarDpiHook.KEY_CAR_DPI_VALUE) ||
                        remote.contains(CarDpiHook.KEY_CAR_DPI_ENABLED)
                    ) {
                        currentEnabled = remote.getBoolean(CarDpiHook.KEY_CAR_DPI_ENABLED, true)
                        currentDpi = CarDpiHook.normalizeCarDpi(
                            remote.getInt(CarDpiHook.KEY_CAR_DPI_VALUE, CarDpiHook.DEFAULT_CAR_DPI),
                        )
                        saveLocalMirror()
                    } else {
                        // First sync: push current local values into remote preferences.
                        writeRemote(currentEnabled, currentDpi)
                    }
                    syncControlsFromState()
                }
                updateStatusBadge(service)
            }
        }

        override fun onServiceDied(service: XposedService) {
            if (xposedService === service) {
                xposedService = null
                remotePrefs = null
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    updateStatusBadge(null)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        localPrefs = getSharedPreferences(CarDpiHook.REMOTE_PREFS_GROUP, MODE_PRIVATE)
        currentEnabled = localPrefs.getBoolean(CarDpiHook.KEY_CAR_DPI_ENABLED, true)
        currentDpi = CarDpiHook.normalizeCarDpi(
            localPrefs.getInt(CarDpiHook.KEY_CAR_DPI_VALUE, CarDpiHook.DEFAULT_CAR_DPI),
        )

        setContentView(buildContentView())
        syncControlsFromState()
        updateStatusBadge(xposedService)

        runCatching { XposedServiceHelper.registerListener(serviceListener) }
    }

    private fun buildContentView(): View {
        val bgColor = if (isDark) Color.rgb(18, 18, 20) else Color.rgb(245, 245, 247)
        val cardColor = if (isDark) Color.rgb(28, 28, 32) else Color.WHITE
        val textPrimary = if (isDark) Color.rgb(245, 245, 247) else Color.rgb(24, 24, 28)
        val textSecondary = if (isDark) Color.rgb(164, 166, 174) else Color.rgb(104, 108, 118)
        val accentColor = Color.rgb(250, 45, 72)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(bgColor)
            isFillViewport = true
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(42), dp(20), dp(32))
        }
        scroll.addView(
            container,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        // Header
        val title = TextView(this).apply {
            text = "AM++ Ultrawide"
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            typeface = Typeface.DEFAULT_BOLD
        }
        val subtitle = TextView(this).apply {
            text = "版本 ${BuildConfig.VERSION_NAME} · 投屏 DPI 独立控制面板"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(4), 0, dp(12))
        }
        statusBadge = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        container.addView(title)
        container.addView(subtitle)
        container.addView(
            statusBadge,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(18)
            },
        )

        // Card 1: Carlink / Non-default Display DPI
        val dpiCard = makeCard(cardColor)
        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val switchLabels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val switchTitle = TextView(this).apply {
            text = "非默认屏幕固定 DPI"
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.DEFAULT_BOLD
        }
        val switchDesc = TextView(this).apply {
            text = "仅对 Carlink / 车机等投屏副屏生效，手机主屏保持系统默认"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(3), dp(12), 0)
        }
        switchLabels.addView(switchTitle)
        switchLabels.addView(switchDesc)
        enabledSwitch = Switch(this).apply {
            setOnCheckedChangeListener { _, checked ->
                if (syncingUi) return@setOnCheckedChangeListener
                applySetting(enabled = checked, dpi = currentDpi, showToast = false)
            }
        }
        switchRow.addView(
            switchLabels,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        switchRow.addView(enabledSwitch)
        dpiCard.addView(switchRow)

        dpiReadout = TextView(this).apply {
            setTextColor(accentColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(18), 0, dp(8))
        }
        dpiCard.addView(dpiReadout)

        dpiSeekBar = SeekBar(this).apply {
            max = (SEEK_MAX_DPI - SEEK_MIN_DPI) / SEEK_STEP
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser || syncingUi) return
                    val value = SEEK_MIN_DPI + progress * SEEK_STEP
                    currentDpi = value
                    updateReadoutAndPresets()
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    applySetting(enabled = currentEnabled, dpi = currentDpi, showToast = false)
                }
            })
        }
        dpiCard.addView(
            dpiSeekBar,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(4)
            },
        )

        val rangeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val minLabel = TextView(this).apply {
            text = "$SEEK_MIN_DPI DPI（更大视野）"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        }
        val maxLabel = TextView(this).apply {
            text = "$SEEK_MAX_DPI DPI（更大字体）"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            gravity = Gravity.END
        }
        rangeRow.addView(minLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        rangeRow.addView(maxLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        dpiCard.addView(
            rangeRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(16)
            },
        )

        // Quick preset rows
        val presetLabel = TextView(this).apply {
            text = "常用预设"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, 0, 0, dp(8))
        }
        dpiCard.addView(presetLabel)

        val rows = listOf(listOf(360, 420, 480, 540), listOf(600, 660, 720))
        for (rowValues in rows) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for ((index, value) in rowValues.withIndex()) {
                val btn = Button(this).apply {
                    text = value.toString()
                    isAllCaps = false
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    minHeight = 0
                    minimumHeight = 0
                    minWidth = 0
                    minimumWidth = 0
                    setPadding(dp(8), dp(10), dp(8), dp(10))
                    setOnClickListener {
                        applySetting(enabled = true, dpi = value, showToast = true)
                    }
                }
                presetButtons[value] = btn
                row.addView(
                    btn,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (index > 0) leftMargin = dp(8)
                    },
                )
            }
            dpiCard.addView(
                row,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                },
            )
        }

        // Custom numeric input row
        val customRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        dpiInput = EditText(this).apply {
            hint = "自定义 DPI (${CarDpiHook.MIN_CAR_DPI}-${CarDpiHook.MAX_CAR_DPI})"
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(3))
            setTextColor(textPrimary)
            setHintTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(if (isDark) Color.rgb(42, 42, 48) else Color.rgb(242, 243, 246))
                cornerRadius = dp(10).toFloat()
            }
        }
        val applyBtn = Button(this).apply {
            text = "应用"
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            background = GradientDrawable().apply {
                setColor(accentColor)
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(18), dp(10), dp(18), dp(10))
            setOnClickListener {
                val parsed = dpiInput.text?.toString()?.trim()?.toIntOrNull()
                if (parsed == null || parsed !in CarDpiHook.MIN_CAR_DPI..CarDpiHook.MAX_CAR_DPI) {
                    Toast.makeText(
                        this@SettingsActivity,
                        "请输入 ${CarDpiHook.MIN_CAR_DPI} 到 ${CarDpiHook.MAX_CAR_DPI} 之间的整数",
                        Toast.LENGTH_SHORT,
                    ).show()
                    return@setOnClickListener
                }
                applySetting(enabled = true, dpi = parsed, showToast = true)
            }
        }
        customRow.addView(dpiInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        customRow.addView(
            applyBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(10)
            },
        )
        dpiCard.addView(customRow)

        val tipText = TextView(this).apply {
            text = "提示：修改投屏 DPI 后，请强行停止并重新打开 Apple Music 使新 DPI 生效。本设置不依赖 Apple Music 内部界面，后续更新 Apple Music 也不会失效。"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(14), 0, 0)
        }
        dpiCard.addView(tipText)

        container.addView(
            dpiCard,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(16)
            },
        )

        // Card 2: Quick Actions
        val actionCard = makeCard(cardColor)
        val actionTitle = TextView(this).apply {
            text = "快捷操作"
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(12))
        }
        actionCard.addView(actionTitle)

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val appInfoBtn = Button(this).apply {
            text = "Apple Music 应用信息"
            isAllCaps = false
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            background = GradientDrawable().apply {
                setColor(if (isDark) Color.rgb(44, 44, 52) else Color.rgb(236, 238, 242))
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener {
                runCatching {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:${ModuleConstants.TARGET_PACKAGE}")
                        },
                    )
                }.onFailure {
                    Toast.makeText(this@SettingsActivity, "未找到 Apple Music", Toast.LENGTH_SHORT).show()
                }
            }
        }
        val launchAmBtn = Button(this).apply {
            text = "打开 Apple Music"
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            background = GradientDrawable().apply {
                setColor(accentColor)
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener {
                val launch = packageManager.getLaunchIntentForPackage(ModuleConstants.TARGET_PACKAGE)
                if (launch != null) {
                    startActivity(launch)
                } else {
                    Toast.makeText(this@SettingsActivity, "未安装 Apple Music", Toast.LENGTH_SHORT).show()
                }
            }
        }
        actionRow.addView(appInfoBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        actionRow.addView(
            launchAmBtn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(10)
            },
        )
        actionCard.addView(actionRow)
        container.addView(actionCard)

        return scroll
    }

    private fun makeCard(cardColor: Int): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = GradientDrawable().apply {
                setColor(cardColor)
                cornerRadius = dp(16).toFloat()
            }
        }

    private fun applySetting(enabled: Boolean, dpi: Int, showToast: Boolean) {
        currentEnabled = enabled
        currentDpi = CarDpiHook.normalizeCarDpi(dpi)
        saveLocalMirror()
        val syncedRemote = writeRemote(currentEnabled, currentDpi)
        syncControlsFromState()
        if (showToast) {
            val msg = if (syncedRemote) {
                "已保存投屏 DPI：$currentDpi（重启 Apple Music 生效）"
            } else {
                "已本地保存 DPI：$currentDpi（等待 LSPosed/Vector 激活后同步）"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveLocalMirror() {
        localPrefs.edit()
            .putBoolean(CarDpiHook.KEY_CAR_DPI_ENABLED, currentEnabled)
            .putInt(CarDpiHook.KEY_CAR_DPI_VALUE, currentDpi)
            .apply()
    }

    private fun writeRemote(enabled: Boolean, dpi: Int): Boolean {
        val prefs = remotePrefs ?: return false
        return runCatching {
            prefs.edit()
                .putBoolean(CarDpiHook.KEY_CAR_DPI_ENABLED, enabled)
                .putInt(CarDpiHook.KEY_CAR_DPI_VALUE, dpi)
                .apply()
            true
        }.getOrDefault(false)
    }

    private fun syncControlsFromState() {
        syncingUi = true
        enabledSwitch.isChecked = currentEnabled
        val seekProgress = ((currentDpi.coerceIn(SEEK_MIN_DPI, SEEK_MAX_DPI) - SEEK_MIN_DPI) / SEEK_STEP)
            .coerceIn(0, dpiSeekBar.max)
        dpiSeekBar.progress = seekProgress
        dpiSeekBar.isEnabled = currentEnabled
        dpiInput.setText(currentDpi.toString())
        dpiInput.setSelection(dpiInput.text.length)
        updateReadoutAndPresets()
        syncingUi = false
    }

    private fun updateReadoutAndPresets() {
        dpiReadout.text = if (currentEnabled) "$currentDpi DPI" else "跟随系统默认"
        dpiReadout.alpha = if (currentEnabled) 1f else 0.5f
        val accentColor = Color.rgb(250, 45, 72)
        val idleBg = if (isDark) Color.rgb(44, 44, 52) else Color.rgb(236, 238, 242)
        val idleText = if (isDark) Color.rgb(235, 235, 240) else Color.rgb(36, 38, 44)
        for ((value, btn) in presetButtons) {
            val selected = currentEnabled && value == currentDpi
            btn.setTextColor(if (selected) Color.WHITE else idleText)
            btn.background = GradientDrawable().apply {
                setColor(if (selected) accentColor else idleBg)
                cornerRadius = dp(10).toFloat()
            }
        }
    }

    private fun updateStatusBadge(service: XposedService?) {
        val connected = service != null && remotePrefs != null
        statusBadge.text = if (connected) {
            "框架已连接：${service?.frameworkName} (API ${service?.apiVersion}) · 实时同步"
        } else {
            "未连接到 Xposed 框架 · 请确认已在 LSPosed / Vector 启用本模块"
        }
        statusBadge.setTextColor(
            if (connected) Color.rgb(34, 178, 92) else Color.rgb(225, 130, 32),
        )
        statusBadge.background = GradientDrawable().apply {
            setColor(
                if (connected) {
                    if (isDark) Color.argb(46, 34, 178, 92) else Color.argb(28, 34, 178, 92)
                } else {
                    if (isDark) Color.argb(46, 225, 130, 32) else Color.argb(28, 225, 130, 32)
                },
            )
            cornerRadius = dp(999).toFloat()
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    companion object {
        private const val SEEK_MIN_DPI = 240
        private const val SEEK_MAX_DPI = 760
        private const val SEEK_STEP = 10
    }
}
