package com.ringerhider;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import android.view.View;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * v3.6.33：熄屏保文件夹 + 锁屏背后重开恢复模糊。
 *
 * 核心机制一（熄屏不关文件夹）：
 *   hook LauncherMain.Y8（Ll8/o$d;Lp8/j;ZZIIZZIZZ)V，args[9] 为原生 forbidCloseFolder。
 *   熄屏 + 持久化标记为 true 时，若本次迁移是 USER_FOLDER -> WORKSPACE，
 *   直接 setResult(null) 跳过整个迁移；state 与文件夹视图保持一致，不失配。
 *   其他迁移仍置 forbidCloseFolder=true 作补充。
 *
 * 核心机制二（锁屏背后重开恢复模糊）：
 *   熄屏后桌面进程内文件夹视图被销毁，模糊渲染节点随之丢失，亮屏回桌面时
 *   只剩半透明灰底（壁纸/图标清晰透出）。像素验收确证：静态重放模糊参数
 *   （路径A 材质参数 / 路径B 采样区域）均不重建底层渲染节点，唯一有效手段是
 *   完整 close -> K6 重开。
 *   本版在 SCREEN_ON 广播后 500ms（锁屏背后、输 PIN 期间）执行
 *   close(false) -> 550ms -> K6(true) 完整重开，解锁回桌面时模糊已重建。
 *   仅在熄屏期间拦截过 USER_FOLDER->WORKSPACE 迁移时触发一次。
 *
 * 保留 v3.6.24 的 Context 修复（桌面自身 Context + commit 同步落盘）。
 *
 * 演进记录：
 *   v3.6.24 修复标记从未写入（getSystemContext 无 data 目录）→ 桌面自身 Context + commit
 *   v3.6.27/28 hook Y8 熄屏跳过 USER_FOLDER->WORKSPACE 迁移
 *   v3.6.31 close->K6 重开确证有效但可见闪动，用户拒绝
 *   v3.6.33 改为锁屏背后重开（SCREEN_ON 后 500ms），无感知闪动
 */
public class GestureRedirect implements IXposedHookLoadPackage {

    private static final String TAG = "RingerHider";
    private static final String VER = "v3.6.33";

    private static final String LAUNCHER_PKG = "com.bbk.launcher2";
    private static final String PREFS_NAME = "folder_hide_state";
    private static final String KEY_EXPANDED = "folderExpanded";
    private static final String LOG_NAME = "rh_gesture.log";

    /** Y8 第 10 个参数（0-based index 9）= forbidCloseFolder */
    private static final int IDX_FORBID_CLOSE = 9;

    /** 本次亮屏前是否发生过熄屏 Y8 跳过（模糊恢复的触发条件） */
    private static volatile boolean sScreenOffSkip = false;

    private static ClassLoader sClassLoader;
    private static Context sAppContext;
    private static String sCtxSource = "none";
    private static boolean sReceiverRegistered = false;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!LAUNCHER_PKG.equals(lpparam.packageName)) {
            return;
        }
        sClassLoader = lpparam.classLoader;
        log("loaded in " + lpparam.packageName);
        resolveAppContext("load");

        Class<?> folderMain = XposedHelpers.findClassIfExists(
                "com.bbk.launcher2.folder.OriginFolderMain", sClassLoader);

        if (folderMain != null) {
            try {
                XposedHelpers.findAndHookMethod(folderMain, "K6", boolean.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                captureViewContext(param.thisObject, "K6");
                                boolean ok = writeFolderExpanded(true);
                                log("K6 -> marker set ok=" + ok + " arg=" + param.args[0]);
                            }
                        });
                log("K6 hooked");
            } catch (Throwable t) {
                log("K6 hook failed: " + t);
            }

            try {
                XposedHelpers.findAndHookMethod(folderMain, "close", boolean.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                captureViewContext(param.thisObject, "close");
                                boolean interactive = isInteractive();
                                // 熄屏期间的 close 不清标记：避免标记被系统行为抹掉
                                if (!interactive) {
                                    log("close while screen OFF -> keep marker");
                                    return;
                                }
                                boolean ok = writeFolderExpanded(false);
                                log("close (screen on) -> marker cleared ok=" + ok);
                            }
                        });
                log("close hooked");
            } catch (Throwable t) {
                log("close hook failed: " + t);
            }
        }

        // ---- 核心：LauncherMain.Y8 的 forbidCloseFolder ----
        hookY8();

        Class<?> helper3 = XposedHelpers.findClassIfExists(
                "com.android.quickstep.VivoLauncherHelper$3", sClassLoader);
        if (helper3 != null) {
            try {
                XposedHelpers.findAndHookMethod(helper3, "recoverToNormalState",
                        boolean.class, boolean.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                boolean marker = readFolderExpanded();
                                String state = readStateName();
                                boolean open = marker || "USER_FOLDER".equals(state);
                                log("recover: marker=" + marker + " state=" + state
                                        + " interactive=" + isInteractive()
                                        + (open ? " -> SKIP" : " -> PASS"));
                                if (open) {
                                    param.setResult(null);
                                }
                            }
                        });
                log("recoverToNormalState hooked");
            } catch (Throwable t) {
                log("recoverToNormalState hook failed: " + t);
            }
        }

        // ---- 亮屏瞬间在锁屏背后重开文件夹的接收器：首次文件夹操作时用真实 Context 懒注册 ----
        // （注册动作在 captureViewContext 里完成，此处无需额外调用）
    }

    /** 亮屏/熄屏广播接收器：熄屏记录事件，亮屏 500ms 后锁屏背后重开文件夹 */
    private static void registerScreenOnReceiver(Context c) {
        if (sReceiverRegistered || c == null) return;
        try {
            IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            c.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    String action = intent.getAction();
                    log("screen event: " + action);
                    if (!Intent.ACTION_SCREEN_ON.equals(action)) return;
                    new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            hiddenDance();
                        }
                    }, 500);
                }
            }, filter, Context.RECEIVER_EXPORTED);
            sReceiverRegistered = true;
            log("screenOn receiver registered");
        } catch (Throwable t) {
            log("screenOn receiver failed: " + t);
        }
    }

    /**
     * 锁屏背后的受控重开：close(false) → 550ms → K6(true)。
     * 原生打开路径完整重建模糊渲染（像素证据确证）。
     * 仅在熄屏期间拦截过 USER_FOLDER→WORKSPACE 迁移时触发一次。
     */
    private static void hiddenDance() {
        try {
            if (!sScreenOffSkip) return;
            sScreenOffSkip = false;
            if (!readFolderExpanded() || !"USER_FOLDER".equals(readStateName())) return;
            Class<?> lmCls = XposedHelpers.findClass("com.bbk.launcher2.LauncherMain", sClassLoader);
            Object lm = XposedHelpers.callStaticMethod(lmCls, "x6");
            if (lm == null) {
                log("hidden dance: no launcher");
                return;
            }
            Object folder = XposedHelpers.getObjectField(lm, "c2");
            if (folder == null) {
                folder = XposedHelpers.callMethod(lm, "getOpenFolder");
            }
            if (folder == null) {
                log("hidden dance: no folder");
                return;
            }
            final Object f = folder;
            log("hidden dance: close(false)");
            XposedHelpers.callMethod(f, "close", false);
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        log("hidden dance: K6(true)");
                        XposedHelpers.callMethod(f, "K6", true);
                    } catch (Throwable t) {
                        log("hidden dance K6 failed: " + t);
                    }
                }
            }, 550);
        } catch (Throwable t) {
            log("hidden dance failed: " + t);
        }
    }

    private void hookY8() {
        try {
            Class<?> lm = XposedHelpers.findClass("com.bbk.launcher2.LauncherMain", sClassLoader);
            Class<?> stateCls = XposedHelpers.findClass("l8.o$d", sClassLoader);
            Class<?> folderIf = XposedHelpers.findClass("p8.j", sClassLoader);

            XposedHelpers.findAndHookMethod(lm, "Y8",
                    stateCls, folderIf,
                    boolean.class, boolean.class,
                    int.class, int.class,
                    boolean.class, boolean.class,
                    int.class, boolean.class, boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                // 先读内存标记（廉价），false 直接返回，
                                // 避免在高频状态机调用里每次都走 PowerManager binder
                                boolean marker = readFolderExpanded();
                                if (!marker) return;
                                if (isInteractive()) return;

                                Object[] a = param.args;
                                if (a.length <= IDX_FORBID_CLOSE) {
                                    log("Y8 unexpected argc=" + a.length);
                                    return;
                                }

                                String oldState = currentY8State(param.thisObject);
                                String newState = String.valueOf(a[0]);

                                // 熄屏时系统把 USER_FOLDER 迁移到 WORKSPACE 并关文件夹。
                                // 直接跳过这次迁移：state 与文件夹视图保持一致，不会失配。
                                if ("USER_FOLDER".equals(oldState) && "WORKSPACE".equals(newState)) {
                                    sScreenOffSkip = true;
                                    log("Y8 screen OFF + marker -> SKIP transition "
                                            + oldState + " => " + newState);
                                    param.setResult(null);
                                    return;
                                }

                                // 其他迁移：仍置原生 forbidCloseFolder（第二处 close 调用点受它控制）
                                if (a[IDX_FORBID_CLOSE] instanceof Boolean) {
                                    Object old = a[IDX_FORBID_CLOSE];
                                    a[IDX_FORBID_CLOSE] = Boolean.TRUE;
                                    log("Y8 screen OFF + marker -> forbidCloseFolder "
                                            + old + " => true (" + oldState + " => " + newState + ")");
                                } else {
                                    log("Y8 args[9] not Boolean: "
                                            + (a[IDX_FORBID_CLOSE] == null ? "null"
                                            : a[IDX_FORBID_CLOSE].getClass().getName()));
                                }
                            } catch (Throwable t) {
                                log("Y8 hook error: " + t);
                            }
                        }
                    });
            log("Y8 hooked (forbidCloseFolder idx=" + IDX_FORBID_CLOSE + ")");
        } catch (Throwable t) {
            log("Y8 hook failed: " + t);
        }
    }

    /** 读 Y8 宿主（LauncherMain）当前 state 字段 c */
    private static String currentY8State(Object host) {
        try {
            Object s = XposedHelpers.getObjectField(host, "c");
            return String.valueOf(s);
        } catch (Throwable t) {
            try {
                return String.valueOf(XposedHelpers.callMethod(host, "getState"));
            } catch (Throwable t2) {
                return "err";
            }
        }
    }

    private static boolean isInteractive() {
        try {
            Context c = getCtx();
            if (c == null) return true;
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Throwable t) {
            return true;
        }
    }

    // ---------------- Context 解析 ----------------

    private static void captureViewContext(Object host, String from) {
        try {
            if (host instanceof View) {
                Context c = ((View) host).getContext();
                if (c != null) {
                    Context app = c.getApplicationContext();
                    // 注册接收器必须用桌面真实 Context（load 期的壳 Context 会 SecurityException）
                    registerScreenOnReceiver(app != null ? app : c);
                    if (sAppContext == null) {
                        sAppContext = (app != null) ? app : c;
                        sCtxSource = "view:" + from;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void resolveAppContext(String from) {
        if (sAppContext != null) return;
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread", true, sClassLoader);
            Object app = XposedHelpers.callStaticMethod(atClass, "currentApplication", new Object[0]);
            if (app instanceof Context) {
                sAppContext = (Context) app;
                sCtxSource = "currentApplication:" + from;
            }
        } catch (Throwable ignored) {
        }
    }

    private static Context getCtx() {
        resolveAppContext("lazy");
        if (sAppContext != null) return sAppContext;
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread", true, sClassLoader);
            Object at = XposedHelpers.callStaticMethod(atClass, "currentActivityThread", new Object[0]);
            Context sys = (Context) XposedHelpers.callMethod(at, "getSystemContext", new Object[0]);
            if (sys != null) {
                sAppContext = sys.createPackageContext(LAUNCHER_PKG, 0);
                sCtxSource = "createPackageContext";
                return sAppContext;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static SharedPreferences prefs() {
        Context c = getCtx();
        if (c == null) return null;
        try {
            return c.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        } catch (Throwable t) {
            sAppContext = null;
            sCtxSource = "none";
            return null;
        }
    }

    // ---------------- 标记读写 ----------------

    private static boolean writeFolderExpanded(boolean expanded) {
        try {
            SharedPreferences sp = prefs();
            if (sp == null) return false;
            return sp.edit().putBoolean(KEY_EXPANDED, expanded).commit();
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean readFolderExpanded() {
        try {
            SharedPreferences sp = prefs();
            if (sp == null) return false;
            return sp.getBoolean(KEY_EXPANDED, false);
        } catch (Throwable t) {
            return false;
        }
    }

    private static String readStateName() {
        try {
            Class<?> lmClass = Class.forName("com.bbk.launcher2.LauncherMain", true, sClassLoader);
            Object launcher = XposedHelpers.callStaticMethod(lmClass, "x6", new Object[0]);
            if (launcher == null) return "nullLauncher";
            return String.valueOf(XposedHelpers.callMethod(launcher, "getState"));
        } catch (Throwable t) {
            return "err:" + t.getClass().getSimpleName();
        }
    }

    // ---------------- 日志 ----------------

    private static void log(String msg) {
        String line = TAG + " " + VER + " [gesture]: " + msg;
        XposedBridge.log(line);
        flog(line);
    }

    private static synchronized void flog(String line) {
        try {
            Context c = getCtx();
            if (c == null) return;
            File dir = c.getFilesDir();
            if (dir == null) return;
            File f = new File(dir, LOG_NAME);
            if (f.exists() && f.length() > 8 * 1024 * 1024) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
            String ts = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
            FileOutputStream fos = new FileOutputStream(f, true);
            fos.write((ts + " " + line + "\n").getBytes("UTF-8"));
            fos.close();
        } catch (Throwable ignored) {
        }
    }
}
