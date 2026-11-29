package com.ringerhider;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * RingerHider 模块主入口。
 *
 * 功能 A（v1.3 稳定）：去掉 OriginOS 音量条下方的响铃/静音切换按钮。
 * 功能 B（v2.0 新增）：控制中心磁贴/功能卡片圆角接管（详见 QsCornerHook）。
 *
 * v1.3：隐藏方式 GONE -> INVISIBLE（保留占位，修复长按截断）。
 * v1.2：inflate 遍历视图树隐藏（主路径）+ 双 attach 备份 + setVisibility 守卫。
 * v1.1：xposedscope 推荐作用域 + 双进程兼容。
 * v1.0：onAttachedToWindow 单路径（被 AOT 内联绕过，未生效）。
 */
public class MainHook implements IXposedHookLoadPackage {

    private static final String TAG = "RingerHider";
    private static final String VER = "v3.3";

    private static final String SYSTEMUI_PKG = "com.android.systemui";
    private static final String PLUGIN_PKG = "com.vivo.systemuiplugin";

    /** vivo 音量条下方圆形响铃/静音按钮的 View 类名 */
    private static final String VIVO_RINGER_FRAME =
            "com.vivo.systemuiplugin.systemui.volume.VivoVolumeScaleFrameForNew";

    /** AOSP 新面板 ringer 抽屉容器类 */
    private static final String MOTION_LAYOUT = "androidx.constraintlayout.motion.widget.MotionLayout";

    /** 需要隐藏的视图资源 id 名（vivo 按钮全家 + AOSP ringer 抽屉容器） */
    private static final String[] HIDE_IDS = {
            "ringer_icon_frame", "ringer_icon_container", "bottom_ring_icon_bg",
            "ringer_icon", "vivo_volume_indicate_text", "volume_ringer_drawer",
    };

    /** 已标记隐藏的 View：setVisibility 守卫据此把 VISIBLE 请求改写为 INVISIBLE */
    private static final Map<View, Boolean> MARKED =
            Collections.synchronizedMap(new WeakHashMap<View, Boolean>());

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        String pkg = lpparam.packageName;
        log(VER + " loaded in process: " + pkg);
        if (!SYSTEMUI_PKG.equals(pkg) && !PLUGIN_PKG.equals(pkg)) {
            return;
        }
        installViewHooks();
        installInflateHook(pkg);
        // v2.3: 配置/命令广播接收器 —— 修复 v2.0~v2.2 的注册时机 bug：
        // handleLoadPackage 时 Application 尚未创建（currentApplication() 返回 null，旧代码静默返回），
        // 改为钩 Application.onCreate（此刻 Context 必然存在）后注册；另保留立即尝试兜底。
        installReceiverRegistration();
        if (PLUGIN_PKG.equals(pkg)) {
            hookPluginFrameDirect(lpparam);
            // v2.1: 圆角取值中枢也可能在插件自身进程实例化，双进程都布防
            QsCornerHook.install(lpparam);
        }
        if (SYSTEMUI_PKG.equals(pkg)) {
            forceAospRingerDrawerUnavailable(lpparam);
            // v2.0: 控制中心磁贴圆角接管（取值中枢在插件类里，运行于系统界面进程）
            // v2.1: 插件类由独立 ClassLoader 加载，QsCornerHook 内部已改为 loadClass 拦截捕获
            QsCornerHook.install(lpparam);
        }
        log(VER + " all hooks installed in " + pkg);
    }

    // ---------------------------------------------------------- 广播接收器注册

    /** 注册时机修复：钩 Application.onCreate（每个进程必经一次，此刻 context 必存在） */
    private void installReceiverRegistration() {
        try {
            XposedHelpers.findAndHookMethod(android.app.Application.class, "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            CornerPrefs.registerReceiver((android.content.Context) param.thisObject);
                        }
                    });
            log("Application.onCreate hook installed (receiver registration point)");
        } catch (Throwable t) {
            log("Application.onCreate hook failed: " + t);
        }
        // 兜底：若此刻 Application 已存在（重加载场景）直接注册
        try {
            CornerPrefs.registerReceiver(android.app.AndroidAppHelper.currentApplication());
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------- 音量隐藏开关（热生效）

    /** 上次观测到的开关状态：检测到 true->false 瞬间把已隐藏视图全部还原 */
    private static volatile boolean sLastEnabled = true;

    /** 读取隐藏开关；返回 false 前若检测到切换，先执行还原扫描（热生效核心）
     *  v2.4 修复：先把 sLastEnabled 置为新值再调 restoreAll——旧写法里嵌套调用链
     *  （setVisibility 钩子 -> ringerActive -> restoreAll -> setVisibility -> 钩子…）
 *  期间 sLastEnabled 始终为 true，每层都重触发 restoreAll，无限递归 512 帧烧穿
 *  线程栈，SIGSEGV 栈溢出（tombstone_11 实锤）。另配合 sRestoring 重入守卫双保险。
     */
    private static boolean ringerActive() {
        boolean en = CornerPrefs.ringerEnabled();
        if (!en && sLastEnabled) {
            sLastEnabled = false;   // 必须先置位：阻断嵌套链里重复触发还原
            restoreAll();
            return en;
        }
        sLastEnabled = en;
        return en;
    }

    /** 还原执行中的重入标志：还原里调的 setVisibility(VISIBLE) 走的是被我们自己
     *  hook 的方法，必须放行（否则会被钩子改写回 INVISIBLE / 再度递归） */
    private static final ThreadLocal<Boolean> sRestoring =
            new ThreadLocal<Boolean>() {
                @Override
                protected Boolean initialValue() {
                    return Boolean.FALSE;
                }
            };

    /** 把当前已隐藏（INVISIBLE）的标记视图全部还原为 VISIBLE（WeakHashMap 遍历，只作用于仍活着的实例） */
    private static void restoreAll() {
        if (sRestoring.get()) {
            return; // 重入保护：嵌套触发时直接返回
        }
        int restored = 0;
        sRestoring.set(Boolean.TRUE);
        try {
            synchronized (MARKED) {
                for (View v : MARKED.keySet()) {
                    try {
                        if (v != null && v.getVisibility() != View.VISIBLE) {
                            v.setVisibility(View.VISIBLE);
                            restored++;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            MARKED.clear();
        } finally {
            sRestoring.set(Boolean.FALSE);
        }
        log("ringer hide turned OFF: " + restored + " view(s) restored to VISIBLE");
    }

    // ---------------------------------------------------------------- 视图层钩子

    private void installViewHooks() {
        // ① attach 层备份（主路径在 inflate 遍历；此处防 inflate 拦截遗漏的创建路径）
        XposedHelpers.findAndHookMethod(View.class, "onAttachedToWindow", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                checkAttached((View) param.thisObject, "onAttachedToWindow");
            }
        });

        // ② 框架分发层 attach（ViewRootImpl 分发链上每一级视图都会经过，双保险）
        try {
            Class<?> attachInfo = Class.forName("android.view.View$AttachInfo");
            XposedHelpers.findAndHookMethod(View.class, "dispatchAttachedToWindow",
                    attachInfo, int.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            checkAttached((View) param.thisObject, "dispatchAttachedToWindow");
                        }
                    });
        } catch (Throwable t) {
            log("dispatchAttachedToWindow hook unavailable: " + t);
        }

        // ③ 复活守卫：把 MARKED 视图的 VISIBLE 请求改写为 INVISIBLE
        //    （保留布局占位：窗口几何维持出厂，避免长按时底部被窗口底边裁掉）
        XposedHelpers.findAndHookMethod(View.class, "setVisibility", int.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                // v2.4 重入守卫：还原流程自己发的 setVisibility 直接放行（否则递归+改写回 INVISIBLE）
                if (sRestoring.get()) {
                    return;
                }
                if ((Integer) param.args[0] != View.VISIBLE) {
                    return;
                }
                View v = (View) param.thisObject;
                if (MARKED.containsKey(v)) {
                    if (!ringerActive()) {
                        return; // 开关已关：放行 VISIBLE，视图自然恢复
                    }
                    param.args[0] = View.INVISIBLE;
                    log("kept hidden (VISIBLE -> INVISIBLE): class=" + v.getClass().getName());
                    return;
                }
                // vivo 按钮类兜底（未标记也拦）
                if (VIVO_RINGER_FRAME.equals(v.getClass().getName())) {
                    if (!ringerActive()) {
                        return;
                    }
                    MARKED.put(v, Boolean.TRUE);
                    param.args[0] = View.INVISIBLE;
                    log("kept hidden (class match)");
                    return;
                }
                // AOSP ringer 抽屉兜底
                if (MOTION_LAYOUT.equals(v.getClass().getName())
                        && "volume_ringer_drawer".equals(idName(v))) {
                    if (!ringerActive()) {
                        return;
                    }
                    MARKED.put(v, Boolean.TRUE);
                    param.args[0] = View.INVISIBLE;
                    log("kept hidden: volume_ringer_drawer");
                }
            }
        });
    }

    private void checkAttached(View v, String via) {
        // 隐藏总开关（热生效：关掉时此调用会触发还原扫描）
        if (!ringerActive()) {
            return;
        }
        String cls = v.getClass().getName();
        if (VIVO_RINGER_FRAME.equals(cls)) {
            hide(v, via + ":class");
            return;
        }
        boolean interesting = cls.contains("Ringer") || cls.contains("ringer")
                || MOTION_LAYOUT.equals(cls);
        if (!interesting) {
            return;
        }
        String idn = idName(v);
        if (idn == null) {
            return;
        }
        if (isHideId(idn)) {
            hide(v, via + ":id=" + idn);
        }
    }

    // ---------------------------------------------------------------- inflate 层钩子（主隐藏路径）

    private void installInflateHook(final String pkg) {
        XC_MethodHook hook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                int res = (Integer) param.args[0];
                String name = layoutName((LayoutInflater) param.thisObject, res);
                if (name == null) {
                    return;
                }
                String lower = name.toLowerCase();
                if (!lower.contains("volume") && !lower.contains("ringer")) {
                    return;
                }
                log("inflate layout: " + name + " (in " + pkg + ")");
                Object result = param.getResult();
                if (result instanceof View) {
                    walkAndHide((View) result);
                }
            }
        };
        XposedHelpers.findAndHookMethod(LayoutInflater.class, "inflate",
                int.class, ViewGroup.class, boolean.class, hook);
        XposedHelpers.findAndHookMethod(LayoutInflater.class, "inflate",
                int.class, ViewGroup.class, hook);
    }

    private void walkAndHide(View v) {
        if (!ringerActive()) {
            return;
        }
        String idn = idName(v);
        if (idn != null && isHideId(idn)) {
            hide(v, "inflate:id=" + idn);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                walkAndHide(g.getChildAt(i));
            }
        }
    }

    // ---------------------------------------------------------------- 工具

    private static boolean isHideId(String name) {
        for (String h : HIDE_IDS) {
            if (h.equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static String idName(View v) {
        try {
            int id = v.getId();
            if (id == View.NO_ID) {
                return null;
            }
            return v.getResources().getResourceEntryName(id);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String layoutName(LayoutInflater inflater, int resId) {
        try {
            return inflater.getContext().getResources().getResourceEntryName(resId);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 隐藏视图：INVISIBLE 而非 GONE。
     * - 不绘制（按钮消失）；框架层 INVISIBLE 不参与命中测试（触摸穿透）；
     * - 保留布局占位：窗口高度维持出厂几何，防止长按时滑条底部被窗口底边裁掉。
     */
    private void hide(View v, String why) {
        if (!ringerActive()) {
            return; // 开关已关：不隐藏
        }
        MARKED.put(v, Boolean.TRUE);
        v.setClickable(false);
        try {
            v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        } catch (Throwable ignored) {
        }
        if (v.getVisibility() != View.INVISIBLE) {
            v.setVisibility(View.INVISIBLE);
        }
        log("HIDDEN ringer view (invisible, keeps slot) (" + why + "): class="
                + v.getClass().getName());
    }

    // ---------------------------------------------------------------- AOSP 防御路径

    private void forceAospRingerDrawerUnavailable(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> bind3 = XposedHelpers.findClass(
                    "com.android.systemui.volume.dialog.ringer.ui.binder."
                            + "VolumeDialogRingerViewBinder$bind$3",
                    lpparam.classLoader);
            Class<?> unavailable = XposedHelpers.findClass(
                    "com.android.systemui.volume.dialog.ringer.ui.viewmodel."
                            + "RingerViewModelState$Unavailable",
                    lpparam.classLoader);
            final Object instance = XposedHelpers.getStaticObjectField(unavailable, "INSTANCE");

            // bind$3.invoke(RingerViewModelState, Continuation)：反汇编确认两参签名；
            // 状态替换为 Unavailable 后官方分支自行执行 drawerContainer.setVisibility(GONE)。
            XposedHelpers.findAndHookMethod(bind3, "invoke", Object.class, Object.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                            if (!ringerActive()) {
                                return; // 开关已关：不替换状态，原生面板自然显示
                            }
                            param.args[0] = instance;
                        }
                    });
            log("AOSP bind$3 state hook installed");
        } catch (Throwable t) {
            log("AOSP bind$3 state hook skipped: " + t);
        }
    }

    /** 若注入插件自身进程，直接对按钮类挂钩（该进程 ClassLoader 可见） */
    private void hookPluginFrameDirect(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> frame = XposedHelpers.findClass(VIVO_RINGER_FRAME, lpparam.classLoader);
            XposedHelpers.findAndHookMethod(frame, "onAttachedToWindow", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    hide((View) param.thisObject, "plugin-process direct");
                }
            });
            log("direct plugin frame hook installed");
        } catch (Throwable t) {
            log("direct plugin frame hook unavailable: " + t);
        }
    }

    private static void log(String msg) {
        XposedBridge.log(TAG + " " + VER + ": " + msg);
    }
}
