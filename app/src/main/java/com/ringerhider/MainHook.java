package com.ringerhider;

import android.content.Context;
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
 * RingerHider ?? *
 *  Av1.3  OriginOS /? *  Bv2.0 ??/????QsCornerHook?? *
 * v1.3?GONE -> INVISIBLE????? * v1.2inflate + ?attach  + setVisibility ? * v1.1xposedscope ?+ ?? * v1.0onAttachedToWindow ?AOT ?? */
public class MainHook implements IXposedHookLoadPackage {

    private static final String TAG = "RingerHider";
    private static final String VER = "v3.16.0";

    private static final String SYSTEMUI_PKG = "com.android.systemui";
    private static final String PLUGIN_PKG = "com.vivo.systemuiplugin";
    private static final String LAUNCHER_PKG = "com.bbk.launcher2";
    private static final String HIBOARD_PKG = "com.vivo.hiboard";

    /** vivo ??View  */
    private static final String VIVO_RINGER_FRAME =
            "com.vivo.systemuiplugin.systemui.volume.VivoVolumeScaleFrameForNew";

    /** AOSP ?ringer ?*/
    private static final String MOTION_LAYOUT = "androidx.constraintlayout.motion.widget.MotionLayout";

    /** ? id vivo ? + AOSP ringer ?*/
    private static final String[] HIDE_IDS = {
            "ringer_icon_frame", "ringer_icon_container", "bottom_ring_icon_bg",
            "ringer_icon", "vivo_volume_indicate_text", "volume_ringer_drawer",
    };

    /**  ViewsetVisibility ???VISIBLE ?INVISIBLE */
    private static final Map<View, Boolean> MARKED =
            Collections.synchronizedMap(new WeakHashMap<View, Boolean>());

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        String pkg = lpparam.packageName;
        log(VER + " loaded in process: " + pkg);
        if (SYSTEMUI_PKG.equals(pkg) || PLUGIN_PKG.equals(pkg)) {
            installViewHooks();
            installInflateHook(pkg);
            // v2.3: /????? v2.0~v2.2 ?bug?            // handleLoadPackage ?Application currentApplication()  null
            // ?Application.onCreate??Context ?            installReceiverRegistration();
            if (PLUGIN_PKG.equals(pkg)) {
                hookPluginFrameDirect(lpparam);
                // v2.1: ??????                QsCornerHook.install(lpparam);
            }
            if (SYSTEMUI_PKG.equals(pkg)) {
                forceAospRingerDrawerUnavailable(lpparam);
                // v2.0: ????                // v2.1: ? ClassLoader QsCornerHook ?loadClass 
                QsCornerHook.install(lpparam);
            }
            log(VER + " all hooks installed in " + pkg);
        } else if (LAUNCHER_PKG.equals(pkg)) {
            // v3.5: dock/?widget/
            installReceiverRegistration();
            LauncherHook.install(lpparam);
            log(VER + " launcher hooks installed in " + pkg);
        } else if (HIBOARD_PKG.equals(pkg)) {
            // v3.5: ??? SDK 
            installReceiverRegistration();
            LauncherHook.installHiboardHooks(lpparam);
            log(VER + " hiboard hooks installed in " + pkg);
        }
    }

    // ---------------------------------------------------------- ?
    /** ?? Application.onCreate? context ??     *  v3.7.1systemui 17.0.9.51 ?SystemUIApplicationImpl.onCreate 
     *  invoke-super Application.onCreate() ?AOT ?     *  ????Application.attach(Context)?
     *   onCreate onCreate ??*/
    private void installReceiverRegistration() {
        XC_MethodHook init = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                initPrefsAndLogger((Context) param.thisObject);
            }
        };
        try {
            XposedHelpers.findAndHookMethod(android.app.Application.class, "attach",
                    Context.class, init);
            log("Application.attach hook installed (primary registration point)");
        } catch (Throwable t) {
            log("Application.attach hook failed: " + t);
        }
        try {
            XposedHelpers.findAndHookMethod(android.app.Application.class, "onCreate", init);
            log("Application.onCreate hook installed (receiver registration point)");
        } catch (Throwable t) {
            log("Application.onCreate hook failed: " + t);
        }
        //  Application ??
        try {
            CornerPrefs.registerReceiver(android.app.AndroidAppHelper.currentApplication());
        } catch (Throwable ignored) {
        }
    }

    /** v3.7.1??try/catch??FileLogger.init ?NPE
     *  ????registerReceiver/loadPersisted???*/
    private static void initPrefsAndLogger(Context ctx) {
        if (ctx == null) {
            return;
        }
        try {
            CornerPrefs.registerReceiver(ctx);
        } catch (Throwable t) {
            log("initPrefs: registerReceiver failed: " + t);
        }
        try {
            CornerPrefs.loadPersisted(ctx);
        } catch (Throwable t) {
            log("initPrefs: loadPersisted failed: " + t);
        }
        DiagLogger.init(ctx); // v3.15.5：持有 context（诊断日志路径解析）
        DiagLogger.syncFromPrefs(); // v3.15.5：进程启动同步诊断开关
        try {
            FileLogger.init(ctx);
        } catch (Throwable t) {
            log("initPrefs: FileLogger.init failed: " + t);
        }
    }

    // ---------------------------------------------------------- ??

    /** ??? true->false ? */
    private static volatile boolean sLastEnabled = true;

    /** ? false ????     *  v2.4 ???sLastEnabled ???restoreAll?
     *  （setVisibility 钩子 -> ringerActive -> restoreAll -> setVisibility -> 钩子…）
 *   sLastEnabled ?true?restoreAll? 512 ? *  SIGSEGV tombstone_11 ? sRestoring ??     */
    private static boolean ringerActive() {
        boolean en = CornerPrefs.ringerEnabled();
        if (!en && sLastEnabled) {
            sLastEnabled = false;   // ??
            restoreAll();
            return en;
        }
        sLastEnabled = en;
        return en;
    }

    /** ?? setVisibility(VISIBLE) ???
     *  hook ?? INVISIBLE / ?*/
    private static final ThreadLocal<Boolean> sRestoring =
            new ThreadLocal<Boolean>() {
                @Override
                protected Boolean initialValue() {
                    return Boolean.FALSE;
                }
            };

    /** INVISIBLE??VISIBLEWeakHashMap  */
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

    // ---------------------------------------------------------------- ?
    private void installViewHooks() {
        // ?attach ? inflate ? inflate 
        XposedHelpers.findAndHookMethod(View.class, "onAttachedToWindow", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                checkAttached((View) param.thisObject, "onAttachedToWindow");
            }
        });

        // ??attachViewRootImpl ?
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

        // ? MARKED ?VISIBLE ?INVISIBLE
        //    ???
        XposedHelpers.findAndHookMethod(View.class, "setVisibility", int.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                // v2.4 ?setVisibility ??+?INVISIBLE?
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
                // vivo ?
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
        // ??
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
     * INVISIBLE  GONE?     * - ?INVISIBLE ???     * - ???     */
    private void hide(View v, String why) {
        if (!ringerActive()) {
            return; // 开关已关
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

    // ---------------------------------------------------------------- AOSP ?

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

            // bind$3.invoke(RingerViewModelState, Continuation)???            // ?? Unavailable ??drawerContainer.setVisibility(GONE)?
            XposedHelpers.findAndHookMethod(bind3, "invoke", Object.class, Object.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                            if (!ringerActive()) {
                                return; // ??
                            }
                            param.args[0] = instance;
                        }
                    });
            log("AOSP bind$3 state hook installed");
        } catch (Throwable t) {
            log("AOSP bind$3 state hook skipped: " + t);
        }
    }

    /** ??? ClassLoader ???*/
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
