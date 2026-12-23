package dev.amenhancer.ultrawide.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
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
import dev.amenhancer.plugin.api.PluginSettingsSession
import dev.amenhancer.ultrawide.UltrawideBuild
import dev.amenhancer.ultrawide.UltrawidePlugin
import dev.amenhancer.ultrawide.config.PluginConfigStore
import dev.amenhancer.ultrawide.hook.CarDpiHook
import dev.amenhancer.ultrawide.hook.ModernXposedRuntime
import dev.amenhancer.ultrawide.hook.WideLayout

/**
 * AM++ 设置页内的 Ultrawide 插件设置正文（View 交付）。
 *
 * 由独立模块版的 SettingsActivity 移植：去掉 LSPosed RemotePreferences 双写与
 * 框架连接状态检测（插件本身就运行在 Apple Music 进程内），配置直连插件存储。
 */
class UltrawideSettingsSession(private val context: Context) : PluginSettingsSession {

    private var wideLayout = WideLayout()
    private lateinit var layoutStatus: TextView
    private val layoutControls = mutableListOf<() -> Unit>()
    private lateinit var enabledSwitch: Switch
    private lateinit var dpiReadout: TextView
    private lateinit var dpiSeekBar: SeekBar
    private lateinit var dpiInput: EditText
    private val presetButtons = LinkedHashMap<Int, Button>()

    private var currentEnabled: Boolean = true
    private var currentDpi: Int = CarDpiHook.DEFAULT_CAR_DPI
    private var syncingUi: Boolean = false
    private var isDark: Boolean = false

    private val prefs: android.content.SharedPreferences = PluginConfigStore.preferences()

    init {
        isDark = (context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        wideLayout = CarDpiHook.readLayout(prefs)
        currentEnabled = prefs.getBoolean(CarDpiHook.KEY_CAR_DPI_ENABLED, true)
        currentDpi = CarDpiHook.normalizeCarDpi(
            prefs.getInt(CarDpiHook.KEY_CAR_DPI_VALUE, CarDpiHook.DEFAULT_CAR_DPI),
        )
    }

    override fun getView(): View = buildContentView()

    override fun close() = Unit

    private fun buildContentView(): View {
        val bgColor = if (isDark) Color.rgb(18, 18, 20) else Color.rgb(245, 245, 247)
        val cardColor = if (isDark) Color.rgb(28, 28, 32) else Color.WHITE
        val textPrimary = if (isDark) Color.rgb(245, 245, 247) else Color.rgb(24, 24, 28)
        val textSecondary = if (isDark) Color.rgb(164, 166, 174) else Color.rgb(104, 108, 118)
        val accentColor = Color.rgb(250, 45, 72)

        val scroll = ScrollView(context).apply {
            setBackgroundColor(bgColor)
            isFillViewport = true
        }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(42), dp(20), dp(32))
        }
        scroll.addView(
            container,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        // Header
        val title = TextView(context).apply {
            text = "AM++ Ultrawide"
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            typeface = Typeface.DEFAULT_BOLD
        }
        val subtitle = TextView(context).apply {
            text = "版本 ${UltrawideBuild.VERSION_NAME} · 横屏布局与投屏 DPI（AM++ 插件）"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(4), 0, dp(12))
        }
        val statusBadge = TextView(context).apply {
            text = "插件运行中 · 宿主 Apple Music ${ModernXposedRuntime.pluginHostVersion().ifEmpty { "未知版本" }}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.rgb(34, 178, 92))
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                setColor(if (isDark) Color.argb(46, 34, 178, 92) else Color.argb(28, 34, 178, 92))
                cornerRadius = dp(999).toFloat()
            }
        }
        container.addView(title)
        container.addView(subtitle)
        container.addView(
            statusBadge,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(18)
            },
        )

        // Card: 运行状态自诊
        val diagCard = makeCard(cardColor)
        val diagHeading = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        diagHeading.addView(View(context).apply {
            background = GradientDrawable().apply { setColor(accentColor); cornerRadius = dp(2).toFloat() }
        }, LinearLayout.LayoutParams(dp(4), dp(16)).apply { rightMargin = dp(8) })
        diagHeading.addView(TextView(context).apply {
            text = "运行状态"; setTextColor(textPrimary); textSize = 16f; typeface = Typeface.DEFAULT_BOLD
        })
        diagCard.addView(diagHeading, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(6)
        })
        fun diagRow(labelText: String, valueText: String, valueColor: Int) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(TextView(context).apply {
                text = labelText; setTextColor(textSecondary); textSize = 13f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(TextView(context).apply {
                text = valueText; setTextColor(valueColor); textSize = 13f; typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.END
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f))
            diagCard.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(5)
            })
        }
        diagRow("宿主", dev.amenhancer.ultrawide.hook.DiagnosticsState.hostSummary, textPrimary)
        diagRow("调节器", dev.amenhancer.ultrawide.hook.DiagnosticsState.companionSummary, textPrimary)
        diagRow("上游双栏", dev.amenhancer.ultrawide.hook.DiagnosticsState.snapshotFlags(),
            if (dev.amenhancer.ultrawide.hook.DiagnosticsState.upstreamDualPaneDetected) accentColor else Color.rgb(52, 199, 108))
        for ((feature, detail) in dev.amenhancer.ultrawide.hook.DiagnosticsState.snapshotHealth()) {
            diagRow(feature, detail, if (detail.startsWith("ACTIVE", true) || detail.startsWith("ENABLED", true)) Color.rgb(52, 199, 108) else textPrimary)
        }
        val logText = TextView(context).apply {
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            setTextColor(textSecondary)
            text = dev.amenhancer.ultrawide.hook.DiagnosticsState.snapshotLogs().ifEmpty { "（暂无日志）" }
        }
        val logScroller = ScrollView(context).apply {
            background = GradientDrawable().apply {
                setColor(if (isDark) Color.argb(60, 0, 0, 0) else Color.argb(18, 0, 0, 0))
                cornerRadius = dp(10).toFloat()
            }
            addView(logText, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        diagCard.addView(
            logScroller,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(220)).apply { topMargin = dp(10) },
        )
        diagCard.addView(
            Button(context).apply {
                text = "复制日志"
                isAllCaps = false
                setTextColor(textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                minHeight = 0; minimumHeight = 0
                setPadding(dp(14), dp(9), dp(14), dp(9))
                background = GradientDrawable().apply {
                    setColor(if (isDark) Color.rgb(44, 44, 52) else Color.rgb(236, 238, 242))
                    cornerRadius = dp(18).toFloat()
                }
                setOnClickListener {
                    runCatching {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        clipboard.setPrimaryClip(
                            android.content.ClipData.newPlainText(
                                "AM++ Ultrawide logs",
                                dev.amenhancer.ultrawide.hook.DiagnosticsState.snapshotLogs(),
                            ),
                        )
                        Toast.makeText(context, "日志已复制", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            },
        )
        container.addView(
            diagCard,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(16)
            },
        )

        // Card: 调节器 App 状态
        val remoteCard = makeCard(cardColor)
        remoteCard.addView(TextView(context).apply {
            text = "独立调节器 App"
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(4))
        })
        remoteCard.addView(TextView(context).apply {
            text = "桌面图标「AM++ UW 调节器」可实时调整布局与投屏 DPI，投屏中调整不会中断车机画面。本页参数在未安装调节器时作为后备使用。"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(3), 0, 0)
        })
        container.addView(
            remoteCard,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(16)
            },
        )

        // Card 0: Lyrics Timing Offset (-3.00s .. +3.00s stepless)
        val lyricsCard = makeCard(cardColor)
        val lyricsHeading = TextView(context).apply {
            text = "歌词同步延时微调"
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(4))
        }
        lyricsCard.addView(lyricsHeading)
        fun formatLyricsOffset(ms: Int): String = when {
            ms == 0 -> "当前：0.00 秒（原速同步）"
            ms > 0 -> String.format(java.util.Locale.US, "当前：提前 +%.2f 秒", ms / 1000f)
            else -> String.format(java.util.Locale.US, "当前：延后 %.2f 秒", ms / 1000f)
        }
        val lyricsReadout = TextView(context).apply {
            text = formatLyricsOffset(wideLayout.lyricsOffsetMs)
            setTextColor(accentColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(4), 0, dp(8))
        }
        lyricsCard.addView(lyricsReadout)

        val lyricsMaxSteps = (WideLayout.MAX_LYRICS_OFFSET_MS - WideLayout.MIN_LYRICS_OFFSET_MS) /
            WideLayout.LYRICS_OFFSET_STEP_MS
        val lyricsBar = SeekBar(context).apply {
            max = lyricsMaxSteps
            minimumHeight = dp(44)
            progress = (wideLayout.lyricsOffsetMs - WideLayout.MIN_LYRICS_OFFSET_MS) /
                WideLayout.LYRICS_OFFSET_STEP_MS
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val ms = WideLayout.MIN_LYRICS_OFFSET_MS + value * WideLayout.LYRICS_OFFSET_STEP_MS
                    wideLayout = wideLayout.copy(lyricsOffsetMs = ms).normalized()
                    lyricsReadout.text = formatLyricsOffset(wideLayout.lyricsOffsetMs)
                    if (!bar.isPressed) saveLayout()
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = saveLayout()
            })
        }
        lyricsCard.addView(lyricsBar)

        val lyricsRangeRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        lyricsRangeRow.addView(
            TextView(context).apply {
                text = "延后 -3.00s（补偿蓝牙延迟）"
                setTextColor(textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        lyricsRangeRow.addView(
            TextView(context).apply {
                text = "提前 +3.00s"
                setTextColor(textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                gravity = Gravity.END
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        lyricsCard.addView(
            lyricsRangeRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            },
        )

        fun updateLyricsOffsetUi(newMs: Int) {
            wideLayout = wideLayout.copy(lyricsOffsetMs = newMs).normalized()
            lyricsBar.progress = (wideLayout.lyricsOffsetMs - WideLayout.MIN_LYRICS_OFFSET_MS) /
                WideLayout.LYRICS_OFFSET_STEP_MS
            lyricsReadout.text = formatLyricsOffset(wideLayout.lyricsOffsetMs)
            saveLayout()
        }
        layoutControls.add {
            lyricsBar.progress = (wideLayout.lyricsOffsetMs - WideLayout.MIN_LYRICS_OFFSET_MS) /
                WideLayout.LYRICS_OFFSET_STEP_MS
            lyricsReadout.text = formatLyricsOffset(wideLayout.lyricsOffsetMs)
        }

        val lyricsBtnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val lyricsQuickButtons = listOf(
            "-0.1s" to { updateLyricsOffsetUi(wideLayout.lyricsOffsetMs - 100) },
            "归零 (0.00s)" to { updateLyricsOffsetUi(0) },
            "+0.1s" to { updateLyricsOffsetUi(wideLayout.lyricsOffsetMs + 100) },
        )
        lyricsQuickButtons.forEachIndexed { idx, (labelText, action) ->
            val btn = Button(context).apply {
                text = labelText
                isAllCaps = false
                setTextColor(textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                minHeight = 0; minimumHeight = 0
                setPadding(dp(8), dp(10), dp(8), dp(10))
                background = GradientDrawable().apply {
                    setColor(if (isDark) Color.rgb(44, 44, 52) else Color.rgb(236, 238, 242))
                    cornerRadius = dp(10).toFloat()
                }
                setOnClickListener { action() }
            }
            lyricsBtnRow.addView(
                btn,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) leftMargin = dp(8)
                },
            )
        }
        lyricsCard.addView(lyricsBtnRow)
        lyricsCard.addView(
            TextView(context).apply {
                text = "支持 0.05 秒步进无极微调，涵盖逐行、逐字卡拉 OK 与伴唱歌词。切回 Apple Music 即生效。"
                setTextColor(textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, dp(10), 0, 0)
            },
        )
        container.addView(
            lyricsCard,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(16)
            },
        )

        val layoutCard = makeCard(cardColor)
        fun label(value: String, heading: Boolean = false) = TextView(context).apply {
            text = value
            setTextColor(if (heading) textPrimary else textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (heading) 16f else 14f)
            if (heading) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(8), 0, dp(4))
            layoutCard.addView(this)
        }
        fun slider(limit: Int, position: () -> Int, caption: () -> String, change: (Int) -> Unit) {
            val readout = label(caption())
            val bar = SeekBar(context).apply {
                max = limit
                minimumHeight = dp(44)
                progress = position()
                contentDescription = caption()
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        change(value)
                        readout.text = caption()
                        bar.contentDescription = caption()
                        if (!bar.isPressed) saveLayout()
                    }
                    override fun onStartTrackingTouch(bar: SeekBar) = Unit
                    override fun onStopTrackingTouch(bar: SeekBar) = saveLayout()
                })
            }
            layoutCard.addView(bar)
            layoutControls.add {
                bar.progress = position()
                readout.text = caption()
                bar.contentDescription = caption()
            }
        }
        label("横屏布局", true)
        slider(23, { (wideLayout.browsePercent - 49).coerceAtLeast(0) }, {
            if (wideLayout.browsePercent == 0) "搜索与浏览 · 记住上次拖动位置"
            else "搜索与浏览 ${wideLayout.browsePercent}%  ·  播放 ${100 - wideLayout.browsePercent}%"
        }) { wideLayout = wideLayout.copy(browsePercent = if (it == 0) 0 else it + 49) }
        slider(18, { wideLayout.songPercent - 50 }, {
            "全屏：封面与播控 ${wideLayout.songPercent}%  ·  歌词 ${100 - wideLayout.songPercent}%"
        }) { wideLayout = wideLayout.copy(songPercent = it + 50) }
        slider(8, { wideLayout.gapPercent }, { "全屏：每处栏间距为屏宽的 ${wideLayout.gapPercent}%" }) {
            wideLayout = wideLayout.copy(gapPercent = it)
        }
        slider(10, { wideLayout.leftPercent }, { "全屏：封面左边距为屏宽的 ${wideLayout.leftPercent}%" }) {
            wideLayout = wideLayout.copy(leftPercent = it)
        }
        slider(12, { wideLayout.titleOffsetPercent }, { "全屏：歌名与歌手下移 ${wideLayout.titleOffsetPercent}%（越贴近封面）" }) {
            wideLayout = wideLayout.copy(titleOffsetPercent = it)
        }

        fun formatStepOffset(steps: Int): String = when {
            steps == 0 -> "默认 (0.0%)"
            steps > 0 -> String.format(java.util.Locale.US, "+%.1f%%", steps * 0.5f)
            else -> String.format(java.util.Locale.US, "%.1f%%", steps * 0.5f)
        }
        val stepSpan = WideLayout.MAX_VERTICAL_STEPS - WideLayout.MIN_VERTICAL_STEPS
        label("播放控件纵向间距（0.0% 即当前默认）", true)
        slider(stepSpan, { wideLayout.controlsTopEdgeSteps - WideLayout.MIN_VERTICAL_STEPS }, {
            "上边缘间距：${formatStepOffset(wideLayout.controlsTopEdgeSteps)}"
        }) { wideLayout = wideLayout.copy(controlsTopEdgeSteps = it + WideLayout.MIN_VERTICAL_STEPS) }
        slider(stepSpan, { wideLayout.controlsBottomEdgeSteps - WideLayout.MIN_VERTICAL_STEPS }, {
            "下边缘间距：${formatStepOffset(wideLayout.controlsBottomEdgeSteps)}"
        }) { wideLayout = wideLayout.copy(controlsBottomEdgeSteps = it + WideLayout.MIN_VERTICAL_STEPS) }
        slider(stepSpan, { wideLayout.controlsGapProgressMediaSteps - WideLayout.MIN_VERTICAL_STEPS }, {
            "进度条 ↔ 播放按钮间距：${formatStepOffset(wideLayout.controlsGapProgressMediaSteps)}"
        }) { wideLayout = wideLayout.copy(controlsGapProgressMediaSteps = it + WideLayout.MIN_VERTICAL_STEPS) }
        slider(stepSpan, { wideLayout.controlsGapMediaModeSteps - WideLayout.MIN_VERTICAL_STEPS }, {
            "播放按钮 ↔ 随机/收藏间距：${formatStepOffset(wideLayout.controlsGapMediaModeSteps)}"
        }) { wideLayout = wideLayout.copy(controlsGapMediaModeSteps = it + WideLayout.MIN_VERTICAL_STEPS) }
        slider(stepSpan, { wideLayout.controlsGapModeSwitchSteps - WideLayout.MIN_VERTICAL_STEPS }, {
            "随机/收藏 ↔ 歌词/列表间距：${formatStepOffset(wideLayout.controlsGapModeSwitchSteps)}"
        }) { wideLayout = wideLayout.copy(controlsGapModeSwitchSteps = it + WideLayout.MIN_VERTICAL_STEPS) }

        label("第一项调整分屏，最左端记住拖动位置。其余项仅影响全屏播放器。修改后切回 Apple Music 查看。")
        layoutStatus = label("已保存 · 插件实时生效")
        layoutCard.addView(Button(context).apply {
            text = "恢复默认布局"
            setOnClickListener {
                wideLayout = WideLayout(lyricsOffsetMs = wideLayout.lyricsOffsetMs)
                layoutControls.forEach { it() }
                saveLayout()
            }
        })
        container.addView(layoutCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })

        val dpiCard = makeCard(cardColor)
        val switchRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val switchLabels = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val switchTitle = TextView(context).apply {
            text = "非默认屏幕固定 DPI"
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.DEFAULT_BOLD
        }
        val switchDesc = TextView(context).apply {
            text = "仅对 Carlink / 车机等投屏副屏生效，手机主屏保持系统默认"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(3), dp(12), 0)
        }
        switchLabels.addView(switchTitle)
        switchLabels.addView(switchDesc)
        enabledSwitch = Switch(context).apply {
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

        dpiReadout = TextView(context).apply {
            setTextColor(accentColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(18), 0, dp(8))
        }
        dpiCard.addView(dpiReadout)

        dpiSeekBar = SeekBar(context).apply {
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

        val rangeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val minLabel = TextView(context).apply {
            text = "$SEEK_MIN_DPI DPI（更大视野）"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        }
        val maxLabel = TextView(context).apply {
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
        val presetLabel = TextView(context).apply {
            text = "常用预设"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, 0, 0, dp(8))
        }
        dpiCard.addView(presetLabel)

        val rows = listOf(listOf(360, 420, 480, 540), listOf(600, 660, 720))
        for (rowValues in rows) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for ((index, value) in rowValues.withIndex()) {
                val btn = Button(context).apply {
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
        val customRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        dpiInput = EditText(context).apply {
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
        val applyBtn = Button(context).apply {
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
                        context,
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

        val tipText = TextView(context).apply {
            text = "提示：修改投屏 DPI 后，请强行停止并重新打开 Apple Music 使新 DPI 生效。版本适配由 AM++ 维护，本插件只负责宽屏。"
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
        val actionTitle = TextView(context).apply {
            text = "快捷操作"
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(12))
        }
        actionCard.addView(actionTitle)

        actionCard.addView(Button(context).apply {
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
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:${dev.amenhancer.ultrawide.ModuleConstants.TARGET_PACKAGE}")
                        },
                    )
                }.onFailure {
                    Toast.makeText(context, "未找到 Apple Music", Toast.LENGTH_SHORT).show()
                }
            }
        })
        container.addView(actionCard)

        return scroll
    }

    private fun makeCard(cardColor: Int): LinearLayout =
        LinearLayout(context).apply {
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
        syncControlsFromState()
        if (showToast) {
            Toast.makeText(
                context,
                "已保存投屏 DPI：$currentDpi（重启 Apple Music 生效）",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun android.content.SharedPreferences.Editor.putLayout() =
        putInt(CarDpiHook.KEY_BROWSE, wideLayout.browsePercent)
            .putInt(CarDpiHook.KEY_SONG, wideLayout.songPercent)
            .putInt(CarDpiHook.KEY_GAP, wideLayout.gapPercent)
            .putInt(CarDpiHook.KEY_LEFT, wideLayout.leftPercent)
            .putInt(CarDpiHook.KEY_TITLE_OFFSET, wideLayout.titleOffsetPercent)
            .putInt(CarDpiHook.KEY_LYRICS_OFFSET_MS, wideLayout.lyricsOffsetMs)
            .putInt(CarDpiHook.KEY_CONTROLS_TOP_EDGE, wideLayout.controlsTopEdgeSteps)
            .putInt(CarDpiHook.KEY_CONTROLS_BOTTOM_EDGE, wideLayout.controlsBottomEdgeSteps)
            .putInt(CarDpiHook.KEY_CONTROLS_GAP_PM, wideLayout.controlsGapProgressMediaSteps)
            .putInt(CarDpiHook.KEY_CONTROLS_GAP_MM, wideLayout.controlsGapMediaModeSteps)
            .putInt(CarDpiHook.KEY_CONTROLS_GAP_MS, wideLayout.controlsGapModeSwitchSteps)

    private fun saveLayout() {
        prefs.edit().putLayout().apply()
        updateLayoutStatus()
    }

    private fun updateLayoutStatus() {
        layoutStatus.text = when {
            !prefs.contains(CarDpiHook.KEY_BROWSE) -> "当前使用默认布局"
            else -> "已保存 · 插件实时生效"
        }
    }

    private fun saveLocalMirror() {
        prefs.edit()
            .putBoolean(CarDpiHook.KEY_CAR_DPI_ENABLED, currentEnabled)
            .putInt(CarDpiHook.KEY_CAR_DPI_VALUE, currentDpi)
            .apply()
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

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()

    private companion object {
        const val SEEK_MIN_DPI = 240
        const val SEEK_MAX_DPI = 760
        const val SEEK_STEP = 10
    }
}
