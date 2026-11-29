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
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import android.animation.ValueAnimator;

/**
 * RingerHider 设置页。
 *
 * v3.0：四预设上方加回自定义圆角滑杆（0~70dp；拖动节流实时下发、松手全量下发并刷新高亮；
 *  预设点击时滑杆同步跳位）。接管范围不变：仍只 hook getTileClipRadiusValue
 *  （仅控制中心磁贴，其余部位一律系统默认）。
 *
 * v2.8：修复 v2.7 启动闪退（switchRow 二次挂载视图）；UI 沿用简约卡片式浅色 Material 风，功能与 v2.6 一致：
 *  - 用 WindowInsets 补状态栏/导航栏安全区（targetSdk 35 强制 edge-to-edge，
 *    修复此前内容顶进状态栏被遮挡的问题）；
 *  - 音量响铃按钮隐藏开关（热生效）；
 *  - 圆角四预设（硬朗6/默认18/圆润25/柔滑31）点选实时生效（仅控制中心磁贴，
 *    其余部位保持系统默认）；
 *  - 维护：重启系统界面 / 软重启（root 优先，广播兜底）。
 *
 * 配置下发：设置页保存后定向广播到系统界面进程（hook 端 CornerPrefs 接收后
 *  更新内存配置并调 QsCornerHook.notifyChanged() 触发 vivo 官方圆角通知链）。
 */
public class CornerSettingsActivity extends Activity {

    /** vivo 官方四档磁贴圆角（getTileClipRadiusValue 的 4 档参考值，单位 dp） */
    private static final String[] PRESET_NAMES = {"硬朗", "默认", "圆润", "柔滑"};
    private static final int[] PRESET_VALUES = {6, 18, 25, 31};

    // ---------------------------------------------------------------- 配色
    private static final int C_BG = 0xFFF6F6FB;        // 页面底色
    private static final int C_CARD = 0xFFFFFFFF;      // 卡片
    private static final int C_TITLE = 0xFF1B1B22;     // 主文字
    private static final int C_TEXT2 = 0xFF8A8A94;     // 次要文字
    private static final int C_ACCENT = 0xFF6155E4;    // 主色（紫蓝）
    private static final int C_ACCENT_DARK = 0xFF4F45C9;
    private static final int C_CHIP_OFF = 0xFFF0F0F6;  // 预设未选中
    private static final int C_CHIP_TEXT = 0xFF3D3D46;
    private static final int C_TONAL = 0xFFEDEBFA;     // 维护按钮底色

    private SharedPreferences mPrefs;
    private final TextView[] mChips = new TextView[PRESET_VALUES.length];
    private TextView mCurrentState;
    private SeekBar mRadiusBar;
    private TextView mRadiusValue;
    private long mLastLivePush;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mPrefs = getSharedPreferences(CornerPrefs.PREFS_NAME, Context.MODE_PRIVATE);

        // 浅色窗口：透明状态栏/导航栏 + 深色图标（底色由页面自带浅灰填充）
        getWindow().setBackgroundDrawable(new ColorDrawable(C_BG));
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                        | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);

        final int padH = dp(18);
        final int padT = dp(16);
        final int padB = dp(28);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(C_BG);
        scroll.setClipToPadding(false);
        scroll.setPadding(padH, padT, padH, padB);
        // 安全区适配：targetSdk 35 edge-to-edge，内容会自动延伸到状态栏/导航栏下方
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

        // ---------------------------------------------------------------- 头部
        TextView title = new TextView(this);
        title.setText("RingerHider");
        title.setTextSize(28);
        title.setTextColor(C_TITLE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        content.addView(title, matchWrap());

        TextView subtitle = new TextView(this);
        subtitle.setText("v3.3 · 磁贴圆角与音量按钮定制");
        subtitle.setTextSize(12);
        subtitle.setTextColor(C_TEXT2);
        subtitle.setGravity(Gravity.CENTER);
        subtitle.setPadding(0, dp(3), 0, dp(18));
        content.addView(subtitle, matchWrap());

        // ---------------------------------------------------------------- 卡片1：音量按钮隐藏
        LinearLayout card1 = card();
        switchRow(card1,
                "隐藏音量响铃按钮",
                "音量条下方的响铃/静音切换按钮不显示，关闭后立即还原。",
                "ringerEnabled", true);
        content.addView(card1, cardLp());

        // ---------------------------------------------------------------- 卡片2：磁贴圆角
        LinearLayout card2 = card();
        card2.addView(titleLabel("控制中心磁贴圆角"));

        TextView desc2 = descLabel("拖动滑杆自定义（0~70dp），或点下方预设一键切换。\n仅作用于控制中心磁贴（大小统一），图标、音量面板、详情页等区域保持系统默认。");
        desc2.setPadding(0, dp(4), 0, dp(10));
        card2.addView(desc2, matchWrap());

        // ---- 自定义滑杆：独立浅色内嵌块，与下方预设拉开间距避免误触 ----
        LinearLayout sliderBox = new LinearLayout(this);
        sliderBox.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable sliderBg = new GradientDrawable();
        sliderBg.setColor(0xFFF4F4FA);
        sliderBg.setCornerRadius(dp(14));
        sliderBox.setBackground(sliderBg);
        sliderBox.setPadding(dp(14), dp(12), dp(14), dp(4));

        LinearLayout sliderHead = new LinearLayout(this);
        sliderHead.setOrientation(LinearLayout.HORIZONTAL);
        sliderHead.setGravity(Gravity.CENTER_VERTICAL);

        TextView sliderLabel = new TextView(this);
        sliderLabel.setText("自定义圆角");
        sliderLabel.setTextSize(13);
        sliderLabel.setTextColor(C_TITLE);
        sliderHead.addView(sliderLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        mRadiusValue = new TextView(this);
        mRadiusValue.setTextSize(15);
        mRadiusValue.setTypeface(Typeface.DEFAULT_BOLD);
        mRadiusValue.setTextColor(C_ACCENT);
        sliderHead.addView(mRadiusValue, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sliderBox.addView(sliderHead, matchWrap());

        mRadiusBar = new SeekBar(this);
        mRadiusBar.setMax(70);
        mRadiusBar.setProgressTintList(ColorStateList.valueOf(C_ACCENT));
        mRadiusBar.setProgressBackgroundTintList(ColorStateList.valueOf(0xFFE6E6EC));
        mRadiusBar.setThumbTintList(ColorStateList.valueOf(C_ACCENT));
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
                toast("已应用自定义 " + seekBar.getProgress() + "dp，控制中心磁贴实时生效");
            }
        });
        sliderBox.addView(mRadiusBar, matchWrap());
        card2.addView(sliderBox, matchWrap());

        // ---- 快速预设小节（与滑杆拉开 16dp，防止误触）----
        TextView presetLabel = new TextView(this);
        presetLabel.setText("快速预设");
        presetLabel.setTextSize(11);
        presetLabel.setTextColor(C_TEXT2);
        presetLabel.setPadding(dp(2), dp(16), 0, dp(8));
        card2.addView(presetLabel, matchWrap());

        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < PRESET_VALUES.length; i++) {
            final int idx = i;
            TextView chip = new TextView(this);
            chip.setTextSize(13);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(0, dp(10), 0, dp(10));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    applyPreset(idx);
                }
            });
            mChips[i] = chip;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            lp.setMargins(dp(4), 0, dp(4), 0);
            chips.addView(chip, lp);
        }
        card2.addView(chips, matchWrap());

        mCurrentState = new TextView(this);
        mCurrentState.setTextSize(12);
        mCurrentState.setTypeface(Typeface.DEFAULT_BOLD);
        mCurrentState.setTextColor(C_ACCENT);
        mCurrentState.setGravity(Gravity.CENTER);
        mCurrentState.setPadding(0, dp(10), 0, 0);
        card2.addView(mCurrentState, matchWrap());
        content.addView(card2, cardLp());

        // ---------------------------------------------------------------- 卡片3：维护
        LinearLayout card3 = card();
        card3.addView(titleLabel("维护"));

        TextView desc3 = descLabel("模块改动后让新 Hook 生效。");
        desc3.setPadding(0, dp(4), 0, dp(12));
        card3.addView(desc3, matchWrap());

        LinearLayout cmds = new LinearLayout(this);
        cmds.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        clp.setMargins(dp(4), 0, dp(4), 0);
        cmds.addView(tonalButton("重启系统界面", CornerPrefs.CMD_RESTART_SYSTEMUI,
                "约 2 秒，状态栏/控制中心重建，模块重载"), clp);
        cmds.addView(tonalButton("执行软重启", CornerPrefs.CMD_SOFT_REBOOT,
                "不重启硬件，用户态框架重启，所有应用重载"), clp);
        card3.addView(cmds, matchWrap());
        content.addView(card3, cardLp());

        // ---------------------------------------------------------------- 底部说明
        TextView foot = descLabel("点预设即时生效，无需重启或重新下拉控制中心；\n更新模块后需重启一次系统界面加载新 Hook。");
        foot.setGravity(Gravity.CENTER);
        foot.setPadding(dp(4), dp(2), dp(4), 0);
        content.addView(foot, matchWrap());

        TextView author = new TextView(this);
        author.setText("开发者：酷安@Supersu 丶清歌");
        author.setTextSize(13);
        author.setTypeface(Typeface.DEFAULT_BOLD);
        author.setTextColor(C_ACCENT);
        author.setGravity(Gravity.CENTER);
        author.setPadding(dp(10), dp(14), dp(10), dp(4));
        // 可点击链接样式：紫色 + 下划线 + 按压水波纹
        author.setPaintFlags(author.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
        GradientDrawable authorBg = new GradientDrawable();
        authorBg.setColor(Color.TRANSPARENT);
        authorBg.setCornerRadius(dp(8));
        author.setBackground(new RippleDrawable(
                ColorStateList.valueOf(0x336155E4), authorBg, null));
        // 呼吸光效：文字透明度与投影柔和脉动，提示可点击（无侵入）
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
    }

    // ---------------------------------------------------------------- 预设应用

    /** 应用四预设之一：写入 tileEnabled/tileRadius 并广播（实时生效） */
    private void applyPreset(int idx) {
        mPrefs.edit()
                .putBoolean("tileEnabled", true)
                .putInt("tileRadius", PRESET_VALUES[idx])
                .apply();
        if (mRadiusBar != null) {
            mRadiusBar.setProgress(PRESET_VALUES[idx]);  // fromUser=false，不会回写/下发
        }
        pushPrefs();
        refreshActiveState();
        toast("已应用「" + PRESET_NAMES[idx] + " " + PRESET_VALUES[idx] + "dp」，控制中心磁贴实时生效");
    }

    /** 刷新预设胶囊高亮与当前状态文字 */
    private void refreshActiveState() {
        boolean enabled = mPrefs.getBoolean("tileEnabled", false);
        int current = mPrefs.getInt("tileRadius", 18);
        if (mRadiusBar != null && mRadiusBar.getProgress() != current) {
            mRadiusBar.setProgress(current);  // fromUser=false，不会回写/下发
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
            // 胶囊文字：名称（加粗 14sp）+ 数值（11sp）两行
            String name = PRESET_NAMES[i];
            SpannableStringBuilder sb = new SpannableStringBuilder(
                    name + "\n" + PRESET_VALUES[i] + "dp");
            sb.setSpan(new AbsoluteSizeSpan(14, true), 0, name.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new StyleSpan(Typeface.BOLD), 0, name.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new AbsoluteSizeSpan(11, true), name.length() + 1, sb.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            mChips[i].setText(sb);
            mChips[i].setTextColor(active ? Color.WHITE : C_CHIP_TEXT);
            mChips[i].setBackground(chipBackground(active));
        }
        if (!enabled) {
            mCurrentState.setText("当前未接管 · 系统默认圆角");
        } else if (activeName != null) {
            mCurrentState.setText("当前生效 · " + activeName + " " + current + "dp");
        } else {
            mCurrentState.setText("当前生效 · 自定义 " + current + "dp");
        }
    }

    /** 胶囊背景（带按压水波纹） */
    private RippleDrawable chipBackground(boolean active) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(active ? C_ACCENT : C_CHIP_OFF);
        g.setCornerRadius(dp(12));
        return new RippleDrawable(ColorStateList.valueOf(0x336155E4), g, null);
    }

    // ---------------------------------------------------------------- 广播下发

    @Override
    protected void onResume() {
        super.onResume();
        // 系统界面重启后内存配置会丢失；打开设置页时重推一次全量配置，恢复圆角接管
        pushPrefs();
        refreshActiveState();
    }

    /** 把当前全部配置广播给系统界面进程（hook 端接收后立即生效） */
    private void pushPrefs() {
        Intent it = new Intent(CornerPrefs.ACTION_PREFS);
        it.setPackage("com.android.systemui");
        for (String k : CornerPrefs.BOOL_KEYS) {
            it.putExtra(k, mPrefs.getBoolean(k, "ringerEnabled".equals(k)));
        }
        for (String k : CornerPrefs.INT_KEYS) {
            it.putExtra(k, mPrefs.getInt(k, 0));
        }
        sendBroadcast(it);
    }

    /** 拖动过程中的节流下发（避免每个进度变化都全量广播） */
    private void pushPrefsThrottled() {
        long now = SystemClock.elapsedRealtime();
        if (now - mLastLivePush < 150) {
            return;
        }
        mLastLivePush = now;
        pushPrefs();
    }

    /** 呼吸光效：文字透明度在 100%→70% 间平滑循环脉动（1.6s 周期），提示可点击 */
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
                int alpha = (int) (255 - 70 * t);   // 255 → 185
                v.setTextColor((C_ACCENT & 0xFFFFFF) | (alpha << 24));
                v.setAlpha(0.75f + 0.25f * (1 - t));
            }
        });
        anim.start();
    }

    private void sendCommand(String cmd) {
        // 优先 root 直执行（用户已授权模块 root）；失败则回退广播（hook 端 system 权限杀）
        String shell = CornerPrefs.CMD_RESTART_SYSTEMUI.equals(cmd)
                ? "p=$(pidof com.android.systemui); [ -n \"$p\" ] && kill $p"
                : "p=$(pidof system_server); [ -n \"$p\" ] && kill $p";
        if (execRoot(shell)) {
            toast("已通过 root 执行");
            return;
        }
        Intent it = new Intent(CornerPrefs.ACTION_COMMAND);
        it.setPackage("com.android.systemui");
        it.putExtra("cmd", cmd);
        sendBroadcast(it);
        toast("root 不可用，已改发广播命令");
    }

    /** 以 root 执行 shell 命令（用户已授权） */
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

    // ---------------------------------------------------------------- UI 组件

    /** 白色圆角卡片 */
    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(C_CARD);
        bg.setCornerRadius(dp(18));
        c.setBackground(bg);
        c.setElevation(dp(1));
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        return c;
    }

    private LinearLayout.LayoutParams cardLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(14);
        return lp;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private TextView titleLabel(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(15);
        t.setTextColor(C_TITLE);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView descLabel(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(11);
        t.setTextColor(C_TEXT2);
        t.setLineSpacing(dp(2), 1f);
        return t;
    }

    /** 开关行：左侧标题+说明，右侧开关（点击整行也可切换） */
    private LinearLayout switchRow(LinearLayout parent, String label, String desc,
                                   final String key, boolean def) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(titleLabel(label));
        TextView d = descLabel(desc);
        d.setPadding(0, dp(3), dp(10), 0);
        col.addView(d, matchWrap());
        row.addView(col, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        final Switch sw = new Switch(this);
        sw.setChecked(mPrefs.getBoolean(key, def));
        // 轨道着色：开启为半透明主色，关闭为浅灰
        if (sw.getTrackDrawable() != null) {
            sw.getTrackDrawable().setTintList(new ColorStateList(
                    new int[][]{{android.R.attr.state_checked}, {}},
                    new int[]{0x886155E4, 0xFFD9D9E3}));
        }
        sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                mPrefs.edit().putBoolean(key, checked).apply();
                pushPrefs();
                toast(checked ? "已开启：按钮即将隐藏" : "已关闭：按钮将立即还原");
            }
        });
        row.addView(sw, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        parent.addView(row, matchWrap());
        return row;
    }

    /** 维护按钮（浅紫底色 + 主色文字 + 水波纹；v3.2: 平面化，去除默认投影，修复卡片底部裁切） */
    private Button tonalButton(String text, final String cmd, final String desc) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setTextColor(C_ACCENT_DARK);
        b.setElevation(0f);
        b.setStateListAnimator(null);
        b.setMinimumHeight(dp(44));
        GradientDrawable g = new GradientDrawable();
        g.setColor(C_TONAL);
        g.setCornerRadius(dp(14));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x334F45C9), g, null));
        b.setPadding(dp(4), dp(6), dp(4), dp(6));
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendCommand(cmd);
                toast("命令已发送");
            }
        });
        b.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                toast(desc);
                return true;
            }
        });
        return b;
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}