package com.ringerhider;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import de.robv.android.xposed.XposedBridge;

/**
 * 模块配置的跨进程通道（hook 端，运行于系统界面进程）。
 *
 * v2.2 重写（v2.0/v2.1 两条链路都没生效的根因）：
 *  XSharedPreferences 在新版 LSPosed 默认失效；直读模块私有目录 XML 又被
 *  SELinux 拒绝（系统界面进程无权访问应用 /data/data）。改用「运行时广播」：
 *  设置页(普通应用进程)发广播 -> 本接收器(系统界面进程)收到后更新内存配置。
 *  广播方向是 应用 -> 系统，系统界面是特权进程，SELinux 允许。
 *
 * v2.3 修复：钩 Application.onCreate 后注册（修复注册时机）。
 * v2.5 新增：收到配置广播后调 QsCornerHook.notifyChanged()，手动触发 vivo
 *  官方圆角通知链（onSystemFilletChanged 逐个广播），让全量磁贴实时重读新圆角——
 *  拖完滑杆松手即生效，不再需要重启或重新下拉控制中心。
 * v2.6：圆角只管控制中心磁贴——键表收窄为 tileEnabled/tileRadius，
 *  xl/icon/volume/notif 四组键不再下发（hook 端也已不读）。
 *
 * 协议：
 *  action = "com.ringerhider.ACTION_CORNER_PREFS"
 *  extras: 所有键值（boolean 用 putBoolean，int 用 putInt）
 *
 * 另支持「命令通道」（设置页请求重启系统界面 / 软重启）：
 *  action = "com.ringerhider.ACTION_COMMAND"
 *  extra "cmd" = "restart_systemui" | "soft_reboot"
 */
public final class CornerPrefs {

    public static final String ACTION_PREFS = "com.ringerhider.ACTION_CORNER_PREFS";
    public static final String ACTION_COMMAND = "com.ringerhider.ACTION_COMMAND";
    public static final String CMD_RESTART_SYSTEMUI = "restart_systemui";
    public static final String CMD_SOFT_REBOOT = "soft_reboot";

    /** 本地持久化文件名（设置页写入；hook 端只走广播，不读文件） */
    public static final String PREFS_NAME = "corner_prefs";

    public static final String[] BOOL_KEYS = {
            "tileEnabled", "ringerEnabled",
    };
    public static final String[] INT_KEYS = {
            "tileRadius",
    };

    public static class Item {
        public final boolean enabled;
        public final int radiusDp;

        Item(boolean enabled, int radiusDp) {
            this.enabled = enabled;
            this.radiusDp = radiusDp;
        }
    }

    /** 内存中的最新配置（广播刷新；初始值为空 = 全部走系统默认行为） */
    private static final AtomicReference<Map<String, Object>> sPrefs =
            new AtomicReference<>(new HashMap<String, Object>());

    private static volatile boolean sRegistered = false;

    /**
     * 在系统界面进程注册广播接收器。
     * v2.3 修复（v2.0~v2.2 全部失效的根因）：handleLoadPackage 时 Application 尚未创建，
     * currentApplication() 返回 null，旧代码静默返回导致接收器从未注册。
     * 现改由 MainHook 钩 Application.onCreate 后传入真实 context 调用。
     */
    public static synchronized void registerReceiver(Context context) {
        if (sRegistered) {
            return;
        }
        if (context == null) {
            XposedBridge.log("RingerHider v3.3 [prefs]: registerReceiver skipped: context is null");
            return;
        }
        try {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    String action = intent.getAction();
                    if (ACTION_PREFS.equals(action)) {
                        Map<String, Object> m = new HashMap<>();
                        for (String k : BOOL_KEYS) {
                            if (intent.hasExtra(k)) {
                                m.put(k, intent.getBooleanExtra(k, false));
                            }
                        }
                        for (String k : INT_KEYS) {
                            if (intent.hasExtra(k)) {
                                m.put(k, intent.getIntExtra(k, 0));
                            }
                        }
                        sPrefs.set(m);
                        XposedBridge.log("RingerHider v3.3 [prefs]: received " + m.size()
                                + " entries via broadcast");
                        // v2.5：触发 vivo 官方圆角通知链——全量磁贴实时重读新配置
                        try {
                            QsCornerHook.notifyChanged();
                        } catch (Throwable t) {
                            XposedBridge.log("RingerHider v3.3 [prefs]: notifyChanged failed: " + t);
                        }
                    } else if (ACTION_COMMAND.equals(action)) {
                        String cmd = intent.getStringExtra("cmd");
                        CommandRunner.run(ctx, cmd);
                    }
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(ACTION_PREFS);
            filter.addAction(ACTION_COMMAND);
            // API 33+ 必须声明 RECEIVER_EXPORTED（跨应用广播），否则 SecurityException
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                try {
                    context.registerReceiver(receiver, filter, 2 /* Context.RECEIVER_EXPORTED */);
                } catch (Throwable t) {
                    context.registerReceiver(receiver, filter);
                }
            } else {
                context.registerReceiver(receiver, filter);
            }
            sRegistered = true;
            XposedBridge.log("RingerHider v3.3 [prefs]: broadcast receiver registered ("
                    + context.getPackageName() + ")");
        } catch (Throwable t) {
            XposedBridge.log("RingerHider v3.3 [prefs]: registerReceiver failed: " + t);
        }
    }

    // ---------------------------------------------------------- 各功能取值

    /** 音量条响铃/静音按钮隐藏开关：默认开（v1.3 行为），配置读不到也默认开 */
    public static boolean ringerEnabled() {
        Map<String, Object> c = sPrefs.get();
        Object v = c.get("ringerEnabled");
        return v == null || Boolean.TRUE.equals(v);
    }

    private static Item item(String eKey, String rKey) {
        Map<String, Object> c = sPrefs.get();
        if (!Boolean.TRUE.equals(c.get(eKey))) {
            return null; // 未启用 -> 走系统原值
        }
        Object r = c.get(rKey);
        int dp = (r instanceof Integer) ? (Integer) r : 0;
        return new Item(true, dp);
    }

    public static Item tile() {
        return item("tileEnabled", "tileRadius");
    }
}
