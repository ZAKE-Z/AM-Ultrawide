<a id="top"></a>

<p align="center">
  <img src="docs/images/b851cbb7f571c6666f1a41377baa778b.jpg" alt="AM++ Ultrawide" width="140">
</p>

<h1 align="center">AM++ Ultrawide</h1>

<p align="center">
  <a href="#zh">简体中文</a> | <a href="#en">English</a>
</p>

<p align="center">
  面向车载投屏（Car+ / Carlink / 车机长条屏）与超宽横屏设备的 Apple Music 7.0+ Xposed 适配模块。<br>
  An Apple Music 7.0+ Xposed adaptation module for automotive projection (Car+ / Carlink / ultrawide head units) and landscape displays.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Version-1.0.0-FA243C" alt="Version 1.0.0">
  <img src="https://img.shields.io/badge/Android-API%2026%2B-3DDC84?logo=android&logoColor=white" alt="Android API 26+">
  <img src="https://img.shields.io/badge/libxposed-API%20102-7F52FF" alt="libxposed API 102">
  <img src="https://img.shields.io/badge/Apple%20Music-7.0%2B-FA243C" alt="Apple Music 7.0+">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-blue" alt="GPL-3.0"></a>
</p>

---

## 界面预览 / Preview

<p align="center">
  <img src="docs/images/preview-01-split-home.jpg" alt="分屏主页与右侧迷你播放器" width="49%">
  <img src="docs/images/preview-02-split-drag.jpg" alt="分屏比例自由拖拽与记忆" width="49%">
</p>
<p align="center">
  <em>左：分屏主页与右侧常驻播放控制 / Right-docked mini player on Home &nbsp;|&nbsp; 右：拖拽调节分屏比例并持久化记忆 / Live split-ratio dragging</em>
</p>

<p align="center">
  <img src="docs/images/preview-03-split-album.jpg" alt="分屏专辑详情与右侧播放栏" width="49%">
  <img src="docs/images/preview-04-player-lyrics.jpg" alt="全屏三栏播放器与实时歌词" width="49%">
</p>
<p align="center">
  <em>左：分屏浏览专辑详情与同步播放栏 / Split album detail browsing &nbsp;|&nbsp; 右：全屏三栏播放器与实时歌词 / 3-column fullscreen player &amp; live lyrics</em>
</p>

<p align="center">
  <img src="docs/images/preview-05-player-queue.jpg" alt="全屏三栏待播列表" width="49%">
  <img src="docs/images/preview-06-lyrics-menu.jpg" alt="歌词翻译与发音菜单" width="49%">
</p>
<p align="center">
  <em>左：右栏无缝切换待播列表 / Up-next queue in right pane &nbsp;|&nbsp; 右：翻译与发音快捷菜单锚点适配 / Anchored translation &amp; pronunciation menu</em>
</p>

---

<a id="zh"></a>

## 简体中文

作为一名在车机投屏和超宽横屏上重度使用 Apple Music 的开发者，我做这个项目的初衷很直接：**让原生 Apple Music 在车载长条屏 / 投屏副屏上真正好用，并且尽可能不随宿主小版本更新而频繁失效。**

### 功能介绍

1. **横屏自由分屏浏览（左侧内容 + 右侧正在播放）**
   - 横屏进入应用后自动切换为左右分屏：左侧完整浏览主页、新发现、广播、资料库或专辑详情，右侧常驻封面、进度条与播放/暂停/切歌控制，无需来回切换界面。
   - **拖拽调节与记忆比例**：拖动中间分割手柄即可实时调整左右分屏比例，松手后自动保存；下次冷启动或切回横屏会保留上次使用的比例，不会重置回默认 50:50。
   - **顺滑进出全屏**：点击右侧封面即可平滑展开至全屏三栏播放页；支持**下滑手势**、**系统全局返回**退出全屏，在全屏播放页点击歌手/专辑跳转时也会自动退出全屏，避免遮挡目标页面；同时修复了退出全屏时右侧背景盖住页面、封面闪烁跳变的问题。

2. **Apple TV / CarPlay 风格全屏三栏播放器**
   - **左栏**：大尺寸专辑封面、歌名与歌手，兼容原生动态封面与模糊背景过渡。
   - **中栏**：宽幅进度条、全幅展开的主播控按钮（上一曲、播放/暂停、下一曲）以及随机、循环、喜爱、更多等辅助控制；针对车机实体旋钮/方向盘按键场景，移除了冗余的屏幕音量条。
   - **右栏**：实时滚动歌词与「继续播放」待播列表独立展示，可通过中栏底部的「翻译 / 歌词 / 队列」按钮一键切换，并修正了翻译/发音弹窗的锚点位置。

3. **资料库与艺人页宽屏滚动优化**
   - 在横屏分屏模式下隐藏资料库列表内嵌的窄搜索框，移除列表顶部的硬截断，使播放列表、专辑、歌曲等页面能够全屏顺滑滚动并透出顶部毛玻璃标签栏。
   - 资料库艺人详情页不再把巨大的圆形头像与艺人名死死钉在顶部，改为跟随下方专辑/歌曲列表一同向上滚动，释放完整浏览视野。

4. **独立投屏 DPI 调节（桌面图标 / 模块设置）**
   - 不注入、不篡改 Apple Music 原生设置页，而是提供独立的 **模块设置入口（桌面图标 / LSPosed 设置）**，通过系统 `Resources` Hook 独立覆盖副屏 / 车联投屏（如 Car+ / Carlink）的显示 DPI（支持快捷预设与自定义数值），实时同步生效。

5. **免版本号白名单的动态适配**
   - 内置 `7.0.0–7.0.3` 快速通道的同时，放弃了硬编码版本白名单；当 Apple Music 常规小版本更新导致混淆类名变化时，会自动通过字节码语义（DexKit + 反射）定位目标符号并按版本缓存到宿主私有目录，在宿主未发生大改版重构前可长期免更新使用。

### 注意事项

- **运行环境要求**：需要 **Apple Music 7.0+**（Fragment 架构版本）以及支持 **libxposed API 102** 的框架（如 **LSPosed / Vector**）。请在管理器中启用本模块，并在作用域中仅勾选 **Apple Music（`com.apple.android.music`）**。
- **首次适配新版本宿主**：当 Apple Music 更新到未内置快速通道的新版本时，首次冷启动会自动执行一次动态符号扫描并生成本地缓存，启动可能略慢 1–2 秒，后续启动即恢复秒开。
- **投屏 DPI 设置说明**：独立设置页通过 `XposedService` 远程偏好与宿主通信，修改 DPI 后请按提示强行停止并重开 Apple Music 生效；如果不需要修改投屏 DPI，直接在设置中关闭开关即可。
- **实测设备说明**：目前仅在开发者自用的 **OPPO Find X8（横屏模式）** 和 **1920×720 车机屏幕** 上完成实测，其他手机型号、车机投屏协议与分辨率/DPI 组合尚未完整测试。
- **非宽屏设备建议**：如果你不是在车机宽屏或横屏分屏场景下使用，**非宽屏设备建议直接使用上游原版项目 [Zennmn/AM-plus-plus](https://github.com/Zennmn/AM-plus-plus)**。
- **隐私与可逆性**：模块不申请网络权限、不收集任何数据；所有修改均在运行时内存生效，在 LSPosed 中取消勾选并重启 Apple Music 即可完全恢复官方原生表现。

### 上游仓库致谢与功能说明

本项目基于开源项目 **[Zennmn/AM-plus-plus](https://github.com/Zennmn/AM-plus-plus)**（GNU GPL v3.0）构建与演进。在构建「苹果音乐车机宽屏适配」时，我保留并复用了上游以下核心能力：

- **Fragment 双栏与三栏平板播放器骨架**：复用了上游对 Apple Music 7.0+ `PlayerMainFragment` / `PlayerSongViewFragment` / `PlayerLyricsViewFragment` 的平板三栏拆分与容器挂载方案。
- **播放器封面与动态背景恢复（`PlayerRecovery`）**：复用了上游用于修复横屏切换、后台返回后封面尺寸异常与模糊背景黑屏的核心恢复机制。
- **车机播控与歌词/队列切换基础组件（`tabletmedia`）**：复用了上游的宽幅进度条、无背景辅助按键样式、歌词/待播队列切换运行时与翻译弹窗重锚定逻辑。
- **基础资源 DPI 覆盖结构**：参考了上游基于 `Resources` 的应用级 DPI 覆盖思路，并在此基础上独立重做了面向车联副屏的 `CarDpiHook` 与独立设置界面。

> **独立重构与精简说明**：为了降低耦合度与维护成本，本项目移除了上游的精确版本白名单限制、手机端底栏收缩、Liquid Glass 特效、LLM 歌词翻译、外挂插件系统及 Apple Music 原生设置页注入等功能；在此基础上独立开发了**可拖拽记忆比例的车机分屏框架、全屏手势/返回拦截与状态同步、资料库与艺人页滚动优化、无硬编码混淆字段的 DexKit 动态发现，以及独立投屏 DPI 设置页**，现作为独立项目维护。

第三方开源组件许可详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)，本项目遵循 [GNU General Public License v3.0](LICENSE) 开源。

---

<a id="en"></a>

## English

As a developer who relies heavily on Apple Music on in-car projection and ultrawide landscape displays, I built **AM++ Ultrawide** with a straightforward goal: **make native Apple Music genuinely comfortable on ultrawide head units and automotive projection displays, while surviving routine app updates without constant module patches.**

### Features

1. **Flexible Landscape Split-Screen Browsing (Content + Persistent Now Playing)**
   - Automatically enters a dual-pane split view in landscape: browse Home, New, Radio, Library, or Album details on the left while keeping album art, seek bar, and transport controls docked on the right.
   - **Draggable & Persistent Split Ratio**: Drag the center divider handle to resize both panes freely; your preferred ratio is saved synchronously and restored across launches.
   - **Seamless Fullscreen Transitions**: Tap the docked artwork to expand into the 3-column fullscreen player; exit smoothly via **swipe-down gesture**, **system Back navigation**, or automatically when tapping an Artist/Album link inside the fullscreen player. Also eliminates Z-order overlap and artwork/background flicker when collapsing back to split view.

2. **Apple TV / CarPlay Styled 3-Column Fullscreen Player**
   - **Left Column**: Large album artwork, track title, and artist with native animated cover & blurred background support.
   - **Center Column**: Wide progress bar, full-width primary transport controls (Previous, Play/Pause, Next), borderless secondary actions (Shuffle, Repeat, Favorite, More), and removal of the redundant on-screen volume slider for steering-wheel / knob ergonomics.
   - **Right Column**: Dedicated live lyrics and Up-Next queue pane with one-tap switching (Translate / Lyrics / Queue) and cleanly anchored translation/pronunciation popups.

3. **Library & Artist Page Scrolling Optimization**
   - Hides cramped in-page Library search bars in split-screen mode and removes the hard top cut-off so Library lists (Playlists, Albums, Songs, Artists) scroll full-height smoothly behind the floating top navigation pills.
   - Unpins the oversized Library Artist header (`artist_image_view` + artist title) so it scrolls off-screen together with the albums/songs list below.

4. **Standalone Projection DPI Override**
   - Keeps Apple Music's native Settings untouched. Provides a standalone launcher / Xposed module settings activity (`XposedService` remote preferences) to configure display DPI specifically for non-default/projection displays (e.g., Car+ / Carlink) with presets and custom input.

5. **Version-Agnostic Dynamic Adaptation (Apple Music 7.0+)**
   - Ships fast-path profiles for `7.0.0–7.0.3` without restricting to an exact version whitelist. When Apple Music updates shift obfuscated names, the module resolves targets dynamically via bytecode semantics (DexKit + Reflection) and caches them per version inside host private storage.

### Notes & Caveats

- **Requirements**: Requires **Apple Music 7.0+** (Fragment player architecture) and an Xposed framework supporting **libxposed API 102** (such as **LSPosed / Vector**). Enable the module and scope **Apple Music (`com.apple.android.music`)**.
- **First Launch After Host Update**: When Apple Music updates to an uncached build, the first cold start runs a one-time bytecode scan (~1–2s extra); subsequent launches use the disk cache with zero overhead.
- **Projection DPI Settings**: The standalone settings UI communicates with the hook via `XposedService` remote preferences. Force-stop and reopen Apple Music after changing DPI so Android reloads display resources.
- **Tested Devices**: Currently tested only on my own **OPPO Find X8 (landscape mode)** and a **1920×720 automotive head-unit display**. Other devices, projection protocols, and resolution/DPI combinations have not been exhaustively verified.
- **Non-Ultrawide Devices**: If you primarily use Apple Music on standard portrait or non-ultrawide screens, **I recommend using the upstream project [Zennmn/AM-plus-plus](https://github.com/Zennmn/AM-plus-plus) instead**.
- **Privacy & Reversibility**: Requests no `INTERNET` permission and collects no data. All hooks run in memory at runtime; disabling the module and restarting Apple Music restores stock behavior completely.

### Upstream Attribution (`Zennmn/AM-plus-plus`)

This project is derived from **[Zennmn/AM-plus-plus](https://github.com/Zennmn/AM-plus-plus)** (GNU GPL v3.0). Specifically, the following upstream components are used:

- **Fragment Dual-Pane & 3-Column Tablet Player Foundation**: Reuses upstream's 3-column mounting and container layout architecture for Apple Music 7.0+ (`PlayerMainFragment`, `PlayerSongViewFragment`, `PlayerLyricsViewFragment`).
- **Player Artwork & Background Recovery (`PlayerRecovery`)**: Reuses upstream recovery logic for artwork sizing and blurred background restoration across orientation/lifecycle changes.
- **Tablet Media Controls & Lyrics/Queue Runtime (`tabletmedia`)**: Reuses wide progress bar geometry, borderless secondary controls, lyrics/queue switcher runtime, and translation popup re-anchoring.
- **Resources-Based DPI Override Concept**: Builds on the `Resources` override approach with a standalone `CarDpiHook` and dedicated settings UI for automotive projection displays.

> **Independent Changes**: To stay lightweight and resilient against host updates, I removed the upstream exact-version whitelist, phone bottom-bar shrink, Liquid Glass renderer, LLM lyrics translation, external plugin system, and native Settings UI injection, and independently built the **persistent draggable split-screen framework, fullscreen gesture/Back exit & state sync, Library/Artist scrolling optimization, obfuscation-free DexKit discovery, and standalone projection DPI settings**.

See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for third-party notices. Licensed under the [GNU General Public License v3.0](LICENSE).
