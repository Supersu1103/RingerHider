# RingerHider

**LSPosed module for vivo OriginOS: hide the ringer toggle under the volume panel, and take over the control-center tile corner radius.**
一个 LSPosed 模块（vivo OriginOS 7），这个目前目前有五大功能：

1. **隐藏音量条下方的「响铃 / 振动 / 静音」切换按钮**——系统不提供这个开关，模块在运行时把它藏掉；
2. **接管控制中心快捷磁贴的圆角**——四档预设 + 自定义滑杆，点选即实时生效，其余部位（头部图标、音量面板、详情页、通知等）保持系统默认；
3. **桌面时间光影仅图标生效**——dock 栏、大小文件夹、桌面小组件、负一屏（智慧桌面）去除时间光影特效，仅保留图标本体（调用栈 + 类名双路识别；负一屏拦截 vivo 系统光影 SDK 的应用方法 no-op）。
4. **去除文件夹自动关闭**——打开此功能后 在文件夹内上滑关闭app 将不再自动关闭文件夹 no-op）。
5. **接管控制中心快捷磁贴的大小比例**——通过滑动调节滑杆可以对控制中心的磁贴大小进行调节 此功能可能会导致部分界面出现异常 no-op）。

<img src="docs/icon-preview.png" width="120" alt="RingerHider 图标">

| 原始效果（按钮存在） | 修改后（按钮隐藏） |
| :---: | :---: |
| ![before](docs/screenshot-before.jpg) | ![after](docs/screenshot-after.png) |
| 音量条下方有响铃/静音切换按钮 | 按钮隐藏，长按时底部圆角完整 |

## 功能

### 开关分类（v3.9 设置页）

| 分类 | 功能 | 细项 |
|---|---|---|
| 系统界面 | 静音按钮隐藏 | 热生效 |
| 系统界面 | 控制中心磁贴圆角 | 滑杆 0~70dp + 四档预设，实时生效 |
| 系统界面 | 磁贴大小 | 滑杆 50~120%（默认 100%），实时生效 |
| 系统桌面 | 时间光影仅图标生效 | dock 栏 / 文件夹 / 桌面小组件统一由本开关控制（v3.10 起细类移除） |
| 系统桌面 | 去除负一屏小组件时间光影效果 | 独立开关（hook 智慧桌面 com.vivo.hiboard 作用域，与桌面本体分开；仅桌面图标保留） |
| 系统桌面 | 文件夹不自动关闭 | 应用在文件夹内上滑回桌面时，文件夹不再跟随系统自动关闭（热生效） |
| 日志诊断 | 诊断日志输出 | 默认关闭；开启后对配置广播/光影刷新/熄屏亮屏等关键事件留痕（关闭期间零开销） |

### 音量响铃按钮隐藏
- 隐藏音量条下方的响铃/静音切换按钮（简洁面板、底部面板、展开面板全部生效）
- 不影响其他任何元素：音量滑条、白色喇叭图标块、音量数字气泡均保持原样
- 采用 `INVISIBLE` 隐藏方式：保留布局占位，面板几何与出厂一致，长按音量条时底部圆角不会被窗口边缘裁掉
- 隐藏后不可触摸（INVISIBLE 视图不参与触摸命中测试），无「幽灵按钮」误触
- 设置页开关热生效：关闭后立即还原（包括当前弹出中的面板）

### 控制中心磁贴圆角
- **四档预设**（vivo 官方参考值）：硬朗 `6dp` / 默认 `18dp` / 圆润 `25dp` / 柔滑 `31dp`
- **自定义滑杆**：`0~70dp` 连续调节，拖动实时下发、松手全量应用
- **实时生效**：点预设/拖滑杆后控制中心磁贴立即变化，无需重启或重新下拉控制中心
- **范围严格**：只改控制中心磁贴（大小磁贴统一）；右上角设置/编辑图标、音量面板、详情页、通知等一律保持系统默认
- 桌面图标即为设置入口（简约卡片式界面，含开发者入口）

## 环境要求

| 项 | 要求 |
|---|---|
| 设备 | vivo / iQOO，OriginOS 7（其他版本未测试，见 [兼容性](#兼容性)） |
| 系统 | 已 root，已安装 LSPosed（或兼容的 Xposed 框架） |
| 已验证版本 | 系统界面 / 系统界面组件 17.0.8.42、17.0.9.51；系统桌面 17.0.0.423、17.0.0.454 |

## 安装

1. 从 [Releases](../../releases) 下载最新版 APK 并安装；
2. 打开 **LSPosed → 模块**，启用 **RingerHider**；
3. 作用域勾选 **系统界面（com.android.systemui）**——列表中会带「推荐」标记；「系统界面组件（com.vivo.systemuiplugin）」为可选兜底，勾选无副作用；
4. 重启系统界面（或重启手机）；
5. 按音量键验证按钮消失；打开桌面图标，在设置页里切换圆角预设/拖动滑杆验证磁贴实时变化。

> 卸载/恢复：在 LSPosed 中取消勾选模块并重启系统界面即可，无需卸载 APK。

## 工作原理

以下结论来自对 `系统界面`（com.android.systemui）与 `系统界面组件`（com.vivo.systemuiplugin）17.0.8.42 的静态逆向（反汇编 + 资源解析）与真机验证。

### 一、音量响铃按钮

1. **屏幕上的音量面板实际是 vivo 插件包里的 `VivoVolumeDialogImpl$BriefDialog`**，布局为 `vivo_volume_brief_dialog_layout_new`。被隐藏的按钮 = 布局中的 `ringer_icon_frame`（自定义 View `VivoVolumeScaleFrameForNew`，内含 `bottom_ring_icon_bg` / `ringer_icon_container` / `ringer_icon`）。
2. 插件通过 `com.android.systemui.action.PLUGIN_VOLUME` 插件服务注入，**运行于系统界面进程**——所以作用域必须勾「系统界面」而不是「系统界面组件」。
3. vivo 自己的代码从不主动把这个按钮设为 VISIBLE（靠布局默认值）；唯一的例外是 `BriefDialog.superDismiss()` 在面板关闭时 `setVisibility(VISIBLE)` 复位，供下次弹出使用——因此任何「设一次 GONE」的做法都会在第二次弹出时复活。

模块的挂钩策略（多重保险）：

| 层 | 机制 | 目的 |
|---|---|---|
| 1 | `LayoutInflater.inflate` 后遍历视图树按资源 ID 隐藏 | 主隐藏路径（大方法，不会被 AOT 内联） |
| 2 | `View.onAttachedToWindow` + `View.dispatchAttachedToWindow` | 备份隐藏路径 |
| 3 | `View.setVisibility` 前置守卫（弱引用标记表） | 把该视图的 VISIBLE 请求改写为 INVISIBLE，堵住 `superDismiss()` 复活 |
| 4 | AOSP 原生音量面板 `bind$3` 状态流替换为 `Unavailable` | 防御性兜底（若某版本改用原生面板，官方降级路径会自行 GONE 整个响铃抽屉） |

**为什么用 INVISIBLE 而不是 GONE（v1.3 修复）**：音量对话框窗口是 `WRAP_CONTENT` 高度——GONE 会让窗口变矮「一个按钮」的高度，而滑条行底部的白色喇叭块在原生设计里向下探出测量边界，窗口变矮后探出段被窗口底边裁掉，表现为**长按音量条时底部圆角被截断**。改用 INVISIBLE 后窗口几何与出厂一致，截断消失，按钮区域变为透明窗口区（视觉终点不变、不可触摸）。

### 二、控制中心磁贴圆角

1. **圆角中枢是 `com.vivo.systemuiplugin.systemui.qs.external.VivoColorAndCornerPicker`**，按系统「圆角程度」档位返回 5 组 dimens：
   | 方法 | 影响范围（交叉引用确认） |
   |---|---|
   | `getTileClipRadiusValue` | 控制中心磁贴内部视图（QSTileImpl/TileView/过渡动画等，35 处调用） |
   | `getSecondPageRadiusValue` | 详情面板（WiFi/蓝牙等 DetailLayout）、编辑页、library 面板 |
   | `getFuncIconRadiusValue` | 仅 QS 头部/尾部按钮（右上角设置、编辑图标） |
   | `getRadiusValue` | Toast、灵动岛设置页等 |
   | `getVolumeRadiusValueForSeekbarAndSwitchButton` | 音量面板（VolumeDialog/Seekbar） |

   → 模块**只接管 `getTileClipRadiusValue`**，其余 4 个 getter 不挂钩，从根源上杜绝「改到不该改的地方」。

2. **插件类由独立 ClassLoader 加载**（直接 `findClass` 找不到）——模块拦截 `ClassLoader.loadClass`，在 picker/manager 类加载瞬间捕获并挂钩。

3. **实时刷新（v2.5）**：取值方法只在视图创建/重绑时查询一次，所以单纯覆盖返回值只在「恰好重建的磁贴」上生效。模块复用 vivo 官方通知链：视图经 `picker.addCallBack` / `VivoQsSystemColorManager.addCallBack` 注册 `CallBacks` 回调，模块在配置广播到达时手动对全部回调触发 `onSystemFilletChanged(filletValue, filletLevel)`，各视图收到后重新查询（已被接管的）取值方法 → 全量磁贴实时重读圆角。实测单次刷新可覆盖全部已注册回调（94 个）。

4. **配置通道**：新版 LSPosed 下 `XSharedPreferences` 失效、SELinux 禁止系统界面读应用私有目录 → 改用**运行时定向广播**（设置页 → `com.android.systemui`）+ **ContentProvider 冷加载**（进程重启后跨进程恢复配置）。接收器注册点：`Application.attach(Context)`（主）+ `Application.onCreate`（兼容）——v3.7.1 实证 17.0.9.51 的 `SystemUIApplicationImpl.onCreate` 里 `super.onCreate()` 被 AOT 内联（空方法），单钩 onCreate 会永不触发；另有取值钩子内懒加载兜底。维护命令（重启系统界面）经广播在 system uid 进程内执行 kill。

### 三、绕过的一些坑

- v2.4：热开关关闭时无限递归栈溢出（`restoreAll → setVisibility(VISIBLE) → 自身钩子 → restoreAll`），用 ThreadLocal 重入守卫修复；
- v1.0/1.1：打包只喂了外部类给 d8，匿名内部类缺失导致模块加载即 `NoClassDefFoundError` 静默失效——**打包务必喂全部 class（含 `Xxx$N.class`）**。

## 故障排查

先看 **LSPosed → RingerHider → 日志**（或管理器日志页搜 `RingerHider`）：

| 日志现象 | 结论 |
|---|---|
| 完全没有日志 | LSPosed 框架本身未激活，检查 LSPosed 管理器首页状态 |
| 有 `loaded in process: com.android.systemui` | 注入正常 |
| 按音量键时有 `HIDDEN ringer view (invisible, keeps slot)` | 隐藏已执行；若按钮仍在，说明该版本 UI 类名/ID 变了，提 issue 附日志 |
| 有 `radius override [getTileClipRadiusValue:tile]` | 圆角接管已执行 |
| 有 `callback registry hooked on manager/picker` + `fillet callbacks notified: N/M` | 实时刷新链正常（M 为已注册回调数） |
| 有 `ClassNotFoundError` / hook 报错 | vivo 更新后类名变动，需更新模块 |

系统界面大版本更新后失效属正常现象（类名/资源 ID 会变），提 issue 附上 LSPosed 日志与系统界面版本号即可。

## 构建

### 方式一：一键脚本（Windows，已实测）

依赖：JDK 17 + Android SDK（platform-35 + build-tools 35.0.0）+ Xposed API 82 jar。

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File build_apk.ps1
```

脚本内含 JDK/SDK/密钥路径说明与已踩坑记录（PowerShell 5.1 的 BOM 问题、`.bat` 传中文参数损坏路径、d8 输出目录、aapt2 `--auto-add-overlay`）。签名密钥请自行生成替换。

### 方式二：Android Studio

标准 Xposed 模块工程结构（`settings.gradle` + `app/build.gradle`，依赖 `de.robv.android.xposed:api:82`，来自 `https://api.xposed.info/` 仓库）。

## 版本历史

| 版本 | 变更 |
|---|---|
| v1.3 | 音量按钮隐藏稳定版（INVISIBLE 修复长按截断） |
| v2.0 | 新增控制中心磁贴圆角接管（四档预设） |
| v2.1 | 插件独立 ClassLoader 拦截捕获 |
| v2.2 | 配置改运行时广播；新增重启系统界面/软重启按钮 |
| v2.3 | 接收器注册时机修复（Application.onCreate）；命令走 root |
| v2.4 | 修复热开关关闭时递归栈溢出崩溃 |
| v2.5 | 实时刷新链（反汇编实证 + 手动触发通知链） |
| v2.6 | 范围收窄：只接管磁贴，其余部位回归系统默认 |
| v2.7 ~ v2.8 | 设置页 UI 重设计（简约卡片式） |
| v2.9 | 全新应用图标（自适应 + 全密度） |
| v3.0 | 自定义圆角滑杆（0~70dp） |
| v3.1 | 标题居中、开发者署名、滑杆防误触排版 |
| v3.2 | 控制中心主题图标、按钮阴影裁切修复、开发者酷安跳转 |
| v3.3 | 开发者入口呼吸光效（可点击提示） |
| v3.5 | 移植「桌面时间光影仅图标生效」（新增 com.bbk.launcher2 + com.vivo.hiboard 作用域 + 设置页开关）：dock 栏模糊背景（NinePatchInsideBlurView）、大小文件夹（OriginFolderIconBlurView）、dock 上方搜索胶囊（IndicatorSearchView）、桌面小组件、负一屏（拦截 vivo 系统光影 SDK 应用方法 no-op）的时间光影全部去除，仅保留图标本体；识别采用调用栈（widget 链经 m4.j）+ 直接类名判定双路；冷启动兜底：系统界面/桌面/负一屏进程重启后从 XSharedPreferences 自动恢复配置（修复其他模块 hook 后/软重启导致圆角失效问题） |
| v3.6 | 合并 GitHub 线 v3.6.33 功能（GestureRedirect：熄屏保文件夹 + 锁屏背后重开恢复模糊），与本机时间光影移植、冷加载修复合并为统一基线 |
| v3.7 | 适配系统界面 17.0.9.51：磁贴圆角取值从 VivoColorAndCornerPicker.getTileClipRadiusValue 迁移到 AOSP QS 接口——三重策略（接口方法直钩 + 调用点 mQs 实现类捕获 + loadClass QS 实现捕获，接口类从系统界面 ClassLoader 捕获修复插件 ClassLoader 缺陷）；新增 FileLogger 文件日志采集（logcat 被系统过滤时的双通道排查）；旧版取值钩保留兼容 |
| v3.7.1 | **修复 17.0.9.51 圆角不生效根因（真机实测生效）**：systemui 的 SystemUIApplicationImpl.onCreate 中 super.onCreate() 被 AOT 内联（空方法）→ Application.onCreate 钩子永不触发 → 接收器未注册、配置未冷加载 → 取值钩子静默放行系统原值。修复：① 增钩 Application.attach(Context)（有方法体不被内联）作主注册点；② 取值钩子内懒加载兜底（配置为空时即时经 ContentProvider 补加载 + 补触发通知链）；③ FileLogger.init 空安全（插件进程 getApplicationContext NPE）+ 初始化三步独立 try/catch + 实现日志轮转；④ QS 实现类钩子沿父类链找方法声明类（修 VivoSimplifyQSFragment 继承场景 NoSuchMethodError）。排查通道：LSPosed 管理器日志导出 zip（免 root，full.log 含被过滤的 systemui 注入日志） |
| v3.7.2 | **修复系统桌面 17.0.0.454 光影失效（真机实测生效）**：根因——光影本体 setGlassEffectTimelineLight 是 framework View 的 vivo 扩展方法（vp.a.c(View) 把 View 本身传给 builder，b(FFFI) 反射直调），旧版只拦截 vp.a builder 标记链与 Enable 开关；454 上 builder 标记链静默失效（当天 0 条标记日志）后，Enable 吞掉不再足够，TimelineLight 本体直调照常显示。修复：View 层 hookAllMethods 直接吞掉 setGlassEffectTimelineLight（2 重载）+ setGlassEffectTimelineLightDelayed（1 重载）+ Enable——挂在 framework 上与桌面 APK 版本彻底解耦；另修 LauncherHook VER 字符串长期停留 v3.5 的遗留 |
| v3.7.3/v3.7.4 | 454 小组件（时钟天气等）残留光影定位与补钩：诊断日志（glass ALLOWED first-seen）实锤两条漏网链——①光影方法还有第三族 setGlassEffect 族；②454 上 vivo 时钟天气组件走 timerwidget/suggestion 体系（TimeWeather4X1RootLayout / SuggestionRootView），非标准 AppWidgetHostView，子树识别认不出；修复：isWidgetHost 增加 Suggestion 识别 + shouldSwallow 父链上溯（widget 内部裸 View / FrameLayout 向上找宿主即吞）+ 新增 glass ALLOWED 首见诊断日志。**注：本版误将 Glass 族一并吞掉，导致 OS7 玻璃效果丢失（下版即修）** |
| v3.7.5 | **修正 v3.7.3 的玻璃误伤（真机验证：玻璃全还原 + 时间光影零泄漏）**：光影方法实为两族——Timeline 族（setGlassEffectTimelineEnable/Light/LightDelayed）= 时间光影（目标）；Glass 族（setGlassEffect / setGlassEffectCustomized(+/Delayed)）= OS7 玻璃质感本体（必须保留）。本版彻底放开 Glass 族，仅拦 Timeline 族（识别逻辑全部保留：载体类名 / Suggestion / 父链上溯）。实测：71 次拦截全覆盖（含时钟天气组件真身 TimeWeather4X1RootLayout），ALLOWED 0 条，dock/文件夹/小组件玻璃质感完整还原 |
| v3.8 | **适配桌面 17.0.0.454（熄屏保文件夹）**：R8 改名三处——①Y8→X8：改用签名形状匹配（enum,iface,Z,Z,I,I,Z,Z,I,Z,Z→void，11 参；两版均唯一命中），彻底免方法名依赖；②K6→M6：候选名表逐个尝试 + 新增「迁移进 USER_FOLDER 即置标记」结构化兑底（名字全失效核心功能仍存活）；③x6/getOpenFolder 改名：改用钩点捕获的实例引用替代静态查找；getState 优先于字段 c。实验版 v3.8.1 尝试熄屏直接吞 close 保视图（免重开零闪动），实测锁屏期间模糊渲染仍丢失（半透明无磨砂），放弃 |
| v3.8.2 | 熄屏恢复闪动优化：还原锁屏背后重开舞蹈，延迟 500ms→100ms（快速解锁时动画完全处于锁屏覆盖窗内）；新增 ACTION_USER_UNLOCKED 双保险触发（亮屏久停锁屏再解锁时补跳舞）；标志先清后跳防双触发 |
| v3.9 | **设置页 iOS 26 风格重做 + 全功能开关化**：①新功能开关分类（系统界面 / 系统桌面两组）；②文件夹不自动关闭新增热开关 gestureEnabled（关闭时自动清残留标记）；③时间光影细分四类（tsDock / tsFolder / tsWidget / tsHiboard，识别与决策分离——categoryOf 只识别归属、shouldSwallow 按细类判定，开关切换即生效）；④修复时间光影开关失灵：补充广播下发到 com.vivo.hiboard / com.vivo.systemuiplugin（旧版漏发导致负一屏配置永不更新）+ 负一屏钩子改为无条件安装运行时判定；⑤自绘 IoSwitch 开关（系统 Switch 在 Android 17 Material 主题下 tint 全部失效不可见，像素分析零绿色实证）；⑥新增 restart_launcher 维护命令 |
| v3.9.2~v3.9.4 | 热生效攻坚：①负一屏重启命令改用 myPid 自杀（app 域读 /proc 被 SELinux 拒，真机实证 pid=-1 从未生效）；②launcher 光影热刷新——配置广播到达后遍历窗口视图走 vp.a 完整链双向调整（去光影 = enable(false)+TimelineLight 参数清零；恢复 = c→f→i 官方链），vp.a 钩子热刷新期间静默防调用风暴；③修复 insideWidgetTree 越级容器判定误伤普通图标（MorphItemIcon 被吞 43 次）；④修复编码事故：PowerShell 5.1 Get-Content 按 GBK 错读 UTF-8 源文件损坏三个 Java 文件（熔接线逐行修复 + 构建脚本加 BOM） |
| v3.10 | **开关结构简化**：①时间光影下 dock / 文件夹 / 桌面小组件三个细类开关移除，统一由「时间光影仅图标生效」总开关控制（catEnabled 三类全部返回 timeShadowEnabled）；②「负一屏小组件」单独成行紧跟总开关——hook 智慧桌面（com.vivo.hiboard）作用域与桌面本体不同进程，独立控制不随总开关显隐；③设置页移除细类面板，subRow 支持描述行 |
| v3.10.1 | **修复负一屏开关失灵（参数顺序 bug）**：v3.10 的 subRow 调用把 key 与 desc 传反——开关读写的是错误键（描述文字被当 key），开关完全无效且 UI 显示键名「tsHiboard」；修复后改名「去除负一屏小组件时间光影效果」+ 正规描述。真机验证：点击开关 → tsHiboard 正确写入 → `restart hiboard (self)` 自杀 → 新进程冷加载新配置（伴随进程 com.vovo.suggestion / timemanager 同步重启），负一屏开关全链路生效 |
| v3.10.2 | **时间光影总开关热刷新稳定性加固**：①恢复链路改为两步独立（先 enable(true) 直接开 Timeline，再走 vp.a 官方链补齐材质参数）——修复「关掉开关后小组件光影未恢复」的链路脆弱问题；②热刷新改三遍扫描（0/400/800ms）——桌面小组件等视图存在懒加载/异步绑定，单次遍历漏掉刷新后才挂载的载体（真机实证「有时开关不生效」）；③负一屏描述改为「仅桌面图标保留」。实测：总开关关闭后 restored=507（恢复路径大规模稳定执行） |
| v3.10.9 | 熄屏恢复闪动优化收尾：舞蹈延迟 500→50ms（锁屏背后触发窗口进一步压缩，真机实测「息屏后基本恢复到之前水平」）；恢复广播链路修复——接收器注册移到 Application.attach（进程重建后自动重注册，解决「整周期零 screen-event」），舞蹈触发条件改为「文件夹开着（marker）」不依赖迁移标志（app 内息屏时桌面状态不迁移，旧条件永远不触发） |
| v3.11 | **UI 细节统一**：磁贴圆角调节面板（原灰底+描边玻璃块）改为纯白无描边大圆角卡片，与其他分组卡片同规格融入 iOS 卡片体系；面板与主卡片同宽同间距；滑杆 thumb 改白色圆点（iOS 风）；移除内层重复 padding |
| v3.11.1 | 滑杆对比度修正：白卡上原浅灰轨道（#E0E0E6）+ 白色 thumb 与背板融为一体；轨道加深为 iOS 标准灰（#D1D1D6）、thumb 改回蓝色圆点，滑块位置一眼可辨 |
| v3.11.2 | 圆角调节区并入「控制中心磁贴圆角」卡片（分隔线区隔，与开关连为一体，消灭两卡间隙）；标题改名「自定义控制中心圆角」；面板可见性改为直接控制面板自身显隐 |
| v3.11.3/v3.11.4 | 调节区 UI 修正：补齐 14dp 水平缩进（与开关行文字齐平，原无内边距贴卡片边缘）+ 垂直呼吸位；分隔线缩进同步 14dp——截图确认标题/分隔线/开关行文字完全对齐，调节区不再错乱挤压 |
| v3.12 | **UI 风格再升级（参考最新 OriginOS/iOS27 参考图）**：①页面背景改冷调淡紫灰（#F4F3F8，低饱和薰衣草调）；②卡片圆角 18→26dp（近胶囊超大圆角，无描边纯白）；③自绘开关轨道加同色系细描边（开启绿描边/关闭灰描边，白色滑块）；④文件夹功能描述改为「应用在文件夹内上滑时回桌面时，文件夹不会再跟随系统自动关闭」 |
| v3.12.1 | **扁平化修正**：①开关描边去除（stroke 叠加填充形成双线观感，改为纯单层填充）；②全页去除投影阴影（卡片/hero/开关 elevation 全部清零，纯白卡与底色扁平分层）；③滑杆与上方标题间距拉开（+6dp） |
| v3.12.2 | **分隔线与滑杆间距补齐**：①系统界面卡「静音按钮隐藏」与「控制中心磁贴圆角」之间补分隔线；②系统桌面卡「时间光影」与「负一屏子行」之间补分隔线；③滑杆上下间距加大（顶部 +6dp、预设标签 +4dp）——三处截图验证全部生效 |
| v3.13 | **新增「日志诊断」功能**：独立分组（系统桌面下方）默认关闭；DiagLogger 零开销设计（关闭期间单次 volatile 读即返回，无文件 I/O）；覆盖三类关键事件——配置广播到达（prefs）、光影热刷新结果（shadow）、熄屏/亮屏与迁移拦截（gesture）。真机排障过程实证两个坑：①scoped storage 拒应用域写公共目录（IOException: Operation not permitted）→ 自动回退宿主进程外部目录；②init 传入的是宿主进程 Application context（路径落在各宿主进程自己的外部目录）。实测：三个诊断点全部落盘（广播 7 entries / refresh blocked=360 restored=0 / SCREEN_OFF+SCREEN_ON） |
| v3.14/v3.14.1 | ~~桌面小组件玻璃与 dock/文件夹统一~~ **已回退**：白纱叠加 + RenderEffect 模糊覆盖小组件内容渲染导致小组件空白崩溃（真机实证），v3.14.3 回退——小组件恢复正常显示。小组件玻璃统一在当前架构下不可行（RemoteViews 跨进程渲染 + setBackground/setRenderEffect 破坏内容层） |
| v3.14.3 | **回退小组件玻璃统一**：移除 uniformWidgetGlass（v3.14/14.1 的白纱+模糊方案导致小组件空白崩溃），小组件恢复正常显示。两套渲染管线（系统 RenderEffect vs 9-patch 自定义）在视图层无法安全统一 |
| v3.15/v3.15.2 | **控制中心磁贴大小调节**：反编译 SystemUIPlugin 实证磁贴尺寸控制链——ResizableContainerView.getCurrentGear() 返回 SizeSpec(widthPx, heightPx) → 磁贴 LayoutParams。钩子用 ClassLoader 拦截捕获 ResizableContainerView（插件 APK 懒加载类），after 回调按 tileScale 缩放 widthPx/heightPx。设置页圆角下方加磁贴大小滑杆（50-120%，默认 100%）。实测：462x462 → 370x370（scale=0.8）生效 |

## 兼容性

| 系统 | 状态 |
|---|---|
| OriginOS 7（系统界面 17.0.8.42） | ✅ 实测生效（隐藏 + 长按无截断 + 磁贴圆角实时切换） |
| OriginOS 7（系统界面 17.0.9.51） | ✅ v3.7.1 实测生效（磁贴圆角接管；配置冷加载经 attach 钩子 + 懒加载兜底） |
| OriginOS 7（系统桌面 17.0.0.454） | ✅ v3.7.2 实测生效（时间光影去除：dock/文件夹/搜索胶囊/小组件，图标本体保留；光影本体 View 层直勾） |
| 其他 OriginOS / Funtouch 版本 | 未测试；类名未混淆时大概率通用，失效则看日志调整 |

## 许可证

[MIT](LICENSE)

## 致谢

- [Xposed Framework](https://github.com/rovo89/Xposed) / [LSPosed](https://github.com/LSPosed/LSPosed)
- 图标为 Pillow 程序化矢量绘制（2048 画布 + Lanczos 降采样），无第三方素材

## 开发者

**酷安 [@Supersu 丶清歌](https://www.coolapk.com/u/704982)**

> AI生成
