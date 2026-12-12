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
    public static final String ACTION_DEBUG_DUMP = "com.ringerhider.ACTION_DEBUG_DUMP";
    public static final String CMD_RESTART_SYSTEMUI = "restart_systemui";
    public static final String CMD_SOFT_REBOOT = "soft_reboot";

    /** 本地持久化文件名（设置页写入；hook 端只走广播，不读文件） */
    public static final String PREFS_NAME = "corner_prefs";

    public static final String[] BOOL_KEYS = {
            "tileEnabled", "ringerEnabled", "timeShadowEnabled",
            "gestureEnabled", "tsDock", "tsFolder", "tsWidget", "tsHiboard",
            "diagEnabled", // v3.13 diag switch (default OFF)
    };
    public static final String[] INT_KEYS = {
            "tileRadius",
            "tileScale",
    };

    /** v3.9：默认开启的布尔键（设置页广播兜底与 hook 端取值共用） */
    public static final String[] DEFAULT_TRUE_KEYS = {
            "ringerEnabled", "timeShadowEnabled",
            "gestureEnabled", "tsDock", "tsFolder", "tsWidget", "tsHiboard",
    };

    /** v3.9：命令通道新增 —— 重启系统桌面（光影/文件夹功能更新后生效用） */
    public static final String CMD_RESTART_LAUNCHER = "restart_launcher";

    /** v3.9.2：重启负一屏（智慧桌面）——热一屏光影细类生效用（进程重启即冷加载新配置+新代码） */
    public static final String CMD_RESTART_HIBOARD = "restart_hiboard";

    public static class Item {
        public final boolean enabled;
        public final int radiusDp;

        Item(boolean enabled, int radiusDp) {
            this.enabled = enabled;
            this.radiusDp = radiusDp;
        }
    }

    /** 内存中的最新配置（广播刷新；初始值为空 = 全部走系统默认行为） */
    static final AtomicReference<Map<String, Object>> sPrefs =
            new AtomicReference<>(new HashMap<String, Object>());

    private static volatile boolean sRegistered = false;

    /** 冷加载成功标志（回调注册完成后据此补触发 notifyChanged） */
    static volatile boolean sColdLoaded = false;

    /** v3.7.1：配置已成功加载标志（attach/onCreate/懒加载三路共用去重） */
    private static volatile boolean sLoaded = false;

    /**
     * v3.7.1 懒加载兜底：取值钩子首次触发时若配置仍为空（注册点钩子全部被
     * AOT 内联绕过等极端场景），此刻 Application 必然已存在，即时补注册 + 冷加载。
     * 加载成功后补触发 notifyChanged 刷新已存在的磁贴。
     */
    static void ensureLoaded() {
        if (sLoaded) {
            return;
        }
        try {
            Context app = android.app.AndroidAppHelper.currentApplication();
            if (app == null) {
                return;
            }
            registerReceiver(app);
            loadPersisted(app);
            if (sLoaded) {
                XposedBridge.log("RingerHider [prefs]: lazy-loaded on first getter call");
                QsCornerHook.notifyChanged();
            }
        } catch (Throwable ignored) {
        }
    }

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
                        // v3.5 防御：空广播（系统噪声/其他模块）不清空配置——
                        // 否则会覆盖冷加载恢复的配置（真机实证：冷加载后被空广播清空）
                        if (!m.isEmpty()) {
                            Map<String, Object> old = sPrefs.get();
                            sPrefs.set(m);
                            XposedBridge.log("RingerHider v3.3 [prefs]: received " + m.size()
                                    + " entries via broadcast");
                            // v3.9.2：光影开关/细类变更 —— launcher 进程即时刷新
                            // （遍历窗口视图，对目标载体反向调用 Timeline 启停，即时增删光影）
                            DiagLogger.syncFromPrefs(); // v3.13 sync diag switch
                            if (DiagLogger.isEnabled()) {
                                DiagLogger.log("prefs", "broadcast received: " + m.size()
                                        + " entries, master=" + m.get("timeShadowEnabled")
                                        + ", gesture=" + m.get("gestureEnabled"));
                            }
                            if (boolChanged(old, m, "timeShadowEnabled", "tsDock",
                                    "tsFolder", "tsWidget")) {
                                try {
                                    LauncherHook.onShadowConfigChanged();
                                } catch (Throwable t) {
                                    XposedBridge.log("RingerHider [prefs]: shadow refresh failed: " + t);
                                }
                            }
                            // v2.5：触发 vivo 官方圆角通知链——全量磁贴实时重读新配置
                            try {
                                QsCornerHook.notifyChanged();
                            } catch (Throwable t) {
                                XposedBridge.log("RingerHider v3.3 [prefs]: notifyChanged failed: " + t);
                            }
                            // v3.16：tileScale 变更时重遍历磁贴大小
                            try {
                                QsCornerHook.refreshTileSize();
                            } catch (Throwable t) {
                                XposedBridge.log("RingerHider v3.16 [prefs]: refreshTileSize failed: " + t);
                            }
                        } else {
                            XposedBridge.log("RingerHider v3.3 [prefs]: empty broadcast ignored "
                                    + "(keep existing config)");
                        }
                    } else if (ACTION_COMMAND.equals(action)) {
                        String cmd = intent.getStringExtra("cmd");
                        CommandRunner.run(ctx, cmd);
                    } else if (ACTION_DEBUG_DUMP.equals(action)) {
                        // 调试：遍历桌面容器子树（时间光影移植验证用）
                        try {
                            Class<?> wmgClass = Class.forName("android.view.WindowManagerGlobal");
                            Object wmg = wmgClass.getMethod("getInstance").invoke(null);
                            java.lang.reflect.Field viewsField = wmgClass.getDeclaredField("mViews");
                            viewsField.setAccessible(true);
                            Object views = viewsField.get(wmg);
                            if (views instanceof java.util.List) {
                                for (Object v : (java.util.List<?>) views) {
                                    if (v instanceof android.view.View) {
                                        com.ringerhider.LauncherHook.dumpContainers((android.view.View) v);
                                    }
                                }
                            }
                        } catch (Throwable t) {
                            XposedBridge.log("RingerHider [debug]: dump failed: " + t);
                        }
                    }
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(ACTION_PREFS);
            filter.addAction(ACTION_COMMAND);
            filter.addAction(ACTION_DEBUG_DUMP);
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

    // ---------------------------------------------------------- 冷启动兜底

    /**
     * 从模块 SharedPreferences 冷加载配置（进程重启后内存配置丢失的兜底）。
     *
     * v3.5 修复：系统界面进程被其他模块 hook 重启 / 软重启后，内存中的 sPrefs
     * 被重置为空 Map → 圆角/音量/时间光影配置全部丢失 → 看起来「失效」。
     * 用户需重新打开设置页（重发广播）才恢复。此处读模块持久化的 corner_prefs
     * 主动恢复配置。
     *
     * 通道演进：XSharedPreferences 在新版 LSPosed 失效（读到全默认值，真机实证）
     * → root cat 被 SELinux 拒（system_app 不能 exec su）→ ContentProvider
     * （模块 App 进程持有 prefs，hook 端跨进程查询）。
     */
    public static void loadPersisted(android.content.Context ctx) {
        if (sLoaded) {
            return;
        }
        if (ctx == null) {
            XposedBridge.log("RingerHider [prefs]: cold-load: context is null");
            return;
        }
        try {
            android.database.Cursor cursor = ctx.getContentResolver().query(
                    PrefsProvider.URI, null, null, null, null);
            if (cursor == null) {
                XposedBridge.log("RingerHider [prefs]: cold-load: provider query returned null");
                return;
            }
            Map<String, Object> m = new HashMap<String, Object>();
            try {
                int keyIdx = cursor.getColumnIndex("key");
                int valIdx = cursor.getColumnIndex("value");
                while (cursor.moveToNext()) {
                    String key = cursor.getString(keyIdx);
                    String val = cursor.getString(valIdx);
                    if (key == null || val == null) {
                        continue;
                    }
                    boolean handled = false;
                    for (String bk : BOOL_KEYS) {
                        if (bk.equals(key)) {
                            m.put(key, Boolean.valueOf("true".equals(val)));
                            handled = true;
                            break;
                        }
                    }
                    if (handled) {
                        continue;
                    }
                    if ("tileRadius".equals(key)) {
                        try {
                            m.put(key, Integer.parseInt(val));
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    if ("tileScale".equals(key)) {
                        try {
                            m.put(key, Integer.parseInt(val));
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            } finally {
                cursor.close();
            }
            sPrefs.set(m);
            sLoaded = true;
            sColdLoaded = true;
            DiagLogger.syncFromPrefs(); // v3.13 sync on cold load
            XposedBridge.log("RingerHider [prefs]: cold-loaded " + m.size()
                    + " entries via ContentProvider");
        } catch (Throwable t) {
            XposedBridge.log("RingerHider [prefs]: cold-load failed: " + t);
        }
    }

    // ---------------------------------------------------------- 各功能取值

    /** 音量条响铃/静音按钮隐藏开关：默认开（v1.3 行为），配置读不到也默认开 */
    public static boolean ringerEnabled() {
        Map<String, Object> c = sPrefs.get();
        Object v = c.get("ringerEnabled");
        return v == null || Boolean.TRUE.equals(v);
    }

    /** 桌面时间光影仅图标生效开关：默认开（v3.5 行为），配置读不到也默认开 */
    public static boolean timeShadowEnabled() {
        Map<String, Object> c = sPrefs.get();
        Object v = c.get("timeShadowEnabled");
        return v == null || Boolean.TRUE.equals(v);
    }

    /** v3.9：文件夹不自动关闭（熄屏保文件夹）总开关，默认开 */
    public static boolean gestureEnabled() {
        Map<String, Object> c = sPrefs.get();
        Object v = c.get("gestureEnabled");
        return v == null || Boolean.TRUE.equals(v);
    }

    /** v3.9：时间光影细类 —— dock 栏（含搜索胶囊），默认开 */
    public static boolean tsDock() {
        Map<String, Object> c = sPrefs.get();
        Object v = c.get("tsDock");
        return v == null || Boolean.TRUE.equals(v);
    }

    /** v3.9：时间光影细类 —— 文件夹，默认开 */
    public static boolean tsFolder() {
        Map<String, Object> c = sPrefs.get();
        Object v = c.get("tsFolder");
        return v == null || Boolean.TRUE.equals(v);
    }

    /** v3.9：时间光影细类 —— 桌面小组件，默认开 */
    public static boolean tsWidget() {
        Map<String, Object> c = sPrefs.get();
        Object v = c.get("tsWidget");
        return v == null || Boolean.TRUE.equals(v);
    }

    /** v3.9：时间光影细类 —— 负一屏（智慧桌面），默认开 */
    public static boolean tsHiboard() {
        Map<String, Object> c = sPrefs.get();
        Object v = c.get("tsHiboard");
        return v == null || Boolean.TRUE.equals(v);
    }

    /** v3.9：指定键的默认值（设置页广播兜底用） */
    /** v3.13 diag log switch: default OFF */
    public static boolean diagEnabled() {
        Map<String, Object> c = sPrefs.get();
        Object v = c.get("diagEnabled");
        return Boolean.TRUE.equals(v);
    }

    /** v3.15 tile scale (100=original) */
    public static float tileScale() {
        Map<String, Object> c = sPrefs.get();
        Object v = c.get("tileScale");
        if (v instanceof Integer) {
            return ((Integer) v) / 100f;
        }
        return 1f;
    }

    public static boolean defaultValueOf(String key) {
        for (String k : DEFAULT_TRUE_KEYS) {
            if (k.equals(key)) {
                return true;
            }
        }
        return false;
    }

    /** v3.9.2：新旧配置中任一指定布尔键取值是否变化（光影热刷新触发判定） */
    private static boolean boolChanged(Map<String, Object> old, Map<String, Object> cur,
                                       String... keys) {
        for (String k : keys) {
            Object a = old == null ? null : old.get(k);
            Object b = cur.get(k);
            if (a == null ? b != null : !a.equals(b)) {
                return true;
            }
        }
        return false;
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
