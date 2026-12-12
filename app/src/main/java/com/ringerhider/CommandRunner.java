package com.ringerhider;

import android.content.Context;
import android.content.Intent;

import de.robv.android.xposed.XposedBridge;

/**
 * 供设置页远程触发的命令（在系统界面进程内执行，拥有 system 权限）。
 *
 *  restart_systemui：kill com.android.systemui —— 原生重启系统界面（Zygote 拉起），
 *                    最快最干净；LSPosed 会在新进程重载模块。
 *  soft_reboot     ：软重启（不重启 kernel/init，用户态重启）——
 *                    ActivityManager shutdown 线程执行 SHUTDOWN（软重启路径），
 *                    或 fallback: kill system_server。系统会自动重新生成。
 *
 * 均以 system uid（系统界面进程身份）执行，无需 root shell。
 */
public final class CommandRunner {

    private CommandRunner() {
    }

    public static void run(Context context, String cmd) {
        XposedBridge.log("RingerHider v2.2 [cmd]: received command: " + cmd);
        if (CornerPrefs.CMD_RESTART_SYSTEMUI.equals(cmd)) {
            restartSystemUi();
        } else if (CornerPrefs.CMD_RESTART_LAUNCHER.equals(cmd)) {
            restartLauncher();
        } else if (CornerPrefs.CMD_RESTART_HIBOARD.equals(cmd)) {
            restartHiboard();
        } else if (CornerPrefs.CMD_SOFT_REBOOT.equals(cmd)) {
            softReboot();
        } else {
            XposedBridge.log("RingerHider v2.2 [cmd]: unknown command ignored: " + cmd);
        }
    }

    /** 重启系统界面：kill systemui 主进程，Zygote 自动拉起 */
    private static void restartSystemUi() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    // system_uid 进程可以 kill 应用进程；找出 systemui pid 并 kill
                    android.app.ActivityManager am = null;
                    try {
                        am = (android.app.ActivityManager) getAm();
                    } catch (Throwable ignored) {
                    }
                    int pid = findPidOf("com.android.systemui");
                    XposedBridge.log("RingerHider v2.2 [cmd]: killing systemui pid=" + pid);
                    if (pid > 0) {
                        killPid(pid);
                    } else {
                        // 找不到 pid 就用 am 重启法
                        amRestartSystemUi();
                    }
                } catch (Throwable t) {
                    XposedBridge.log("RingerHider v2.2 [cmd]: restart systemui failed: " + t);
                }
            }
        }, "rh-restart").start();
    }

    /** v3.9.4：重启系统桌面（命令发给 launcher 自己 → 本进程内执行）：
     *  普通应用域 findPidOf 读 /proc 被 SELinux 拒（真机实证 pid=-1），
     *  目标即本进程，直接 myPid 自杀，系统自动重新拉起 */
    private static void restartLauncher() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    int pid = android.os.Process.myPid();
                    XposedBridge.log("RingerHider [cmd]: restart launcher (self) pid=" + pid);
                    killPid(pid);
                } catch (Throwable t) {
                    XposedBridge.log("RingerHider [cmd]: restart launcher failed: " + t);
                }
            }
        }, "rh-restart-launcher").start();
    }

    /** v3.9.4：重启负一屏（命令发给 hiboard 自己 → 本进程内执行）：
     *  同 restartLauncher——app 域读 /proc 被拒，myPid 自杀后系统重新拉起，
     *  新进程冷加载最新配置 + 新模块代码（负一屏热生效唯一可靠通道） */
    private static void restartHiboard() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    int pid = android.os.Process.myPid();
                    XposedBridge.log("RingerHider [cmd]: restart hiboard (self) pid=" + pid);
                    killPid(pid);
                } catch (Throwable t) {
                    XposedBridge.log("RingerHider [cmd]: restart hiboard failed: " + t);
                }
            }
        }, "rh-restart-hiboard").start();
    }

    private static Object getAm() {
        return null;
    }

    /** 软重启：杀 system_server（zygote 感知后重启用户态框架，不重启内核） */
    private static void softReboot() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    int pid = findPidOf("system_server");
                    XposedBridge.log("RingerHider v2.2 [cmd]: soft reboot via system_server pid=" + pid);
                    if (pid > 0) {
                        killPid(pid);
                    } else {
                        XposedBridge.log("RingerHider v2.2 [cmd]: system_server pid not found, abort");
                    }
                } catch (Throwable t) {
                    XposedBridge.log("RingerHider v2.2 [cmd]: soft reboot failed: " + t);
                }
            }
        }, "rh-softreboot").start();
    }

    private static void amRestartSystemUi() {
        try {
            // framework-internal restart of persistent app
            Class<?> amClass = Class.forName("android.app.ActivityManagerNative");
            Object am = amClass.getMethod("getDefault").invoke(null);
            amClass.getMethod("killPids", int[].class, String.class, boolean.class)
                    .invoke(am, new int[]{findPidOf("com.android.systemui")}, "restart", true);
        } catch (Throwable t) {
            XposedBridge.log("RingerHider v2.2 [cmd]: amRestart fallback failed: " + t);
        }
    }

    /** 遍历 /proc 找指定进程名的 pid（system 身份可读） */
    private static int findPidOf(String processName) {
        java.io.File proc = new java.io.File("/proc");
        java.io.File[] pids = proc.listFiles();
        if (pids == null) {
            return -1;
        }
        for (java.io.File p : pids) {
            String name = p.getName();
            if (!name.matches("\\d+")) {
                continue;
            }
            try {
                java.io.BufferedReader br = new java.io.BufferedReader(
                        new java.io.InputStreamReader(
                                new java.io.FileInputStream(new java.io.File(p, "cmdline"))));
                String line = br.readLine();
                br.close();
                if (processName.equals(line)) {
                    return Integer.parseInt(name);
                }
            } catch (Throwable ignored) {
            }
        }
        return -1;
    }

    /** system uid 直接 Process.killProcess 可杀特权进程 */
    private static void killPid(int pid) {
        try {
            Class<?> process = Class.forName("android.os.Process");
            process.getMethod("killProcess", int.class).invoke(null, pid);
            XposedBridge.log("RingerHider v2.2 [cmd]: killProcess(" + pid + ") issued");
        } catch (Throwable t) {
            XposedBridge.log("RingerHider v2.2 [cmd]: killProcess failed: " + t);
        }
    }

    /** root 读文本文件（冷加载 corner_prefs.xml 用）；失败返回 null */
    public static String readTextFileAsRoot(String path) {
        StringBuilder sb = new StringBuilder();
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", "cat " + path});
            java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.getInputStream()));
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
            p.waitFor();
            if (sb.length() > 0) {
                return sb.toString();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
