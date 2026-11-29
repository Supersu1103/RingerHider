# RingerHider

**LSPosed module for vivo OriginOS: hide the ringer toggle under the volume panel, and take over the control-center tile corner radius.**

一个 LSPosed 模块（vivo OriginOS 7），提供两件事：

1. **隐藏音量条下方的「响铃 / 振动 / 静音」切换按钮**——系统不提供这个开关，模块在运行时把它藏掉；
2. **接管控制中心快捷磁贴的圆角**——四档预设 + 自定义滑杆，点选即实时生效，其余部位（头部图标、音量面板、详情页、通知等）保持系统默认。

<img src="docs/icon-preview.png" width="120" alt="RingerHider 图标">

| 原始效果（按钮存在） | 修改后（按钮隐藏） |
| :---: | :---: |
| ![before](docs/screenshot-before.jpg) | ![after](docs/screenshot-after.png) |
| 音量条下方有响铃/静音切换按钮 | 按钮隐藏，长按时底部圆角完整 |

## 功能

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
| 已验证版本 | 系统界面 / 系统界面组件 17.0.8.42 |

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

4. **配置通道**：新版 LSPosed 下 `XSharedPreferences` 失效、SELinux 禁止系统界面读应用私有目录 → 改用**运行时定向广播**（设置页 → `com.android.systemui`）。接收器在钩住 `Application.onCreate` 后注册（此时 context 必存在）；维护命令（重启系统界面/软重启）优先走 `su` 执行，广播兜底。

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

## 兼容性

| 系统 | 状态 |
|---|---|
| OriginOS 7（系统界面 17.0.8.42） | ✅ 实测生效（隐藏 + 长按无截断 + 磁贴圆角实时切换） |
| 其他 OriginOS / Funtouch 版本 | 未测试；类名未混淆时大概率通用，失效则看日志调整 |

## 许可证

[MIT](LICENSE)

## 致谢

- [Xposed Framework](https://github.com/rovo89/Xposed) / [LSPosed](https://github.com/LSPosed/LSPosed)
- 图标为 Pillow 程序化矢量绘制（2048 画布 + Lanczos 降采样），无第三方素材

## 开发者

**酷安 [@Supersu 丶清歌](https://www.coolapk.com/u/704982)**

> AI生成