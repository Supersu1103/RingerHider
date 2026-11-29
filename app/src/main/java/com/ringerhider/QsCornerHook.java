package com.ringerhider;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 控制中心磁贴圆角接管 hook。
 *
 * v2.6（范围收窄，用户实测反馈）：
 *  实测 v2.5 预设全量生效但溢出——icon 把控制中心右上角设置/编辑按钮也改了，
 *  volume 改了音量条面板（非控制中心场景）。反汇编交叉引用（5 个 getter 的全部
 *  调用点）确认各 getter 的真实影响面：
 *    getTileClipRadiusValue        35 处调用，全部是 QS 磁贴/面板内部视图
 *                                  （TileView.getRadius/VivoQSTileImpl.handleUpdateBgShapeState/
 *                                  VivoQSFragment/VivoQsTransitionLayout/拖拽动画/悬停效果/
 *                                  QS 内部滑条…）——正是"控制中心磁贴圆角"本身。
 *    getSecondPageRadiusValue      详情面板（BaseDetailLayout/各 DetailLayout）、
 *                                  编辑页（VivoQSConnectGroupEditView）、library 面板——
 *                                  非控制中心主界面，不接管。
 *    getFuncIconRadiusValue        仅 QS 头部/尾部按钮（VivoQSHeader 等）——即右上角
 *                                  设置/编辑小图标，不接管。
 *    getRadiusValue                Toast/灵动岛设置页等，不接管。
 *    getVolumeRadiusValueFor…      音量面板（VivoVolumeDialog、VivoVolumeSeekbar），
 *                                  非控制中心场景，不接管。
 *  结论：v2.6 只 hook getTileClipRadiusValue，其余 4 个 getter 一律走系统原值。
 *  设置页同步简化为四个预设（硬朗 6 / 默认 18 / 圆润 25 / 柔滑 31），滑杆已移除。
 *
 * v2.5（实时刷新，实测生效）：
 *  根因（LSPosed 日志实锤）：5 个取值方法只在视图创建/重绑时被查询——拖滑杆后只有
 *  恰好被重建的磁贴捡到新值。修复：复用 vivo 官方实时刷新链（反汇编实证）：
 *    系统圆角变化 -> VivoThemeIconProxy$2 -> 更新 mFilletValue/mFilletLevel 并
 *    post 主线程 -> VivoQsSystemColorManager$1 桥 -> post mainHandler -> 遍历
 *    manager.mCallBacks 逐个调 CallBacks.onSystemFilletChanged(I I)V；各视图类
 *    收到后重新查询（已被接管的）取值方法。
 *    模块在配置广播到达时手动触发这条通知链 -> 全量磁贴实时重读圆角。
 *  注册入口两个（都钩）：picker.addCallBack（多数视图用）+ manager.addCallBack/
 *  removeCallBack（VivoEffectHelper/VivoQSTileImpl 直用；picker 内部也转调 manager）。
 *  实测：94 个回调注册，每次广播 93/94 全部通知成功。
 *
 * 类结构（反汇编实证）：
 *  VivoColorAndCornerPicker（external 包，插件独立 ClassLoader）：
 *    5 个取值方法 + getFilletLevel() + addCallBack()（无 removeCallBack）；
 *  VivoQsSystemColorManager（color 包）：addCallBack/removeCallBack（post mainHandler）、
 *    字段 mCallBacks(ArrayList)/mThemeProxy/mainHandler。
 *  VivoThemeIconProxy：字段 mFilletValue(默认15)/mFilletLevel(默认1)。
 *  通知传值规则（Lambda0.run 实证）：level==1 传 (int)density*15，否则原始 mFilletValue。
 *
 * v2.1：插件类由独立 ClassLoader 加载——loadClass 拦截捕获（v2.0 直接 findClass 失败）。
 */
public final class QsCornerHook {

    private static final String TAG = "RingerHider";
    private static final String VER = "v3.3";

    private static final String PICKER =
            "com.vivo.systemuiplugin.systemui.qs.external.VivoColorAndCornerPicker";

    /** addCallBack/removeCallBack 的另一宿主（与 picker 同在插件 dex） */
    private static final String MANAGER =
            "com.vivo.systemuiplugin.systemui.qs.color.VivoQsSystemColorManager";

    /** 已挂钩取值方法的 Class 去重（类可能经多个 classloader 加载） */
    private static final Set<Class<?>> sHooked =
            Collections.newSetFromMap(new WeakHashMap<Class<?>, Boolean>());

    /** 已挂钩回调注册方法的 Class 去重 */
    private static final Set<Class<?>> sRegistryHooked =
            Collections.newSetFromMap(new WeakHashMap<Class<?>, Boolean>());

    /** 经 addCallBack 捕获的 vivo 圆角回调（与 manager.mCallBacks 双源并用） */
    private static final Set<Object> sCallbacks =
            Collections.newSetFromMap(new WeakHashMap<Object, Boolean>());

    /** picker 实例（addCallBack 时捕获，可经 mVivoQsThemeInterface 找到 manager） */
    private static volatile Object sPickerInstance;

    /** VivoQsSystemColorManager 实例（读 mThemeProxy 状态与 mCallBacks 名单） */
    private static volatile Object sManagerInstance;

    /** 每个方法前 N 次覆盖打日志（诊断用，避免刷屏） */
    private static final Map<String, int[]> sLogged =
            Collections.synchronizedMap(new HashMap<String, int[]>());

    private QsCornerHook() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        // ① 直接尝试（绝大多数情况找不到——插件类走独立 ClassLoader；但零成本）
        try {
            Class<?> direct = XposedHelpers.findClass(PICKER, lpparam.classLoader);
            hookPickerMethods(direct, "direct-classloader");
        } catch (Throwable ignored) {
        }
        try {
            Class<?> mgr = XposedHelpers.findClass(MANAGER, lpparam.classLoader);
            hookRegistry(mgr, "manager");
        } catch (Throwable ignored) {
        }
        // ② 拦截所有 ClassLoader.loadClass：插件类被加载瞬间捕获并挂钩
        hookAllClassLoaders();
        log("QS corner hook armed (picker + manager capture via loadClass interception)");
    }

    /** 拦截 java.lang.ClassLoader 的两个 loadClass 重载，捕获插件类加载事件 */
    private static void hookAllClassLoaders() {
        XC_MethodHook capture = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                if (param.hasThrowable()) {
                    return;
                }
                Object res = param.getResult();
                if (res instanceof Class) {
                    Class<?> c = (Class<?>) res;
                    String name = c.getName();
                    if (PICKER.equals(name)) {
                        hookPickerMethods(c, "loadClass-capture");
                    } else if (MANAGER.equals(name)) {
                        hookRegistry(c, "manager");
                    }
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(ClassLoader.class, "loadClass",
                    String.class, capture);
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

    /** 对 VivoColorAndCornerPicker 挂磁贴圆角取值钩子（带去重）。
     *  v2.6：只接管 getTileClipRadiusValue；其余 4 个 getter 不接管（走系统原值），
     *  避免溢出到头部图标/音量面板/详情页/通知等非磁贴区域。 */
    private static synchronized void hookPickerMethods(Class<?> picker, String via) {
        if (sHooked.contains(picker)) {
            return;
        }
        try {
            hookRadius(picker, "getTileClipRadiusValue", "tile");
            sHooked.add(picker);
            log("VivoColorAndCornerPicker captured via " + via
                    + " (loader=" + picker.getClassLoader() + ") -- tile radius getter hooked");
        } catch (Throwable t) {
            log("hookPickerMethods failed (" + via + "): " + t);
        }
        // picker 自身也声明 addCallBack（反汇编实证）——一并钩上
        hookRegistry(picker, "picker");
    }

    /**
     * 在指定类上钩 addCallBack（picker/manager 都声明），捕获回调实例与宿主实例。
     * removeCallBack 仅 manager 声明——只在 manager 上尝试。
     */
    private static synchronized void hookRegistry(final Class<?> owner, final String ownerTag) {
        if (sRegistryHooked.contains(owner)) {
            return;
        }
        boolean addHooked = false;
        try {
            Class<?> cbClass = XposedHelpers.findClass(PICKER + "$CallBacks",
                    owner.getClassLoader());
            XposedHelpers.findAndHookMethod(owner, "addCallBack", cbClass, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    Object cb = param.args[0];
                    if (cb == null) {
                        return;
                    }
                    int total;
                    synchronized (QsCornerHook.class) {
                        sCallbacks.add(cb);
                        total = sCallbacks.size();
                    }
                    if ("manager".equals(ownerTag)) {
                        sManagerInstance = param.thisObject;
                    } else {
                        sPickerInstance = param.thisObject;
                    }
                    log("fillet callback registered: " + cb.getClass().getName()
                            + " (total " + total + ", via " + ownerTag + ")");
                }
            });
            addHooked = true;
            if ("manager".equals(ownerTag)) {
                XposedHelpers.findAndHookMethod(owner, "removeCallBack", cbClass, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        Object cb = param.args[0];
                        if (cb != null) {
                            synchronized (QsCornerHook.class) {
                                sCallbacks.remove(cb);
                            }
                        }
                    }
                });
            }
            sRegistryHooked.add(owner);
            log("callback registry hooked on " + ownerTag + " (" + owner.getName() + ")");
        } catch (Throwable t) {
            if (!addHooked) {
                log("callback registry hook unavailable on " + ownerTag + ": "
                        + t.getClass().getSimpleName());
            } else {
                log("removeCallBack hook unavailable on " + ownerTag + ": "
                        + t.getClass().getSimpleName() + " (addCallBack already hooked)");
            }
        }
    }

    // ---------------------------------------------------------- 实时刷新入口

    /**
     * 配置变更后手动触发 vivo 官方圆角通知链：对全部已注册回调逐个调
     * onSystemFilletChanged(filletValue, filletLevel)——与 vivo 自身改"圆角程度"
     * 时的传播完全同路，各视图类收到后重新查询（已被接管的）取值方法，
     * 全量磁贴实时应用新圆角。
     * vivo 的通知经 mainHandler/mainCallbackHandler（均主线程）派发，回调操作
     * 视图——必须主线程触发。
     */
    public static void notifyChanged() {
        try {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                notifyChangedInternal();
                return;
            }
            new Handler(Looper.getMainLooper()).post(new Runnable() {
                @Override
                public void run() {
                    notifyChangedInternal();
                }
            });
        } catch (Throwable t) {
            log("notifyChanged dispatch failed: " + t);
            notifyChangedInternal();
        }
    }

    private static void notifyChangedInternal() {
        // ---- 解析 manager 实例（优先 manager 钩点捕获，兜底 picker.mVivoQsThemeInterface）----
        Object manager = sManagerInstance;
        if (manager == null && sPickerInstance != null) {
            try {
                manager = XposedHelpers.getObjectField(sPickerInstance, "mVivoQsThemeInterface");
            } catch (Throwable t) {
                log("notifyChanged: resolve manager from picker failed: " + t);
            }
        }

        // ---- 通知值与 vivo 原生同源：mThemeProxy 的当前系统圆角状态 ----
        int filletValue = 15;   // VivoThemeIconProxy 构造默认值
        int filletLevel = 1;
        if (manager != null) {
            try {
                Object proxy = XposedHelpers.getObjectField(manager, "mThemeProxy");
                if (proxy != null) {
                    filletValue = XposedHelpers.getIntField(proxy, "mFilletValue");
                    filletLevel = XposedHelpers.getIntField(proxy, "mFilletLevel");
                }
            } catch (Throwable t) {
                log("notifyChanged: read mThemeProxy state failed: " + t);
            }
        }
        // vivo Lambda0.run 传值规则：level==1 传 (int)density*15，否则原始值
        if (filletLevel == 1) {
            filletValue = (int) densityF() * 15;
        }

        // ---- 回调名单双源：manager.mCallBacks（权威）∪ 捕获集合（兜底）----
        Set<Object> targets = new HashSet<Object>();
        if (manager != null) {
            try {
                Object list = XposedHelpers.getObjectField(manager, "mCallBacks");
                if (list instanceof List) {
                    targets.addAll((List<?>) list);
                }
            } catch (Throwable t) {
                log("notifyChanged: read mCallBacks failed: " + t);
            }
        }
        Object[] captured;
        synchronized (QsCornerHook.class) {
            captured = sCallbacks.toArray();
        }
        for (Object cb : captured) {
            targets.add(cb);
        }

        int sent = 0;
        for (Object cb : targets) {
            try {
                XposedHelpers.callMethod(cb, "onSystemFilletChanged", filletValue, filletLevel);
                sent++;
            } catch (Throwable ignored) {
                // 单个回调失败不影响其余
            }
        }
        log("notifyChanged: " + sent + "/" + targets.size()
                + " fillet callbacks notified (value=" + filletValue + "px, level=" + filletLevel + ")");
    }

    // ---------------------------------------------------------- 取值方法接管

    private static void hookRadius(Class<?> picker, final String method, final String what) {
        XposedHelpers.findAndHookMethod(picker, method, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                CornerPrefs.Item cfg = cornerItem(what);
                if (cfg == null) {
                    return; // 未启用 -> 走系统原值
                }
                int px = dp2px(cfg.radiusDp);
                logOnce(method + ":" + what, cfg.radiusDp + "dp -> " + px + "px");
                param.setResult(px);
            }
        });
    }

    private static CornerPrefs.Item cornerItem(String what) {
        if ("tile".equals(what)) {
            return CornerPrefs.tile();
        }
        return null; // v2.6：其余 getter 不接管，一律走系统原值
    }

    /** 仅前 N 次打日志，避免 QS 绑定时刷屏 */
    private static void logOnce(String id, String detail) {
        int[] n = sLogged.get(id);
        if (n == null) {
            n = new int[1];
            sLogged.put(id, n);
        }
        if (n[0] < 6) {
            n[0]++;
            log("radius override [" + id + "] " + detail);
        }
    }

    private static float sDensity = -1f;

    private static float densityF() {
        if (sDensity <= 0) {
            try {
                Context app = android.app.AndroidAppHelper.currentApplication();
                sDensity = app.getResources().getDisplayMetrics().density;
            } catch (Throwable t) {
                // 兜底：本设备实测 ro.sf.lcd_density=560 -> 3.5x；宁可近似也不抛错
                sDensity = 3.5f;
            }
        }
        return sDensity;
    }

    private static int dp2px(int dp) {
        return Math.round(dp * densityF());
    }

    private static void log(String msg) {
        XposedBridge.log(TAG + " " + VER + " [corner]: " + msg);
    }
}
