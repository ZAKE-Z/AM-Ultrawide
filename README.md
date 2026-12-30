# AM++ Ultrawide（AM++ 宽屏适配插件）

> 面向 **车载投屏（Car+ / Carlink / 车机长条屏）** 与 **超宽横屏设备** 的 AM++ SDK v2 插件。
> 当前版本：**2.0.7**。
>
> 本项目自 v1.1.0 起已从「独立 Xposed 模块」转型为 **AM++ 插件**；v2.0.0 面向 Apple Music
> **7.0.x / 7.1.x** 完成适配与验证。不再 fork 上游 Apple Music 适配代码，也不提供独立模块安装包。

## 界面预览

<p align="center">
  <img src="docs/images/preview-01-split-home.jpg" alt="分屏主页与右侧迷你播放器" width="49%">
  <img src="docs/images/preview-02-split-drag.jpg" alt="分屏比例自由拖拽与记忆" width="49%">
</p>
<p align="center">
  <em>左：分屏主页与右侧常驻播放控制 &nbsp;|&nbsp; 右：拖拽调节分屏比例并持久化记忆</em>
</p>

<p align="center">
  <img src="docs/images/preview-03-split-album.jpg" alt="分屏专辑详情与右侧播放栏" width="49%">
  <img src="docs/images/preview-04-player-lyrics.jpg" alt="全屏三栏播放器与实时歌词" width="49%">
</p>
<p align="center">
  <em>左：分屏浏览专辑详情与同步播放栏 &nbsp;|&nbsp; 右：全屏三栏播放器与实时歌词</em>
</p>

<p align="center">
  <img src="docs/images/preview-05-player-queue.jpg" alt="全屏三栏待播列表" width="49%">
  <img src="docs/images/preview-06-lyrics-menu.jpg" alt="歌词翻译与发音菜单" width="49%">
</p>
<p align="center">
  <em>左：右栏无缝切换待播列表 &nbsp;|&nbsp; 右：翻译与发音快捷菜单锚点适配</em>
</p>

---

## 它是什么

**AM++ Ultrawide** 是一个导入到上游 [AM++](https://github.com/Zennmn/AM-plus-plus) 中使用的插件，而不是独立应用或独立 Xposed/LSPosed 模块。

职责分工：

- **上游 AM++**：负责 Apple Music 版本适配、竖屏/平板基础体验、液态玻璃、字体/歌词组件、设置框架与插件运行时。
- **AM++ Ultrawide 插件**：只负责 **超宽屏 / 车机横屏** 相关增强
- **AM++ UW 调节器 App（可选）**：独立小应用，可在投屏/超宽屏播放时实时调节布局与 DPI；不安装也不影响插件基础功能。

## 主要功能

- **横屏双栏 / 超宽分屏播放器**
  - 左侧歌曲信息、封面与播放控制，右侧独立歌词栏
  - 支持拖拽调整分栏比例并记忆位置
  - 全屏播放器三栏布局几何优化（封面、标题、副标题、控件、进度条）
  - 兼容上游 AM++ 的液态玻璃与原生过渡动画
- **歌词栏增强**
  - 右侧歌词独立布局、字号/行距/锚点适配
  - 卡拉 OK 行宽度自适应（`kka` 适配器与 flexbox 行宽初始化）
  - 歌词同步延时微调（±3.00s，0.05s 步进）
  - 动态歌词模糊与渐隐效果
- **Apple Music 7.1.x 动态适配**
  - 内置 7.0.x 快速路径 profile
  - 7.1.0 (1635) 通过 DexKit + 反射语义发现并缓存
  - 自动适配原生封面访问器、歌词绑定、卡拉 OK 宽度、BottomSheet、视频尺寸等高阶混淆变化
  - 支持原生播放器静态封面测量与背景生命周期恢复
- **投屏副屏 DPI 覆盖**
  - 可单独设置 Carlink / 车机等投屏副屏的逻辑 DPI（200–960，预设或自定义）
  - 主屏/跟随系统模式自动放行
- **独立调节器 App 实时联动（可选）**
  - 包名 `dev.amenhancer.ultrawide.remote`，与上游 AM++ 完全隔离
  - 广播主通道毫秒级同步布局参数到 Apple Music 进程
  - 无悬浮窗遮挡；不安装调节器时插件完全自包含

## 与旧版独立模块的关系

| | 旧版独立模块（≤ 1.0.9） | 插件版（≥ 1.1.0 / 当前 2.0.x） |
|---|---|---|
| 形态 | 独立 LSPosed 模块，fork 上游代码 | AM++ 设置内导入的 ZIP 插件 |
| 安装方式 | LSPosed 单独勾选模块与作用域 | 安装上游 AM++ 后在插件管理导入 ZIP |
| Apple Music 适配 | 本项目自行维护 | 上游 AM++ 负责，插件动态解析所需成员 |
| 竖屏 / 平板 / 液态玻璃 / 字体 | fork 同步上游 | 上游 AM++ 自带 |
| 超宽屏 / 车机横屏 | 本项目 | 本插件 |
| 与上游同步成本 | 每次更新都需移植 | 仅跟随插件 API 演进微调 |

旧版独立模块源码保留在 `../AM-plus-plus-ultrawide`（v1.0.9 历史归档，不再维护）。

## 环境要求

- Android 8.0+（`minAndroidApi 26`）
- **arm64-v8a** 设备（插件内置 `libdexkit.so`）
- 已安装并启用上游 **AM++**（LSPosed 作用域包含 Apple Music）
- Apple Music 7.0+（Fragment 播放器架构）；当前重点验证版本：**7.1.0 (1635)**，内置 7.0.0–7.0.3 快速 profile
- 可选：AM++ UW 调节器 App `dev.amenhancer.ultrawide.remote`

## 安装与使用

1. 在 LSPosed 中安装并启用最新版 **AM++**，作用域勾选 `com.apple.android.music`。
2. 打开 AM++ 设置 → **插件管理** → 导入 `AM++-Ultrawide-Plugin-2.0.7.zip`。
3. 在插件列表确认 **AM++ Ultrawide** 已启用，然后完全重启（强停）Apple Music。
4. 横屏/超宽屏/车机投屏进入全屏播放器即可看到左右分栏与右侧歌词。
5. 进入 AM++ 设置 → 插件卡片 → **插件设置**，或点击卡片右上角进入完整设置页。
6. 可选：在手机上安装 `AM++-UW-Remote-<版本>.apk`（AM++ UW 调节器），投屏播放时实时拖动参数即可同步生效。

> 首次在 Apple Music 7.1.0 上启动时，插件会执行一次 DexKit 语义发现并缓存到本机
> `SharedPreferences`（`ampp-dynamic-symbols-v1`）；之后重启直接读取缓存，启动速度正常。
> 插件更新了发现规则后会提升缓存 schema 自动重新发现。

## 插件设置项

入口在 AM++ 设置 → 插件管理卡片 → **插件设置**（独立调节器 App 中也提供同一组参数）：

- **分屏比例**：浏览页/歌曲页/歌词页比例、左侧边距、栏间距、歌名下移
- **播放控制几何**：5 条纵向间距滑杆（封面/标题/进度/控件/模式切换行）
- **歌词**：同步延时微调（±3.00s）、歌词模糊半径偏移、歌词字号/行距偏移
- **投屏副屏 DPI**：关闭跟随系统，或选择 200–960 的预设/自定义值
- **双栏开关 / 全屏隐藏状态栏**：可在设置中关闭横屏双栏或状态栏隐藏
- **翻译与输出**：字幕翻译弹窗偏移、iOS 风格音量/播放设备按钮样式

## 构建（开发者）

```bash
./toolchain-setup.sh   # 首次：安装 JDK 17 + Android SDK(platform-36/build-tools) + kotlinc 2.5.0 + DexKit 等依赖
./build-plugin.sh      # 编译 Kotlin → D8 → 产出 AM++-Ultrawide-Plugin-<版本>.zip
```

产物结构（AM++ SDK v2 插件 ZIP）：

```text
plugin.json                         # formatVersion 2 / apiVersion 2 / entryClass / versionCode
code.jar                            # classes.dex（插件代码）
assets/host-profiles/*.json         # 7.0.x 快速路径宿主 profile
assets/tablet-media/*               # 平板播放器图标/音量等静态资源
lib/arm64-v8a/libdexkit.so          # DexKit 原生库（由 AM++ 插件加载器注入）
```

### 目录结构

```text
src/main/kotlin/dev/amenhancer/ultrawide/
├── UltrawidePlugin.kt              # SDK v2 插件入口（onLoad/onStart/onStop/createSettings）
├── ModuleConstants.kt              # 包名与功能 key
├── config/                         # PluginConfigStore / 设置 schema / 上游配置客户端
├── model/                          # 设置/健康状态模型
├── ui/                             # 插件设置页 UI（Apple 风格滑杆与开关）
├── host/                           # 宿主视图会话、属性租约、profile 读取
├── hook/
│   ├── ModernXposedRuntime.kt      # 旧 Hook API 门面 → AM++ PluginHooks
│   ├── FeatureInstallation.kt      # PlayerRecovery / DualPane / DPI 安装流水线
│   ├── DynamicAppleMusicResolver.kt# 7.x 动态发现（反射 + DexKit）与缓存
│   ├── Fragment*                   # Fragment 播放器契约、双栏会话、歌词/视频/恢复
│   ├── StandalonePlayerInterop.kt  # 宽屏时让上游独立 Compose 播放器让位给原生三栏
│   ├── Tablet*                     # 横屏布局、歌词排版、几何策略
│   ├── tabletmedia/                # 三栏 UI、控件、音量、输出与播放模式
│   ├── splitscreen/                # 分屏协调器、BottomSheet 桥、右侧播放器布局
│   ├── AppleMusicDpiOverride.kt    # 投屏副屏 DPI 覆盖
│   ├── LyricsTimingOffsetHook.kt   # 歌词同步延时
│   └── CompanionBridge.kt          # 与独立调节器 App 的广播/Provider 桥
└── DexKitSupport / DiagnosticsState 等
```

## 架构说明

1. **命名空间完全隔离**：插件类加载器父优先于 AM++ 模块类加载器，为避免与上游
   `dev.amenhancer.module.*` / `dev.amenhancer.host.*` 冲突，插件所有类位于
   `dev.amenhancer.ultrawide.**`。禁止复用模块旧包名。
2. **Hook 运行时门面**：`hook/ModernXposedRuntime.kt` 保留 `ModernMethodHook` /
   `hookMethod` / `hookAllMethods` / `callMethod` 旧 API，底层通过 AM++ SDK v2
   `PluginHooks.hook(..., exclusive = false)` 注册为**非独占**插件 Hook；所有回调
   `runCatching` 容错，单点异常不会拖垮宿主。
3. **配置存储**：插件与宿主同进程，配置收敛到插件数据目录 `ultrawide-config.json`，
   并暴露 `SharedPreferences` 兼容视图，设置页与 DPI/歌词 Hook 共用同一份数据。
   不再使用独立模块的 LSPosed RemotePreferences 或跨进程 Provider 配置。
4. **DexKit 加载**：插件只打包 `libdexkit.so`，Java API 由 AM++ 模块提供（父优先解析），
   原生库通过 AM++ 模块运行时的 resolver 在模块进程空间加载，避免包可见性/命名空间问题。
   动态发现结果按 `package|versionCode|lastUpdateTime|schema` 缓存，支持离线快速启动。
5. **动态符号发现**：7.0.x 优先命中内置 profile（反射校验后使用）；未知 7.x 构建走
   `DynamicAppleMusicResolver` 语义发现并先经过 `FragmentDualPanePreflight` 全量契约校验，
   校验通过才缓存与安装，失败则安全退回原生播放器并记录具体失败步骤。
6. **无 Android 资源表**：插件 ZIP 不带编译资源，旧模块的 `R.id.*` 标记改用
   `LyricRowMarkers`（弱引用表）；需要原生资源 ID 的地方按宿主包名动态 `getIdentifier`。
7. **调节器实时桥**：独立调节器 App 保存参数后发送显式广播
   `dev.amenhancer.ultrawide.CONFIG_CHANGED`（`setPackage` 到 Apple Music），插件动态注册
   exported receiver 接收并立即重排当前 Activity；Provider 仅作为可解析时的兜底通道，
   受 Android 11+ 包可见性限制时不会反复探测报错。

## 常见问题

**Q：插件管理里还会显示很多“冲突详情”吗？**

正常应为 0 项。本插件只注册非独占 Hook，并在加载完成后把自身与上游 AM++ 内置功能
共享宿主方法的非独占登记按“观察型兼容项”处理，避免把有意共存的多重 Hook 误报为冲突。
只有真正的独占冲突导致插件状态变成“冲突阻止 / BLOCKED”时才需要处理。

**Q：安装后没有看到分屏？**

- 确认系统在横屏/投屏副屏且 `screenWidthDp >= 600`（Apple Music 的 `w600dp` 平板资源生效）。
  2.0.3 起，Car+ / Carlink 等非默认副屏上的横屏会被直接视为投屏宽屏，不再受 DPI 覆盖后
  `screenWidthDp < 600` 的限制；同时 `CarDpiHook` 会同步缩放配置里的 `screenWidthDp` /
  `screenHeightDp`，避免 DPI 覆盖后 Apple Music 的 `w600dp` 资源失效。
- 确认 AM++ 插件卡片中插件处于“运行中/ACTIVE”，且设置里“横屏双栏”开启。
- 查看日志中是否有 `player_recovery: ACTIVE`、`dual_pane: ACTIVE`；若为 `DEGRADED`，
  日志会给出具体 `step` 失败原因，反馈时请一并附上。
- 2.0.5 起直接按窗口像素形状判定：只要实际窗口宽度 ≥ 高度的 2 倍（如 `1920×720`、手机横屏 `2780×1264`），
  就触发分屏/原生双栏接管，不再依赖 displayId 或 DPI 后的 dp 宽度；并且只有原生三栏会话已实际安装时，
  才会拦截上游独立播放器，原生布局失败时保留 AM++ 原有播放器效果，避免退化成原始单栏全屏。
- 2.0.6 修复“时好时坏 / 重启后大概率不生效”：插件加载是异步的，冷启动或重启时 Apple Music 的
  `MusicContentFragment.onViewCreated` / `PlayerMainFragment.onCreateView` 可能在插件完成宿主符号解析前就已执行，
  导致 Hook 错过首帧。现在插件安装完成后会通过 `RetroactiveAttach` 扫描当前 Activity 已存在的 Fragment，
  补挂分屏会话、原生三栏会话与右侧歌词会话，并在启动阶段和 Activity resume 时重试补挂。
- 2.0.7 新增 `HookReadyGate`：插件 `onLoad` 一开始就给 `Activity.onCreate` 装一个同步门闩，
  若插件 Hook 注册还没完成，宿主 Activity 的 `onCreate` 最多等待 2.5 秒（热缓存通常约 60ms），
  让插件 Hook 在首帧 Fragment/View 创建前就位，从源头避免错过首帧；若插件启动晚于 `onCreate`，
  仍由 `RetroactiveAttach` 补挂兜底。
- 分屏主页激活时日志会出现 `Unified SplitScreenSession activated (1920x720, density=..., projection=true, ratio=...)`；
  全屏播放器让位给原生三栏时会出现 `Standalone player deferred to native three-column layout`；
  排查车机问题时请一并附上 `dual-pane reconcile:`、`CarDpiHook projection display config:` 和
  `Standalone player kept/deferred` 这几类日志。
- 更新插件后建议强停并重新打开 Apple Music；必要时代谢缓存会自动按 schema 版本重建。

**Q：手机强制横屏三栏正常，但投屏到车机只显示原版左右两栏？**

上游 AM++ 1.7.x 在 Apple Music 7.1.x 上会启用独立的 Compose 播放器（`StandalonePlayerSession`），
它在展开时会接管原生 `player_root`，在车机等投屏副屏上按自带的 Portrait/Narrow/Tablet 两栏规则绘制，
从而遮住插件的原生三栏布局。2.0.2 新增 `StandalonePlayerInterop`：当插件的双栏/超宽布局可用
（`dualPaneEnabled` 且宽屏 `w600dp` 横屏）时，拦截上游独立播放器的展开回调、迷你播放器拖拽接管与
配置切换后的残留所有权，把展开播放器交还给原生 Fragment 布局，由插件继续绘制三栏；竖屏或不符合
宽屏条件时仍保留上游独立播放器。日志中会出现 `Standalone player interop installed` 以及
`Standalone player deferred to native three-column layout`。

**Q：不安装独立调节器 App 可以用吗？**

可以。调节器 App 只是实时调参的便捷入口；所有布局/DPI/歌词参数都可以在 AM++ 内的插件设置页修改，重启播放器后生效。

## 许可

GPL-3.0（继承上游 AM++ 与本项目旧版许可）。
