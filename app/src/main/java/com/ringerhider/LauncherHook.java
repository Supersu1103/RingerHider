package com.ringerhider;

import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 桌面时间光影 hook（v3.5 正式移植版）。
 *
 * 背景：com.doubao.timeshadow 模块（「桌面时间光影_仅图标生效」）在真机上失效。
 * 真机诊断（v3.4-diag 日志实锤）根因：
 *   vivo 桌面把时间光影加在「单元格容器」上（ShortcutAndWidgetContainer /
 *   OriginFolderIconBlurView 等），调用链：
 *     vp.a.c(view=容器) 创建 builder
 *     vp.a.f(true) -> View.setGlassEffectTimelineEnable(view=容器)  <- 生效点
 *     vp.a.i(false,true,true,true,false) -> vp.a.b(0.0,-1.5,3.5,...)
 *   doubao 模块的 widget 识别（isInsideWidget）只查 view 自身的父链是否含
 *   AppWidgetHostView —— 容器不在 widget 链上、调用栈也不经 m4.j，双路全漏，
 *   容器上的光影调用被放行 -> 容器内所有内容（含小组件）保留光影。
 *
 * 本 hook 的识别策略（加强版）：
 *   1. vp.a.c after：view 子树含 AppWidgetHostView（容器装 widget 场景）→
 *      标记 builder/view 为 widget；
 *   2. View.setGlassEffectTimelineEnable before：view 在标记集合 或
 *      view 子树实时含 AppWidgetHostView → setResult(null) 吞掉调用；
 *   3. vp.a.f/i/b before：builder 标记为 widget → setResult 吞掉（第二层保险）。
 *
 * 效果：图标/文件夹图标单元格容器（无 widget 子视图）照常带光影；
 * 小组件单元格容器（子树含 AppWidgetHostView）的光影被吞 → 仅图标生效。
 *
 * 原子组件（atomicos）：宿主视图非 AppWidgetHostView，子树识别可能漏——
 * 运行时若仍有残留，抓日志看其光影调用的 view 类名再补识别规则。
 */
public final class LauncherHook {

    private static final String TAG = "RingerHider";
    private static final String VER = "v3.15.5";

    private static final String VP_A = "vp.a";

    /** v3.9.2：launcher 进程已安装标志（onShadowConfigChanged 仅在本进程有效） */
    static volatile boolean sLauncherInstalled = false;

    /** v3.9.3：热刷新进行中标志（见同名字段说明）；v3.9.4 同时用于 vp.a 链静默 */
    private static volatile boolean sRefreshingFlag = false;

    /** vp.a builder 实例（widget 路径标记） */
    private static final Set<Object> sWidgetBuilders =
            Collections.synchronizedSet(new HashSet<Object>());

    /** 本次 vp.a.c 调用是否为 widget 路径（调用栈判定，before/after 之间传递） */
    private static final ThreadLocal<Boolean> sWidgetCallMark =
            new ThreadLocal<Boolean>() {
                @Override
                protected Boolean initialValue() {
                    return Boolean.FALSE;
                }
            };

    /** 被标记为 widget 的 view（setGlassEffectTimelineEnable 快速路径） */
    private static final Set<View> sWidgetViews =
            Collections.synchronizedSet(new HashSet<View>());

    /** 诊断：放行的光影调用按 方法@view类 去重记录一次（照亮放行盲区） */
    private static final Set<String> sAllowedLogged =
            Collections.synchronizedSet(new HashSet<String>());

    /**
     * 调用栈是否来自 widget 处理链。
     * 反汇编实证：m4.j（widget 处理类）直接调 vp.a.c(View) 创建 builder
     * （m4.j.B(): vp.a.c(view) -> g(false) -> vp.a.c(view) -> f(false)），
     * 图标路径则走 launcher 布局代码。栈帧扫描前 16 帧找 m4.j / m4.k
     * （widget 绑定类；不能用宽泛的 "widget" 匹配——图标容器类名也含 Widget）。
     */
    private static boolean isWidgetCallStack() {
        try {
            StackTraceElement[] st = Thread.currentThread().getStackTrace();
            int n = Math.min(16, st.length);
            for (int i = 3; i < n; i++) {
            String cls = st[i].getClassName();
                if (cls.contains("m4.j") || cls.contains("m4.k")
                        || cls.endsWith(".WidgetBind")
                        || cls.contains("AppWidgetHost")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 已挂钩的 Class 去重 */
    private static final Set<Class<?>> sHooked = new HashSet<Class<?>>();

    private LauncherHook() {
    }

    public static boolean enabled() {
        return CornerPrefs.timeShadowEnabled();
    }

    /** 调试广播：全树查找 widget 宿主视图并打父链（不依赖 widget 重建） */
    public static void dumpContainers(View root) {
        if (root == null) {
            return;
        }
        log("dump root=" + safeName(root));
        findWidgetHost(root, null, 0);
    }

    /** 全树查找 widget 宿主视图并输出父链（时间光影 widget 识别验证） */
    private static void findWidgetHost(View v, ViewGroup parent, int depth) {
        if (v == null || depth > 20) {
            return;
        }
        Class<?> c = v.getClass();
        String n = c.getName();
        if (n.contains("AppWidgetHost") || n.contains("LiveContainer")
                || n.startsWith("com.bbk.launcher2.widg")
                || n.contains("timerwidget") || n.contains("TimeWeather")
                || n.contains("Hotseat") || n.contains("Dock")) {
            StringBuilder chain = new StringBuilder();
            View cur = v;
            int d = 0;
            while (cur != null && d < 12) {
                if (chain.length() > 0) {
                    chain.insert(0, " <- ");
                }
                chain.insert(0, cur.getClass().getName());
                cur = cur.getParent() instanceof View ? (View) cur.getParent() : null;
                d++;
            }
            log("DUMP: " + chain);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int n2 = g.getChildCount();
            for (int i = 0; i < n2; i++) {
                findWidgetHost(g.getChildAt(i), g, depth + 1);
            }
        }
    }

    /** 负一屏（智慧桌面）时间光影：拦截系统光影 SDK 入口（b(View) 静态工厂） */
    public static void installHiboardHooks(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!enabled()) {
            return;
        }
        hookSdkEntry(lpparam, "com.vivo.systemlighteffect.sdk.a");
        hookSdkEntry(lpparam, "com.vivo.systemlighteffect.sdk.d");
        // 类可能晚加载：ClassLoader 拦截兜底
        XC_MethodHook capture = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                if (param.hasThrowable()) {
                    return;
                }
                Object res = param.getResult();
                if (res instanceof Class) {
                    String n = ((Class<?>) res).getName();
                    if (n.startsWith("com.vivo.systemlighteffect.sdk.")) {
                        hookSdkClass((Class<?>) res);
                    }
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(ClassLoader.class, "loadClass", String.class, capture);
        } catch (Throwable t) {
            log("hiboard loadClass hook failed: " + t);
        }
        log("hiboard SDK hooks installed");
    }

    private static final Set<Class<?>> sSdkHooked = new HashSet<Class<?>>();

    private static void hookSdkEntry(XC_LoadPackage.LoadPackageParam lpparam, String className) {
        try {
            Class<?> c = XposedHelpers.findClassIfExists(className, lpparam.classLoader);
            if (c != null) {
                hookSdkClass(c);
            }
        } catch (Throwable t) {
            log("sdk entry " + className + " failed: " + t);
        }
    }

    private static synchronized void hookSdkClass(Class<?> sdkClass) {
        if (sSdkHooked.contains(sdkClass)) {
            return;
        }
        sSdkHooked.add(sdkClass);
        // b(View) 正常返回（吞 null 会致 hiboard NPE 崩溃，真机实证）；
        // 改为 no-op 控制器的应用方法（c/d/e）—— 控制器对象有效但光影不生效
        hookSdkNoop(sdkClass, "c", new Class<?>[0]);
        hookSdkNoop(sdkClass, "d", new Class<?>[]{boolean.class});
        hookSdkNoop(sdkClass, "e", new Class<?>[]{boolean.class, boolean.class, boolean.class});
        log("SDK " + sdkClass.getName() + " application methods hooked");
    }

    private static void hookSdkNoop(Class<?> sdkClass, String method, Class<?>[] types) {
        try {
            Object[] params = new Object[types.length + 1];
            System.arraycopy(types, 0, params, 0, types.length);
            params[types.length] = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    // v3.9：总开关 + 负一屏细类，双条件实时判定（热生效）
                    if (!enabled() || !CornerPrefs.tsHiboard()) {
                        return;
                    }
                    param.setResult(null); // no-op：跳过光影应用
                }
            };
            XposedHelpers.findAndHookMethod(sdkClass, method, params);
            log("SDK " + sdkClass.getName() + "." + method + " hooked");
        } catch (Throwable t) {
            log("SDK " + sdkClass.getName() + "." + method + " hook failed: " + t);
        }
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        hookAllClassLoaders(lpparam);
        try {
            Class<?> vpA = XposedHelpers.findClassIfExists(VP_A, lpparam.classLoader);
            if (vpA != null) {
                hookVpA(vpA);
            }
        } catch (Throwable t) {
            log("direct vp.a attempt failed: " + t);
        }
        sLauncherInstalled = true; // v3.9.2：标记本进程钩已就位（热刷新入口生效）
        hookViewEnable();
        // v3.7.2：光影本体方法（TimelineLight）是 framework View 的 vivo 扩展方法
        // （vp.a.c(View) 把 View 本身传给 builder，b(FFFI) 反射调的就是 View 上的它）。
        // 桌面 17.0.0.454 实证：builder 标记链静默失效后 enable 吞掉不再足够——
        // 光影本体 Light 直调 View 照常显示。View 层直勾与桌面 APK 版本彻底解耦。
        hookViewLight("setGlassEffectTimelineLight");
        hookViewLight("setGlassEffectTimelineLightDelayed");
        // v3.7.5 修正：光影方法分两族——
        //  Timeline 族（setGlassEffectTimelineEnable/Light/LightDelayed）= 时间光影（要去除）；
        //  Glass 族（setGlassEffect / setGlassEffectCustomized(+/Delayed)）= OS7 玻璃质感本体（必须保留）！
        // v3.7.3 误把 Glass 族一并吞掉导致桌面玻璃效果丢失（真机实锤），此族彻底放开不再挂钩。
        log("LauncherHook installed in " + lpparam.packageName);
    }

    // ------------------------------------------------------------ ClassLoader 拦截

    private static void hookAllClassLoaders(final XC_LoadPackage.LoadPackageParam lpparam) {
        XC_MethodHook capture = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                if (param.hasThrowable()) {
                    return;
                }
                Object res = param.getResult();
                if (res instanceof Class && VP_A.equals(((Class<?>) res).getName())) {
                    hookVpA((Class<?>) res);
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(ClassLoader.class, "loadClass", String.class, capture);
        } catch (Throwable t) {
            log("hook loadClass(String) failed: " + t);
        }
        try {
            XposedHelpers.findAndHookMethod(ClassLoader.class, "loadClass",
                    String.class, boolean.class, capture);
        } catch (Throwable t) {
            log("hook loadClass(String,boolean) failed: " + t);
        }
    }

    // ------------------------------------------------------------ vp.a builder 链

    private static synchronized void hookVpA(Class<?> vpA) {
        if (sHooked.contains(vpA)) {
            return;
        }
        sHooked.add(vpA);
        try {
            // c(View) before/after —— 识别「需要去掉光影」的路径：
            //  ① 调用栈 widget 处理链（m4.j）—— widget 宿主视图
            //  ② 文件夹图标容器（OriginFolderIconBlurView 等）
            //  ③ dock/hotseat 下的 ShortcutAndWidgetContainer（父链含 Hotseat）
            // 主屏图标容器与图标本体不标记 → 保留时间光影。
            XposedHelpers.findAndHookMethod(vpA, "c", View.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (sRefreshingFlag) {
                        return; // v3.9.4：热刷新自己的恢复链静默
                    }
                    if (!enabled()) {
                        return;
                    }
                    if (isWidgetCallStack()) {
                        sWidgetCallMark.set(Boolean.TRUE);
                        log("widget path detected via call stack (vp.a.c)");
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.hasThrowable()) {
                        return;
                    }
                    if (sRefreshingFlag) {
                        return; // v3.9.4：热刷新链不标记
                    }
                    if (!enabled()) {
                        return;
                    }
                    View v = (View) param.args[0];
                    Object builder = param.getResult();
                    if (builder == null || v == null) {
                        return;
                    }
                    boolean widget = sWidgetCallMark.get();
                    sWidgetCallMark.set(Boolean.FALSE);
                    if (!widget) {
                        widget = categoryOf(v) != CAT_NONE; // v3.9
                    }
                    if (widget) {
                        sWidgetBuilders.add(builder);
                        if (v instanceof ViewGroup) {
                            sWidgetViews.add(v);
                        }
                        log("disable target marked (view=" + safeName(v) + ")");
                    }
                }
            });
            log("vp.a.c hooked");
        } catch (Throwable t) {
            log("vp.a.c hook failed: " + t);
        }
        // f(Z) / i(ZZZZZ) / b(FFFI) before —— builder 标记为 widget 则吞掉
        hookVpIntercept(vpA, "f", new Object[]{boolean.class}, "f(Z)");
        hookVpIntercept(vpA, "i", new Object[]{
                boolean.class, boolean.class, boolean.class, boolean.class, boolean.class},
                "i(ZZZZZ)");
        hookVpIntercept(vpA, "b", new Object[]{
                float.class, float.class, float.class, int.class},
                "b(FFFI)");
    }

    /** builder 拦截：widget 标记的 builder 吞掉调用（setResult 返回 builder 本身） */
    private static void hookVpIntercept(Class<?> vpA, String method, final Object[] types,
            String label) {
        try {
            Object[] params = new Object[types.length + 1];
            System.arraycopy(types, 0, params, 0, types.length);
            params[types.length] = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (sRefreshingFlag) {
                        return; // v3.9.4：热刷新自己的恢复链静默
                    }
                    if (!enabled()) {
                        return;
                    }
                    Object builder = param.thisObject;
                    if (builder != null && sWidgetBuilders.contains(builder)) {
                        param.setResult(builder); // 吞掉：跳过光影应用
                        log("vp.a." + label + " swallowed (widget builder)");
                    }
                }
            };
            XposedHelpers.findAndHookMethod(vpA, method, params);
            log("vp.a." + label + " hooked");
        } catch (Throwable t) {
            log("vp.a." + label + " hook failed: " + t);
        }
    }

    // ------------------------------------------------------------ framework View 层（生效点）

    /** View.setGlassEffectTimelineEnable：真正生效点，widget 容器调用直接吞掉 */
    private static void hookViewEnable() {
        try {
            Object[] params = new Object[]{boolean.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (sRefreshingFlag) {
                        return; // v3.9.3：热刷新自己的调用直接放行原方法
                    }
                    if (!enabled()) {
                        return;
                    }
                    if (shouldSwallow((View) param.thisObject)) {
                        param.setResult(null);
                        log("setGlassEffectTimelineEnable swallowed (view="
                                + safeName((View) param.thisObject) + ")");
                    }
                }
            }};
            XposedHelpers.findAndHookMethod(View.class, "setGlassEffectTimelineEnable", params);
            log("View.setGlassEffectTimelineEnable hooked");
        } catch (Throwable t) {
            log("View.setGlassEffectTimelineEnable hook failed: " + t);
        }
    }

    /**
     * v3.7.2：View 层光影本体方法直勾。
     * hookAllMethods 覆盖全部重载（4 参/12 参）——签名无关，抗 framework/桌面更新；
     * 该方法是 vivo 扩展，AOSP/无光影设备上 hook 数为 0，无副作用。
     */
    private static void hookViewLight(String method) {
        try {
            Set<XC_MethodHook.Unhook> hooks = XposedBridge.hookAllMethods(View.class, method,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                            if (sRefreshingFlag) {
                                return; // v3.9.3：热刷新自己的调用直接放行原方法
                            }
                            if (!enabled()) {
                                return;
                            }
                            View v = (View) param.thisObject;
                            if (shouldSwallow(v)) {
                                param.setResult(null);
                                log(param.method.getName() + " swallowed (view=" + safeName(v) + ")");
                            } else {
                                // 诊断：放行的调用首见记录（定位 widget 光影真身）
                                String key = param.method.getName() + "@" + v.getClass().getName();
                                if (sAllowedLogged.add(key)) {
                                    log("glass ALLOWED first-seen: " + key);
                                }
                            }
                        }
                    });
            log("View." + method + " hooked (" + hooks.size() + " overload(s))");
        } catch (Throwable t) {
            log("View." + method + " hook failed: " + t);
        }
    }

    /** v3.9：光影吞掉类别（对应设置页细类开关） */
    private static final int CAT_NONE = 0;
    private static final int CAT_DOCK = 1;
    private static final int CAT_FOLDER = 2;
    private static final int CAT_WIDGET = 3;

    /** v3.10.1：dock / 文件夹 / 桌面小组件统一由时间光影总开关控制（细类开关已移除）；
     *  负一屏（智慧桌面作用域）单独开关 tsHiboard 不变 */
    private static boolean catEnabled(int cat) {
        switch (cat) {
            case CAT_DOCK:
            case CAT_FOLDER:
            case CAT_WIDGET:
                return CornerPrefs.timeShadowEnabled();
            default:
                return false;
        }
    }

    /** v3.7.2 起：统一吞掉入口；v3.9 分类化 —— 仅当对应细类开启才吞（总开关在钩子回调里） */
    private static boolean shouldSwallow(View v) {
        return catEnabled(categoryOf(v));
    }

    // ------------------------------------------------------------ v3.9.2 热刷新

    /**
     * 光影开关/细类变更（配置广播到达，launcher 进程内）：遍历全部窗口视图，
     * 对每个目标载体按新配置反向调用 Timeline 启停——去光影 → enable(false)，
     * 恢复 → enable(true)。开关切换即时可见，无需重启桌面。
     * v3.10.2：三遍扫描（0/400/800ms）——桌面小组件等视图存在懒加载/异步绑定，
     * 单次遍历会漏掉刷新后才挂载的载体（真机实证「有时开关不生效」）；多遍覆盖。
     */
    public static void onShadowConfigChanged() {
        if (!sLauncherInstalled) {
            return; // 非 launcher 进程（systemui/hiboard）无本地视图可刷新
        }
        final int[] delays = {0, 400, 800};
        final int[] total = {0, 0};
        for (final int d : delays) {
            try {
                new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        int[] r = shadowWalkPass();
                        total[0] += r[0];
                        total[1] += r[1];
                        if (d == delays[delays.length - 1]) {
                            log("shadow refresh done (3 passes): blocked=" + total[0]
                                    + " restored=" + total[1]
                                    + " (master=" + enabled() + ")");
                            DiagLogger.log("shadow", "refresh 3 passes: blocked="
                                    + total[0] + " restored=" + total[1]);
                        }
                    }
                }, d);
            } catch (Throwable t) {
                log("onShadowConfigChanged dispatch failed: " + t);
            }
        }
    }

    /** 单遍窗口视图扫描：静默 walk 自身调用（防 hook 互触风暴），返回 [blocked, restored] */
    private static int[] shadowWalkPass() {
        sRefreshingFlag = true; // v3.9.3：静默 walk 自身的调用（防 hook 互触风暴）
        int blocked = 0;
        int restored = 0;
        try {
            Class<?> wmgClass = Class.forName("android.view.WindowManagerGlobal");
            Object wmg = wmgClass.getMethod("getInstance").invoke(null);
            java.lang.reflect.Field viewsField = wmgClass.getDeclaredField("mViews");
            viewsField.setAccessible(true);
            Object views = viewsField.get(wmg);
            if (views instanceof List) {
                java.util.Set<View> seen = new java.util.HashSet<View>();
                for (Object o : (List<?>) views) {
                    if (o instanceof View) {
                        int[] r = collectAndApply((View) o, seen);
                        blocked += r[0];
                        restored += r[1];
                    }
                }
            }
        } catch (Throwable t) {
            log("shadow refresh walk failed: " + t);
        } finally {
            sRefreshingFlag = false;
        }
        return new int[]{blocked, restored};
    }

    /** 返回 [blockedCount, restoredCount] */
    private static int[] collectAndApply(View root, java.util.Set<View> seen) {
        int blocked = 0;
        int restored = 0;
        int cat = categoryOf(root);
        if (cat != CAT_NONE) {
            boolean block = enabled() && catEnabled(cat);
            if (applyTimelineEnable(root, !block)) {
                if (block) {
                    blocked++;
                } else {
                    restored++;
                }
            }
        }
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (c != null && seen.add(c)) {
                    int[] r = collectAndApply(c, seen);
                    blocked += r[0];
                    restored += r[1];
                }
            }
        }
        return new int[]{blocked, restored};
    }

    /**
     * v3.9.4：反向调整单个载体的光影状态（双向完整链）。v3.10.2 增强。
     *
     * block=true（去光影）：enable(false) 关闭 Timeline + setGlassEffectTimelineLight
     *   清零参数（透明色/0 偏移/0 模糊）覆盖已渲染的光影——真机实证 v3.9.3 只调
     *   enable 开关对已应用光影无效，TimelineLight 本体是唯一的渲染清除路径。
     * block=false（恢复光影，v3.10.2）：先 enable(true) 直接开 Timeline（独立 try），
     *   再走 vp.a 官方链 c(view).f(true).i(false,false,false,false,false) 补齐材质
     *   参数（白天基准预设；夜间色差由系统下一时间刻度自然校正）。两步各自独立，
     *   单步失败不影响另一步——修复「关掉开关后小组件未恢复」的链路脆弱问题。
     * 返回是否至少一步成功（false = 非 vivo 光影载体）。
     */
    private static boolean applyTimelineEnable(View v, boolean block) {
        boolean any = false;
        try {
            XposedHelpers.callMethod(v, "setGlassEffectTimelineEnableDelayed", !block);
            XposedHelpers.callMethod(v, "setGlassEffectTimelineEnable", !block);
            any = true;
        } catch (Throwable ignored) {
            // 非 vivo 扩展 View：跳过
        }
        if (block) {
            try {
                // 4 参重载清零 --- TimelineLight 透明/零偏移/零模糊
                XposedHelpers.callMethod(v, "setGlassEffectTimelineLightDelayed",
                        0, 0f, 0f, 0f);
                XposedHelpers.callMethod(v, "setGlassEffectTimelineLight",
                        0, 0f, 0f, 0f);
                any = true;
            } catch (Throwable ignored) {
                // 无 4 参重载的载体：enable 已尽力
            }
        } else {
            try {
                Class<?> vpA = v.getClass().getClassLoader().loadClass("vp.a");
                Object builder = XposedHelpers.callStaticMethod(vpA, "c", v);
                XposedHelpers.callMethod(builder, "f", true);
                XposedHelpers.callMethod(builder, "i",
                        false, false, false, false, false);
                any = true;
            } catch (Throwable ignored) {
                // vp.a 链失败（如 view 非光影载体）：enable(true) 已尽力
            }
        }
        return any;
    }

    /** v3.9：识别 view 光影归属类别（识别与吞掉决策分离，细类开关变化立即生效） */
    private static int categoryOf(View v) {
        if (v == null) {
            return CAT_NONE;
        }
        String name = v.getClass().getName();
        // dock 栏：模糊背景 / 搜索胶囊 / hotseat 容器
        if (name.contains("IndicatorSearchView")
                || name.contains("NinePatchInsideBlurView")) {
            return CAT_DOCK;
        }
        if (name.contains("ShortcutAndWidgetContainer")) {
            View parent = v.getParent() instanceof View ? (View) v.getParent() : null;
            int hops = 0;
            while (parent != null && hops < 8) {
                String pn = parent.getClass().getName();
                if (pn.contains("Hotseat") || pn.contains("Dock")) {
                    return CAT_DOCK;
                }
                parent = parent.getParent() instanceof View ? (View) parent.getParent() : null;
                hops++;
            }
            return CAT_NONE;
        }
        // 文件夹
        if (name.contains("OriginFolderIconBlurView")
                || name.contains("FolderIcon")
                || name.contains("ContainerForIconInFolder")) {
            return CAT_FOLDER;
        }
        // 小组件：缓存命中 / 宿主类名 / 子树 / 父链
        if (sWidgetViews.contains(v) || isWidgetHost(v)) {
            sWidgetViews.add(v);
            return CAT_WIDGET;
        }
        if (containsWidget(v)) {
            sWidgetViews.add(v);
            return CAT_WIDGET;
        }
        if (insideWidgetTree(v)) {
            return CAT_WIDGET;
        }
        return CAT_NONE;
    }

    /** v3.7.4：沿父链上溯；v3.9.3 收敛 —— 只认「祖先直接是 widget 宿主」。
     *  v3.9.2 的越级容器判定（sWidgetViews 缓存/containsWidget 祖先）把与 widget
     *  同格子的普通图标误判成 widget（MorphItemIcon 被吞 43 次，图标本体光影误伤），
     *  收敛后：widget 宿主内部子视图仍能命中，同层图标不再误判。 */
    private static boolean insideWidgetTree(View v) {
        View cur = v;
        int hops = 0;
        while (cur != null && hops < 16) {
            if (isWidgetHost(cur)) {
                return true; // 祖先本身是可识别的 widget 宿主
            }
            Object p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
            hops++;
        }
        return false;
    }

    // ------------------------------------------------------------ 去光影目标识别（v3.9 并入 categoryOf）

    // ------------------------------------------------------------ widget 子树识别

    /** view 子树（深度限制 24）是否含 AppWidgetHostView */
    private static boolean containsWidget(View v) {
        if (v == null) {
            return false;
        }
        if (isWidgetHost(v)) {
            return true;
        }
        if (!(v instanceof ViewGroup)) {
            return false;
        }
        return containsWidgetInGroup((ViewGroup) v, 0);
    }

    // ------------------------------------------------------------ v3.15.5 小组件玻璃统一
    /**
     * v3.15.5：桌面小组件玻璃与 dock/文件夹统一——给 widget 视图加白纱叠加 + 强模糊。
     * 根因（反编译实证）：小组件走 vivo card.engine.sdk.nEffect（系统 RenderEffect，
     * 低模糊无叠加），dock/文件夹走 NinePatchInsideBlurView（高模糊+白纱+亮边）。
     * 两套管线零交集。统一方案：对 widget 视图叠加半透白纱 + 加大模糊半径，
     * 视觉上与 dock/文件夹趋近。运行时遍历 widget 宿主视图应用。
     */
    private static boolean isWidgetHost(View v) {
        Class<?> c = v.getClass();
        String n = c.getName();
        return n.contains("AppWidgetHostView")
                || n.contains("LiveContainer")   // 原子组件兜底识别（预留）
                || n.contains("AtomicService")
                // v3.7.4：vivo suggestion 组件 widget（时钟天气等，454 实证）——
                // 不走标准 AppWidgetHostView，类名在 com.vivo.suggestion.component.widget.view 下
                || n.contains("Suggestion")
                // v3.9.3：vivo 时钟天气组件本体（真机日志实锤 TimeWeather4X1RootLayout
                // 位于 com.vivo.timerwidget.timeweatherwidget 包）
                || n.contains("timeweatherwidget");
    }

    private static boolean containsWidgetInGroup(ViewGroup g, int depth) {
        if (depth > 24) {
            return false;
        }
        int n = g.getChildCount();
        for (int i = 0; i < n; i++) {
            View c = g.getChildAt(i);
            if (c == null) {
                continue;
            }
            if (isWidgetHost(c)) {
                return true;
            }
            if (c instanceof ViewGroup && containsWidgetInGroup((ViewGroup) c, depth + 1)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------ 工具

    private static String safeName(View v) {
        if (v == null) {
            return "null";
        }
        try {
            return v.getClass().getName();
        } catch (Throwable t) {
            return "?";
        }
    }

    private static void log(String msg) {
        XposedBridge.log(TAG + " " + VER + " [time-shadow]: " + msg);
    }
}
