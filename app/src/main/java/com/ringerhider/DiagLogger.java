package com.ringerhider;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 诊断日志（v3.13.7）：可选功能，默认关闭。
 *
 * 零开销设计：
 *  - 关闭期间 log() 只做一次 volatile 布尔读 + return，无任何文件 I/O、无字符串拼接；
 *  - 开关状态由 CornerPrefs 广播/冷加载到达时同步（syncFromPrefs），进程内静态 volatile。
 *
 * 路径解析（v3.13.7 修复）：主路径 /sdcard/RingerHider/logs（存储根目录，用户要求）；
 *  探测写失败（scoped storage 拒写普通应用域，SecurityException 实证）时回退应用专属
 *  外部目录 /sdcard/Android/data/com.ringerhider/files/RingerHider/logs（免权限可写）。
 * 解析独立 try-catch，失败原因经 XposedBridge 留痕。
 */
public final class DiagLogger {

    private static final String LOG_NAME = "rh_diag.log";
    private static final long MAX_SIZE = 2 * 1024 * 1024;

    private static volatile boolean sEnabled = false;
    private static String sLogPath;
    private static android.content.Context sCtx;

    private DiagLogger() {
    }

    /** 初始化（MainHook 进程启动钩调用，持有 app context） */
    public static void init(android.content.Context ctx) {
        sCtx = ctx;
    }

    /** 开关状态同步（CornerPrefs 冷加载/广播到达时调用） */
    public static void syncFromPrefs() {
        sEnabled = CornerPrefs.diagEnabled();
    }

    /** 当前是否开启 */
    public static boolean isEnabled() {
        return sEnabled;
    }

    /**
     * 诊断留痕。关闭期间：一次 volatile 读即返回，零额外开销。
     */
    public static void log(String tag, String msg) {
        if (!sEnabled) {
            return;
        }
        try {
            if (sLogPath == null) {
                sLogPath = resolvePath();
                if (sLogPath == null) {
                    return;
                }
            }
            File f = new File(sLogPath);
            if (f.exists() && f.length() > MAX_SIZE) {
                    File old = new File(sLogPath + ".1");
                    if (old.exists()) {
                        old.delete();
                    }
                    f.renameTo(old);
                }
            String ts = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
                    .format(new Date());
            String line = ts + " [" + tag + "] " + msg + "\n";
            FileOutputStream fos = new FileOutputStream(sLogPath, true);
            fos.write(line.getBytes("UTF-8"));
            fos.close();
        } catch (Throwable t) {
            // 诊断日志自身失败不影响任何功能
        }
    }

    /** 解析可写路径：主路径（存储根目录）→ 回退（应用专属外部目录）。失败返回 null。 */
    private static String resolvePath() {
        // 主路径：/sdcard/RingerHider/logs
        try {
            File base = android.os.Environment.getExternalStorageDirectory();
            File dir = new File(base, "RingerHider/logs");
            if (!dir.exists()) {
                dir.mkdirs();
            }
            File probe = new File(dir, ".probe");
            if (probe.createNewFile() && probe.delete()) {
                de.robv.android.xposed.XposedBridge.log("RingerHider [diag]: path="
                        + dir.getAbsolutePath());
                return new File(dir, LOG_NAME).getAbsolutePath();
            }
        } catch (Throwable t) {
            de.robv.android.xposed.XposedBridge.log("RingerHider [diag]: primary path failed: " + t);
        }
        // 回退：应用专属外部目录（免存储权限）
        try {
            if (sCtx != null) {
                File ext = sCtx.getExternalFilesDir(null);
                File dir2 = new File(ext, "RingerHider/logs");
                dir2.mkdirs();
                File probe2 = new File(dir2, ".probe");
                if (probe2.createNewFile() && probe2.delete()) {
                    de.robv.android.xposed.XposedBridge.log("RingerHider [diag]: path(fallback)="
                            + dir2.getAbsolutePath());
                    return new File(dir2, LOG_NAME).getAbsolutePath();
                }
            }
        } catch (Throwable t) {
            de.robv.android.xposed.XposedBridge.log("RingerHider [diag]: fallback path failed: " + t);
        }
        de.robv.android.xposed.XposedBridge.log("RingerHider [diag]: no writable path");
        return null;
    }
}
