package com.ringerhider;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.animation.ArgbEvaluator;

/**
 * RingerHider 设置页（v3.9 · iOS 26 液态玻璃风格重做）。
 *
 * 布局结构（开关分类）：
 *   系统界面 ─ 静音按钮隐藏 / 控制中心磁贴圆角（滑杆 + 四档预设）
 *   系统桌面 ─ 时间光影仅图标生效（细类：dock 栏 / 文件夹 / 桌面小组件 / 负一屏小组件）
 *              文件夹不自动关闭（熄屏保持打开）
 *   维护    ─ 重启系统界面 / 重启系统桌面
 *
 * v3.9 关键修复：pushPrefs 补发 com.vivo.hiboard（负一屏）与 com.vivo.systemuiplugin
 *  两个进程 —— 旧版漏发导致时间光影开关在负一屏永不生效；负一屏钩子安装也不再检查
 *  开关状态，改为运行时实时判定，彻底热生效。
 *
 * 配置协议：全部布尔键（v3.9 新增 gestureEnabled / tsDock / tsFolder / tsWidget /
 *  tsHiboard）经 ACTION_PREFS 定向广播到四个宿主进程，hook 端 CornerPrefs 接收即生效。
 */
public class CornerSettingsActivity extends Activity {

    /** vivo 官方四档磁贴圆角（getTileClipRadiusValue 的 4 档参考值，单位 dp） */
    private static final String[] PRESET_NAMES = {"硬朗", "默认", "圆润", "柔滑"};
    private static final int[] PRESET_VALUES = {6, 18, 25, 31};

    /** 配置下发目标进程（v3.9：补 hiboard / systemuiplugin） */
    private static final String[] TARGET_PKGS = {
            "com.android.systemui", "com.vivo.systemuiplugin",
            "com.bbk.launcher2", "com.vivo.hiboard",
    };

    // ---------------------------------------------------------------- iOS 26 配色
    private static final int C_BG = 0xFFF4F3F8; // v3.15.5：冷调淡紫灰        // iOS systemGroupedBackground
    private static final int C_CARD = 0xFFFFFFFF;      // 卡片
    private static final int C_TITLE = 0xFF000000;     // 行标题
    private static final int C_TEXT2 = 0xFF6D6D72;     // iOS secondaryLabel
    private static final int C_LINE = 0xFFE5E5EA;      // iOS separator
    private static final int C_GREEN = 0xFF34C759;     // iOS 开关绿
    private static final int C_BLUE = 0xFF007AFF;      // iOS tint 蓝
    private static final int C_SEG_BG = 0xFFE9E9EE;    // segmented 容器
    private static final int C_CHIP_TEXT = 0xFF3C3C43; // segmented 未选中文字

    private SharedPreferences mPrefs;
    private final TextView[] mChips = new TextView[PRESET_VALUES.length];
    private final View[] mChipCells = new View[PRESET_VALUES.length];
    private TextView mCurrentState;
    private SeekBar mRadiusBar;
    private TextView mRadiusValue;
    private long mLastLivePush;

    // 开关展开面板（开 = 可见）
    private LinearLayout mTilePanel;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mPrefs = getSharedPreferences(CornerPrefs.PREFS_NAME, Context.MODE_PRIVATE);

        getWindow().setBackgroundDrawable(new ColorDrawable(C_BG));
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                        | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);

        final int padH = dp(16);
        final int padT = dp(8);
        final int padB = dp(28);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false); // v3.9.3：隐藏右侧原生滚动条（用户要求）
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setBackgroundColor(C_BG);
        scroll.setClipToPadding(false);
        scroll.setPadding(padH, padT, padH, padB);
        scroll.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                v.setPadding(padH, padT + insets.getSystemWindowInsetTop(),
                        padH, padB + insets.getSystemWindowInsetBottom());
                return insets;
            }
        });

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---------------------------------------------------------------- 顶部小标题（旧版比例：紧凑）
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.setPadding(dp(20), dp(18), dp(20), dp(16));
        GradientDrawable heroBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFFFFFFFF, 0xFFE8F1FF, 0xFFF1EDFC});
        heroBg.setCornerRadius(dp(18));
        hero.setBackground(heroBg);
        
        content.addView(hero, cardLp());

        TextView title = new TextView(this);
        title.setText("RingerHider");
        title.setTextSize(22);
        title.setTextColor(C_TITLE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        hero.addView(title, matchWrap());

        TextView subtitle = new TextView(this);
        subtitle.setText("OriginOS 7 深度定制 · v3.16.0");
        subtitle.setTextSize(11);
        subtitle.setTextColor(C_TEXT2);
        subtitle.setGravity(Gravity.CENTER);
        subtitle.setPadding(0, dp(2), 0, dp(0));
        hero.addView(subtitle, matchWrap());

        // ================================================================ 分组：系统界面
        content.addView(sectionLabel("系统界面"));

        LinearLayout cardSysUi = card();
        switchRow(cardSysUi, "静音按钮隐藏",
                "音量条下方的响铃/静音切换按钮不显示，关闭立即还原。",
                "ringerEnabled");
        divider(cardSysUi); // v3.15.5：两开关行之间补分隔线
        switchRow(cardSysUi, "控制中心磁贴圆角",
                "接管快捷开关磁贴的边角半径，图标、音量面板等保持默认。",
                "tileEnabled");
        // v3.15.5：圆角调节内容并入本卡片（与上方开关连为一体），分隔线区隔
        divider(cardSysUi);

        // ---- 磁贴圆角展开面板（tileEnabled 开时显示，旧版内嵌比例）
        mTilePanel = new LinearLayout(this);
        mTilePanel.setOrientation(LinearLayout.VERTICAL);
        mTilePanel.setPadding(dp(14), dp(6), dp(14), dp(16)); // v3.15.5：与开关行对齐的 20dp 缩进 + 垂直呼吸位

        LinearLayout sliderHead = new LinearLayout(this);
        sliderHead.setOrientation(LinearLayout.HORIZONTAL);
        sliderHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView sliderLabel = new TextView(this);
        sliderLabel.setText("自定义控制中心圆角");
        sliderLabel.setTextSize(13);
        sliderLabel.setTextColor(C_TITLE);
        sliderHead.addView(sliderLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        mRadiusValue = new TextView(this);
        mRadiusValue.setTextSize(14);
        mRadiusValue.setTypeface(Typeface.DEFAULT_BOLD);
        mRadiusValue.setTextColor(C_BLUE);
        sliderHead.addView(mRadiusValue, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sliderHead.setPadding(0, 0, 0, dp(6)); // v3.15.5.1：滑杆与标题拉开间距
        mTilePanel.addView(sliderHead, matchWrap());

        mRadiusBar = new SeekBar(this);
        mRadiusBar.setMax(70);
        mRadiusBar.setProgressTintList(ColorStateList.valueOf(C_BLUE));
        // v3.15.5.1：轨道加深为 iOS 标准灰（原 #E0E0E6 在白卡上对比度过低，与背板融为一体）
        mRadiusBar.setProgressBackgroundTintList(ColorStateList.valueOf(0xFFD1D1D6));
        mRadiusBar.setThumbTintList(ColorStateList.valueOf(C_BLUE)); // 蓝色圆点，与轨道两端清晰区分
        mRadiusBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) {
                    return;
                }
                mPrefs.edit().putBoolean("tileEnabled", true).putInt("tileRadius", progress).apply();
                mRadiusValue.setText(progress + "dp");
                mCurrentState.setText("当前生效 · 自定义 " + progress + "dp");
                pushPrefsThrottled();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                mPrefs.edit().putBoolean("tileEnabled", true)
                        .putInt("tileRadius", seekBar.getProgress()).apply();
                pushPrefs();
                refreshActiveState();
            }
        });
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.topMargin = dp(6); // v3.15.5：滑杆与上方标题拉开
        mTilePanel.addView(mRadiusBar, barLp);

        // ---- v3.15.5：磁贴大小滑杆（圆角下方）----
        LinearLayout tileSizeHead = new LinearLayout(this);
        tileSizeHead.setOrientation(LinearLayout.HORIZONTAL);
        tileSizeHead.setGravity(Gravity.CENTER_VERTICAL);
        tileSizeHead.setPadding(0, dp(10), 0, dp(2));
        TextView tileSizeLabel = new TextView(this);
        tileSizeLabel.setText("自定义磁贴大小（实验性功能可能影响布局）");
        tileSizeLabel.setTextSize(13);
        tileSizeLabel.setTextColor(C_TITLE);
        tileSizeHead.addView(tileSizeLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        final TextView tileSizeValue = new TextView(this);
        tileSizeValue.setTextSize(14);
        tileSizeValue.setTypeface(Typeface.DEFAULT_BOLD);
        tileSizeValue.setTextColor(C_BLUE);
        tileSizeValue.setText(mPrefs.getInt("tileScale", 100) + "%");
        tileSizeHead.addView(tileSizeValue, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        mTilePanel.addView(tileSizeHead, matchWrap());

        SeekBar tileSizeBar = new SeekBar(this);
        tileSizeBar.setMax(20); // 100~120, offset 100
        tileSizeBar.setProgress(mPrefs.getInt("tileScale", 100) - 100);
        tileSizeBar.setProgressTintList(ColorStateList.valueOf(C_BLUE));
        tileSizeBar.setProgressBackgroundTintList(ColorStateList.valueOf(0xFFD1D1D6));
        tileSizeBar.setThumbTintList(ColorStateList.valueOf(C_BLUE));
        tileSizeBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) {
                    return;
                }
                int scale = progress + 100; // 100~120
                mPrefs.edit().putInt("tileScale", scale).apply();
                tileSizeValue.setText(scale + "%");
                pushPrefsThrottled();
            }
            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                pushPrefs();
                toast("该功能应用后需要重启系统界面生效");
            }
        });
        LinearLayout.LayoutParams tileSizeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tileSizeLp.topMargin = dp(4);
        mTilePanel.addView(tileSizeBar, tileSizeLp);

        // ---- iOS segmented 四档预设
        TextView presetLabel = new TextView(this);
        presetLabel.setText("快速预设");
        presetLabel.setTextSize(11);
        presetLabel.setTextColor(C_TEXT2);
        presetLabel.setPadding(0, dp(12), 0, dp(6)); // v3.15.5：滑杆与快速预设拉开
        mTilePanel.addView(presetLabel, matchWrap());

        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable segBg = new GradientDrawable();
        segBg.setColor(C_SEG_BG);
        segBg.setCornerRadius(dp(12));
        seg.setBackground(segBg);
        seg.setPadding(dp(2), dp(2), dp(2), dp(2));
        for (int i = 0; i < PRESET_VALUES.length; i++) {
            final int idx = i;
            TextView chip = new TextView(this);
            chip.setTextSize(13);
            chip.setGravity(Gravity.CENTER);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    applyPreset(idx);
                }
            });
            mChips[i] = chip;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
            lp.setMargins(dp(2), 0, dp(2), 0);
            seg.addView(chip, lp);
            mChipCells[i] = chip;
        }
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(30));
        mTilePanel.addView(seg, segLp);

        mCurrentState = new TextView(this);
        mCurrentState.setTextSize(11);
        mCurrentState.setTypeface(Typeface.DEFAULT_BOLD);
        mCurrentState.setTextColor(C_BLUE);
        mCurrentState.setGravity(Gravity.CENTER);
        mCurrentState.setPadding(0, dp(8), 0, 0);
        mTilePanel.addView(mCurrentState, matchWrap());

        cardSysUi.addView(mTilePanel, matchWrap());
        content.addView(cardSysUi, cardLp());

        // ================================================================ 分组：系统桌面
        content.addView(sectionLabel("系统桌面"));

        LinearLayout cardDesk = card();

        IoSwitch tsSwitch = switchRow(cardDesk, "时间光影仅图标生效",
                "去除 dock / 文件夹 / 小组件上随时段变化的光影，图标本体保留。多数载体即时生效，个别约 1 分钟内自然校正（完全即时可点下方「重启系统桌面」）。",
                "timeShadowEnabled");

        // ---- v3.15.5：dock / 文件夹 / 桌面小组件三个细类已并入时间光影总开关；
        //  负一屏小组件 hook 智慧桌面（com.vivo.hiboard）作用域，与桌面本体不同进程，
        //  单独成行，紧跟时间光影开关（独立控制，不随总开关显隐） ----
        divider(cardDesk); // v3.15.5：总开关与负一屏子行之间补分隔线
        subRow(cardDesk, "去除负一屏小组件时间光影效果",
                "tsHiboard",
                "去除负一屏（智慧桌面）小组件上随时段变化的光影，仅桌面图标保留。");

        divider(cardDesk);
        switchRow(cardDesk, "文件夹不自动关闭",
                "应用在文件夹内上滑时回桌面时，文件夹不会再跟随系统自动关闭。",
                "gestureEnabled");
        content.addView(cardDesk, cardLp());

        // ================================================================ 分组：日志诊断（v3.15.5，默认关闭）
        content.addView(sectionLabel("日志诊断"));

        LinearLayout cardDiag = card();
        switchRow(cardDiag, "诊断日志输出",
                "输出模块运行时发生的关键性事件留痕供排查（默认关闭不会占用任何资源）。",
                "diagEnabled");
        content.addView(cardDiag, cardLp());

        // ================================================================ 分组：维护
        content.addView(sectionLabel("维护"));

        LinearLayout cardMaint = card();
        actionRow(cardMaint, "重启系统界面", CornerPrefs.CMD_RESTART_SYSTEMUI,
                "状态栏 / 控制中心 / 音量条改动后生效");
        divider(cardMaint);
        actionRow(cardMaint, "重启系统桌面", CornerPrefs.CMD_RESTART_LAUNCHER,
                "光影 / 文件夹功能改动后生效");
        content.addView(cardMaint, cardLp());

        // ================================================================ 底部
        TextView foot = new TextView(this);
        foot.setText("开关即时生效；光影类开关关闭后，光影将在下一个时间刻度自然恢复。\n更新模块后重启对应进程加载新 Hook。");
        foot.setTextSize(12);
        foot.setTextColor(C_TEXT2);
        foot.setGravity(Gravity.CENTER);
        foot.setLineSpacing(dp(3), 1f);
        foot.setPadding(dp(4), dp(6), dp(4), 0);
        content.addView(foot, matchWrap());

        TextView author = new TextView(this);
        author.setText("开发者：酷安@Supersu 丶清歌");
        author.setTextSize(13);
        author.setTypeface(Typeface.DEFAULT_BOLD);
        author.setTextColor(C_BLUE);
        author.setGravity(Gravity.CENTER);
        author.setPadding(dp(10), dp(14), dp(10), dp(4));
        author.setPaintFlags(author.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
        GradientDrawable authorBg = new GradientDrawable();
        authorBg.setColor(Color.TRANSPARENT);
        authorBg.setCornerRadius(dp(8));
        author.setBackground(new RippleDrawable(
                ColorStateList.valueOf(0x33007AFF), authorBg, null));
        startBreathingEffect(author);
        author.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://www.coolapk.com/u/704982")));
                } catch (Throwable t) {
                    toast("未找到可打开链接的应用");
                }
            }
        });
        content.addView(author, matchWrap());

        setContentView(scroll);
        refreshActiveState();
        syncTilePanelVisibility();
    }

    // ---------------------------------------------------------------- 预设应用

    private void applyPreset(int idx) {
        mPrefs.edit()
                .putBoolean("tileEnabled", true)
                .putInt("tileRadius", PRESET_VALUES[idx])
                .apply();
        if (mRadiusBar != null) {
            mRadiusBar.setProgress(PRESET_VALUES[idx]);
        }
        pushPrefs();
        refreshActiveState();
        toast("已应用「" + PRESET_NAMES[idx] + " " + PRESET_VALUES[idx] + "dp」");
    }

    private void refreshActiveState() {
        boolean enabled = mPrefs.getBoolean("tileEnabled", false);
        int current = mPrefs.getInt("tileRadius", 18);
        if (mRadiusBar != null && mRadiusBar.getProgress() != current) {
            mRadiusBar.setProgress(current);
        }
        if (mRadiusValue != null) {
            mRadiusValue.setText(current + "dp");
        }
        String activeName = null;
        for (int i = 0; i < PRESET_VALUES.length; i++) {
            boolean active = enabled && current == PRESET_VALUES[i];
            if (active) {
                activeName = PRESET_NAMES[i];
            }
            mChips[i].setText(PRESET_NAMES[i]);
            mChips[i].setTextColor(active ? C_TITLE : C_CHIP_TEXT);
            mChips[i].setBackground(active ? selectedSeg() : null);
            mChips[i].setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        }
        if (mCurrentState != null) {
            if (!enabled) {
                mCurrentState.setText("当前未接管 · 系统默认圆角");
            } else if (activeName != null) {
                mCurrentState.setText("当前生效 · " + activeName + " " + current + "dp");
            } else {
                mCurrentState.setText("当前生效 · 自定义 " + current + "dp");
            }
        }
    }

    /** iOS segmented 选中块（白底圆角 + 微阴影） */
    private GradientDrawable selectedSeg() {
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.WHITE);
        g.setCornerRadius(dp(9));
        return g;
    }

    /** 磁铁面板可见性同步（整块跟随 tileEnabled；v3.15.5 并入卡片后直接控面板自身） */
    private void syncTilePanelVisibility() {
        if (mTilePanel != null) {
            mTilePanel.setVisibility(
                    mPrefs.getBoolean("tileEnabled", false) ? View.VISIBLE : View.GONE);
        }
    }

    // ---------------------------------------------------------------- 广播下发

    @Override
    protected void onResume() {
        super.onResume();
        pushPrefs();
        refreshActiveState();
        syncTilePanelVisibility();
    }

    /** 全量配置广播到四个宿主进程（v3.9：补 hiboard / systemuiplugin，修复负一屏开关失灵） */
    private void pushPrefs() {
        for (String pkg : TARGET_PKGS) {
            Intent it = new Intent(CornerPrefs.ACTION_PREFS);
            it.setPackage(pkg);
            for (String k : CornerPrefs.BOOL_KEYS) {
                it.putExtra(k, mPrefs.getBoolean(k, CornerPrefs.defaultValueOf(k)));
            }
            for (String k : CornerPrefs.INT_KEYS) {
                it.putExtra(k, mPrefs.getInt(k, 0));
            }
            sendBroadcast(it);
        }
    }

    private void pushPrefsThrottled() {
        long now = SystemClock.elapsedRealtime();
        if (now - mLastLivePush < 150) {
            return;
        }
        mLastLivePush = now;
        pushPrefs();
    }

    private void startBreathingEffect(final TextView v) {
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(1600);
        anim.setRepeatCount(ValueAnimator.INFINITE);
        anim.setRepeatMode(ValueAnimator.REVERSE);
        anim.setInterpolator(new AccelerateDecelerateInterpolator());
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                float t = (Float) animation.getAnimatedValue();
                int alpha = (int) (255 - 70 * t);
                v.setTextColor((C_BLUE & 0xFFFFFF) | (alpha << 24));
                v.setAlpha(0.75f + 0.25f * (1 - t));
            }
        });
        anim.start();
    }

    private void sendCommand(String cmd) {
        String pkg = CornerPrefs.CMD_RESTART_LAUNCHER.equals(cmd)
                ? "com.bbk.launcher2" : "com.android.systemui";
        String proc = CornerPrefs.CMD_RESTART_LAUNCHER.equals(cmd)
                ? "com.bbk.launcher2" : "com.android.systemui";
        String shell = "p=$(pidof " + proc + "); [ -n \"$p\" ] && kill $p";
        if (execRoot(shell)) {
            toast("已通过 root 执行");
            return;
        }
        Intent it = new Intent(CornerPrefs.ACTION_COMMAND);
        it.setPackage(pkg);
        it.putExtra("cmd", cmd);
        sendBroadcast(it);
        toast("root 不可用，已改发广播命令");
    }

    private boolean execRoot(String shellCmd) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", shellCmd});
            int code = p.waitFor();
            p.destroy();
            return code == 0;
        } catch (Throwable t) {
            return false;
        }
    }

    // ---------------------------------------------------------------- iOS 26 UI 组件

    /** 白色大圆角分组卡片（旧版比例：圆角 18、上下内距 4） */
    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(C_CARD);
        bg.setCornerRadius(dp(26)); // v3.15.5
        c.setBackground(bg);
        // v3.15.5.1：去除卡片投影（扁平化）
        c.setPadding(0, dp(4), 0, dp(4));
        return c;
    }

    /** 开关展开面板的宿主卡片（v3.15.5：与主卡片同规格纯白无描边，融入 iOS 卡片体系） */
    private LinearLayout wrapPanel(LinearLayout inner) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(C_CARD); // 纯白，与其他分组卡片一致
        bg.setCornerRadius(dp(26)); // v3.15.5
        c.setBackground(bg);
        // v3.15.5.1：去除卡片投影（扁平化）
        c.setPadding(dp(14), dp(12), dp(14), dp(14));
        c.addView(inner, matchWrap());
        return c;
    }

    private LinearLayout.LayoutParams cardLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        return lp;
    }

    private LinearLayout.LayoutParams panelLp() {
        // v3.15.5：与主卡片同宽同间距（卡片无左右边距、底部 8dp），面板融入卡片流
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(8);
        return lp;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    /** 分组标题（旧版比例：12sp、紧凑上下距） */
    private TextView sectionLabel(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(12);
        t.setTextColor(C_TEXT2);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(dp(14), dp(2), dp(14), dp(5));
        LinearLayout.LayoutParams lp = matchWrap();
        t.setLayoutParams(lp);
        return t;
    }

    /** 分组内分隔线（左缩进 20dp，iOS 风） */
    private void divider(LinearLayout parent) {        View line = new View(this);
        line.setBackgroundColor(C_LINE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        lp.setMargins(dp(14), 0, 0, 0);
        parent.addView(line, lp);
    }

    /** 带开关的功能行（整行可点切换；返回开关引用供开关联动）。
     *  v3.9：弃用 android.widget.Switch（Android 17 Material 渲染下 tint 全部失效不可见，
     *  像素分析零绿色实证），改用自绘 IoSwitch（iOS 外观 51x31pt，绿色胶囊+白圆）。 */
    private IoSwitch switchRow(final LinearLayout parent, String label, String desc,
                               final String key) {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(8), dp(12), dp(8));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(15);
        t.setTextColor(C_TITLE);
        col.addView(t, matchWrap());
        TextView d = new TextView(this);
        d.setText(desc);
        d.setTextSize(11);
        d.setTextColor(C_TEXT2);
        d.setPadding(0, dp(2), dp(10), 0);
        d.setLineSpacing(dp(1), 1f);
        col.addView(d, matchWrap());
        row.addView(col, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        final IoSwitch sw = new IoSwitch(this);
        sw.setChecked(mPrefs.getBoolean(key, CornerPrefs.defaultValueOf(key)));
        sw.setOnCheckedChangeListener(new IoSwitch.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(IoSwitch s, boolean checked) {
                mPrefs.edit().putBoolean(key, checked).apply();
                pushPrefs();
                onToggleSideEffect(key, checked, sw);
            }
        });
        LinearLayout.LayoutParams swp = new LinearLayout.LayoutParams(dp(44), dp(26));
        swp.leftMargin = dp(8);
        row.addView(sw, swp);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sw.toggle();
            }
        });
        GradientDrawable rowBg = new GradientDrawable();
        rowBg.setColor(Color.TRANSPARENT);
        rowBg.setCornerRadius(dp(14));
        row.setBackground(new RippleDrawable(
                ColorStateList.valueOf(0x14007AFF), rowBg, null));
        parent.addView(row, matchWrap());
        return sw;
    }

    /** 开关联动的面板展示 / 相关提示 / 负一屏热生效处理 */
    private void onToggleSideEffect(String key, boolean checked, IoSwitch source) {
        if ("tileEnabled".equals(key)) {
            syncTilePanelVisibility();
            toast(checked ? "圆角接管已开启" : "圆角接管已关闭");
        } else if ("timeShadowEnabled".equals(key)) {
            toast(checked ? "光影去除已开启（dock / 文件夹 / 小组件即时生效）"
                    : "光影去除已关闭，光影将即时恢复");
        } else if ("gestureEnabled".equals(key)) {
            toast(checked ? "熄屏后将保持文件夹打开（即时生效）" : "已恢复系统默认：熄屏自动关文件夹");
        } else if ("tsHiboard".equals(key)) {
            restartHiboardQuietly();
            toast((checked ? "已去除 " : "已恢复 ") + "负一屏小组件的时间光影（正在刷新负一屏）");
        } else if ("ringerEnabled".equals(key)) {
            toast(checked ? "已开启：按钮即将隐藏" : "已关闭：按钮将立即还原");
        }
    }

    /**
     * v3.9.2：负一屏热生效 —— 负一屏进程重启即冷加载最新配置与模块代码，
     * 系统自动重新拉起；用户下次滑到负一屏时已是新状态（光影 SDK 只在构建时应用，
     * 无法像 launcher 一样反向调 Timeline 启停，故用进程级刷新）。
     */
    private void restartHiboardQuietly() {
        Intent it = new Intent(CornerPrefs.ACTION_COMMAND);
        it.setPackage("com.vivo.hiboard");
        it.putExtra("cmd", CornerPrefs.CMD_RESTART_HIBOARD);
        sendBroadcast(it);
    }

    /** 子行（可选描述；旧版比例） */
    private void subRow(final LinearLayout parent, String label, final String key,
                        String desc) {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(6), dp(10), dp(6));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(13);
        t.setTextColor(C_TITLE);
        col.addView(t, matchWrap());
        if (desc != null && desc.length() > 0) {
            TextView d = new TextView(this);
            d.setText(desc);
            d.setTextSize(11);
            d.setTextColor(C_TEXT2);
            d.setPadding(0, dp(1), dp(8), 0);
            col.addView(d, matchWrap());
        }
        row.addView(col, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        final IoSwitch sw = new IoSwitch(this);
        sw.setChecked(mPrefs.getBoolean(key, CornerPrefs.defaultValueOf(key)));
        sw.setOnCheckedChangeListener(new IoSwitch.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(IoSwitch s, boolean checked) {
                mPrefs.edit().putBoolean(key, checked).apply();
                pushPrefs();
                onToggleSideEffect(key, checked, sw);
            }
        });
        LinearLayout.LayoutParams swp = new LinearLayout.LayoutParams(dp(44), dp(26));
        swp.leftMargin = dp(6);
        row.addView(sw, swp);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sw.toggle();
            }
        });
        GradientDrawable rowBg = new GradientDrawable();
        rowBg.setColor(Color.TRANSPARENT);
        rowBg.setCornerRadius(dp(12));
        row.setBackground(new RippleDrawable(
                ColorStateList.valueOf(0x14007AFF), rowBg, null));
        parent.addView(row, matchWrap());
    }

    /** 维护操作行（旧版比例：15sp 紧凑） */
    private void actionRow(LinearLayout parent, final String label, final String cmd,
                           final String desc) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(15);
        t.setTextColor(C_BLUE);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(14), dp(11), dp(14), dp(11));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.TRANSPARENT);
        bg.setCornerRadius(dp(14));
        t.setBackground(new RippleDrawable(
                ColorStateList.valueOf(0x1A007AFF), bg, null));
        t.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendCommand(cmd);
            }
        });
        t.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                toast(desc);
                return true;
            }
        });
        parent.addView(t, matchWrap());
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // ---------------------------------------------------------------- 自绘 iOS 开关

    /**
     * iOS 风格自绘开关（51x31pt）：绿色胶囊轨道 + 白色圆 thumb（带滑动动画）。
     * v3.9：替代 android.widget.Switch —— 真机像素分析实证系统 Switch 的
     * track/thumb tint 在 Android 17（OriginOS 7）Material 主题下全部失效不可见。
     */
    private static class IoSwitch extends View {

        public interface OnCheckedChangeListener {
            void onCheckedChanged(IoSwitch s, boolean checked);
        }

        private static final int ON = 0xFF34C759;
        private static final int OFF = 0xFFE9E9EA;

        private boolean mOn = false;
        private float mPos = 0f; // 0=关 1=开
        private ValueAnimator mAnim;
        private OnCheckedChangeListener mListener;
        private final Paint mTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mThumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final ArgbEvaluator mEvaluator = new ArgbEvaluator();

        IoSwitch(Context c) {
            super(c);
            mThumbPaint.setColor(Color.WHITE);

            setClickable(true);
        }

        public void setOnCheckedChangeListener(OnCheckedChangeListener l) {
            mListener = l;
        }

        public boolean isChecked() {
            return mOn;
        }

        public void setChecked(boolean on) {
            mOn = on;
            mPos = on ? 1f : 0f;
            invalidate();
        }

        public void toggle() {
            setCheckedAnimated(!mOn);
        }

        @Override
        public boolean performClick() {
            setCheckedAnimated(!mOn);
            return true;
        }

        private void setCheckedAnimated(boolean on) {
            mOn = on;
            if (mAnim != null) {
                mAnim.cancel();
            }
            mAnim = ValueAnimator.ofFloat(mPos, on ? 1f : 0f);
            mAnim.setDuration(180);
            mAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator animation) {
                    mPos = (Float) animation.getAnimatedValue();
                    invalidate();
                }
            });
            mAnim.start();
            if (mListener != null) {
                mListener.onCheckedChanged(this, on);
            }
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            // v3.9.1：尺寸由外部 LayoutParams 决定（支持整体比例缩放），
            // 仅在未指定时回退默认 51x31dp
            int wMode = MeasureSpec.getMode(widthMeasureSpec);
            int hMode = MeasureSpec.getMode(heightMeasureSpec);
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int h = MeasureSpec.getSize(heightMeasureSpec);
            if (wMode == MeasureSpec.UNSPECIFIED || wMode == MeasureSpec.AT_MOST && w <= 0) {
                w = dp2(getContext(), 51);
            }
            if (hMode == MeasureSpec.UNSPECIFIED || hMode == MeasureSpec.AT_MOST && h <= 0) {
                h = dp2(getContext(), 31);
            }
            setMeasuredDimension(w, h);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float r = h / 2f;
            int trackColor = (Integer) mEvaluator.evaluate(mPos, OFF, ON);
            mTrackPaint.setColor(trackColor);
            RectF track = new RectF(0, 0, w, h);
            canvas.drawRoundRect(track, r, r, mTrackPaint);
            // thumb：直径 = 高 - 4，左右留 2dp 边距滑动
            float d = h - dp2(getContext(), 4);
            float pad = dp2(getContext(), 2);
            float min = pad;
            float max = w - d - pad;
            float cx = min + (max - min) * mPos;
            float cy = h / 2f;
            canvas.drawCircle(cx + d / 2f, cy, d / 2f, mThumbPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (event.getAction() == MotionEvent.ACTION_UP) {
                if (event.getX() >= -dp2(getContext(), 12)
                        && event.getX() <= getWidth() + dp2(getContext(), 12)
                        && event.getY() >= -dp2(getContext(), 12)
                        && event.getY() <= getHeight() + dp2(getContext(), 12)) {
                    performClick();
                    return true;
                }
            }
            return super.onTouchEvent(event);
        }

        private static int dp2(Context c, int v) {
            return Math.round(v * c.getResources().getDisplayMetrics().density);
        }
    }
}
