package com.ringerhider;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * v3.6.19：文件夹不自动关闭 —— 在 recoverToNormalState 层面拦截。
 *
 * 核心发现：
 *   - recoverToNormalState 在桌面进程执行（LauncherMain 可用），能正确检查文件夹状态；
 *   - handleNormalGestureEnd 在 gesture system 进程执行，LauncherMain 在后台不可用。
 *
 * 方案：
 *   hook VivoLauncherHelper$3.recoverToNormalState(ZZ)：
 *   - beforeHookedMethod：检查 LauncherMain state == USER_FOLDER（文件夹展开）；
 *   - 若是 → setResult(null) 跳过整个方法（不关闭文件夹，mIsOpen 保持 true）；
 *   - 若否 → 放行（正常恢复桌面状态，无文件夹时状态机一致）。
 *
 *   文件夹展开时上滑回桌面 → recoverToNormalState 被跳过 → 文件夹不收起；
 *   无文件夹时上滑回桌面 → recoverToNormalState 正常执行 → 桌面正常恢复；
 *   用户点外部关闭文件夹 → 不经过 recoverToNormalState → close 正常执行 → 文件夹收起。
 */
public class GestureRedirect implements IXposedHookLoadPackage {

    private static final String TAG = "RingerHider";
    private static final String VER = "v3.6.19";

    private static final String LAUNCHER_PKG = "com.bbk.launcher2";

    private static ClassLoader sClassLoader;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!LAUNCHER_PKG.equals(lpparam.packageName)) {
            return;
        }
        sClassLoader = lpparam.classLoader;
        log("loaded in " + lpparam.packageName);

        Class<?> helper3 = XposedHelpers.findClassIfExists(
                "com.android.quickstep.VivoLauncherHelper$3",
                sClassLoader);
        if (helper3 == null) {
            log("VivoLauncherHelper$3 not found");
            return;
        }

        try {
            XposedHelpers.findAndHookMethod(helper3, "recoverToNormalState",
                    boolean.class, boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (isFolderOpen()) {
                                log("folder open -> skip recoverToNormalState");
                                param.setResult(null);
                            } else {
                                log("no folder -> pass recoverToNormalState");
                            }
                        }
                    });
            log("recoverToNormalState hooked (folder-only skip)");
        } catch (Throwable t) {
            log("hook failed: " + t);
        }
    }

    /** 检查文件夹是否展开（recoverToNormalState 在桌面进程执行，LauncherMain 可用） */
    private static boolean isFolderOpen() {
        try {
            Class<?> lmClass = Class.forName(
                    "com.bbk.launcher2.LauncherMain", true, sClassLoader);
            Object launcher = XposedHelpers.callStaticMethod(
                    lmClass, "x6", new Object[0]);
            if (launcher == null) {
                return false;
            }
            Object state = XposedHelpers.callMethod(launcher, "getState");
            Class<?> stateClass = Class.forName("l8.o$d", true, sClassLoader);
            Object userFolder = XposedHelpers.getStaticObjectField(
                    stateClass, "USER_FOLDER");
            return userFolder != null && userFolder.equals(state);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void log(String msg) {
        XposedBridge.log(TAG + " " + VER + " [gesture]: " + msg);
    }
}
