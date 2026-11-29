# RingerHider

**LSPosed module that removes the ringer/mute toggle button under the OriginOS volume slider.**

一个 LSPosed 模块，用于去掉 vivo OriginOS 音量条下方的「响铃 / 振动 / 静音」切换按钮。

[![效果对比](docs/screenshot-before.jpg)](#效果)
[![效果对比](docs/screenshot-after.png)](#效果)

| 原始效果（按钮存在） | 修改后（按钮隐藏） |
| :---: | :---: |
| ![before](docs/screenshot-before.jpg) | ![after](docs/screenshot-after.png) |
| 音量条下方有响铃/静音切换按钮 | 按钮隐藏，长按时底部圆角完整 |

## 背景

OriginOS（vivo 的 Android 定制系统）的音量面板会在竖向音量条下方显示一个圆形按钮，点击循环切换「响铃 / 振动 / 静音」。如果你从不使用这个切换方式（比如习惯用侧边静音键或控制中心），它就是一块多余的 UI。

系统并未提供关闭它的设置项，因此本项目通过 LSPosed（Xposed 框架）在运行时将其隐藏。

## 功能

- 隐藏音量条下方的响铃/静音切换按钮（简洁面板、底部面板、展开面板全部生效）
- 不影响其他任何元素：音量滑条、白色喇叭图标块、音量数字气泡均保持原样
- 采用 `INVISIBLE` 隐藏方式：保留布局占位，面板几何与出厂一致，长按音量条时底部圆角不会被窗口边缘裁掉
- 隐藏后不可触摸（INVISIBLE 视图不参与触摸命中测试），无「幽灵按钮」误触
- 作用域内自带「推荐」标记（`xposedscope` 元数据），LSPosed 会直接提示勾选「系统界面」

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
5. 按音量键验证：音量条下方的按钮应直接消失。

> 卸载/恢复：在 LSPosed 中取消勾选模块并重启系统界面即可，无需卸载 APK。

## 工作原理

以下结论来自对 `系统界面`（com.android.systemui）与 `系统界面组件`（com.vivo.systemuiplugin）17.0.8.42 的静态逆向（反汇编 + 资源解析）：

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

## 故障排查

先看 **LSPosed → RingerHider → 日志**（或管理器日志页搜 `RingerHider`）：

| 日志现象 | 结论 |
|---|---|
| 完全没有日志 | LSPosed 框架本身未激活，检查 LSPosed 管理器首页状态 |
| 有 `loaded in process: com.android.systemui` | 注入正常 |
| 按音量键时有 `HIDDEN ringer view (invisible, keeps slot)` | 隐藏已执行；若按钮仍在，说明该版本 UI 类名/ID 变了，提 issue 附日志 |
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

> 注意：**打包时务必把 javac 产出的全部 class（含匿名内部类 `MainHook$N.class`）喂给 d8**。本项目 v1.0/v1.1 曾因只传入外部类文件导致 APK 内缺少 6 个回调类，模块加载即 `NoClassDefFoundError` 静默失效——这是这类极简模块最容易踩的坑。

## 备选方案：iTZ 主题布局补丁

不使用 Xposed 框架时，可尝试 `itz-patches/` 目录下的 4 个布局补丁片段（visibility=gone + 尺寸清零双保险），随 iTZ 主题一起编译，覆盖 `com.vivo.systemuiplugin` 的对应布局。限制与说明见各文件内注释。已验证 LSPosed 方案后不再推荐此路线。

## 兼容性

| 系统 | 状态 |
|---|---|
| OriginOS 7（系统界面 17.0.8.42） | ✅ 实测生效（隐藏 + 长按无截断） |
| 其他 OriginOS / Funtouch 版本 | 未测试；类名未混淆时大概率通用，失效则看日志调整 |

## 许可证

[MIT](LICENSE)

## 致谢

- [Xposed Framework](https://github.com/rovo89/Xposed) / [LSPosed](https://github.com/LSPosed/LSPosed)
- 图标为脚本程序化绘制（Pillow，4x 超采样抗锯齿）

> AI生成
