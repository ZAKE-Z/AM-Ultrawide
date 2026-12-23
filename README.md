<a id="top"></a>

# AM++ Ultrawide（AM++ 宽屏适配插件）

> 面向车载投屏（Car+ / Carlink / 车机长条副屏）与超宽横屏设备的 **AM++ 官方插件**。
> 从 v1.1.0 起，本项目从「独立 Xposed 模块」全面转型为 **AM++ SDK v2 插件**（ZIP）。

---

## 与旧架构的关系

| | 旧版（独立模块 ≤ 1.0.9） | 新版（AM++ 插件 ≥ 1.1.0） |
|---|---|---|
| 形态 | 独立 LSPosed 模块，fork 上游代码 | AM++ 设置内导入的 ZIP 插件 |
| Apple Music 版本适配 | 本项目自行维护（需频繁同步上游） | **上游 AM++ 维护**（7.0/7.1 已内置） |
| 竖屏 / 平板 / 液态玻璃 / 字体替换 | fork 同步 | **上游 AM++ 自带** |
| 超宽屏 / 车机横屏 | 本项目 | 本插件（本仓库） |
| 版本同步成本 | 每次上游更新都需人工移植 | 基本消失，仅需随插件 API 演进微调 |

**分工**：安装最新版上游 [AM++](https://github.com/Zennmn/AM-plus-plus)（提供 Apple Music
版本适配与全部竖屏/平板/玻璃/歌词功能）→ 在 AM++ 设置内导入本插件 → 本插件只做
**超宽屏 / 车机横屏** 适配。

## 安装（用户）

1. 在 LSPosed 中安装并启用上游 **AM++** 模块，勾选 Apple Music 作用域。
2. 打开 AM++ 设置 → **插件管理** → 导入 `AM++-Ultrawide-Plugin-<版本>.zip`。
3. 启用插件，完全重启 Apple Music。
4. 插件设置入口在 AM++ 设置的插件卡片内（歌词延时 / 横屏布局滑杆 / 投屏 DPI）。

## 构建（开发者）

```bash
./toolchain-setup.sh   # 首次：装 JDK17 + Android SDK(platform-36/build-tools) + kotlinc 2.5.0 + dexkit 等
./build-plugin.sh      # 产出 AM++-Ultrawide-Plugin-<版本>.zip
```

产物结构（符合 AM++ SDK v2 包格式）：

```
plugin.json                    # formatVersion 2 / apiVersion 2 / entryClass
code.jar                       # classes.dex + host-profiles/*.json（快速路径 profile 资源）
lib/arm64-v8a/libdexkit.so     # DexKit 原生库（AM++ 插件加载器按 ABI 目录注入 librarySearchPath）
```

## 架构要点（移植自独立模块时确定的设计）

1. **包名全面隔离**：插件类加载器是父优先委托（父 = AM++ 模块类加载器），任何与 AM++
   同名（`dev.amenhancer.module.*` / `dev.amenhancer.host.*`）的类都会被模块版本抢先解析。
   因此全部源码迁移到 **`dev.amenhancer.ultrawide.**`** 新命名空间，严禁回用旧包名。
2. **运行时门面**：`hook/ModernXposedRuntime.kt` 保留旧 API（`ModernMethodHook` /
   `hookMethod` / `hookAllMethods` / `callMethod`），下游 30+ 个 Hook 文件零改动；
   物理层换成 SDK v2 的 `PluginHooks.hook`（非独占、默认优先级），注册记录由 AM++
   冲突分析系统自行登记。回调全程 `runCatching` 容错——插件运行时会因回调异常关闭整个插件。
3. **配置存储**：`config/PluginConfigStore.kt` = 插件数据目录下的单个 JSON
   （`ultrawide-config.json`）+ `SharedPreferences` 兼容视图，CarDpiHook / 设置界面
   读写代码零改动。旧版的 LSPosed RemotePreferences 与 ContentProvider 通道全部移除。
4. **DexKit**：不打包 Java 类（AM++ 模块内置 dexkit 2.2.0，父优先会解析到模块副本），
   只打包 `libdexkit.so`；`DexKitSupport` 用 `System.loadLibrary("dexkit")` 加载。
5. **宿主 profile**：`host-profiles/*.json` 打进 code.jar（classpath 资源），
   并在 `AppleMusicHostProfiles.read` 增加 `openAsset` 兜底。
6. **无资源表**：插件 ZIP 不支持 Android 资源，旧模块 `R.id.*` 的 setTag 键位改用
   `LyricRowMarkers`（WeakHashMap 弱引用标记）。
7. **版本门槛**：AM++ 确认当前 Apple Music 构建受支持后才启动插件；插件自身再用
   `AppleMusicHostFactory.isSupportedHost` + 动态解析（DexKit 语义发现，无硬编码混淆字段）
   做二次校验，未知小版本通常也能自适应。

## 插件设置页

入口在 AM++ 设置 → 插件管理卡片 → 「设置」。可调项与旧版一致：

- 歌词同步延时微调（±3.00s，0.05s 步进）
- 横屏布局：分屏比例（记忆拖动位置）、全屏封面/歌词占比、栏间距、封面左边距、歌名下移
- 播放控件纵向间距 5 条滑杆（0.0% = 内置默认基准几何）
- 投屏副屏 DPI（200-960，预设 + 自定义；仅影响 Carlink / 车机等投屏副屏）

## 旧版独立模块

`../AM-plus-plus-ultrawide` 保留为 v1.0.9 历史源码，不再维护。

## 许可

GPL-3.0（继承上游 AM++ 与本项目旧版许可）。
