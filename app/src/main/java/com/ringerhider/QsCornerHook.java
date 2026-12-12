package com.ringerhider;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.content.res.Resources;

import java.util.ArrayList;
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
 * ??? hook? *
 * v2.6?
 *   v2.5 ???icon ?/
 *  volume ?? ?getter ? *  ???getter ? *    getTileClipRadiusValue        35 ??QS /
 *                                  （TileView.getRadius/VivoQSTileImpl.handleUpdateBgShapeState/
 *                                  VivoQSFragment/VivoQsTransitionLayout//?/
 *                                  QS ?????"?? *    getSecondPageRadiusValue      BaseDetailLayout/?DetailLayout?? *                                  VivoQSConnectGroupEditView?library ?? *                                  ?? *    getFuncIconRadiusValue        ?QS /VivoQSHeader ?? *                                  /?? *    getRadiusValue                Toast/???? *    getVolumeRadiusValueFor?     VivoVolumeDialogVivoVolumeSeekbar
 *                                  ??? *  ?v2.6 ?hook getTileClipRadiusValue?4 ?getter ???? *  ??6 / ? 18 /  25 /  31?? *
 * v2.5（实时刷新，实测生效）：
 *  LSPosed 5 ??????? *  ??? vivo ? *    ? -> VivoThemeIconProxy$2 ->  mFilletValue/mFilletLevel ? *    post ?-> VivoQsSystemColorManager$1 ?-> post mainHandler -> 
 *    manager.mCallBacks ?CallBacks.onSystemFilletChanged(I I)V? *    ?????? *    ???-> ??? *  picker.addCallBack??? manager.addCallBack/
 *  removeCallBackVivoEffectHelper/VivoQSTileImpl picker ?manager?? *  ?4 ?? 93/94 ? *
 * ? *  VivoColorAndCornerPickerexternal ? ClassLoader
 *    5 ??+ getFilletLevel() + addCallBack() removeCallBack
 *  VivoQsSystemColorManagercolor addCallBack/removeCallBackpost mainHandler?? *    ? mCallBacks(ArrayList)/mThemeProxy/mainHandler? *  VivoThemeIconProxy?mFilletValue(?15)/mFilletLevel(?1)? *  ??Lambda0.run level==1 ?(int)density*15?mFilletValue? *
 * v2.1?ClassLoader ?loadClass v2.0  findClass ?? */
public final class QsCornerHook {

    private static final String TAG = "RingerHider";
    private static final String VER = "v3.16.0";

    private static final String PICKER =
            "com.vivo.systemuiplugin.systemui.qs.external.VivoColorAndCornerPicker";

    /** addCallBack/removeCallBack ? picker  dex?*/
    private static final String MANAGER =
            "com.vivo.systemuiplugin.systemui.qs.color.VivoQsSystemColorManager";

    /**
     * v3.7 ?17.0.9.51?? VivoColorAndCornerPicker
     * .getTileClipRadiusValue ?AOSP QS com.android.systemui.plugins
     * .qs.QS#getTileClipRadiusValue?dex VivoQuickSettingsControllerEx
     * ?VivoColorAndCornerPicker ??addCallBack ??     * ??loadClass ?? QS ?hook 
     * ???     */
    private static final String QS_IFACE =
            "com.android.systemui.plugins.qs.QS";

    /**  Class ???classloader ?*/
    private static final Set<Class<?>> sHooked =
            Collections.newSetFromMap(new WeakHashMap<Class<?>, Boolean>());

    /** 已挂钩回调注册方法的 Class 去重 */
    private static final Set<Class<?>> sRegistryHooked =
            Collections.newSetFromMap(new WeakHashMap<Class<?>, Boolean>());

    /** ?addCallBack ?vivo ? manager.mCallBacks ?*/
    private static final Set<Object> sCallbacks =
            Collections.newSetFromMap(new WeakHashMap<Object, Boolean>());

    /** picker addCallBack ? mVivoQsThemeInterface  manager?*/
    private static volatile Object sPickerInstance;

    /** VivoQsSystemColorManager ? mThemeProxy ? mCallBacks ?*/
    private static volatile Object sManagerInstance;

    /** ?N ?? */
    private static final Map<String, int[]> sLogged =
            Collections.synchronizedMap(new HashMap<String, int[]>());

    private QsCornerHook() {
    }

    /** QS ?ClassLoader ?ClassLoader ?*/
    private static volatile Class<?> sQsIface;

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        // v3.7?QS  ClassLoader???
        try {
            sQsIface = XposedHelpers.findClassIfExists(QS_IFACE, lpparam.classLoader);
        } catch (Throwable ignored) {
        }
        // ? QS ?ROM 
        if (sQsIface != null) {
            try {
                hookRadius(sQsIface, "getTileClipRadiusValue", "tile-iface");
                log("QS interface method hooked directly");
            } catch (Throwable t) {
                log("QS interface direct hook failed: " + t);
            }
        }
        // 策略二：钩调用点宿主（VivoQuickSettingsControllerEx.createAndSetMixWidget），
        //   after  mQs ??
        hookQsCallSite(lpparam);
        // ??picker / manager 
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
        // ???ClassLoader.loadClass?
        hookAllClassLoaders();
        // v3.16：tile size 用 onSizeChanged 方案
        hookTileSize(lpparam);
        log("QS corner hook armed (QS iface + call-site + picker/manager + loadClass)");
    }

    /** v3.7? mQs ?? */
    private static void hookQsCallSite(XC_LoadPackage.LoadPackageParam lpparam) {
        // v3.16：tile size 改用 onSizeChanged 方案（createAndSetMixWidget 在插件进程，
        // SystemUI ClassLoader 找不到该类）
    }

    // ---------------------------------------------------------- v3.16 tile size
    // 钩 View.onSizeChanged（面板打开时触发），遍历视图树，
    // 匹配磁贴容器名，缩放其子视图（以中心为 pivot）。

    /** OS6 + OS7 磁贴布局资源名 */
    private static final String[] TILE_LAYOUT_NAMES = {
            "vivo_super_fixed_qs_tile_layout",
            "vivo_super_custom_qs_tile_layout",
            "super_qs_tile_layout",
            "super_qs_tile_group",
            "superCenter_expanded",
            "vivo_super_qs_container",
    };

    private static volatile android.view.View sLastPanelRoot;
    private static volatile long sLastTraverseMs;
    private static final List<android.view.View> sScaledViews =
            Collections.synchronizedList(new ArrayList<android.view.View>());

    private static void hookTileSize(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            XposedHelpers.findAndHookMethod(android.view.View.class, "onSizeChanged",
                    int.class, int.class, int.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            try {
                                android.view.View v = (android.view.View) param.thisObject;
                                int w = param.args[0] != null ? (Integer) param.args[0] : 0;
                                int h = param.args[1] != null ? (Integer) param.args[1] : 0;
                                if (w < 200 || h < 200) {
                                    return;
                                }
                                long now = android.os.SystemClock.uptimeMillis();
                                if (now - sLastTraverseMs < 400) {
                                    return;
                                }
                                sLastTraverseMs = now;
                                sLastPanelRoot = v;
                                traverseAndScale(v);
                            } catch (Throwable t) {
                                log("tile-size onSizeChanged error: " + t);
                            }
                        }
                    });
            log("tile-size onSizeChanged hook installed");
        } catch (Throwable t) {
            log("tile-size onSizeChanged hook failed: " + t);
        }
    }

    public static void refreshTileSize() {
        android.view.View root = sLastPanelRoot;
        if (root != null) {
            try {
                traverseAndScale(root);
            } catch (Throwable t) {
                log("tile-size refresh error: " + t);
            }
        }
    }

    private static void traverseAndScale(android.view.View root) {
        try {
            float scale = CornerPrefs.tileScale();
            sScaledViews.clear();
            if (scale <= 0 || scale == 1f) {
                resetAllScales();
            }
            scaleTilesRecursive(root, scale);
        } catch (Throwable t) {
            log("tile-size traverse error: " + t);
        }
    }

    private static void scaleTilesRecursive(android.view.View view, float scale) {
        if (view == null) {
            return;
        }
        String name = resourceEntryName(view);
        if (name != null && isTileLayoutName(name)
                && view instanceof android.view.ViewGroup) {
            android.view.ViewGroup vg = (android.view.ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                android.view.View child = vg.getChildAt(i);
                scaleView(child, scale);
                sScaledViews.add(child);
            }
            return;
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup vg = (android.view.ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                scaleTilesRecursive(vg.getChildAt(i), scale);
            }
        }
    }

    private static boolean isTileLayoutName(String name) {
        for (String n : TILE_LAYOUT_NAMES) {
            if (n.equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static void resetAllScales() {
        synchronized (sScaledViews) {
            for (android.view.View v : sScaledViews) {
                try {
                    v.setScaleX(1f);
                    v.setScaleY(1f);
                } catch (Throwable ignored) {
                }
            }
        }
        sScaledViews.clear();
    }

    private static String resourceEntryName(android.view.View v) {
        try {
            int id = v.getId();
            if (id == android.view.View.NO_ID) {
                return null;
            }
            return v.getResources().getResourceEntryName(id);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void scaleView(final android.view.View v, final float scale) {
        if (v.getWidth() > 0 && v.getHeight() > 0) {
            v.setPivotX(v.getWidth() / 2f);
            v.setPivotY(v.getHeight() / 2f);
            v.setScaleX(scale);
            v.setScaleY(scale);
        } else {
            v.post(new Runnable() {
                @Override
                public void run() {
                    if (v.getWidth() > 0 && v.getHeight() > 0) {
                        v.setPivotX(v.getWidth() / 2f);
                        v.setPivotY(v.getHeight() / 2f);
                        v.setScaleX(scale);
                        v.setScaleY(scale);
                    }
                }
            });
        }
    }

    private static void hookAllClassLoaders() {
        XC_MethodHook capture = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                if (param.hasThrowable()) {
                    return;
                }
                Object res = param.getResult();
                if (!(res instanceof Class)) {
                    return;
                }
                Class<?> c = (Class<?>) res;
                String name = c.getName();
                if (PICKER.equals(name)) {
                    hookPickerMethods(c, "loadClass-capture");
                } else if (MANAGER.equals(name)) {
                    hookRegistry(c, "manager");
                } else if (isQsImpl(c)) {
                    // v3.7QS ????hook ???                    hookQsImplMethods(c);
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

    /** v3.7? AOSP QS  install ???ClassLoader ?*/
    private static boolean isQsImpl(Class<?> c) {
        Class<?> qs = sQsIface;
        if (qs == null) {
            return false;
        }
        try {
            return qs.isAssignableFrom(c);
        } catch (Throwable t) {
            return false;
        }
    }

    /** v3.7hook QS  getTileClipRadiusValue??     *  v3.7.1??? VivoSimplifyQSFragment
     *   VivoQSFragment??findMethodExact ?? NoSuchMethodError?     *  ??*/
    private static synchronized void hookQsImplMethods(Class<?> qsImpl) {
        if (sHooked.contains(qsImpl)) {
            return;
        }
        Class<?> decl = qsImpl;
        boolean found = false;
        while (decl != null && decl != Object.class) {
            try {
                decl.getDeclaredMethod("getTileClipRadiusValue");
                found = true;
                break;
            } catch (NoSuchMethodException e) {
                decl = decl.getSuperclass();
            }
        }
        sHooked.add(qsImpl); // ???loadClass ?
        if (!found || decl == null) {
            return; // 方法在接口默认实现里或不可钩——静默跳过
        }
        if (sHooked.contains(decl)) {
            return;
        }
        try {
            hookRadius(decl, "getTileClipRadiusValue", "tile");
            sHooked.add(decl);
            log("QS impl captured via loadClass-capture (" + qsImpl.getName()
                    + " -> declared in " + decl.getName() + ") -- tile radius getter hooked");
        } catch (Throwable t) {
            log("QS impl hook failed (" + qsImpl.getName() + "): " + t);
        }
    }

    /** ?VivoColorAndCornerPicker ??     *  v2.6? getTileClipRadiusValue?4 ?getter ?     *  ?/??*/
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
        // picker ??addCallBack???        hookRegistry(picker, "picker");
    }

    /**
     *  addCallBackpicker/manager ?     * removeCallBack ?manager ??manager ??     */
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
                    // v3.5 ??                    // ???notifyChanged ????
                    if (CornerPrefs.sColdLoaded) {
                        CornerPrefs.sColdLoaded = false;
                        try {
                            notifyChanged();
                            log("cold-loaded notifyChanged dispatched after callback registration");
                        } catch (Throwable t) {
                            log("cold-loaded notifyChanged failed: " + t);
                        }
                    }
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
     * ?vivo ??     * onSystemFilletChanged(filletValue, filletLevel)? vivo ???"
     * ??
     * ??     * vivo ??mainHandler/mainCallbackHandler?     * ??     */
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
        // ----  manager ?manager ?picker.mVivoQsThemeInterface?---
        Object manager = sManagerInstance;
        if (manager == null && sPickerInstance != null) {
            try {
                manager = XposedHelpers.getObjectField(sPickerInstance, "mVivoQsThemeInterface");
            } catch (Throwable t) {
                log("notifyChanged: resolve manager from picker failed: " + t);
            }
        }

        // ----  vivo mThemeProxy ?----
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
        // vivo Lambda0.run ??level==1 ?(int)density*15??
        if (filletLevel == 1) {
            filletValue = (int) densityF() * 15;
        }
        // v3.5 ???hook ???        // ? hook ??
        // v3.5 修复：广播 hook 拦截后的配置值（不是系统原值）——
        // 重启后磁贴已应用 hook 值，若广播系统原值会覆盖（真机实证：5dp 被 73px 覆盖）
        CornerPrefs.Item cfg = CornerPrefs.tile();
        log("notifyChanged: tile() = " + cfg
                + ", tileEnabled=" + CornerPrefs.sPrefs.get().get("tileEnabled")
                + ", tileRadius=" + CornerPrefs.sPrefs.get().get("tileRadius"));
        if (cfg != null) {
            filletValue = dp2px(cfg.radiusDp);
            log("notifyChanged: broadcasting config value " + filletValue
                    + "px (" + cfg.radiusDp + "dp) instead of system value");
        }

        // ---- manager.mCallBacks?----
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
                // ?
                }
        }
        log("notifyChanged: " + sent + "/" + targets.size()
                + " fillet callbacks notified (value=" + filletValue + "px, level=" + filletLevel + ")");
    }

    // ---------------------------------------------------------- ??
    private static void hookRadius(Class<?> picker, final String method, final String what) {
        XposedHelpers.findAndHookMethod(picker, method, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                // v3.7.1??AOT  Application
                // sLoaded 后仅一次 volatile 读，开销可忽
                CornerPrefs.ensureLoaded();
                CornerPrefs.Item cfg = cornerItem(what);
                if (cfg == null) {
                    return; // 未启用 -> 走系统原值
                }
                int px = dp2px(cfg.radiusDp);
                logOnce(method + ":" + what, cfg.radiusDp + "dp -> " + px + "px");
                if (DiagLogger.isEnabled()) {
                    DiagLogger.log("corner", method + " " + what + " override "
                            + cfg.radiusDp + "dp -> " + px + "px");
                }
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

    /**  N ?QS ?*/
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
                // ? ro.sf.lcd_density=560 -> 3.5x??                sDensity = 3.5f;
            }
        }
        return sDensity;
    }

    private static int dp2px(int dp) {
        return Math.round(dp * densityF());
    }

    private static void log(String msg) {
        FileLogger.log(TAG + " " + VER + " [corner]: " + msg);
    }
}
