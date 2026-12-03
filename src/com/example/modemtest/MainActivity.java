package com.example.modemtest;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.telecom.PhoneAccount;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.text.InputType;
import android.text.method.ScrollingMovementMethod;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * ModemTest v3.0 —— Material 3 Expressive 界面 / 已移除 ping 功能
 *
 * 本类只负责业务：拨号调度、挂断兜底、双卡探测、权限。
 * 长相全部在 {@link UiKit}，本类拿不到任何色值。
 *
 * 功能：
 *  1) 自动拨号三种模式（互斥）：① 单号 ② 两号码轮流 A→B→A ③ 双卡绑定 SIM1→号码1 / SIM2→号码2
 *  2) 到点自动挂断：endCall() → ITelephony 反射 → getITelephony 反射 → 无障碍点击
 *
 * v3.0 变更：
 *  - 移除 ping 时延模块（连同 INTERNET / ACCESS_NETWORK_STATE 权限）
 *  - 界面换 M3 Expressive：pill 按钮、24dp 卡片、三段互斥选择器、底部固定操作栏
 *  - 三个模式从两个可同时勾选的 CheckBox 改成 Segmented Button —— 原来能勾出
 *    「轮流 + 双卡绑定」这种互相矛盾的组合，现在结构上不可能
 */
public class MainActivity extends Activity {

    private static final String PREF = "modemtest";
    private static final int REQ = 1001;

    private static final int MODE_SINGLE  = 0;   // 只打号码1
    private static final int MODE_ROUND   = 1;   // 号码1 / 号码2 交替
    private static final int MODE_SIMBIND = 2;   // SIM1→号码1，SIM2→号码2

    /** 底部操作栏高度（dp），滚动内容要让出这块空间，否则最后一张卡片被压住 */
    private static final int DOCK_H = 108;

    private UiKit k;
    private String verName = "";

    // ---- 视图 ----
    private EditText etPhone1, etPhone2, etTimes, etTalk, etGap;
    private UiKit.M3Switch swAutoHangup;
    private UiKit.Segmented segMode;
    private TextView btnMain, fabHangup, tvStatus, tvLog, tvSimInfo, tvA11y;
    private TextView tvProgressLabel, tvProgressNum;
    private UiKit.M3Progress pbProgress;
    private SharedPreferences sp;

    private final Handler ui = new Handler(Looper.getMainLooper());

    // ---- 拨号状态机 ----
    private boolean dialing = false;
    private int dialIndex = 0, dialTotal = 0, totalCalls = 0;
    private long talkMs = 0, gapMs = 0;
    private int roundIdx = 0;          // 0 = 该打 号码1/SIM1，1 = 号码2/SIM2
    private int count1 = 0, count2 = 0;
    private String phone1 = "", phone2 = "";
    private int modeIndex = MODE_SINGLE;

    private final List<PhoneAccountHandle> simHandles = new ArrayList<PhoneAccountHandle>();
    private final List<String> simLabels = new ArrayList<String>();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        sp = getSharedPreferences(PREF, MODE_PRIVATE);
        k = new UiKit(this);
        try {
            android.content.pm.PackageInfo pi =
                    getPackageManager().getPackageInfo(getPackageName(), 0);
            verName = pi.versionName == null ? "" : pi.versionName;
        } catch (Exception ignore) { verName = ""; }

        modeIndex = loadMode();
        applyStatusBar();

        View content;
        try {
            content = buildUi();
        } catch (Throwable t) {
            content = buildErrorUi(t);
        }
        setContentView(content);

        log("包名: " + getPackageName() + "  版本: " + verName);
        log("无障碍服务: " + (HangupService.isEnabled(MainActivity.this) ? "已开启 ✓" : "未开启（自动挂断需要它）"));
        logRestored();
        refreshA11yChip();
        try { refreshSim(); } catch (Throwable t) { log("refreshSim 异常: " + t); }
        try { askPermissions(); } catch (Throwable t) { log("askPermissions 异常: " + t); }
    }

    /** 启动时告诉用户「上次填的东西已经回来了」，否则他分不清是记住了还是碰巧 */
    private void logRestored() {
        try {
            String p1 = sp.getString("phone1", "");
            String p2 = sp.getString("phone2", "");
            if (p1.isEmpty() && p2.isEmpty()) return;
            StringBuilder sb = new StringBuilder("已载入上次配置: ");
            if (!p1.isEmpty()) sb.append("号码1=").append(p1);
            if (!p2.isEmpty()) sb.append("  号码2=").append(p2);
            sb.append("  ").append(prefNum("times", 10)).append("通/")
              .append(prefNum("talk", 10)).append("s通话/")
              .append(prefNum("gap", 10)).append("s间隔");
            log(sb.toString());
        } catch (Throwable ignore) {}
    }

    /**
     * 把界面上的所有输入落盘。
     *
     * 调用时机：onPause（切后台 / 按 home / 被系统回收前都会走到）和点「开始」时。
     * 只在点开始时存是不够的 —— 填完号码直接退出是最常见的丢数据场景。
     */
    private void saveInputs() {
        if (etPhone1 == null || etPhone2 == null || etTimes == null
                || etTalk == null || etGap == null || swAutoHangup == null) return;
        sp.edit()
          .putString("phone1", etPhone1.getText().toString().trim())
          .putString("phone2", etPhone2.getText().toString().trim())
          .putString("times", etTimes.getText().toString().trim())
          .putString("talk", etTalk.getText().toString().trim())
          .putString("gap", etGap.getText().toString().trim())
          .putBoolean("autohangup", swAutoHangup.isChecked())
          .putInt("mode", modeIndex)
          .apply();
    }

    /**
     * 读一个「可能存过 int 也可能存过 String」的偏好值。
     *
     * v3.0 及以前 times / talk / gap 存的是 int；v3.1 起改存 String，
     * 好处是用户输错内容（比如「1o」）也能原样保留，不至于重启后被重置成默认值。
     * 这里走 getAll() 再 String.valueOf，避免 getString 读到旧 int 时抛 ClassCastException。
     */
    private String prefNum(String key, int def) {
        try {
            Object o = sp.getAll().get(key);
            if (o == null) return String.valueOf(def);
            String s = String.valueOf(o).trim();
            return s.length() == 0 ? String.valueOf(def) : s;
        } catch (Throwable t) {
            return String.valueOf(def);
        }
    }

    @Override protected void onPause() {
        super.onPause();
        saveInputs();
    }

    @Override protected void onResume() {
        super.onResume();
        if (HangupService.isEnabled(MainActivity.this)) log("无障碍服务: 已开启 ✓");
        refreshA11yChip();
        try { refreshSim(); } catch (Throwable t) { log("refreshSim 异常: " + t); }
    }

    /**
     * 读模式。v3.0 之前存的是两个 boolean（round / simbind），
     * 这里做一次迁移，老用户升级后模式不会莫名变回「单号」。
     */
    private int loadMode() {
        int m = sp.getInt("mode", -1);
        if (m >= 0 && m <= 2) return m;
        if (sp.getBoolean("simbind", false)) return MODE_SIMBIND;
        if (sp.getBoolean("round", false)) return MODE_ROUND;
        return MODE_SINGLE;
    }

    private void applyStatusBar() {
        try {
            getWindow().setStatusBarColor(UiKit.SURFACE);
            getWindow().setNavigationBarColor(UiKit.SURFACE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                int f = getWindow().getDecorView().getSystemUiVisibility();
                f &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                getWindow().getDecorView().setSystemUiVisibility(f);
            }
        } catch (Throwable ignore) {}
    }

    private View buildErrorUi(Throwable t) {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(UiKit.SURFACE);
        TextView tv = k.mono(11f, UiKit.ERROR);
        int p = k.dp(16);
        tv.setPadding(p, p, p, p);
        tv.setText("UI 构建失败（请把下面内容反馈给开发）：\n\n" + t + "\n\n" +
                android.util.Log.getStackTraceString(t));
        sv.addView(tv);
        return sv;
    }

    static {
        final Thread.UncaughtExceptionHandler def = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            public void uncaughtException(Thread t, Throwable e) {
                try { android.util.Log.e("ModemTestCrash", "uncaught", e); } catch (Throwable ignore) {}
                if (def != null) def.uncaughtException(t, e);
            }
        });
    }

    private int dp(int v) { return k.dp(v); }

    private LinearLayout.LayoutParams mt(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(topDp);
        return lp;
    }

    // ================================================================= UI 组装

    private View buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(UiKit.SURFACE);

        ScrollView page = new ScrollView(this);
        page.setFillViewport(true);
        page.setBackgroundColor(UiKit.SURFACE);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        // 底部留出操作栏高度，否则最后一张卡片会被 dock 压住
        col.setPadding(dp(20), dp(14), dp(20), dp(DOCK_H));
        page.addView(col, new ScrollView.LayoutParams(-1, -2));

        col.addView(buildHeader());
        col.addView(buildNetTestEntry());
        col.addView(buildModeSelector());
        col.addView(buildCardNumbers());
        col.addView(buildCardParams());
        col.addView(buildCardRun());
        col.addView(buildCardLog());

        root.addView(page, new FrameLayout.LayoutParams(-1, -1));
        root.addView(buildDock(), dockLp());
        return root;
    }

    private FrameLayout.LayoutParams dockLp() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2);
        lp.gravity = Gravity.BOTTOM;
        return lp;
    }

    /** 顶栏：大标题 + 版本副标题 + 无障碍状态药丸 */
    private LinearLayout buildHeader() {
        LinearLayout head = k.row();
        head.setGravity(Gravity.TOP);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(k.h1("ModemTest"));
        String v = verName.length() > 0 ? "v" + verName + " · " : "";
        col.addView(k.tag(v + "modem 拨号 / 自动挂断"));

        tvA11y = k.chip("无障碍 检测中", UiKit.ON_SURFACE_VAR);
        tvA11y.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                buzz();
                openAccessibilitySettings();
            }
        });
        k.spread(head, col, tvA11y);
        return head;
    }

    /**
     * 网络自动化测试入口。
     *
     * 做成整卡片可点而不是小按钮：这是独立模块（飞行模式 / 搜网 / SIM 停用 /
     * 制式切换），放在拨号设置上面，一眼能看到、也不至于抢占拨号主流程。
     */
    private LinearLayout buildNetTestEntry() {
        LinearLayout card = k.card();
        LinearLayout row = k.row();

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText("网络测试");
        title.setTextSize(15f);
        title.setTypeface(android.graphics.Typeface.create("sans-serif-medium",
                android.graphics.Typeface.NORMAL));
        title.setTextColor(UiKit.ON_SURFACE);
        col.addView(title);

        TextView sub = new TextView(this);
        sub.setText("飞行模式 · 搜网 · SIM 停用 · 制式切换");
        sub.setTextSize(11.5f);
        sub.setTextColor(UiKit.ON_SURFACE_VAR);
        sub.setPadding(0, dp(3), 0, 0);
        col.addView(sub);

        TextView arrow = new TextView(this);
        arrow.setText("›");
        arrow.setTextSize(22f);
        arrow.setTextColor(UiKit.PRIMARY);
        arrow.setPadding(dp(8), 0, dp(4), 0);

        k.spread(row, col, arrow);
        row.setBackground(k.buttonBg(0));   // 透明按下态，点哪都行
        row.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                buzz();
                try {
                    startActivity(new Intent(MainActivity.this, NetTestActivity.class));
                } catch (Throwable t) {
                    toast("打开网络测试失败：" + t);
                }
            }
        });
        card.addView(row);
        return card;
    }

    /** 拨号模式：三段互斥选择器 */
    private LinearLayout buildModeSelector() {
        segMode = new UiKit.Segmented(this, k,
                new String[]{"单号", "轮流", "双卡"}, modeIndex);
        segMode.setOnSegment(new UiKit.OnSegment() {
            public void onSegment(int i) {
                buzz();
                modeIndex = i;
                applyModeUi();
                sp.edit().putInt("mode", modeIndex).apply();
            }
        });
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setLayoutParams(mt(16));
        wrap.addView(segMode, new LinearLayout.LayoutParams(-1, dp(48)));
        return wrap;
    }

    private LinearLayout buildCardNumbers() {
        LinearLayout c = k.card();
        k.cardTitle(c, "号码", "单号只用号码1；轮流与双卡需要两个号码");

        etPhone1 = k.phoneInput(sp.getString("phone1", ""), "必填");
        c.addView(k.field("号码 1", etPhone1));

        etPhone2 = k.phoneInput(sp.getString("phone2", ""), "双卡/轮流模式必填");
        c.addView(k.field("号码 2", etPhone2));

        LinearLayout r = k.row();
        r.setLayoutParams(mt(14));
        tvSimInfo = k.tag("SIM: 检测中…");
        tvSimInfo.setLineSpacing(dp(3), 1f);
        k.spread(r, tvSimInfo, k.textButton("刷新卡", new View.OnClickListener() {
            public void onClick(View v) { buzz(); refreshSim(); }
        }));
        c.addView(r);

        applyModeUi();
        return c;
    }

    private LinearLayout buildCardParams() {
        LinearLayout c = k.card();
        k.cardTitle(c, "参数", "每号码 N 通 · 通话 N 秒 · 间隔 N 秒");

        etTimes = k.numberInput(prefNum("times", 10), "10");
        etTalk  = k.numberInput(prefNum("talk", 10), "10");
        etGap   = k.numberInput(prefNum("gap", 10), "10");

        LinearLayout r = k.row();
        r.setLayoutParams(mt(12));

        LinearLayout b1 = k.field("次数", etTimes);
        LinearLayout b2 = k.field("通话秒", etTalk);
        LinearLayout b3 = k.field("间隔秒", etGap);

        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, -2, 1f);
        LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(0, -2, 1f);
        LinearLayout.LayoutParams l3 = new LinearLayout.LayoutParams(0, -2, 1f);
        l2.leftMargin = dp(10);
        l3.leftMargin = dp(10);
        r.addView(b1, l1);
        r.addView(b2, l2);
        r.addView(b3, l3);
        c.addView(r);

        swAutoHangup = k.switchView(sp.getBoolean("autohangup", true));
        LinearLayout.LayoutParams slp = mt(6);
        c.addView(k.switchRow("到点自动挂断", swAutoHangup), slp);
        return c;
    }

    private LinearLayout buildCardRun() {
        LinearLayout c = k.card();

        LinearLayout head = k.row();
        TextView title = k.tag("执行", UiKit.ON_SURFACE);
        title.setTextSize(15f);
        title.setTypeface(android.graphics.Typeface.create("sans-serif-medium", 0));
        tvStatus = k.tag("待开始");
        k.spread(head, title, tvStatus);
        c.addView(head);

        LinearLayout pr = k.row();
        pr.setLayoutParams(mt(14));
        tvProgressLabel = k.tag("还没有开始");
        tvProgressNum = k.tag("0 / 0", UiKit.PRIMARY);
        tvProgressNum.setTextSize(14f);
        tvProgressNum.setTypeface(android.graphics.Typeface.create("sans-serif-medium", 0));
        k.spread(pr, tvProgressLabel, tvProgressNum);
        c.addView(pr);

        pbProgress = new UiKit.M3Progress(this);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, dp(8));
        plp.topMargin = dp(10);
        c.addView(pbProgress, plp);
        return c;
    }

    private LinearLayout buildCardLog() {
        LinearLayout c = k.card();

        LinearLayout head = k.row();
        TextView title = k.tag("运行日志", UiKit.ON_SURFACE);
        title.setTextSize(15f);
        title.setTypeface(android.graphics.Typeface.create("sans-serif-medium", 0));
        LinearLayout btns = k.row();
        btns.addView(k.textButton("清空", new View.OnClickListener() {
            public void onClick(View v) { buzz(); tvLog.setText(""); }
        }));
        btns.addView(k.textButton("复制", new View.OnClickListener() {
            public void onClick(View v) { buzz(); copyLog(); }
        }));
        k.spread(head, title, btns);
        c.addView(head);

        LinearLayout well = k.well(150);
        tvLog = k.mono(10.5f, UiKit.ON_SURFACE_VAR);
        tvLog.setLineSpacing(dp(2), 1f);
        tvLog.setMovementMethod(new ScrollingMovementMethod());
        ScrollView sv = new ScrollView(this);
        sv.addView(tvLog, new ScrollView.LayoutParams(-1, -2));
        well.addView(sv, new LinearLayout.LayoutParams(-1, -1));
        c.addView(well);
        return c;
    }

    /** 底部固定操作栏：挂断 + 开始/停止 */
    private LinearLayout buildDock() {
        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.VERTICAL);
        dock.setBackgroundColor(UiKit.SURFACE);
        dock.setPadding(dp(20), dp(8), dp(20), dp(20));

        // 与内容区之间的细分隔线
        View line = new View(this);
        line.setBackgroundColor(UiKit.OUTLINE_VAR);
        LinearLayout.LayoutParams llp =
                new LinearLayout.LayoutParams(-1, Math.max(1, k.dp(0.7f)));
        llp.bottomMargin = dp(10);
        dock.addView(line, llp);

        LinearLayout r = k.row();
        fabHangup = k.button("挂断", UiKit.PRIMARY_CONTAINER, UiKit.ON_PRIMARY_CONTAINER, 56, 18);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(dp(56), dp(56));
        fabHangup.setLayoutParams(flp);
        fabHangup.setTextSize(12f);
        fabHangup.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { buzz(); hangup(); }
        });
        r.addView(fabHangup);

        btnMain = k.button("开始", UiKit.PRIMARY, UiKit.ON_PRIMARY, 56);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, dp(56), 1f);
        mlp.leftMargin = dp(10);
        btnMain.setLayoutParams(mlp);
        btnMain.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                buzz();
                if (dialing) stopDial(); else startDial();
            }
        });
        r.addView(btnMain);
        dock.addView(r);
        return dock;
    }

    /** 模式切换后要联动的地方：号码2 是否可编辑、提示文案 */
    private void applyModeUi() {
        if (etPhone2 == null) return;
        boolean needTwo = modeIndex != MODE_SINGLE;
        etPhone2.setEnabled(needTwo);
        etPhone2.setAlpha(needTwo ? 1f : 0.45f);
    }

    private void copyLog() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            String txt = tvLog.getText().toString();
            if (txt.length() == 0) { toast("日志为空"); return; }
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("ModemTest log", txt));
                toast("日志已复制（" + txt.length() + " 字）");
            }
        } catch (Throwable t) { toast("复制失败: " + t.getClass().getSimpleName()); }
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            log("已打开辅助功能设置 → 找到「ModemTest」并打开");
        } catch (Throwable t) { log("打不开辅助功能设置: " + t); }
    }

    private void refreshA11yChip() {
        if (tvA11y == null) return;
        boolean on = HangupService.isEnabled(MainActivity.this);
        k.chipStyle(tvA11y, on ? "无障碍 已开" : "无障碍 未开",
                on ? UiKit.OK : UiKit.TERTIARY);
    }

    // ================================================================= 双卡探测
    private void refreshSim() {
        simHandles.clear();
        simLabels.clear();
        TelecomManager tcm = (TelecomManager) getSystemService(TELECOM_SERVICE);
        if (tcm == null) { setSimInfo("SIM: 读不到 TelecomManager", true); return; }
        try {
            List<PhoneAccountHandle> handles = tcm.getCallCapablePhoneAccounts();
            if (handles != null) {
                for (PhoneAccountHandle h : handles) {
                    if (h == null) continue;
                    String label = null;
                    try {
                        PhoneAccount pa = tcm.getPhoneAccount(h);
                        if (pa != null && pa.getLabel() != null) label = String.valueOf(pa.getLabel());
                    } catch (Throwable ignore) {}
                    if (label == null) label = h.getId();
                    int idx = simLabels.size() + 1;
                    simLabels.add("SIM" + idx + ":" + label);
                    simHandles.add(h);
                    log("发现卡 " + idx + ": " + label);
                }
            }
        } catch (Throwable t) {
            log("枚举 PhoneAccount 失败: " + t);
        }
        String sub = "";
        try {
            SubscriptionManager sm = (SubscriptionManager) getSystemService(TELEPHONY_SUBSCRIPTION_SERVICE);
            if (sm != null) {
                List<SubscriptionInfo> infos = sm.getActiveSubscriptionInfoList();
                if (infos != null) {
                    StringBuilder sb = new StringBuilder();
                    for (SubscriptionInfo si : infos) {
                        sb.append("[slot").append(si.getSimSlotIndex()).append("] ")
                          .append(si.getDisplayName()).append("  ");
                    }
                    sub = sb.toString();
                }
            }
        } catch (Throwable ignore) {}
        if (simHandles.isEmpty()) {
            setSimInfo("未发现可拨号 SIM（需要电话权限，可点「刷新卡」）" +
                    (sub.isEmpty() ? "" : "\n系统里的卡: " + sub), true);
        } else {
            setSimInfo("可拨号卡: " + simLabels.toString() + (sub.isEmpty() ? "" : "\n系统卡: " + sub), false);
        }
    }

    private void setSimInfo(String s, boolean bad) {
        if (tvSimInfo == null) return;
        tvSimInfo.setText(s);
        tvSimInfo.setTextColor(bad ? UiKit.TERTIARY : UiKit.ON_SURFACE_VAR);
    }

    // ================================================================= 自动拨号
    private void startDial() {
        if (dialing) { toast("正在拨号中"); return; }
        phone1 = etPhone1.getText().toString().trim();
        phone2 = etPhone2.getText().toString().trim();

        if (modeIndex == MODE_SIMBIND) {
            if (phone1.isEmpty() || phone2.isEmpty()) { toast("双卡模式：号码1、号码2 都要填"); return; }
            if (simHandles.size() < 2) {
                toast("只找到 " + simHandles.size() + " 张可拨号卡，需要两张");
                log("✗ 双卡模式不可用：可拨号卡 " + simHandles.size() + " 个（点「刷新卡」）");
                return;
            }
        } else if (modeIndex == MODE_ROUND) {
            if (phone1.isEmpty() || phone2.isEmpty()) { toast("轮流模式：两个号码都要填"); return; }
        } else {
            if (phone1.isEmpty()) { toast("号码1 必填"); return; }
        }
        try {
            dialTotal = Integer.parseInt(etTimes.getText().toString().trim());
            talkMs = Long.parseLong(etTalk.getText().toString().trim()) * 1000L;
            gapMs = Long.parseLong(etGap.getText().toString().trim()) * 1000L;
        } catch (Exception e) { toast("次数/时长/间隔要填数字"); return; }
        if (dialTotal <= 0) { toast("次数要 > 0"); return; }
        if (talkMs < 1000) { toast("通话时长至少 1 秒"); return; }

        // 解析成功说明这组参数是合法的，落盘（onPause 也会存，这里存一份解析后的规范值）
        saveInputs();

        dialing = true;
        dialIndex = 0; count1 = 0; count2 = 0; roundIdx = 0;
        totalCalls = (modeIndex == MODE_SINGLE) ? dialTotal : dialTotal * 2;

        log("===== 开始 =====");
        if (modeIndex == MODE_SIMBIND) {
            log("模式: 双卡绑定 | " + simLabels.get(0) + "→号码1 " + phone1
                    + " | " + simLabels.get(1) + "→号码2 " + phone2);
        } else if (modeIndex == MODE_ROUND) {
            log("模式: 轮流拨打 | 号码1 " + phone1 + " → 号码2 " + phone2);
        } else {
            log("模式: 单号 | " + phone1);
        }
        log("每号 " + dialTotal + " 通 | 通话 " + (talkMs / 1000) + "s + 间隔 " + (gapMs / 1000) + "s");
        if (!HangupService.isEnabled(MainActivity.this)) {
            log("⚠ 无障碍未开启 → 到点无法自动挂断（点右上角药丸）");
            toast("无障碍未开启，到点可能挂不断");
        }
        refreshA11yChip();
        applyMainButton();
        status("准备拨号…");
        dialNext();
    }

    private void finishDial() {
        dialing = false;
        applyMainButton();
        status("全部完成");
        tvProgressLabel.setText("全部完成");
        log("===== 结束：共拨 " + (count1 + count2) + " 通 =====");
    }

    private void dialNext() {
        if (!dialing) return;

        final String number;
        final String who;
        final PhoneAccountHandle handle;

        if (modeIndex == MODE_SIMBIND) {
            if (count1 >= dialTotal && count2 >= dialTotal) { finishDial(); return; }
            if (roundIdx == 0 && count1 < dialTotal) {
                handle = simHandles.get(0); who = simLabels.get(0) + "→号码1"; number = phone1;
                count1++; roundIdx = 1;
            } else if (count2 < dialTotal) {
                handle = simHandles.get(1); who = simLabels.get(1) + "→号码2"; number = phone2;
                count2++; roundIdx = 0;
            } else if (count1 < dialTotal) {
                handle = simHandles.get(0); who = simLabels.get(0) + "→号码1"; number = phone1;
                count1++; roundIdx = 1;
            } else { finishDial(); return; }
        } else if (modeIndex == MODE_ROUND) {
            handle = null;
            if (roundIdx == 0 && count1 < dialTotal) {
                number = phone1; who = "号码1"; count1++; roundIdx = 1;
            } else if (count2 < dialTotal) {
                number = phone2; who = "号码2"; count2++; roundIdx = 0;
            } else if (count1 < dialTotal) {
                number = phone1; who = "号码1"; count1++; roundIdx = 1;
            } else { finishDial(); return; }
        } else {
            handle = null;
            if (count1 >= dialTotal) { finishDial(); return; }
            number = phone1; who = "号码1"; count1++;
        }

        dialIndex++;
        status("拨打中 " + dialIndex + "/" + totalCalls);
        tvProgressLabel.setText("第 " + dialIndex + " 通进行中");
        log("[" + dialIndex + "] " + who + " -> " + number + (handle != null ? "  (指定卡)" : ""));
        try {
            placeCall(number, handle);
        } catch (Exception e) {
            log("拨打失败: " + e);
            status("拨打失败");
            dialing = false;
            applyMainButton();
            return;
        }
        ui.postDelayed(new Runnable(){ public void run(){ hangup(); }}, talkMs);
        ui.postDelayed(new Runnable(){ public void run(){ dialNext(); }}, talkMs + gapMs);
    }

    private void placeCall(String number, PhoneAccountHandle handle) {
        Uri uri = Uri.fromParts("tel", number, null);
        if (handle != null) {
            TelecomManager tcm = (TelecomManager) getSystemService(TELECOM_SERVICE);
            if (tcm == null) throw new IllegalStateException("no TelecomManager");
            android.os.Bundle extras = new android.os.Bundle();
            extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle);
            tcm.placeCall(uri, extras);
            log("  placeCall 指定卡: " + handle.getId());
        } else {
            Intent it = new Intent(Intent.ACTION_CALL, uri);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(it);
        }
    }

    private void stopDial() {
        if (!dialing) { toast("没有在进行"); return; }
        dialing = false;
        applyMainButton();
        status("已手动停止");
        tvProgressLabel.setText("已停止");
        log("手动停止（已拨 " + count1 + " / " + count2 + "）");
        hangup();
    }

    /**
     * 挂断四级兜底：endCall() → ITelephony 反射 → getITelephony 反射 → 无障碍点击
     * （本版只实现 endCall + 无障碍两路，另外两路在无系统权限时不可用且会拉长失败时间）
     */
    private void hangup() {
        if (!swAutoHangup.isChecked()) return;
        new Thread(new Runnable(){ public void run(){
            String tried = "";
            try {
                TelecomManager tcm = (TelecomManager) getSystemService(TELECOM_SERVICE);
                if (tcm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    tried += "endCall() ";
                    if (tcm.endCall()) { log("挂断成功 (TelecomManager.endCall)"); return; }
                    log("endCall() 返回 false（权限/appops 被 ROM 拦）");
                }
            } catch (Throwable t) {
                log("endCall() 异常: " + t.getClass().getSimpleName());
            }
            if (!HangupService.isEnabled(MainActivity.this)) {
                log("挂断失败：" + tried.trim() + " 均不可用");
                log("  → 点右上角「无障碍」药丸去开启");
                status("挂断失败");
                refreshA11yChip();
                return;
            }
            log("走无障碍点击挂断按钮...");
            final boolean ok = HangupService.clickHangup();
            ui.post(new Runnable(){ public void run(){
                if (ok) { log("挂断成功 (无障碍点击)"); status("已挂断"); }
                else { log("挂断失败 (无障碍没找到挂断按钮)"); status("挂断失败"); }
            }});
        }}).start();
    }

    // ================================================================= 权限
    private void askPermissions() {
        List<String> need = new ArrayList<String>();
        for (String p : new String[]{
                Manifest.permission.CALL_PHONE,
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.ANSWER_PHONE_CALLS,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION}) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) need.add(p);
        }
        if (!need.isEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            requestPermissions(need.toArray(new String[0]), REQ);
        } else {
            log("运行时权限已全部授予 ✓");
        }
    }

    @Override public void onRequestPermissionsResult(int rc, String[] ps, int[] gr) {
        super.onRequestPermissionsResult(rc, ps, gr);
        for (int i = 0; i < ps.length; i++) {
            log("权限 " + ps[i].replace("android.permission.", "") + " -> " +
                    (gr[i] == PackageManager.PERMISSION_GRANTED ? "已授权" : "拒绝"));
        }
        refreshSim();
    }

    // ================================================================= 小工具
    private void log(final String s) {
        ui.post(new Runnable(){ public void run(){
            if (tvLog == null) return;
            tvLog.append(s + "\n");
            View p = (View) tvLog.getParent();
            if (p instanceof ScrollView) ((ScrollView) p).fullScroll(View.FOCUS_DOWN);
        }});
    }

    /** 状态文字 + 进度条，一处统一刷新 */
    private void status(final String s) {
        ui.post(new Runnable(){ public void run(){
            if (tvStatus != null) tvStatus.setText(s);
            if (tvProgressNum != null) tvProgressNum.setText((count1 + count2) + " / " + totalCalls);
            if (pbProgress != null) {
                pbProgress.setRatio(totalCalls <= 0 ? 0f : (float) (count1 + count2) / totalCalls);
            }
        }});
    }

    /** 主按钮在「开始 / 停止」两态间切换，配色跟着换 */
    private void applyMainButton() {
        if (btnMain == null) return;
        if (dialing) {
            btnMain.setText("停止");
            btnMain.setTextColor(UiKit.ON_ERROR);
            btnMain.setBackground(k.buttonBg(UiKit.ERROR));
        } else {
            btnMain.setText("开始");
            btnMain.setTextColor(UiKit.ON_PRIMARY);
            btnMain.setBackground(k.buttonBg(UiKit.PRIMARY));
        }
        if (fabHangup != null) fabHangup.setEnabled(true);
    }

    private void toast(final String s) {
        ui.post(new Runnable(){ public void run(){
            Toast.makeText(MainActivity.this, s, Toast.LENGTH_SHORT).show();
        }});
    }

    private void buzz() { buzz(20); }

    private void buzz(final int ms) {
        ui.post(new Runnable(){ public void run(){
            try {
                android.os.Vibrator v = (android.os.Vibrator) getSystemService(VIBRATOR_SERVICE);
                if (v != null && v.hasVibrator()) v.vibrate(ms);
            } catch (Throwable ignore) {}
        }});
    }
}
