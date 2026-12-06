package com.example.modemtest;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 网络自动化测试页面。
 *
 * 引擎状态放在 {@link Holder} 静态持有：测试过程中必然会被切到系统设置页
 * （要读那个窗口的控件树），Activity 会进后台、可能被回收。回来后必须能重新
 * 接上正在跑的测试并看到之前的日志，否则「跑着跑着界面变空白」比不跑还糟。
 */
public class NetTestActivity extends Activity implements NetTestEngine.Listener {

    private static final String PREF = "nettest";
    private static final int LOG_MAX = 500;

    // ------------------------------------------------------------ 跨重建状态

    static final class Holder {
        static NetTestEngine engine;
        static final List<String> logs = new ArrayList<String>();
        static final List<NetTestEngine.Step> steps = new ArrayList<NetTestEngine.Step>();
        static int done = 0, total = 0;
        static String lastLabel = "";
        static String reportPath = null;
        static NetTestActivity ui = null;

        static void log(String s) {
            logs.add(s);
            while (logs.size() > LOG_MAX) logs.remove(0);
            final NetTestActivity a = ui;
            if (a != null) a.appendLog(s);
        }

        static boolean running() {
            return engine != null && engine.running();
        }
    }

    private UiKit k;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private EditText etCycles, etGap, etScan, etPrefWait, etOnHold, etOffHold;
    private UiKit.Segmented segSim;
    private UiKit.M3Switch swAirplane, swWifi, swBt, swSearch, swSim, swPrefs;
    private final List<TextView> prefChips = new ArrayList<TextView>();
    private final List<String> prefSelected = new ArrayList<String>();

    private TextView btnRun, tvProgressLabel, tvProgressNum, tvLog, tvA11y, tvResult;
    private TextView tvHeroState;
    private final TextView[] itemStatus = new TextView[6];
    private LinearLayout logCard;
    private UiKit.M3Progress pbProgress;
    private ScrollView svLog;
    private ScrollView svPage;
    private SharedPreferences sp;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // 测试要跑几分钟并且必然离开本页面，屏幕不能灭
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        sp = getSharedPreferences(PREF, MODE_PRIVATE);
        k = new UiKit(this);
        applyStatusBar();
        setContentView(buildUi());
        restoreInputs();
        Holder.ui = this;
        replayState();
        refreshA11yChip();

        // 恢复输入后必须把页面拉回顶部：apply() 依次 setText 时最后处理的输入框
        // 会把自己的 requestRectangleOnScreen 顶上去，结果一进页面看到的是
        // 「飞行开保持」那几行、标题和返回按钮都被滚走了。
        ui.post(new Runnable() {
            public void run() {
                if (svPage != null) {
                    svPage.scrollTo(0, 0);
                }
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        Holder.ui = this;
        refreshA11yChip();
        applyRunButton();
    }

    @Override
    protected void onPause() {
        saveInputs();
        Holder.ui = null;
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (Holder.ui == this) Holder.ui = null;
        super.onDestroy();
    }

    private void applyStatusBar() {
        try {
            getWindow().setStatusBarColor(UiKit.SURFACE);
            getWindow().setNavigationBarColor(UiKit.SURFACE);
            getWindow().getDecorView().setSystemUiVisibility(0);
        } catch (Throwable ignore) { }
    }

    // ============================================================ 布局

    private View buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(UiKit.SURFACE);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setClipToPadding(false);
        svPage = sv;
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = k.dp(16);
        col.setPadding(pad, k.dp(12), pad, k.dp(112));
        sv.addView(col, new FrameLayout.LayoutParams(-1, -2));
        root.addView(sv, new FrameLayout.LayoutParams(-1, -1));

        col.addView(buildHeader());
        col.addView(buildHero());
        col.addView(buildCardItems());
        col.addView(buildCardParams());
        col.addView(buildEntryRow());
        logCard = buildCardLog();
        logCard.setVisibility(View.GONE);
        col.addView(logCard);

        FrameLayout.LayoutParams nlp = new FrameLayout.LayoutParams(-1, -2);
        nlp.gravity = Gravity.BOTTOM;
        root.addView(k.navDock(1, new UiKit.OnNav() {
            public void onNav(int i) {
                if (i == 1) return;
                buzz();
                try {
                    Intent it = new Intent(NetTestActivity.this, MainActivity.class);
                    it.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                    startActivity(it);
                    overridePendingTransition(0, 0);
                } catch (Throwable t) {
                    toast("切回拨号测试失败：" + t);
                }
            }
        }), nlp);

        // 让根容器抢走初始焦点：否则第一个 EditText 自动获焦，
        // ScrollView 会为把它滚进可视区而把页面顶到中间，进来看到的不是标题
        root.setFocusableInTouchMode(true);
        root.requestFocus();
        return root;
    }

    private LinearLayout buildHeader() {
        LinearLayout row = k.row();
        row.setGravity(Gravity.TOP);

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);

        TextView t = new TextView(this);
        t.setText("网络测试");
        t.setTextSize(22f);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setTextColor(UiKit.ON_SURFACE);
        titles.addView(t);

        TextView sub = new TextView(this);
        // 显示机型：制式能力是按机型记的，换测试机时这里一眼能看出识别到的是哪台
        sub.setText("ModemTest · " + android.os.Build.MODEL + " · Android " + android.os.Build.VERSION.RELEASE);
        sub.setTextSize(11.5f);
        sub.setTextColor(UiKit.ON_SURFACE_VAR);
        titles.addView(sub);

        tvA11y = k.chip("无障碍 未开", UiKit.ERROR);
        tvA11y.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                buzz();
                openAccessibility();
            }
        });
        k.spread(row, titles, tvA11y);
        return row;
    }

    private LinearLayout buildCardParams() {
        LinearLayout card = k.card();
        k.cardTitle(card, "参数", "改完退出即保存，下次原样恢复");

        TextView lbl = k.tag("被测卡");
        lbl.setPadding(0, k.dp(12), 0, k.dp(6));
        card.addView(lbl);
        segSim = new UiKit.Segmented(this, k, new String[]{"双卡", "SIM1", "SIM2"}, 0);
        card.addView(segSim, new LinearLayout.LayoutParams(-1, k.dp(48)));

        LinearLayout r1 = k.row();
        etCycles = k.blockInput("", "1");
        etGap = k.blockInput("", "3");
        etScan = k.blockInput("", "150");
        k.addCell(r1, k.field("总轮数", etCycles));
        k.addCell(r1, k.field("项间间隔 (s)", etGap));
        k.addCell(r1, k.field("搜网超时 (s)", etScan));
        card.addView(r1);

        LinearLayout r2 = k.row();
        etPrefWait = k.blockInput("", "10");
        etOnHold = k.blockInput("", "3");
        etOffHold = k.blockInput("", "6");
        k.addCell(r2, k.field("制式预算 (s)", etPrefWait));
        k.addCell(r2, k.field("飞行开保持 (s)", etOnHold));
        k.addCell(r2, k.field("飞行关保持 (s)", etOffHold));
        card.addView(r2);

        TextView hint = k.tag("搜网扫完实测 100~125s，超时别低于 150。"
                + "飞行模式保持时间太短，紧接的搜网会被系统直接拒绝。");
        hint.setPadding(0, k.dp(10), 0, 0);
        card.addView(hint);

        LinearLayout actions = k.row();
        actions.addView(k.textButton("恢复默认", new View.OnClickListener() {
            public void onClick(View v) {
                buzz();
                resetDefaults();
            }
        }));
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, -2);
        alp.topMargin = k.dp(4);
        actions.setLayoutParams(alp);
        card.addView(actions);
        return card;
    }

    private LinearLayout buildCardItems() {
        LinearLayout card = k.card();
        k.cardTitle(card, "测试项", "没勾的不执行");

        swAirplane = k.switchView(true);
        card.addView(itemRow(0, "飞行模式开关", "开 → 保持 → 关 → 保持", swAirplane));

        swWifi = k.switchView(false);
        card.addView(itemRow(1, "WLAN 开关", "下拉快捷设置 → 互联网面板，开 → 关，测完还原", swWifi));

        swBt = k.switchView(false);
        card.addView(itemRow(2, "蓝牙开关", "连接偏好设置 → 蓝牙，开 → 关，测完还原", swBt));

        swSearch = k.switchView(true);
        card.addView(itemRow(3, "搜网", "关自动选网，统计运营商数量", swSearch));

        swSim = k.switchView(true);
        card.addView(itemRow(4, "SIM 停用 / 启用", "点开关 + 走完启用引导", swSim));

        swPrefs = k.switchView(false);
        card.addView(itemRow(5, "首选网络类型", "逐项切换并校验回显值", swPrefs));

        // 制式多选：没勾的制式不会被切换
        TextView lbl = k.tag("只在勾选的制式之间切换");
        lbl.setPadding(k.dp(2), k.dp(14), 0, k.dp(8));
        card.addView(lbl);

        LinearLayout chips = k.row();
        String[] types = {NetTestEngine.PREF_5G, NetTestEngine.PREF_LTE,
                NetTestEngine.PREF_3G, NetTestEngine.PREF_2G};
        for (final String type : types) {
            final TextView chip = new TextView(this);
            chip.setText(shortName(type));
            chip.setTextSize(13f);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(k.dp(14), k.dp(9), k.dp(14), k.dp(9));
            chip.setClickable(true);
            chip.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    buzz();
                    if (!supported(type)) {
                        toast(android.os.Build.MODEL + " 的设置里没有 "
                                + shortName(type) + " 选项，该制式跳过");
                        return;
                    }
                    if (prefSelected.contains(type)) prefSelected.remove(type);
                    else prefSelected.add(type);
                    paintChips();
                }
            });
            chips.addView(chip, new LinearLayout.LayoutParams(0, -2, 1f));
            prefChips.add(chip);
        }
        card.addView(chips);
        paintChips();
        return card;
    }

    /**
     * 「左标题 + 右开关」一行。
     *
     * 开关必须包在 FrameLayout 里再放进 row：M3Switch.onMeasure 里直接
     * setMeasuredDimension(trackW, trackH)，无视父给的 spec，放在水平
     * LinearLayout 里会把整行高度拉成 32dp，左边两行文字的第二行就被裁掉半截。
     */
    private LinearLayout itemRow(int idx, String title, String sub, View control) {
        LinearLayout row = k.row();

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setPadding(0, k.dp(9), 0, k.dp(9));
        row.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(14.5f);
        t.setTextColor(UiKit.ON_SURFACE);
        t.setIncludeFontPadding(false);
        left.addView(t, new LinearLayout.LayoutParams(-1, -2));

        TextView s = new TextView(this);
        s.setText(sub);
        s.setTextSize(11.5f);
        s.setTextColor(UiKit.ON_SURFACE_VAR);
        s.setIncludeFontPadding(false);
        s.setPadding(0, k.dp(4), 0, 0);
        left.addView(s, new LinearLayout.LayoutParams(-1, -2));

        TextView st = new TextView(this);
        st.setText("待测");
        st.setTextSize(11.5f);
        st.setTextColor(UiKit.ON_SURFACE_VAR);
        st.setIncludeFontPadding(false);
        st.setPadding(0, k.dp(3), 0, 0);
        left.addView(st, new LinearLayout.LayoutParams(-1, -2));
        if (idx >= 0 && idx < itemStatus.length) itemStatus[idx] = st;

        FrameLayout box = new FrameLayout(this);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL);
        box.addView(control, blp);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-2, -2);
        rlp.leftMargin = k.dp(12);
        row.addView(box, rlp);
        return row;
    }

    /**
     * 状态 Hero（代原「运行」卡）：当前步 + 大号步数 + 进度 + 开始/停止。
     * 报告目录挪到底部的入口卡，恢复默认挪到参数卡尾部。
     */
    private LinearLayout buildHero() {
        LinearLayout card = k.heroCard();

        tvHeroState = k.tag("待机", UiKit.ON_PRIMARY_CONTAINER);
        tvHeroState.setTextSize(12f);
        card.addView(tvHeroState);

        tvProgressLabel = k.tag("待开始", UiKit.ON_PRIMARY_CONTAINER);
        tvProgressLabel.setTextSize(13f);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-1, -2);
        llp.topMargin = k.dp(4);
        card.addView(tvProgressLabel, llp);

        tvProgressNum = new TextView(this);
        tvProgressNum.setText("0 / 0 步");
        tvProgressNum.setTextSize(24f);
        tvProgressNum.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tvProgressNum.setTextColor(UiKit.ON_PRIMARY_CONTAINER);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-1, -2);
        nlp.topMargin = k.dp(3);
        card.addView(tvProgressNum, nlp);

        TextView note = k.tag("⚠ 测试期间会自动切到系统设置页，请勿锁屏", UiKit.ON_PRIMARY_CONTAINER);
        note.setTextSize(11f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = k.dp(4);
        card.addView(note, tlp);

        pbProgress = new UiKit.M3Progress(this);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, k.dp(8));
        plp.topMargin = k.dp(8);
        card.addView(pbProgress, plp);

        tvResult = k.tag("", UiKit.ON_PRIMARY_CONTAINER);
        tvResult.setPadding(0, k.dp(6), 0, 0);
        card.addView(tvResult);

        btnRun = k.button("开始测试", UiKit.PRIMARY, UiKit.ON_PRIMARY, 44);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, k.dp(44));
        blp.topMargin = k.dp(10);
        btnRun.setLayoutParams(blp);
        btnRun.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                buzz();
                if (Holder.running()) stopTest();
                else startTest();
            }
        });
        card.addView(btnRun);
        return card;
    }

    /** 底部并排入口：运行日志（展开/收起下面的日志卡） + 测试报告（打开报告目录） */
    private LinearLayout buildEntryRow() {
        LinearLayout r = k.row();
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.topMargin = k.dp(12);
        r.setLayoutParams(rlp);

        LinearLayout logE = k.entryCard("运行日志", "展开 / 收起");
        logE.setClickable(true);
        logE.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                buzz();
                if (logCard != null) {
                    logCard.setVisibility(logCard.getVisibility() == View.VISIBLE
                            ? View.GONE : View.VISIBLE);
                }
            }
        });
        LinearLayout repE = k.entryCard("测试报告", "打开报告目录");
        repE.setClickable(true);
        repE.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                buzz();
                openReportDir();
            }
        });
        k.addCell(r, logE);
        k.addCell(r, repE);
        return r;
    }

    private LinearLayout buildCardLog() {
        LinearLayout card = k.card();
        LinearLayout head = k.row();
        TextView t = new TextView(this);
        t.setText("日志");
        t.setTextSize(15f);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setTextColor(UiKit.ON_SURFACE);
        k.spread(head, t, k.textButton("清空", new View.OnClickListener() {
            public void onClick(View v) {
                buzz();
                Holder.logs.clear();
                tvLog.setText("");
            }
        }));
        card.addView(head);

        svLog = new ScrollView(this);
        svLog.setBackgroundColor(UiKit.SURFACE_LOWEST);
        tvLog = k.mono(11.5f, UiKit.ON_SURFACE_VAR);
        tvLog.setTextIsSelectable(true);
        tvLog.setPadding(k.dp(12), k.dp(10), k.dp(12), k.dp(10));
        svLog.addView(tvLog, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, k.dp(260));
        lp.topMargin = k.dp(10);
        svLog.setLayoutParams(lp);
        card.addView(svLog);
        return card;
    }

    // ============================================================ 测试项状态行

    /** Step 名 / progress 标签 -> 测试项下标（引擎命名：飞行模式开关 / WLAN 开关 / 蓝牙开关 / SIMx 搜网 / SIMx 停用/启用 / SIMx 制式 → …） */
    private static int itemIndexFor(String name) {
        if (name == null) return -1;
        if (name.contains("飞行")) return 0;
        if (name.contains("WLAN")) return 1;
        if (name.contains("蓝牙")) return 2;
        if (name.contains("搜网")) return 3;
        if (name.contains("停用")) return 4;
        if (name.contains("制式")) return 5;
        return -1;
    }

    private void setItemStatus(int idx, String text, int color) {
        if (idx < 0 || idx >= itemStatus.length || itemStatus[idx] == null) return;
        itemStatus[idx].setText(text);
        itemStatus[idx].setTextColor(color);
    }

    /** 已完成一步 -> 状态行显示结果（同一项多步/多轮时以最新一步为准） */
    private void applyStepStatus(NetTestEngine.Step st) {
        int idx = itemIndexFor(st.name);
        if (idx < 0) return;
        if (st.pass) {
            setItemStatus(idx, "✓ 通过 · " + String.format(java.util.Locale.US, "%.1f", st.seconds) + "s",
                    UiKit.OK);
        } else {
            setItemStatus(idx, "✗ 失败", UiKit.ERROR);
        }
    }

    /** 某项开跑 -> 状态行标「进行中」；已有结果的不降级（record 的 onProgress 紧跟 onStep，会把刚通过的又标回进行中） */
    private void markItemRunning(String label) {
        int idx = itemIndexFor(label);
        if (idx < 0 || idx >= itemStatus.length || itemStatus[idx] == null) return;
        if ("待测".equals(itemStatus[idx].getText().toString())) {
            setItemStatus(idx, "进行中", UiKit.PRIMARY);
        }
    }

    private void resetItemStatuses() {
        for (int i = 0; i < itemStatus.length; i++) {
            setItemStatus(i, "待测", UiKit.ON_SURFACE_VAR);
        }
    }

    // ============================================================ 入参

    private int num(EditText et, int def, int min, int max) {
        try {
            String s = et.getText().toString().trim();
            if (s.length() == 0) return def;
            int v = Integer.parseInt(s);
            return Math.max(min, Math.min(max, v));
        } catch (Throwable t) {
            return def;
        }
    }

    private NetTestEngine.Params collect() {
        NetTestEngine.Params p = new NetTestEngine.Params();
        p.cycles = num(etCycles, 1, 1, 99);
        p.gapMs = num(etGap, 3, 0, 600) * 1000;
        p.scanTimeoutMs = num(etScan, 150, 30, 600) * 1000;
        p.prefSettleMs = num(etPrefWait, 10, 3, 120) * 1000;
        p.onHoldMs = num(etOnHold, 3, 0, 60) * 1000;
        p.offHoldMs = num(etOffHold, 6, 0, 60) * 1000;
        p.tAirplane = swAirplane.isChecked();
        p.tWifi = swWifi.isChecked();
        p.tBt = swBt.isChecked();
        p.tSearch = swSearch.isChecked();
        p.tSim = swSim.isChecked();
        p.tPrefs = swPrefs.isChecked();
        p.simIndex = segSim.getSelected();
        p.prefTypes = new ArrayList<String>(prefSelected);
        return p;
    }

    private void apply(NetTestEngine.Params p) {
        etCycles.setText(String.valueOf(p.cycles));
        etGap.setText(String.valueOf(p.gapMs / 1000));
        etScan.setText(String.valueOf(p.scanTimeoutMs / 1000));
        etPrefWait.setText(String.valueOf(p.prefSettleMs / 1000));
        etOnHold.setText(String.valueOf(p.onHoldMs / 1000));
        etOffHold.setText(String.valueOf(p.offHoldMs / 1000));
        swAirplane.setChecked(p.tAirplane);
        swWifi.setChecked(p.tWifi);
        swBt.setChecked(p.tBt);
        swSearch.setChecked(p.tSearch);
        swSim.setChecked(p.tSim);
        swPrefs.setChecked(p.tPrefs);
        segSim.select(p.simIndex);
        prefSelected.clear();
        for (String t : p.prefTypes) {
            // 本机不支持的制式不留在选中列表里，否则界面显示"没选"但引擎还在跑它
            if (supported(t)) prefSelected.add(t);
        }
        paintChips();
    }

    private NetTestEngine.Params defaults() {
        NetTestEngine.Params p = new NetTestEngine.Params();
        p.prefTypes.add(NetTestEngine.PREF_5G);
        p.prefTypes.add(NetTestEngine.PREF_LTE);
        return p;
    }

    private void restoreInputs() {
        NetTestEngine.Params p = defaults();
        try {
            p.cycles = sp.getInt("cycles", p.cycles);
            p.gapMs = sp.getInt("gap", p.gapMs);
            p.scanTimeoutMs = sp.getInt("scan", p.scanTimeoutMs);
            p.prefSettleMs = sp.getInt("prefw", p.prefSettleMs);
            p.onHoldMs = sp.getInt("onhold", p.onHoldMs);
            p.offHoldMs = sp.getInt("offhold", p.offHoldMs);
            p.tAirplane = sp.getBoolean("t_airplane", p.tAirplane);
            p.tWifi = sp.getBoolean("t_wifi", p.tWifi);
            p.tBt = sp.getBoolean("t_bt", p.tBt);
            p.tSearch = sp.getBoolean("t_search", p.tSearch);
            p.tSim = sp.getBoolean("t_sim", p.tSim);
            p.tPrefs = sp.getBoolean("t_prefs", p.tPrefs);
            p.simIndex = sp.getInt("sim_index", p.simIndex);
            String types = sp.getString("pref_types", "");
            if (types != null && types.length() > 0) {
                p.prefTypes.clear();
                for (String s : types.split(",")) {
                    if (s.length() > 0) p.prefTypes.add(s);
                }
            }
        } catch (Throwable ignore) { }
        apply(p);
    }

    private void saveInputs() {
        try {
            NetTestEngine.Params p = collect();
            SharedPreferences.Editor e = sp.edit();
            e.putInt("cycles", p.cycles);
            e.putInt("gap", p.gapMs);
            e.putInt("scan", p.scanTimeoutMs);
            e.putInt("prefw", p.prefSettleMs);
            e.putInt("onhold", p.onHoldMs);
            e.putInt("offhold", p.offHoldMs);
            e.putBoolean("t_airplane", p.tAirplane);
            e.putBoolean("t_wifi", p.tWifi);
            e.putBoolean("t_bt", p.tBt);
            e.putBoolean("t_search", p.tSearch);
            e.putBoolean("t_sim", p.tSim);
            e.putBoolean("t_prefs", p.tPrefs);
            e.putInt("sim_index", p.simIndex);
            StringBuilder sb = new StringBuilder();
            for (String s : p.prefTypes) {
                if (sb.length() > 0) sb.append(',');
                sb.append(s);
            }
            e.putString("pref_types", sb.toString());
            e.apply();
        } catch (Throwable ignore) { }
    }

    private void resetDefaults() {
        apply(defaults());
        toast("已恢复默认");
    }

    // ============================================================ 跑

    private boolean a11yRetried = false;

    private void startTest() {
        NetTestEngine.Params p = collect();
        android.util.Log.d("NetTest", "startTest 参数: 飞行=" + p.tAirplane + " WLAN=" + p.tWifi
                + " 蓝牙=" + p.tBt + " 搜网=" + p.tSearch
                + " SIM=" + p.tSim + " 制式=" + p.tPrefs
                + " needA11y=" + needsA11y(p) + " a11yReady=" + A11y.ready());
        if (!p.tAirplane && !p.tWifi && !p.tBt && !p.tSearch && !p.tSim && !p.tPrefs) {
            toast("至少勾选一个测试项");
            return;
        }
        if (p.tPrefs && p.prefTypes.isEmpty()) {
            toast("勾选了首选网络类型，但没选制式");
            return;
        }

        // 只有需要读界面/点界面的项才检查无障碍。
        // 服务绑定是异步的，刚进页面/刚重装完可能还没连上，给一次 1.5s 宽限，
        // 而不是立刻把人踢到无障碍设置页。
        if (needsA11y(p) && !A11y.ready()) {
            if (!a11yRetried) {
                a11yRetried = true;
                toast("正在连接无障碍服务…");
                ui.postDelayed(new Runnable() {
                    public void run() {
                        startTest();
                    }
                }, 1500);
                return;
            }
            a11yRetried = false;
            toast("WLAN / 蓝牙 / 搜网 / SIM / 制式 需要无障碍服务，请先开启");
            openAccessibility();
            return;
        }
        a11yRetried = false;
        hideKeyboard();
        saveInputs();

        resetItemStatuses();
        Holder.logs.clear();
        Holder.steps.clear();
        Holder.done = 0;
        Holder.total = Math.max(p.stepCount(), 1);
        Holder.lastLabel = "";
        Holder.reportPath = null;
        Holder.logs.add("准备开始 —— 请勿锁屏，测试期间会自动切到系统设置页");
        tvLog.setText(joinLogs());
        tvResult.setText("");

        Holder.engine = new NetTestEngine(this, p, this);
        Holder.engine.start();
        applyRunButton();
        updateProgress(0, Holder.total, "启动中");
    }

    /** 本次勾选的项是否需要无障碍（飞行模式能直写就不需要） */
    private boolean needsA11y(NetTestEngine.Params p) {
        if (p.tSearch || p.tSim || p.tPrefs || p.tWifi || p.tBt) return true;
        if (!p.tAirplane) return false;
        try {
            return checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")
                    != android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return true;
        }
    }

    private void stopTest() {
        NetTestEngine e = Holder.engine;
        if (e == null) return;
        e.stop();
        btnRun.setText("正在停止…");
        btnRun.setEnabled(false);
    }

    private void applyRunButton() {
        if (btnRun == null) return;
        boolean running = Holder.running();
        if (tvHeroState != null) tvHeroState.setText(running ? "正在测试" : "待机");
        btnRun.setEnabled(true);
        btnRun.setText(running ? "停止" : "开始测试");
        btnRun.setBackground(k.buttonBg(running ? UiKit.TERTIARY : UiKit.PRIMARY));
        btnRun.setTextColor(running ? UiKit.ON_ERROR : UiKit.ON_PRIMARY);
    }

    private void replayState() {
        tvLog.setText(joinLogs());
        if (svLog != null) {
            svLog.post(new Runnable() {
                public void run() {
                    svLog.fullScroll(View.FOCUS_DOWN);
                }
            });
        }
        resetItemStatuses();
        for (NetTestEngine.Step st : Holder.steps) applyStepStatus(st);
        updateProgress(Holder.done, Holder.total, Holder.lastLabel);
        if (!Holder.running() && Holder.reportPath != null) {
            tvResult.setText("报告：" + Holder.reportPath);
        }
        applyRunButton();
    }

    private String joinLogs() {
        StringBuilder sb = new StringBuilder();
        for (String s : Holder.logs) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(s);
        }
        return sb.toString();
    }

    // ============================================================ 回调

    @Override
    public void onLog(String line) {
        Holder.log(line);
    }

    private void appendLog(String line) {
        if (tvLog == null) return;
        ui.post(new Runnable() {
            public void run() {
                tvLog.setText(joinLogs());
                if (svLog != null) svLog.fullScroll(View.FOCUS_DOWN);
            }
        });
    }

    @Override
    public void onStep(final NetTestEngine.Step s) {
        Holder.steps.add(s);
        ui.post(new Runnable() {
            public void run() {
                applyStepStatus(s);
            }
        });
    }

    @Override
    public void onProgress(final int done, final int total, final String label) {
        Holder.done = done;
        Holder.total = total;
        Holder.lastLabel = label;
        ui.post(new Runnable() {
            public void run() {
                updateProgress(done, total, label);
                if (!"结束".equals(label)) markItemRunning(label);
            }
        });
    }

    private void updateProgress(int done, int total, String label) {
        if (tvProgressLabel == null) return;
        tvProgressLabel.setText(label == null || label.length() == 0 ? "待开始" : label);
        tvProgressNum.setText(done + " / " + total + " 步");
        if (pbProgress != null) {
            pbProgress.setRatio(total <= 0 ? 0f : Math.min(1f, done * 1f / total));
        }
    }

    @Override
    public void onFinished(final String reportPath, final int pass, final int fail,
                           final boolean stopped) {
        Holder.reportPath = reportPath;
        ui.post(new Runnable() {
            public void run() {
                comeBackToFront();
                applyRunButton();
                tvResult.setText((stopped ? "已停止" : "完成")
                        + " · 通过 " + pass + " · 失败 " + fail
                        + (reportPath == null ? "" : "\n报告：" + reportPath));
                toast(stopped ? "已停止" : ("完成：通过 " + pass + "，失败 " + fail));
            }
        });
    }

    /**
     * 跑完把本页拉回前台。
     *
     * 最后一步（蓝牙 / 搜网 / SIM / 制式）会把系统设置页留在最上层，App 沉到后台，
     * 于是 onFinished 的 toast 和「完成 · 通过 N」一样都看不见 —— 12-04 那次
     * 「挂在蓝牙项」的误判就是这么来的：其实三项全过了，只是没人看得到。
     *
     * 优先 moveTaskToFront（REORDER_TASKS，normal 级，装完即得）；这条被 ROM
     * 拦掉时退回 startActivity 重排。本应用挂着系统绑定的无障碍服务，属于
     * 后台启动 Activity 的豁免情形，第二条在 targetSdk 30 上可用。
     */
    private void comeBackToFront() {
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null) {
                am.moveTaskToFront(getTaskId(), ActivityManager.MOVE_TASK_NO_USER_ACTION);
            }
        } catch (Throwable t) {
            android.util.Log.w("NetTest", "  moveTaskToFront 失败：" + t);
        }
        // 上面那条是异步动画，给 400ms 再判；没拿到焦点说明被拦了，换第二条路。
        ui.postDelayed(new Runnable() {
            public void run() {
                if (hasWindowFocus()) return;
                try {
                    Intent i = new Intent(NetTestActivity.this, NetTestActivity.class);
                    i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                    startActivity(i);
                } catch (Throwable t) {
                    android.util.Log.w("NetTest", "  startActivity 回前台失败：" + t);
                }
            }
        }, 400);
    }

    // ============================================================ 杂项

    /** 本机型已记录支持的制式（"5G,LTE,3G"）；空串 = 还没探测过，全部可选 */
    private String caps() {
        try {
            return sp.getString(NetTestEngine.capsKey(), "");
        } catch (Throwable t) {
            return "";
        }
    }

    private boolean supported(String type) {
        String c = caps();
        if (c.length() == 0) return true;      // 未知就先全放开，跑一次就知道
        String key = type.startsWith("5G") ? "5G"
                : type.startsWith("LTE") ? "LTE"
                : type.startsWith("3G") ? "3G" : "2G";
        return c.contains(key);
    }

    private void paintChips() {
        for (TextView chip : prefChips) {
            String type = fullName(chip.getText().toString());
            boolean sup = supported(type);
            boolean on = prefSelected.contains(type) && sup;
            chip.setEnabled(sup);
            chip.setTextColor(sup
                    ? (on ? UiKit.ON_PRIMARY_CONTAINER : UiKit.ON_SURFACE_VAR)
                    : UiKit.OUTLINE);
            android.graphics.drawable.GradientDrawable g =
                    new android.graphics.drawable.GradientDrawable();
            g.setCornerRadius(k.dp(14));
            g.setColor(on ? UiKit.PRIMARY_CONTAINER : UiKit.SURFACE_HIGH);
            if (!sup) g.setStroke(k.dp(1), UiKit.OUTLINE_VAR);
            chip.setBackground(g);
            chip.setAlpha(sup ? 1f : 0.55f);
        }
    }

    private static String shortName(String type) {
        if (NetTestEngine.PREF_5G.equals(type)) return "5G";
        return type;
    }

    private static String fullName(String shortName) {
        if ("5G".equals(shortName)) return NetTestEngine.PREF_5G;
        return shortName;
    }

    private void refreshA11yChip() {
        boolean on = A11y.ready();
        k.chipStyle(tvA11y, on ? "无障碍 已开" : "无障碍 未开",
                on ? UiKit.OK : UiKit.ERROR);
    }

    private void openAccessibility() {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            toast("找到 ModemTest 并打开");
        } catch (Throwable t) {
            toast("打开无障碍设置失败");
        }
    }

    private void openReportDir() {
        try {
            File dir = new NetTestEngine(this, collect(), this).reportDir();
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.parse("file://" + dir.getAbsolutePath()), "resource/folder");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            toast("没有可打开文件管理器的应用，报告在："
                    + getExternalFilesDir("reports"));
        }
    }

    private void hideKeyboard() {
        try {
            InputMethodManager im = (InputMethodManager)
                    getSystemService(INPUT_METHOD_SERVICE);
            View f = getCurrentFocus();
            if (im != null && f != null) im.hideSoftInputFromWindow(f.getWindowToken(), 0);
        } catch (Throwable ignore) { }
    }

    private void toast(final String s) {
        ui.post(new Runnable() {
            public void run() {
                android.widget.Toast.makeText(NetTestActivity.this, s,
                        android.widget.Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void buzz() {
        try {
            android.os.Vibrator v = (android.os.Vibrator)
                    getSystemService(VIBRATOR_SERVICE);
            if (v != null) v.vibrate(18);
        } catch (Throwable ignore) { }
    }
}
