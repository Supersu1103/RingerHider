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
 * v3.6.33?+ ?? *
 * ?
 *   hook LauncherMain.Y8Ll8/o$d;Lp8/j;ZZIIZZIZZ)Vargs[9] ?forbidCloseFolder? *    +  true  USER_FOLDER -> WORKSPACE? *    setResult(null) state ??? *    forbidCloseFolder=true ?? *
 * ?
 *   ????? *   ??????? *   A  / ?B ??? *    close -> K6 ? *   ??SCREEN_ON ?500ms? PIN ? *   close(false) -> 550ms -> K6(true) ? *   ?USER_FOLDER->WORKSPACE ?? *
 *  v3.6.24 ?Context ????Context + commit ??? *
 * ? *   v3.6.24 ???getSystemContext ?data ? ? Context + commit
 *   v3.6.27/28 hook Y8 熄屏跳过 USER_FOLDER->WORKSPACE 迁移
 *   v3.6.31 close->K6 ??
 *   v3.6.33 SCREEN_ON ?500ms? * v3.8? 17.0.0.454
 *   Y8X8R8 ?????enum,iface,Z,Z,I,I,Z,Z,I,Z,Zvoid? *     ?idx9 forbidCloseFolder ? *   ?6M6????M6/K6 ? USER_FOLDER
 *     ?X8 ? *   ?6/getOpenFolder  hook ? *     X8 ??LauncherMainopen/close ??OriginFolderMain?? *   ?urrentY8State ?getState()? c ?? */
public class GestureRedirect implements IXposedHookLoadPackage {

    private static final String TAG = "RingerHider";
    private static final String VER = "v3.15.5";

    /** v3.8.2??     *  v3.6.33 ?500ms ?????100ms?     *  ?onUserUnlocked??*/
    private static final long DANCE_DELAY_MS = 50;

    /** v3.8.1 ?????*/
    private static final boolean DANCE_ENABLED = true;

    private static final String LAUNCHER_PKG = "com.bbk.launcher2";
    private static final String PREFS_NAME = "folder_hide_state";
    private static final String KEY_EXPANDED = "folderExpanded";
    private static final String LOG_NAME = "rh_gesture.log";

    /** Y8/X8 ?10 ?0-based index 9? forbidCloseFolder */
    private static final int IDX_FORBID_CLOSE = 9;

    private static final String ST_USER_FOLDER = "USER_FOLDER";
    private static final String ST_WORKSPACE = "WORKSPACE";

    /** v3.8???R8 ?23=K6?54=M6 */
    private static final String[] OPEN_METHODS = {"M6", "K6"};

    /** v3.8?hiddenDance ?null=?*/
    private static volatile String sOpenMethodName;

    /** v3.8 X8 ?LauncherMain  x6 ? */
    private static volatile Object sLauncherMain;

    /** v3.8 open/close ?OriginFolderMain ?getOpenFolder?*/
    private static volatile Object sFolderMain;

    /** ??? Y8/X8 ?*/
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
            // v3.8???R8 ?23=K6?54=M6???            //  X8 ?USER_FOLDER ??
            for (String name : OPEN_METHODS) {
                try {
                    final String mname = name;
                    XposedHelpers.findAndHookMethod(folderMain, mname, boolean.class,
                            new XC_MethodHook() {
                                @Override
                                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                                    captureViewContext(param.thisObject, mname);
                                    sFolderMain = param.thisObject;
                                    // v3.9??????
                                    if (!CornerPrefs.gestureEnabled()) {
                                        if (readFolderExpanded()) {
                                            writeFolderExpanded(false);
                                            sScreenOffSkip = false;
                                        }
                                        return;
                                    }
                                    boolean ok = writeFolderExpanded(true);
                                    log(mname + " -> marker set ok=" + ok + " arg=" + param.args[0]);
                                }
                            });
                    sOpenMethodName = name;
                    log("open-method hooked: " + name + " (candidate " + OPEN_METHODS.length + ")");
                    break; // ?
                } catch (Throwable t) {
                    log("open-method candidate " + name + " miss: "
                            + t.getClass().getSimpleName());
                }
            }

            try {
                XposedHelpers.findAndHookMethod(folderMain, "close", boolean.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                                captureViewContext(param.thisObject, "close");
                                sFolderMain = param.thisObject;
                                boolean interactive = isInteractive();
                                // ?close ??
                                //?????
                                if (!interactive) {
                                    if (CornerPrefs.gestureEnabled()) {
                                        log("close while screen OFF -> keep marker");
                                    } else {
                                        writeFolderExpanded(false);
                                        log("close while screen OFF (feature off) -> marker cleared");
                                    }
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

        // ---- 核心：状态迁移方法（v3.8 签名形状匹配，免方法名依赖） ----
        hookStateTransition();

        Class<?> helper3 = XposedHelpers.findClassIfExists(
                "com.android.quickstep.VivoLauncherHelper$3", sClassLoader);
        if (helper3 != null) {
            try {
                XposedHelpers.findAndHookMethod(helper3, "recoverToNormalState",
                        boolean.class, boolean.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                                // v3.9??????
                                if (!CornerPrefs.gestureEnabled()) {
                                    if (readFolderExpanded()) {
                                        writeFolderExpanded(false);
                                        sScreenOffSkip = false;
                                    }
                                    return;
                                }
                                boolean marker = readFolderExpanded();
                                String state = readStateName();
                                boolean open = marker || ST_USER_FOLDER.equals(state);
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

        // ---- v3.10.8: register screen receiver at process start ----
        //  Old approach registered only when a folder was opened; after process
        //  rebuild the receiver was lost and SCREEN_ON never arrived (real-device
        //  log: zero screen-event across whole cycle). Register on Application.attach
        //  so registration survives process rebuilds.
        try {
            XposedHelpers.findAndHookMethod(android.app.Application.class, "attach",
                    android.content.Context.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            registerScreenOnReceiver((Context) param.thisObject);
                        }
                    });
            log("Application.attach hook installed (screen receiver registration)");
        } catch (Throwable t) {
            log("Application.attach hook failed: " + t);
        }
        }

    /** ?/??500ms ??*/
    private static void registerScreenOnReceiver(Context c) {
        if (sReceiverRegistered || c == null) {
            if (c == null) {
                log("registerScreenOnReceiver: context is null (receiver NOT registered)");
            }
            return;
        }
        try {
            IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            // v3.8.2 ???            // ???
            if (android.os.Build.VERSION.SDK_INT >= 24) {
                filter.addAction(Intent.ACTION_USER_UNLOCKED);
            }
            c.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    String action = intent.getAction();
                    log("screen event: " + action);
                    if (DiagLogger.isEnabled()) {
                        DiagLogger.log("gesture", "screen event " + action);
                    }
                    boolean fire = Intent.ACTION_SCREEN_ON.equals(action)
                            || Intent.ACTION_USER_UNLOCKED.equals(action);
                    if (!fire) return;
                    new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            hiddenDance();
                        }
                    }, DANCE_DELAY_MS);
                }
            }, filter, Context.RECEIVER_EXPORTED);
            sReceiverRegistered = true;
            log("screenOn receiver registered");
        } catch (Throwable t) {
            log("screenOn receiver failed: " + t);
        }
    }

    /**
     * ?close(false) ?550ms ?open(true)?     * ???     * ?USER_FOLDERWORKSPACE ??     * v3.8LauncherMain/OriginFolderMain
     *   ?x6/getOpenFolder ???     */
    private static void hiddenDance() {
        try {
            if (!DANCE_ENABLED) {
                return;
            }
            // v3.9???
            if (!CornerPrefs.gestureEnabled()) {
                sScreenOffSkip = false;
                return;
            }
            // v3.10.7：触发条件改为「文件夹开着（marker）」——在 app 内息屏时桌面
            //  状态未迁移（sScreenOffSkip 从未置位），旧条件永远不触发；marker=true
            //  即文件夹开着需要恢复模糊。SCREEN_ON 在锁屏背后到达（未解锁），
            //  舞蹈 500ms 后执行，无感知。
            if (!readFolderExpanded()) return;
            sScreenOffSkip = false; // 复位标志（USER_UNLOCKED 双保险触发时防重）
            String openName = sOpenMethodName;
            if (openName == null) {
                log("hidden dance: open-method name unknown (no hook hit), skip");
                return;
            }
            Object lm = sLauncherMain;
            if (lm == null) {
                try {
                    Class<?> lmCls = XposedHelpers.findClass(
                            "com.bbk.launcher2.LauncherMain", sClassLoader);
                    lm = XposedHelpers.callStaticMethod(lmCls, "x6");
                } catch (Throwable ignored) {
                }
            }
            if (lm == null) {
                log("hidden dance: no launcher");
                return;
            }
            Object folder = sFolderMain;
            if (folder == null) {
                try {
                    folder = XposedHelpers.getObjectField(lm, "c2");
                } catch (Throwable ignored) {
                }
            }
            if (folder == null) {
                try {
                    folder = XposedHelpers.callMethod(lm, "getOpenFolder");
                } catch (Throwable ignored) {
                }
            }
            if (folder == null) {
                log("hidden dance: no folder");
                return;
            }
            final Object f = folder;
            final String mOpen = openName;
            log("hidden dance: close(false)");
            if (DiagLogger.isEnabled()) {
                DiagLogger.log("gesture", "hidden dance: close(false)");
            }
            XposedHelpers.callMethod(f, "close", false);
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        log("hidden dance: " + mOpen + "(true)");
                        if (DiagLogger.isEnabled()) {
                            DiagLogger.log("gesture", "hidden dance: " + mOpen + "(true)");
                        }
                        XposedHelpers.callMethod(f, mOpen, true);
                    } catch (Throwable t) {
                        log("hidden dance open failed: " + t);
                    }
                }
            }, 550);
        } catch (Throwable t) {
            log("hidden dance failed: " + t);
        }
    }

    /**
     * v3.8?Y8/X8R8 ?     *    = (enum, interface, Z, Z, I, I, Z, Z, I, Z, Z) -> void?1 ??     *   ?423 ? Y8?54 ? X8
     *   idx9 = forbidCloseFolder ????     */
    private void hookStateTransition() {
        try {
            Class<?> lm = XposedHelpers.findClass("com.bbk.launcher2.LauncherMain", sClassLoader);
            java.lang.reflect.Method target = null;
            int hit = 0;
            for (java.lang.reflect.Method m : lm.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length != 11) continue;
                if (m.getReturnType() != void.class) continue;
                if (!p[0].isEnum() || !p[1].isInterface()) continue;
                if (p[2] != boolean.class || p[3] != boolean.class) continue;
                if (p[4] != int.class || p[5] != int.class) continue;
                if (p[6] != boolean.class || p[7] != boolean.class) continue;
                if (p[8] != int.class) continue;
                if (p[9] != boolean.class || p[10] != boolean.class) continue;
                hit++;
                if (target == null) target = m;
            }
            if (target == null) {
                log("state-transition: no method matches 11-param shape");
                return;
            }
            if (hit > 1) {
                log("state-transition: ambiguous shape (" + hit + " hits), skipped");
                return;
            }
            XposedBridge.hookMethod(target, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        sLauncherMain = param.thisObject;

                        // v3.9??????
                        if (!CornerPrefs.gestureEnabled()) {
                            if (readFolderExpanded()) {
                                writeFolderExpanded(false);
                                sScreenOffSkip = false;
                                log("feature OFF -> marker cleared, all transitions pass through");
                            }
                            return;
                        }

                        Object[] a = param.args;
                        String oldState = currentY8State(param.thisObject);
                        String newState = String.valueOf(a[0]);

                        // ?USER_FOLDER = ? ???                        //open  open  true
                        boolean entering = ST_USER_FOLDER.equals(newState)
                                && !ST_USER_FOLDER.equals(oldState);
                        if (entering) {
                            boolean ok = writeFolderExpanded(true);
                            log("transition INTO USER_FOLDER -> marker set ok=" + ok
                                    + " (old=" + oldState + ")");
                        }

                        // ??false 
                        boolean marker = readFolderExpanded();
                        if (!marker) return;
                        if (isInteractive()) return;

                        if (a.length <= IDX_FORBID_CLOSE) {
                            log("state-transition unexpected argc=" + a.length);
                            return;
                        }

                        //  USER_FOLDER ?WORKSPACE ??                        // ?state ??
                        if (ST_USER_FOLDER.equals(oldState) && ST_WORKSPACE.equals(newState)) {
                            sScreenOffSkip = true;
                            log("screen OFF + marker -> SKIP transition "
                                    + oldState + " => " + newState);
                            if (DiagLogger.isEnabled()) {
                                DiagLogger.log("gesture", "SKIP transition "
                                        + oldState + " => " + newState);
                            }
                            param.setResult(null);
                            return;
                        }

                        // ??forbidCloseFolder?? close 
                        if (a[IDX_FORBID_CLOSE] instanceof Boolean) {
                            Object old = a[IDX_FORBID_CLOSE];
                            a[IDX_FORBID_CLOSE] = Boolean.TRUE;
                            log("screen OFF + marker -> forbidCloseFolder "
                                    + old + " => true (" + oldState + " => " + newState + ")");
                        }
                    } catch (Throwable t) {
                        log("state-transition hook error: " + t);
                    }
                }
            });
            log("state-transition hooked structurally: " + target.getName()
                    + " idx" + IDX_FORBID_CLOSE + "=forbidCloseFolder");
        } catch (Throwable t) {
            log("state-transition hook failed: " + t);
        }
    }

    /** LauncherMain?state?getState()? c  */
    private static String currentY8State(Object host) {
        try {
            return String.valueOf(XposedHelpers.callMethod(host, "getState"));
        } catch (Throwable t) {
            try {
                return String.valueOf(XposedHelpers.getObjectField(host, "c"));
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
                    //  Contextload ?Context ?SecurityException?                    registerScreenOnReceiver(app != null ? app : c);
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

    // ---------------- ? ----------------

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
            Object launcher = sLauncherMain;
            if (launcher == null) {
                Class<?> lmClass = Class.forName("com.bbk.launcher2.LauncherMain", true, sClassLoader);
                try {
                    launcher = XposedHelpers.callStaticMethod(lmClass, "x6", new Object[0]);
                } catch (Throwable ignored) {
                    return "err:noLauncher";
                }
            }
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
