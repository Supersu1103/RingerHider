package com.ringerhider;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 文件日志采集（v3.7 调试版）。
 *
 * 用于系统界面 17.0.9.51 圆角失效排查：LSPosed logcat 被系统过滤不可靠，
 * 关键 hook 事件（QS 接口捕获 / 取值拦截 / 回调注册 / 通知链）双写——
 * logcat + 文件（root 可 cat /data/user/0/com.ringerhider/files/）。
 *
 * 日志文件：rh_debug.log（5MB 轮转）
 */
public final class FileLogger {

    private static final String LOG_NAME = "rh_debug.log";
    private static final int MAX_SIZE = 5 * 1024 * 1024;

    private static volatile Context sCtx;

    public static void init(Context ctx) {
        if (ctx == null) {
            return;
        }
        // v3.7.1：插件进程实证 Application.onCreate 期间 getApplicationContext()
        // 可能 NPE（ContextWrapper.mBase 尚为 null）——降级用传入 ctx 本身。
        Context app = null;
        try {
            app = ctx.getApplicationContext();
        } catch (Throwable ignored) {
        }
        sCtx = (app != null) ? app : ctx;
    }

    /** 双写：logcat + 文件 */
    public static void log(String msg) {
        de.robv.android.xposed.XposedBridge.log(msg);
        writeFile(msg);
    }

    private static void writeFile(String msg) {
        Context c = sCtx;
        if (c == null) {
            return;
        }
        try {
            File dir = c.getFilesDir();
            if (dir == null) {
                return;
            }
            File f = new File(dir, LOG_NAME);
            if (f.exists() && f.length() > MAX_SIZE) {
                // v3.7.1：实现轮转（旧版此处为空块，日志会无限增长）
                File old = new File(dir, LOG_NAME + ".1");
                if (old.exists()) {
                    old.delete();
                }
                f.renameTo(old);
            }
            String ts = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
                    .format(new Date());
            FileOutputStream fos = new FileOutputStream(f, true);
            fos.write((ts + " " + msg + "\n").getBytes("UTF-8"));
            fos.close();
        } catch (Throwable ignored) {
        }
    }
}
