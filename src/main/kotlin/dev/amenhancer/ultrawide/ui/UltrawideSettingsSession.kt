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
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import dev.amenhancer.plugin.api.PluginSettingsSession
import dev.amenhancer.ultrawide.UltrawideBuild
import dev.amenhancer.ultrawide.config.PluginConfigStore
import dev.amenhancer.ultrawide.hook.CarDpiHook
import dev.amenhancer.ultrawide.hook.ModernXposedRuntime
import dev.amenhancer.ultrawide.hook.WideLayout

/**
 * AM++ 设置页内的 Ultrawide 插件设置正文（View 交付）。
 *
 * 标题由 AM++ 宿主提供，本页不再重复渲染大标题；
 * 滑杆为 Apple Music 风格粗圆角轨道，按钮为全圆角胶囊。
 */
class UltrawideSettingsSession(private val context: Context) : PluginSettingsSession {

    private var wideLayout = WideLayout()
    private lateinit var layoutStatus: TextView
    private val layoutControls = mutableListOf<() -> Unit>()
    private lateinit var enabledSwitch: Switch
    private lateinit var dpiReadout: TextView
    private lateinit var dpiSlider: AppleSlider
    private lateinit var dpiInput: EditText
    private val presetButtons = LinkedHashMap<Int, Button>()

    private var currentEnabled: Boolean = true
    private var currentDpi: Int = CarDpiHook.DEFAULT_CAR_DPI
    private var syncingUi: Boolean = false
    private var isDark: Boolean = false

    private val prefs: android.content.SharedPreferences = PluginConfigStore.preferences()

    // 配色
    private var cardColor: Int = 0
    private var cardStroke: Int = 0
    private var subBg: Int = 0
    private var subBgPressed: Int = 0
    private var trackColor: Int = 0
    private var thumbStroke: Int = 0
    private var textPrimary: Int = 0
    private var textSecondary: Int = 0

    private val accent: Int = Color.rgb(250, 45, 72)
    private val accentDeep: Int = Color.rgb(206, 26, 50)

    init {
        isDark = (context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        if (isDark) {
            cardColor = Color.rgb(26, 26, 31); cardStroke = Color.argb(28, 255, 255, 255)
            subBg = Color.rgb(44, 44, 52); subBgPressed = Color.rgb(56, 56, 66)
            trackColor = Color.rgb(58, 58, 66); thumbStroke = Color.argb(36, 255, 255, 255)
            textPrimary = Color.rgb(245, 245, 247); textSecondary = Color.rgb(164, 166, 174)
        } else {
            cardColor = Color.WHITE; cardStroke = Color.argb(18, 0, 0, 0)
            subBg = Color.rgb(238, 240, 244); subBgPressed = Color.rgb(226, 229, 235)
            trackColor = Color.rgb(226, 228, 233); thumbStroke = Color.argb(30, 0, 0, 0)
            textPrimary = Color.rgb(24, 24, 28); textSecondary = Color.rgb(104, 108, 118)
        }
        wideLayout = CarDpiHook.readLayout(prefs)
        currentEnabled = prefs.getBoolean(CarDpiHook.KEY_CAR_DPI_ENABLED, true)
        currentDpi = CarDpiHook.normalizeCarDpi(
            prefs.getInt(CarDpiHook.KEY_CAR_DPI_VALUE, CarDpiHook.DEFAULT_CAR_DPI),
        )
    }

    override fun getView(): View = buildContentView().also { root ->
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                v.post { hideHostLargeTitle(v) }
            }

            override fun onViewDetachedFromWindow(v: View) = Unit
        })
    }

    /** 隐藏 AM++ 宿主叠加在正文上的插件名大标题（保留我们自己顶部的静态标题）。 */
    private fun hideHostLargeTitle(root: View) {
        runCatching {
            var top: View = root
            var depth = 0
            while (top.parent is View && depth < 24) {
                top = top.parent as View
                depth += 1
            }
            hideGiantTitleIn(top, root)
        }
    }

    private fun hideGiantTitleIn(view: View, skipSubtree: View) {
        if (view === skipSubtree) return
        if (view.tag == "ampp_uw_static_title") return
        if (view is TextView) {
            val name = view.text?.toString()?.trim()
            val giantThreshold = 24f * view.resources.displayMetrics.scaledDensity
            if (name?.startsWith("AM++ Ultrawide") == true && view.textSize >= giantThreshold) {
                view.visibility = View.GONE
                return
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) hideGiantTitleIn(view.getChildAt(i), skipSubtree)
        }
    }

    override fun close() = Unit

    // ---- 通用样式 ----------------------------------------------------------

    private fun dp(value: Number): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()

    private fun makeCard(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(18), dp(18), dp(18))
        background = GradientDrawable().apply {
            setColor(cardColor); cornerRadius = dp(20).toFloat(); setStroke(dp(1), cardStroke)
        }
    }

    private fun headingRow(parent: LinearLayout, title: String) {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(View(context).apply {
            background = GradientDrawable().apply { setColor(accent); cornerRadius = dp(2).toFloat() }
        }, LinearLayout.LayoutParams(dp(4), dp(16)).apply { rightMargin = dp(8) })
        row.addView(TextView(context).apply {
            text = title
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
        })
        parent.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(6)
        })
    }

    private fun capsule(label: String, filled: Boolean, action: () -> Unit): Button = Button(context).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        stateListAnimator = null
        minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
        setTextColor(if (filled) Color.WHITE else textPrimary)
        setPadding(dp(16), dp(10), dp(16), dp(10))
        background = GradientDrawable().apply {
            cornerRadius = dp(999).toFloat()
            setColor(if (filled) accent else subBg)
            if (!filled) setStroke(dp(1), cardStroke)
        }
        setOnClickListener { action() }
    }

    private fun label(value: String, heading: Boolean = false) = TextView(context).apply {
        text = value
        setTextColor(if (heading) textPrimary else textSecondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (heading) 15f else 13.5f)
        if (heading) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(8), 0, dp(2))
    }

    /** Apple Music 风格滑杆行：标题居左，当前值居右，下方粗圆角滑杆。 */
    private fun sliderRow(
        parent: LinearLayout,
        title: String,
        limit: Int,
        position: () -> Int,
        caption: () -> String,
        change: (Int) -> Unit,
    ): Triple<AppleSlider, TextView, () -> Unit> {
        val value = TextView(context).apply {
            text = caption()
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.END
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(TextView(context).apply {
            text = title
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(value, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        parent.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        })
        val slider = AppleSlider(context, trackColor, accent, Color.WHITE, thumbStroke).apply {
            max = limit
            setProgressSilently(position())
            onUserProgress = { v, dragging ->
                change(v)
                value.text = caption()
                if (!dragging) saveLayout()
            }
        }
        parent.addView(slider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(2)
        })
        val refresh = {
            slider.setProgressSilently(position())
            value.text = caption()
        }
        layoutControls.add(refresh)
        return Triple(slider, value, refresh)
    }

    private fun buildContentView(): View {
        val bgColor = if (isDark) Color.rgb(15, 15, 18) else Color.rgb(245, 245, 247)
        val textPrimary = textPrimary

        val scroll = ScrollView(context).apply {
            setBackgroundColor(bgColor)
            isFillViewport = true
        }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(32))
        }
        scroll.addView(
            container,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        // 顶部静态标题（宿主的悬停大标题会在运行时被隐藏）
        val title = TextView(context).apply {
            text = "AM++ Ultrawide"
            setTag("ampp_uw_static_title")
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            typeface = Typeface.DEFAULT_BOLD
        }
        container.addView(title)
        container.addView(View(context).apply {
            background = GradientDrawable().apply { setColor(accent); cornerRadius = dp(2).toFloat() }
        }, LinearLayout.LayoutParams(dp(56), dp(4)).apply { topMargin = dp(8); bottomMargin = dp(10) })
        container.addView(TextView(context).apply {
            text = "版本 ${UltrawideBuild.VERSION_NAME} · 横屏布局与投屏 DPI"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, 0, 0, dp(12))
        })

        // 小状态徽标（大标题由 AM++ 宿主提供，不再重复渲染）
        val statusBadge = TextView(context).apply {
            text = "AM++ Ultrawide · ${UltrawideBuild.VERSION_NAME} · 实时同步"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(Color.rgb(52, 199, 108))
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                setColor(if (isDark) Color.argb(46, 52, 199, 108) else Color.argb(28, 52, 199, 108))
                cornerRadius = dp(999).toFloat()
            }
        }
        container.addView(
            statusBadge,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(16)
            },
        )

        // Card: 运行状态自诊
        val diagCard = makeCard()
        headingRow(diagCard, "运行状态")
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
            if (dev.amenhancer.ultrawide.hook.DiagnosticsState.upstreamDualPaneDetected) accent else Color.rgb(52, 199, 108))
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
            capsule("复制日志", filled = false) {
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

        // Card: 调节器 App 提示
        val remoteCard = makeCard()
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

        // Card 0: 歌词延时
        val lyricsCard = makeCard()
        headingRow(lyricsCard, "歌词同步延时微调")
        fun formatLyricsOffset(ms: Int): String = when {
            ms == 0 -> "0.00 秒 · 原速同步"
            ms > 0 -> String.format(java.util.Locale.US, "提前 +%.2f 秒", ms / 1000f)
            else -> String.format(java.util.Locale.US, "延后 %.2f 秒", -ms / 1000f)
        }
        val lyricsMaxSteps = (WideLayout.MAX_LYRICS_OFFSET_MS - WideLayout.MIN_LYRICS_OFFSET_MS) /
            WideLayout.LYRICS_OFFSET_STEP_MS
        val lyricsValue = TextView(context).apply {
            text = formatLyricsOffset(wideLayout.lyricsOffsetMs)
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.END
        }
        val lyricsRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        lyricsRow.addView(TextView(context).apply {
            text = "歌词延时"; setTextColor(textPrimary); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        lyricsRow.addView(lyricsValue, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        lyricsCard.addView(lyricsRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        })
        val lyricsBar = AppleSlider(context, trackColor, accent, Color.WHITE, thumbStroke).apply {
            max = lyricsMaxSteps
            setProgressSilently((wideLayout.lyricsOffsetMs - WideLayout.MIN_LYRICS_OFFSET_MS) /
                WideLayout.LYRICS_OFFSET_STEP_MS)
            onUserProgress = { v, dragging ->
                val ms = WideLayout.MIN_LYRICS_OFFSET_MS + v * WideLayout.LYRICS_OFFSET_STEP_MS
                wideLayout = wideLayout.copy(lyricsOffsetMs = ms).normalized()
                lyricsValue.text = formatLyricsOffset(wideLayout.lyricsOffsetMs)
                if (!dragging) saveLayout()
            }
        }
        lyricsCard.addView(lyricsBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        })
        fun updateLyricsOffsetUi(newMs: Int) {
            wideLayout = wideLayout.copy(lyricsOffsetMs = newMs).normalized()
            lyricsBar.setProgressSilently((wideLayout.lyricsOffsetMs - WideLayout.MIN_LYRICS_OFFSET_MS) /
                WideLayout.LYRICS_OFFSET_STEP_MS)
            lyricsValue.text = formatLyricsOffset(wideLayout.lyricsOffsetMs)
            saveLayout()
        }
        layoutControls.add {
            lyricsBar.setProgressSilently((wideLayout.lyricsOffsetMs - WideLayout.MIN_LYRICS_OFFSET_MS) /
                WideLayout.LYRICS_OFFSET_STEP_MS)
            lyricsValue.text = formatLyricsOffset(wideLayout.lyricsOffsetMs)
        }
        val lyricsBtnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val lyricsQuickButtons = listOf(
            "-0.1s" to { updateLyricsOffsetUi(wideLayout.lyricsOffsetMs - 100) },
            "归零 (0.00s)" to { updateLyricsOffsetUi(0) },
            "+0.1s" to { updateLyricsOffsetUi(wideLayout.lyricsOffsetMs + 100) },
        )
        lyricsQuickButtons.forEachIndexed { idx, (labelText, action) ->
            lyricsBtnRow.addView(
                capsule(labelText, filled = false, action = action),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) leftMargin = dp(8)
                },
            )
        }
        lyricsCard.addView(lyricsBtnRow)
        lyricsCard.addView(
            TextView(context).apply {
                text = "0.05 秒步进无极微调，涵盖逐行、逐字卡拉 OK 与伴唱歌词。投屏中调整即时生效。"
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

        // Card 1: 横屏布局
        val layoutCard = makeCard()
        headingRow(layoutCard, "横屏布局")
        sliderRow(layoutCard, "分屏（搜索与浏览）", 23, { (wideLayout.browsePercent - 49).coerceAtLeast(0) }, {
            if (wideLayout.browsePercent == 0) "全部给播放 · 记忆位置"
            else "浏览 ${wideLayout.browsePercent}% ／ 播放 ${100 - wideLayout.browsePercent}%"
        }) { wideLayout = wideLayout.copy(browsePercent = if (it == 0) 0 else it + 49) }
        sliderRow(layoutCard, "全屏 · 封面与歌词", 18, { wideLayout.songPercent - 50 }, {
            "封面播控 ${wideLayout.songPercent}% ／ 歌词 ${100 - wideLayout.songPercent}%"
        }) { wideLayout = wideLayout.copy(songPercent = it + 50) }
        sliderRow(layoutCard, "全屏 · 栏间距", 8, { wideLayout.gapPercent }, {
            "${wideLayout.gapPercent}% 屏宽"
        }) { wideLayout = wideLayout.copy(gapPercent = it) }
        sliderRow(layoutCard, "全屏 · 封面左边距", 10, { wideLayout.leftPercent }, {
            "${wideLayout.leftPercent}% 屏宽"
        }) { wideLayout = wideLayout.copy(leftPercent = it) }
        sliderRow(layoutCard, "全屏 · 歌名歌手下移", 12, { wideLayout.titleOffsetPercent }, {
            "${wideLayout.titleOffsetPercent}% 屏宽"
        }) { wideLayout = wideLayout.copy(titleOffsetPercent = it) }

        fun formatStepOffset(steps: Int): String = when {
            steps == 0 -> "默认 (0.0%)"
            steps > 0 -> String.format(java.util.Locale.US, "+%.1f%%", steps * 0.5f)
            else -> String.format(java.util.Locale.US, "%.1f%%", steps * 0.5f)
        }
        val stepSpan = WideLayout.MAX_VERTICAL_STEPS - WideLayout.MIN_VERTICAL_STEPS
        label("播放控件纵向间距", heading = true)
        sliderRow(layoutCard, "播控上边缘", stepSpan, { wideLayout.controlsTopEdgeSteps - WideLayout.MIN_VERTICAL_STEPS }, {
            formatStepOffset(wideLayout.controlsTopEdgeSteps)
        }) { wideLayout = wideLayout.copy(controlsTopEdgeSteps = it + WideLayout.MIN_VERTICAL_STEPS) }
        sliderRow(layoutCard, "播控下边缘", stepSpan, { wideLayout.controlsBottomEdgeSteps - WideLayout.MIN_VERTICAL_STEPS }, {
            formatStepOffset(wideLayout.controlsBottomEdgeSteps)
        }) { wideLayout = wideLayout.copy(controlsBottomEdgeSteps = it + WideLayout.MIN_VERTICAL_STEPS) }
        sliderRow(layoutCard, "进度条 ↔ 播放键", stepSpan, { wideLayout.controlsGapProgressMediaSteps - WideLayout.MIN_VERTICAL_STEPS }, {
            formatStepOffset(wideLayout.controlsGapProgressMediaSteps)
        }) { wideLayout = wideLayout.copy(controlsGapProgressMediaSteps = it + WideLayout.MIN_VERTICAL_STEPS) }
        sliderRow(layoutCard, "播放键 ↔ 随机/收藏", stepSpan, { wideLayout.controlsGapMediaModeSteps - WideLayout.MIN_VERTICAL_STEPS }, {
            formatStepOffset(wideLayout.controlsGapMediaModeSteps)
        }) { wideLayout = wideLayout.copy(controlsGapMediaModeSteps = it + WideLayout.MIN_VERTICAL_STEPS) }
        sliderRow(layoutCard, "随机/收藏 ↔ 歌词/列表", stepSpan, { wideLayout.controlsGapModeSwitchSteps - WideLayout.MIN_VERTICAL_STEPS }, {
            formatStepOffset(wideLayout.controlsGapModeSwitchSteps)
        }) { wideLayout = wideLayout.copy(controlsGapModeSwitchSteps = it + WideLayout.MIN_VERTICAL_STEPS) }

        layoutCard.addView(TextView(context).apply {
            text = "第一项调整分屏（最左端记住拖动位置），其余仅影响全屏播放器。调整实时同步到投屏画面。"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(8), 0, dp(8))
        })
        layoutStatus = TextView(context).apply {
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, 0, 0, dp(10))
        }
        layoutCard.addView(layoutStatus)
        layoutCard.addView(
            capsule("恢复默认布局", filled = false) {
                wideLayout = WideLayout(lyricsOffsetMs = wideLayout.lyricsOffsetMs)
                layoutControls.forEach { it() }
                saveLayout()
            },
        )
        container.addView(layoutCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })

        // Card 2: 投屏 DPI
        val dpiCard = makeCard()
        val switchRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val switchLabels = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        switchLabels.addView(TextView(context).apply {
            text = "投屏副屏固定 DPI"
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
        })
        switchLabels.addView(TextView(context).apply {
            text = "仅对 Carlink / 车机等投屏副屏生效，手机主屏保持系统默认"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(3), dp(12), 0)
        })
        enabledSwitch = Switch(context).apply {
            setOnCheckedChangeListener { _, checked ->
                if (syncingUi) return@setOnCheckedChangeListener
                applySetting(enabled = checked, dpi = currentDpi, showToast = false)
            }
            val thumb = android.content.res.ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_checked), intArrayOf(android.R.attr.state_checked)),
                intArrayOf(subBgPressed, accent),
            )
            val track = android.content.res.ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_checked), intArrayOf(android.R.attr.state_checked)),
                intArrayOf(cardStroke, Color.argb(90, 250, 45, 72)),
            )
            thumbTintList = thumb
            trackTintList = track
        }
        switchRow.addView(
            switchLabels,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        switchRow.addView(enabledSwitch)
        dpiCard.addView(switchRow)

        dpiReadout = TextView(context).apply {
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(12), dp(16), dp(10))
        }
        dpiCard.addView(dpiReadout, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val dpiValue = TextView(context).apply {
            text = "$currentDpi"
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.END
        }
        val dpiRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        dpiRow.addView(TextView(context).apply {
            text = "投屏副屏 DPI"; setTextColor(textPrimary); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        dpiRow.addView(dpiValue, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        dpiCard.addView(dpiRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        })
        dpiSlider = AppleSlider(context, trackColor, accent, Color.WHITE, thumbStroke).apply {
            max = (SEEK_MAX_DPI - SEEK_MIN_DPI) / SEEK_STEP
            setProgressSilently((currentDpi.coerceIn(SEEK_MIN_DPI, SEEK_MAX_DPI) - SEEK_MIN_DPI) / SEEK_STEP)
            onUserProgress = { v, dragging ->
                if (!syncingUi) {
                    currentDpi = SEEK_MIN_DPI + v * SEEK_STEP
                    updateReadoutAndPresets()
                    if (!dragging) applySetting(enabled = currentEnabled, dpi = currentDpi, showToast = false)
                }
            }
        }
        dpiCard.addView(dpiSlider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(4)
        })

        val rangeRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        rangeRow.addView(TextView(context).apply {
            text = "$SEEK_MIN_DPI · 更大视野"
            setTextColor(textSecondary); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        rangeRow.addView(TextView(context).apply {
            text = "更大字体 · $SEEK_MAX_DPI"
            setTextColor(textSecondary); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); gravity = Gravity.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        dpiCard.addView(
            rangeRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(16)
            },
        )

        val presetLabel = TextView(context).apply {
            text = "常用预设"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, 0, 0, dp(8))
        }
        dpiCard.addView(presetLabel)

        val rows = listOf(listOf(360, 420, 480, 540), listOf(600, 660, 720))
        for (rowValues in rows) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for ((index, value) in rowValues.withIndex()) {
                val btn = capsule(value.toString(), filled = false) {
                    applySetting(enabled = true, dpi = value, showToast = true)
                }
                btn.textSize = 14f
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
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = GradientDrawable().apply {
                setColor(subBg); cornerRadius = dp(999).toFloat(); setStroke(dp(1), cardStroke)
            }
        }
        customRow.addView(dpiInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        customRow.addView(
            capsule("应用", filled = true) {
                val parsed = dpiInput.text?.toString()?.trim()?.toIntOrNull()
                if (parsed == null || parsed !in CarDpiHook.MIN_CAR_DPI..CarDpiHook.MAX_CAR_DPI) {
                    Toast.makeText(
                        context,
                        "请输入 ${CarDpiHook.MIN_CAR_DPI} 到 ${CarDpiHook.MAX_CAR_DPI} 之间的整数",
                        Toast.LENGTH_SHORT,
                    ).show()
                    return@capsule
                }
                applySetting(enabled = true, dpi = parsed, showToast = true)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(10)
            },
        )
        dpiCard.addView(customRow)

        dpiCard.addView(TextView(context).apply {
            text = "修改投屏 DPI 后需强行停止并重新打开 Apple Music 生效；布局间距类调整实时生效，投屏不会中断。"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(14), 0, 0)
        })

        container.addView(
            dpiCard,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(16)
            },
        )

        // Card 3: 快捷操作
        val actionCard = makeCard()
        headingRow(actionCard, "快捷操作")
        actionCard.addView(
            capsule("Apple Music 应用信息", filled = false) {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:${dev.amenhancer.ultrawide.ModuleConstants.TARGET_PACKAGE}")
                        },
                    )
                }.onFailure {
                    Toast.makeText(context, "未找到 Apple Music", Toast.LENGTH_SHORT).show()
                }
            },
        )
        container.addView(actionCard)

        return scroll
    }


    private fun applySetting(enabled: Boolean, dpi: Int, showToast: Boolean) {
        currentEnabled = enabled
        currentDpi = CarDpiHook.normalizeCarDpi(dpi)
        saveLocalMirror()
        syncControlsFromState()
        if (showToast) {
            Toast.makeText(context, "已保存投屏 DPI：$currentDpi（重启 Apple Music 生效）", Toast.LENGTH_SHORT).show()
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
            else -> "已保存 · 插件实时读取"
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
        if (::dpiSlider.isInitialized) {
            dpiSlider.setProgressSilently((currentDpi.coerceIn(SEEK_MIN_DPI, SEEK_MAX_DPI) - SEEK_MIN_DPI) / SEEK_STEP)
            dpiSlider.alpha = if (currentEnabled) 1f else 0.45f
        }
        dpiInput.setText(currentDpi.toString())
        dpiInput.setSelection(dpiInput.text.length)
        updateReadoutAndPresets()
        syncingUi = false
    }

    private fun updateReadoutAndPresets() {
        dpiReadout.text = if (currentEnabled) "$currentDpi DPI" else "跟随系统"
        dpiReadout.background = GradientDrawable().apply {
            setColor(if (currentEnabled) Color.argb(30, 250, 45, 72) else subBg)
            cornerRadius = dp(16).toFloat()
        }
        for ((value, btn) in presetButtons) {
            val selected = currentEnabled && value == currentDpi
            btn.background = GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                setColor(if (selected) accent else subBg)
            }
            btn.setTextColor(if (selected) Color.WHITE else textPrimary)
        }
    }

    private companion object {
        const val SEEK_MIN_DPI = 240
        const val SEEK_MAX_DPI = 760
        const val SEEK_STEP = 10
    }
}
