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
 * 去掉 OriginOS 音量条下方的响铃/静音切换按钮。
 *
 * v1.3 变更（修复 v1.2 的长按截断 bug）：
 *  隐藏方式由 GONE 改为 INVISIBLE（保留布局占位、不绘制、不可触摸）。
 *  根因：vivo 音量对话框窗口为 WRAP_CONTENT——GONE 会让整个窗口高度缩短
 *  「按钮高度」一段；而滑条行底部的白色喇叭块在原生设计里向下探出测量边界
 *  （由按钮占位兜底），窗口变矮后探出段被窗口底边裁掉 → 长按时底部圆角被截断。
 *  改为 INVISIBLE 后窗口几何与出厂完全一致（截断消失），按钮区域变为透明
 *  窗口区（面板视觉终点不变），且 INVISIBLE 视图框架层直接跳过命中测试，
 *  触摸穿透，无需额外处理点击。
 *  复活守卫同步改为：VISIBLE 请求一律改写为 INVISIBLE。
 *
 * v1.2：inflate 后遍历视图树按 id 隐藏（主路径）+ dispatchAttachedToWindow 双
 *  attach 备份路径 + setVisibility 守卫 + AOSP bind$3 状态流替换（防御）。
 * v1.1：xposedscope 推荐作用域 + 双进程兼容。
 * v1.0：onAttachedToWindow 单路径（被 AOT 内联绕过，未生效）。
 *
 * 逆向依据（17.0.8.42）：屏幕上的音量面板 = vivo 插件 BriefDialog
 * （vivo_volume_brief_dialog_layout_new），按钮 = ringer_icon_frame
 * （VivoVolumeScaleFrameForNew），复活路径 = BriefDialog.superDismiss()。
 */
public class MainHook implements IXposedHookLoadPackage {

    private static final String TAG = "RingerHider";
    private static final String VER = "v1.3";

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
        if (PLUGIN_PKG.equals(pkg)) {
            hookPluginFrameDirect(lpparam);
        }
        if (SYSTEMUI_PKG.equals(pkg)) {
            forceAospRingerDrawerUnavailable(lpparam);
        }
        log(VER + " all hooks installed in " + pkg);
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
                if ((Integer) param.args[0] != View.VISIBLE) {
                    return;
                }
                View v = (View) param.thisObject;
                if (MARKED.containsKey(v)) {
                    param.args[0] = View.INVISIBLE;
                    log("kept hidden (VISIBLE -> INVISIBLE): class=" + v.getClass().getName());
                    return;
                }
                // vivo 按钮类兜底（未标记也拦）
                if (VIVO_RINGER_FRAME.equals(v.getClass().getName())) {
                    MARKED.put(v, Boolean.TRUE);
                    param.args[0] = View.INVISIBLE;
                    log("kept hidden (class match)");
                    return;
                }
                // AOSP ringer 抽屉兜底
                if (MOTION_LAYOUT.equals(v.getClass().getName())
                        && "volume_ringer_drawer".equals(idName(v))) {
                    MARKED.put(v, Boolean.TRUE);
                    param.args[0] = View.INVISIBLE;
                    log("kept hidden: volume_ringer_drawer");
                }
            }
        });
    }

    private void checkAttached(View v, String via) {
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
