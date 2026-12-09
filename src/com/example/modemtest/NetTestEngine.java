package com.example.modemtest;

import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Build;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 网络自动化测试引擎 —— PC 版 AndroidNetTest 的端上等价实现。
 *
 * 原版靠电脑上的 adb 驱动：dump 控件树 → input tap → getprop 读状态。
 * 这里全部搬到设备内，用无障碍服务完成同样的三件事：
 *   读树 → A11y.all()；点击 → A11y.click()；读状态 → Settings/TelephonyManager。
 *
 * 因此不需要 root、不需要 USB、不需要在电脑上装任何东西。
 *
 * 设计约束（踩过的坑，改代码前先读）：
 *  1) 页面之间的过渡动画会吞点击。每次操作后要么等目标控件出现、要么等
 *     文本快照稳定，绝不「点完立刻点下一个」。
 *  2) 停用的 SIM 会从 SIM 列表里消失号码、排序也会变，定位必须先按号码、
 *     再按索引、再按「已停用」标记，三级兜底。
 *  3) 飞行模式开关翻过去只要几十毫秒，但射频上下电要几秒。保持时间是参数，
 *     不是礼貌性延时——设成 0 会导致紧接的搜网被系统秒拒。
 */
public class NetTestEngine {

    // ------------------------------------------------------------ 常量

    /** 搜网失败时系统的提示语，命中即判定为「系统拒绝」而不是「只扫到 1 家」 */
    private static final String[] SCAN_ERROR_WORDS =
            {"找不到网络", "请重试", "搜索失败", "无法搜索", "暂时无法"};

    /** 首选网络类型的四个选项，文案必须与设置页完全一致 */
    public static final String PREF_5G = "5G（推荐）";
    public static final String PREF_LTE = "LTE";
    public static final String PREF_3G = "3G";
    public static final String PREF_2G = "2G";

    private static final String[] ONBOARD_BUTTONS = {"开始设置", "继续", "完成", "下一步"};

    /**
     * 停用 SIM 的确认按钮文案。
     *
     * 「关闭」是这套 ROM 的写法：弹窗标题是「要停用 TRUE-H 吗？」，
     * 左边「取消」、右边「关闭」。按语义想当然去找「停用」会一直等不到，
     * 表现为「点了开关但没停用」。
     */
    private static final String[] CONFIRM_BUTTONS =
            {"关闭", "停用", "禁用", "确定", "确认", "好", "OK"};

    private static final String T_HOME = "关于本机";
    private static final String T_NET = "网络和互联网";
    private static final String T_AIRPLANE = "飞行模式";
    private static final String T_SIM = "SIM 卡";
    private static final String T_SIM_USE = "使用此 SIM 卡";
    private static final String T_AUTO_SELECT = "自动选择网络";
    private static final String T_CHOOSE_NET = "选择网络";
    private static final String T_PREF = "首选网络类型";

    /**
     * WLAN 的抓手：快捷设置里的磁贴文案 + 「互联网」面板里的开关 id。
     *
     * 不再走 Settings$WifiSettingsActivity：这台 ROM 的 WLAN 设置页对无障碍
     * 返回空窗口根节点（uiautomator 能读、getRootInActiveWindow 拿不到），
     * 点上去也是白点。快捷设置和互联网面板都是 TYPE_SYSTEM 窗口，内容可读，
     * 面板里的开关本身 clickable，ACTION_CLICK 就能翻，不依赖手势注入。
     */
    private static final String T_WIFI_TILE = "WLAN";
    private static final String ID_WIFI_TOGGLE = "wifi_toggle";

    /**
     * 蓝牙开关不在「已连接的设备」首屏 —— 这台 ROM 把整行开关从该页删掉了，
     * 必须下钻：设置 → 已连接的设备 → 连接偏好设置 → 蓝牙 → 「启用蓝牙」。
     */
    private static final String T_CONN_PREFS = "连接偏好设置";
    private static final String T_BT_ENTRY = "蓝牙";
    private static final String T_BT_SWITCH = "启用蓝牙";

    // ------------------------------------------------------------ 参数

    public static class Params {
        public int cycles = 1;
        public int gapMs = 3000;
        public int scanTimeoutMs = 150000;
        public int prefSettleMs = 10000;
        public int onHoldMs = 3000;
        public int offHoldMs = 6000;

        public boolean tAirplane = true;
        public boolean tWifi = false;
        public boolean tBt = false;
        public boolean tSearch = true;
        public boolean tSim = true;
        public boolean tPrefs = false;

        /** 要切换的制式，取 PREF_* 常量 */
        public List<String> prefTypes = new ArrayList<String>();

        /** 测哪张卡：0 = 全部，1 = SIM1，2 = SIM2 */
        public int simIndex = 0;

        public Params copy() {
            Params p = new Params();
            p.cycles = cycles;
            p.gapMs = gapMs;
            p.scanTimeoutMs = scanTimeoutMs;
            p.prefSettleMs = prefSettleMs;
            p.onHoldMs = onHoldMs;
            p.offHoldMs = offHoldMs;
            p.tAirplane = tAirplane;
            p.tWifi = tWifi;
            p.tBt = tBt;
            p.tSearch = tSearch;
            p.tSim = tSim;
            p.tPrefs = tPrefs;
            p.prefTypes = new ArrayList<String>(prefTypes);
            p.simIndex = simIndex;
            return p;
        }

        public int stepCount() {
            int n = 0;
            int sims = simIndex == 0 ? 2 : 1;
            if (tAirplane) n++;
            if (tWifi) n++;
            if (tBt) n++;
            if (tSearch) n += sims;
            if (tSim) n += sims;
            if (tPrefs) n += sims * Math.max(prefTypes.size(), 1);
            return n * Math.max(cycles, 1);
        }
    }

    // ------------------------------------------------------------ 结果

    public static class Step {
        public String name = "";
        public boolean pass = false;
        public String detail = "";
        public double seconds = 0;
        public List<String> operators = new ArrayList<String>();
        public Double scanSeconds = null;

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("name", name);
                o.put("pass", pass);
                o.put("detail", detail);
                o.put("seconds", round2(seconds));
                if (scanSeconds != null) o.put("scan_seconds", round2(scanSeconds));
                if (!operators.isEmpty()) {
                    JSONArray a = new JSONArray();
                    for (String s : operators) a.put(s);
                    o.put("operators", a);
                }
            } catch (Exception ignore) { }
            return o;
        }
    }

    public interface Listener {
        void onLog(String line);

        void onStep(Step s);

        /** done/total 用于进度条，label 是当前动作 */
        void onProgress(int done, int total, String label);

        void onFinished(String reportPath, int passCount, int failCount, boolean stopped);
    }

    /** 用户主动停止：不算失败，也不计入结果 */
    private static class Abort extends RuntimeException {
        Abort() { super("stopped"); }
    }

    // ------------------------------------------------------------ 状态

    private final Context ctx;
    private final Params p;
    private final Listener cb;
    private volatile boolean stopping = false;
    private Thread worker;

    private int doneCount = 0;
    private int totalCount = 0;
    private final List<Step> steps = new ArrayList<Step>();
    private final long startedAt = System.currentTimeMillis();

    public NetTestEngine(Context ctx, Params params, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.p = params.copy();
        this.cb = listener;
        this.totalCount = Math.max(p.stepCount(), 1);
    }

    public Params params() {
        return p;
    }

    public boolean running() {
        return worker != null && worker.isAlive();
    }

    public void start() {
        if (running()) return;
        A11y.abortWaits = false;
        worker = new Thread(new Runnable() {
            public void run() {
                loop();
            }
        }, "nettest");
        worker.start();
    }

    /** 立即停止：不走完当前步骤，也不恢复设备状态（与 PC 版行为一致） */
    public void stop() {
        stopping = true;
        A11y.abortWaits = true;
        Thread w = worker;
        if (w != null) w.interrupt();
    }

    public boolean isStopping() {
        return stopping;
    }

    private void checkStop() {
        if (stopping) throw new Abort();
    }

    // ------------------------------------------------------------ 主循环

    private void loop() {
        String reportPath = null;
        int pass = 0, fail = 0;
        boolean stopped = false;

        try {
            log("开始测试：" + describePlan());
            // 只有真正要读界面/点界面的项才要求无障碍。
            // 飞行模式走直写 Settings 时不碰任何界面——它是唯一能在
            // 无障碍关着的情况下跑的项，不该被统一前置检查挡掉。
            if (needsA11y() && !A11y.ready()) {
                log("无障碍服务未开启 —— WLAN / 蓝牙 / 搜网 / SIM 停用 / 制式切换都要点系统设置页");
                Step s = new Step();
                s.name = "前置检查";
                s.pass = false;
                s.detail = "无障碍服务未开启。飞行模式可单独跑，其余项请先到"
                        + " 设置 → 辅助功能 里打开 ModemTest";
                record(s);
                throw new Abort();
            }

            for (int c = 1; c <= Math.max(p.cycles, 1); c++) {
                checkStop();
                log("======== 第 " + c + "/" + Math.max(p.cycles, 1) + " 轮 ========");

                if (p.tAirplane) {
                    checkStop();
                    progress("飞行模式开关");
                    Step s = testAirplane();
                    record(s);
                    gap();
                }

                if (p.tWifi) {
                    checkStop();
                    progress("WLAN 开关");
                    Step s = testWifi();
                    record(s);
                    gap();
                }

                if (p.tBt) {
                    checkStop();
                    progress("蓝牙开关");
                    Step s = testBt();
                    record(s);
                    gap();
                }

                if (p.tSearch) {
                    for (int sim : simsToTest()) {
                        checkStop();
                        progress("SIM" + sim + " 搜网");
                        Step s = testNetworkSearch(sim);
                        record(s);
                        gap();
                    }
                }

                if (p.tSim) {
                    for (int sim : simsToTest()) {
                        checkStop();
                        progress("SIM" + sim + " 停用/启用");
                        Step s = testSimToggle(sim);
                        record(s);
                        gap();
                    }
                }

                if (p.tPrefs) {
                    for (int sim : simsToTest()) {
                        for (String type : p.prefTypes) {
                            checkStop();
                            progress("SIM" + sim + " 制式 → " + type);
                            Step s = testPrefType(sim, type);
                            record(s);
                            gap();
                        }
                    }
                }
            }
        } catch (Abort a) {
            stopped = true;
            log("已停止");
        } catch (Throwable t) {
            log("异常中止：" + t);
            stopped = true;
        } finally {
            A11y.abortWaits = false;
            for (Step s : steps) {
                if (s.pass) pass++;
                else fail++;
            }
            reportPath = writeReport(pass, fail, stopped);
            finish(reportPath, pass, fail, stopped);
        }
    }

    /**
     * 本次勾选的项里，有没有必须依赖无障碍的。
     *
     * 搜网 / SIM 停用 / 制式切换都要读系统设置页、点界面上的控件，必须无障碍；
     * 飞行模式只要拿到 WRITE_SECURE_SETTINGS 就直写系统设置，与界面无关，
     * 所以「只勾飞行模式 + 已授权」时可以完全不开无障碍。
     */
    private boolean needsA11y() {
        if (p.tSearch || p.tSim || p.tPrefs || p.tWifi || p.tBt) return true;
        return p.tAirplane && !canWriteSecureSettings();
    }

    private List<Integer> simsToTest() {        List<Integer> out = new ArrayList<Integer>();
        if (p.simIndex == 0) {
            out.add(1);
            out.add(2);
        } else {
            out.add(p.simIndex);
        }
        return out;
    }

    private String describePlan() {
        StringBuilder sb = new StringBuilder();
        sb.append("轮数 ").append(Math.max(p.cycles, 1));
        sb.append(" · 项间间隔 ").append(p.gapMs / 1000).append("s");
        sb.append(" · 搜网超时 ").append(p.scanTimeoutMs / 1000).append("s");
        sb.append(" · 被测卡 ").append(p.simIndex == 0 ? "双卡" : ("SIM" + p.simIndex));
        sb.append(" · 项目 ");
        List<String> t = new ArrayList<String>();
        if (p.tAirplane) t.add("飞行模式");
        if (p.tWifi) t.add("WLAN");
        if (p.tBt) t.add("蓝牙");
        if (p.tSearch) t.add("搜网");
        if (p.tSim) t.add("SIM停用");
        if (p.tPrefs) t.add("制式:" + p.prefTypes);
        sb.append(t.isEmpty() ? "（未勾选任何项）" : t.toString());
        return sb.toString();
    }

    private void gap() {
        if (p.gapMs <= 0) return;
        long deadline = System.currentTimeMillis() + p.gapMs;
        while (System.currentTimeMillis() < deadline) {
            checkStop();
            A11y.sleep(Math.min(200, deadline - System.currentTimeMillis()));
        }
    }

    // ============================================================ 1. 飞行模式

    private Step testAirplane() {
        long t0 = System.currentTimeMillis();
        Step s = new Step();
        s.name = "飞行模式开关";
        boolean onOk = false, offOk = false;
        boolean direct = canWriteSecureSettings();
        try {
            log("  驱动方式：" + (direct ? "直写 Settings（快）" : "无障碍点界面（慢）"));

            // 基线：确保当前是关闭态，否则「开启」这一步测不出来
            if (airplaneOn()) {
                boolean closed = direct ? airplaneDirect(false) : airplaneByUi(false);
                if (!closed) log("  基线：飞行模式原为开启，无法关闭");
            }

            onOk = direct ? airplaneDirect(true) : airplaneByUi(true);
            if (onOk && p.onHoldMs > 0) {
                log("  飞行模式已开启，保持 " + (p.onHoldMs / 1000f) + "s 等射频下电");
                hold(p.onHoldMs);
            } else if (!onOk) {
                log("  开启失败（当前=" + (airplaneOn() ? "开" : "关") + "）");
            }

            offOk = direct ? airplaneDirect(false) : airplaneByUi(false);
            if (offOk && p.offHoldMs > 0) {
                log("  飞行模式已关闭，保持 " + (p.offHoldMs / 1000f) + "s 等重新注册");
                hold(p.offHoldMs);
            } else if (!offOk) {
                log("  关闭失败（当前=" + (airplaneOn() ? "开" : "关") + "）");
            }

            s.pass = onOk && offOk;
            s.detail = (direct ? "[直写] " : "[界面] ")
                    + "开启=" + (onOk ? "OK" : "FAIL")
                    + "（保持" + (p.onHoldMs / 1000) + "s）"
                    + " 关闭=" + (offOk ? "OK" : "FAIL")
                    + "（保持" + (p.offHoldMs / 1000) + "s）"
                    + " 当前=" + (airplaneOn() ? "开" : "关");
        } catch (Abort a) {
            throw a;
        } catch (Throwable t) {
            s.detail = "异常: " + t;
        } finally {
            // 无论成败都要把飞行模式关掉，否则下一项全废
            if (!stopping && airplaneOn()) {
                log("  兜底：测试结束，关闭飞行模式");
                if (!airplaneDirect(false)) airplaneByUi(false);
                waitToggle(false, 6000);
            }
            s.seconds = (System.currentTimeMillis() - t0) / 1000.0;
        }
        return s;
    }

    // ============================================================ 1b. WLAN / 蓝牙

    private static final int RADIO_WIFI = 0;
    private static final int RADIO_BT = 1;

    /** WLAN 可达性：0=没试过 1=互联网面板能开 2=开不了 */
    private int wifiPageState = 0;

    private Step testWifi() {
        return testRadioToggle(RADIO_WIFI, "WLAN 开关", T_WIFI_TILE);
    }

    private Step testBt() {
        return testRadioToggle(RADIO_BT, "蓝牙开关", T_BT_SWITCH);
    }

    /**
     * WLAN / 蓝牙的公共流程：归一 → 开 → 保持 → 关 → 保持 → 还原。
     *
     * 和飞行模式的差别：这两项没有可直写的开关（Android 10 起
     * setWifiEnabled 对普通应用直接返回 false，蓝牙的 enable 同理），
     * 只能点设置页里的真实 Switch。好处是开关本身是 checkable 节点，
     * 读数、点击、回读都能走同一条链路，不像飞行模式那行被 ROM 裁掉。
     *
     * 判定以系统状态为准（WifiManager / BluetoothAdapter），界面 checked
     * 只用来交叉印证，避免「界面看着翻了、系统没翻」的假通过。
     */
    private Step testRadioToggle(int kind, String name, String switchLabel) {
        long t0 = System.currentTimeMillis();
        Step s = new Step();
        s.name = name;
        boolean onOk = false, offOk = false, origOn = false;
        try {
            // WLAN 驱动方式在部分 ROM 上压根不存在，先探再跑，
            // 免得每一步都白等 15s 超时，最后给一句没用的 FAIL。
            if (kind == RADIO_WIFI && !wifiUsable()) {
                s.detail = "无法驱动 WLAN：快捷设置里的「互联网」面板没能打开"
                        + "（下拉与点磁贴都失败），setWifiEnabled 又被系统按"
                        + "「targetSdk≥Q 的普通应用」拒绝。蓝牙项不受影响。";
                log("  " + s.detail);
                return s;
            }
            origOn = radioOn(kind);
            log("  当前状态：" + (origOn ? "开" : "关") + "（系统）");

            // 基线：先归到关闭态，否则「开启」这一步测不出变化
            if (origOn) {
                if (!toggleRadio(kind, false)) log("  基线：点开关失败");
                if (!waitRadio(kind, false, 12000)) {
                    log("  基线：原为开启，关闭未生效 —— 仍继续测");
                } else {
                    log("  基线：已归到关闭态");
                }
                A11y.sleep(600);
            }

            boolean clickedOn = toggleRadio(kind, true);
            onOk = clickedOn && waitRadio(kind, true, 15000);
            if (onOk && p.onHoldMs > 0) {
                log("  已开启，保持 " + (p.onHoldMs / 1000f) + "s");
                hold(p.onHoldMs);
            } else if (!onOk) {
                log("  开启失败（点击=" + clickedOn + " 系统=" + (radioOn(kind) ? "开" : "关") + "）");
            }

            boolean clickedOff = toggleRadio(kind, false);
            offOk = clickedOff && waitRadio(kind, false, 15000);
            if (offOk && p.offHoldMs > 0) {
                log("  已关闭，保持 " + (p.offHoldMs / 1000f) + "s");
                hold(p.offHoldMs);
            } else if (!offOk) {
                log("  关闭失败（点击=" + clickedOff + " 系统=" + (radioOn(kind) ? "开" : "关") + "）");
            }

            s.pass = onOk && offOk;
            s.detail = "开启=" + (onOk ? "OK" : "FAIL")
                    + "（保持" + (p.onHoldMs / 1000) + "s）"
                    + " 关闭=" + (offOk ? "OK" : "FAIL")
                    + "（保持" + (p.offHoldMs / 1000) + "s）"
                    + " 当前=" + (radioOn(kind) ? "开" : "关")
                    + "（" + driverName(kind) + "）";
        } catch (Abort a) {
            throw a;
        } catch (Throwable t) {
            s.detail = "异常: " + t;
        } finally {
            // 测完回到用户原来的状态：WLAN/蓝牙不像飞行模式，
            // 把 WLAN 关掉会让人以为设备断网了
            if (!stopping && origOn && !radioOn(kind)) {
                log("  还原：原本是开启的，重新打开");
                toggleRadio(kind, true);
                waitRadio(kind, true, 10000);
            }
            // 面板收起来再走，免得挡住后面的搜网 / 制式切换页面
            if (kind == RADIO_WIFI && !stopping) closeQsPanel();
            // 报告里的「当前」取的是还原之前的值，补一句测后状态，免得误读成没还原
            if (!stopping && s.detail != null) {
                s.detail += " 测后=" + (radioOn(kind) ? "开" : "关");
            }
            s.seconds = (System.currentTimeMillis() - t0) / 1000.0;
        }
        return s;
    }

    /** 实际用的驱动方式，写进报告方便排查 */
    private String driverName(int kind) {
        if (kind == RADIO_BT) return "设置页开关";
        return wifiPageState == 1 ? "快捷设置·互联网面板" : "直调 API";
    }

    /**
     * 把开关拨到 want，返回「点击动作是否发出」。
     *
     * 蓝牙走设置页三层下钻；WLAN 先试直调 API（targetSdk < Q 的构建才有戏），
     * 不行再打开快捷设置的互联网面板点那个 Switch。
     */
    private boolean toggleRadio(int kind, boolean want) {
        if (radioOn(kind) == want) return true;

        if (kind == RADIO_BT) {
            if (!ensureBtPage()) return false;
            checkStop();
            boolean ok = A11y.clickSwitch(T_BT_SWITCH);
            A11y.sleep(800);
            return ok;
        }

        if (wifiDirect(want)) {
            A11y.sleep(400);
            return true;
        }
        if (!openInternetPanel()) {
            wifiPageState = 2;
            return false;
        }
        return flipWifiSwitch(want);
    }

    /**
     * WLAN 能不能驱动：只看「互联网面板能不能打开并读到那个 Switch」。
     *
     * 开跑前探一次，别让后面每次点击都白等超时。
     */
    private boolean wifiUsable() {
        if (wifiPageState == 1) {
            if (onInternetPanel()) return true;
        } else if (wifiPageState == 2) {
            return false;
        }
        if (openInternetPanel()) {
            wifiPageState = 1;
            return true;
        }
        wifiPageState = 2;
        return false;
    }

    /** 「互联网」面板是否已经在屏上 —— 只认 id，不认文字（磁贴也叫 WLAN） */
    private boolean onInternetPanel() {
        return A11y.findByViewId(ID_WIFI_TOGGLE, true) != null;
    }

    /**
     * 打开快捷设置里的「互联网」面板。
     *
     * 走两步：拉下快捷设置 → 点 WLAN 磁贴。磁贴里有两个可点区域，
     * 左上角那一小块（qs_tile_toggle_target）是直接开关，整块（qs_tile_large）
     * 按下去才是展开面板；我们要的是面板里那个能读能点的 Switch，
     * 所以点文字所在的整块区域。
     */
    private boolean openInternetPanel() {
        if (onInternetPanel()) return true;

        for (int attempt = 1; attempt <= 3; attempt++) {
            A11y.quickSettings();
            A11y.sleep(900);
            if (A11y.findLabel(T_WIFI_TILE, true) == null) {
                // Android 12+ 第一次只拉下通知栏，再滑一次才到完整 QS
                A11y.swipeDown();
                A11y.sleep(1000);
            }
            AccessibilityNodeInfo tile = A11y.findLabel(T_WIFI_TILE, true);
            if (tile == null) {
                log("  WLAN：第 " + attempt + " 次没找到快捷设置里的「" + T_WIFI_TILE
                        + "」磁贴（" + A11y.diag() + "）");
                continue;
            }
            Rect tr = A11y.bounds(tile);
            if (tr.width() <= 0 || tr.height() <= 0) continue;
            A11y.tap(tr.centerX(), tr.centerY());
            if (waitPanel(3500)) {
                log("  已打开互联网面板（第 " + attempt + " 次）");
                return true;
            }
            log("  WLAN：第 " + attempt + " 次点磁贴后没等到面板");
        }
        return false;
    }

    private boolean waitPanel(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            checkStop();
            if (onInternetPanel()) {
                // 面板刚弹出时 Switch 状态可能还没绑定完，静置一下再读
                A11y.sleep(500);
                return true;
            }
            A11y.sleep(200);
        }
        return onInternetPanel();
    }

    /**
     * 收起快捷设置面板。
     *
     * 顺序：BACK 先关掉面板里的详情页 → 反射 collapsePanels 收整块 →
     * 都不行才回桌面（HOME 一定收得掉，但会把 App 顶到后台，放最后）。
     */
    private void closeQsPanel() {
        if (!onInternetPanel() && A11y.findLabel(T_WIFI_TILE, true) == null) return;
        if (onInternetPanel()) {
            A11y.back();
            A11y.sleep(400);
        }
        // collapsePanels 是异步动画：实测刚调用完 400ms 去读树，磁贴还在，
        // 会被误判成「没收起」。轮询等它走完，最多 1.8s。
        for (int i = 0; i < 6; i++) {
            A11y.collapsePanel();
            A11y.sleep(300);
            if (A11y.findLabel(T_WIFI_TILE, true) == null) return;
        }
        log("  面板没收起（" + A11y.lastPanelErr + "），回桌面兜底");
        A11y.home();
        A11y.sleep(600);
    }

    /**
     * 拨互联网面板里的 WLAN 开关。
     *
     * Switch 自身 clickable=true，ACTION_CLICK 比坐标注入可靠；
     * 失败再退到点中心坐标。
     */
    private boolean flipWifiSwitch(boolean want) {
        AccessibilityNodeInfo sw = A11y.findByViewId(ID_WIFI_TOGGLE, true);
        if (sw == null) {
            log("  WLAN：面板里没找到 " + ID_WIFI_TOGGLE);
            return false;
        }
        Boolean cur = A11y.checkedNode(sw);
        if (cur != null && cur == want) return true;
        if (A11y.click(sw)) {
            A11y.sleep(800);
            return true;
        }
        Rect r = A11y.bounds(sw);
        if (r.width() > 0 && r.height() > 0) return A11y.tap(r.centerX(), r.centerY());
        return false;
    }

    /**
     * 直调 WifiManager.setWifiEnabled。
     *
     * Android 10 起这条 API 对「targetSdk >= Q 的普通应用」一律返回 false，
     * 只有系统应用 / 拿到 NETWORK_SETTINGS 才放行。返回 true 也只代表调用被
     * 受理，真正是否翻过去仍由 waitRadio 用系统状态复核。
     */
    private boolean wifiDirect(boolean on) {
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager)
                    ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return false;
            boolean ok = wm.setWifiEnabled(on);
            log("  直调 setWifiEnabled(" + on + ") → " + ok);
            return ok;
        } catch (Throwable t) {
            log("  直调 setWifiEnabled 异常：" + t);
            return false;
        }
    }

    private boolean ensureBtPage() {
        if (A11y.hasText(T_BT_SWITCH) && A11y.switchFor(T_BT_SWITCH) != null) return true;
        return openBtPage();
    }

    /**
     * 进到「启用蓝牙」那一页。逐级试，不猜自己在哪一层。
     *
     * 这台 ROM 的真实层级是三层：
     *   已连接的设备 → 连接偏好设置（标题页，内含「蓝牙」行）→ 蓝牙页（启用蓝牙 + switch_widget）
     *
     * 但 ACTION_BLUETOOTH_SETTINGS 不一定落在最上层：Settings 的返回栈会被
     * 原样恢复，上一轮把页面留在了「蓝牙」或「连接偏好设置」，再发同一个
     * intent 只会把旧页面顶上来。v3.4 硬编码「首屏必须是已连接的设备」，
     * 于是第一步就报「找不到连接偏好设置」—— 12-04 那次「挂在蓝牙项」
     * 就是这个，不是卡死，是入口假设被上一轮的页面状态打破了。
     *
     * 所以改成三级瀑布：开关在不在 → 点「蓝牙」行能不能到 → 再下钻一层。
     * 每一级都自己验证结果，落在哪一层都能收敛。
     */
    private boolean openBtPage() {
        if (!startSettings(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS))) return false;

        // ① 已经落在「蓝牙」页：开关就在眼前（本 ROM 走 ACTION_BLUETOOTH_SETTINGS 的常态）
        if (A11y.waitText(T_BT_SWITCH, 3000)) {
            A11y.sleep(600);
            return true;
        }
        checkStop();

        // ② 落在「连接偏好设置」或「已连接的设备」：这两页都有一行「蓝牙」
        if (clickRow(T_BT_ENTRY, 5000) && A11y.waitText(T_BT_SWITCH, 8000)) {
            A11y.sleep(600);
            return true;
        }
        checkStop();

        // ③ 还差一层：先从「已连接的设备」进「连接偏好设置」，再点「蓝牙」
        if (!clickRow(T_CONN_PREFS, 6000)) {
            log("  蓝牙：找不到「" + T_CONN_PREFS + "」（页面：" + A11y.dump() + "）");
            return false;
        }
        if (!clickRow(T_BT_ENTRY, 6000)) {
            log("  蓝牙：「" + T_CONN_PREFS + "」页里找不到「" + T_BT_ENTRY + "」");
            return false;
        }
        if (!A11y.waitText(T_BT_SWITCH, 8000)) {
            log("  蓝牙：没出现「" + T_BT_SWITCH + "」（页面：" + A11y.dump() + "）");
            return false;
        }
        A11y.sleep(600);
        return true;
    }

    private boolean startSettings(Intent i) {
        try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable t) {
            log("  打开设置页失败：" + t);
            return false;
        }
        A11y.sleep(1000);
        return true;
    }

    /**
     * 点一行入口（文字节点，不可点，靠点在文字中心命中整行）。
     *
     * 点完必须静置：Android 17 的转场比文字出现慢，立刻找下一层会
     * 命中上一页的残留节点 —— 和 SIM 停用踩的是同一个坑。
     */
    private boolean clickRow(String label, long waitMs) {
        if (!A11y.waitText(label, waitMs)) {
            if (!A11y.scrollTo(label, 3)) return false;
            A11y.sleep(500);
        }
        checkStop();
        AccessibilityNodeInfo n = A11y.find(label);
        if (n == null) return false;
        Rect r = A11y.bounds(n);
        boolean ok = false;
        if (r.width() > 0 && r.height() > 0) ok = A11y.tap(r.centerX(), r.centerY());
        if (!ok) ok = A11y.click(n);
        A11y.sleep(900);
        return ok;
    }

    /** 系统侧真实状态：WLAN 读 WifiManager，蓝牙读 BluetoothAdapter */
    private boolean radioOn(int kind) {
        if (kind == RADIO_WIFI) {
            try {
                android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager)
                        ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) return wm.isWifiEnabled();
            } catch (Throwable ignore) { }
            return globalFlag("wifi_on");
        }
        try {
            android.bluetooth.BluetoothManager bm = (android.bluetooth.BluetoothManager)
                    ctx.getApplicationContext().getSystemService(Context.BLUETOOTH_SERVICE);
            android.bluetooth.BluetoothAdapter a = bm == null ? null : bm.getAdapter();
            if (a != null) return a.isEnabled();
        } catch (Throwable ignore) { }
        return globalFlag("bluetooth_on");
    }

    private boolean globalFlag(String key) {
        try {
            return Settings.Global.getInt(ctx.getContentResolver(), key, 0) == 1;
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean waitRadio(int kind, boolean want, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            checkStop();
            if (radioOn(kind) == want) return true;
            A11y.sleep(300);
        }
        return radioOn(kind) == want;
    }

    // ============================================================ 2. 搜网

    private Step testNetworkSearch(int sim) {
        long t0 = System.currentTimeMillis();
        Step s = new Step();
        s.name = "SIM" + sim + " 搜网";
        boolean enteredSelect = false;
        try {
            if (!openNetworkPage()) {
                s.detail = "无法进入网络设置页";
                return s;
            }
            if (!openSimDetail(sim)) {
                s.detail = "无法进入 SIM" + sim + " 详情页";
                return s;
            }
            if (!A11y.scrollTo(T_AUTO_SELECT, 14)) {
                s.detail = "未找到「" + T_AUTO_SELECT + "」开关（页面：" + A11y.dump() + "）";
                return s;
            }
            // 基线：自动选网必须是开的，否则点下去是「打开」而不是「进入选网」
            Boolean auto = A11y.checked(T_AUTO_SELECT);
            if (Boolean.FALSE.equals(auto)) {
                A11y.clickSwitch(T_AUTO_SELECT);
                if (!waitChecked(T_AUTO_SELECT, true, 5000)) log("  警告：无法开启自动选择网络");
            }

            if (!simReady(sim)) {
                // 模组刚从飞行模式恢复时，SIM 要几秒才 LOADED；不等就扫，
                // 系统会直接回「找不到网络，请重试。」——第一张卡最容易撞上
                log("  SIM" + sim + " 未就绪（" + simStateName(sim) + "），等待注册…");
                if (!waitSimReady(sim, 25000)) {
                    log("  警告：等待 25s 仍未就绪，仍尝试扫描");
                }
            }

            // 第一次被系统秒拒时退回、静置 10s 再扫。模组刚出飞行模式时这是常态。
            List<String> operators = new ArrayList<String>();
            String error = "";
            double scanSecs = 0;
            for (int attempt = 1; attempt <= 2; attempt++) {
                checkStop();
                ScanResult r = runScan();
                enteredSelect = enteredSelect || r.entered;
                scanSecs = r.seconds;
                operators = r.operators;
                error = r.error;
                if (!operators.isEmpty() || attempt == 2) break;
                log("  本次扫描未成功（" + (error.isEmpty() ? "超时" : error) + "），10s 后重试一次");
                // 不管 entered 判定结果如何，都先退回能看见开关的那一页：
                // 选网页加载要 10s 左右，waitText 容易判早，照着 false 就不 back，
                // 会卡在选网页上、后面 openSimDetail 必然失败（实测踩过）
                for (int k = 0; k < 4 && !A11y.hasText(T_AUTO_SELECT); k++) {
                    checkStop();
                    A11y.back();
                    A11y.sleep(500);
                }
                if (!A11y.hasText(T_AUTO_SELECT)) {
                    if (!openSimDetail(sim)) break;
                    A11y.scrollTo(T_AUTO_SELECT, 14);
                }
                Boolean nowAuto = A11y.checked(T_AUTO_SELECT);
                if (Boolean.FALSE.equals(nowAuto)) A11y.clickSwitch(T_AUTO_SELECT);
                hold(10000);
            }

            s.operators = operators;
            s.scanSeconds = scanSecs;
            s.pass = !operators.isEmpty();
            if (!operators.isEmpty()) {
                s.detail = "耗时 " + fmt(scanSecs) + "s，发现 " + operators.size() + " 个运营商";
            } else if (!error.isEmpty()) {
                s.detail = "系统提示「" + error + "」（" + fmt(scanSecs) + "s）";
            } else {
                s.detail = "超时 " + fmt(scanSecs) + "s 未发现运营商";
            }
            if (!operators.isEmpty() && scanSecs > p.scanTimeoutMs / 1000.0 * 0.9) {
                log("  注意：搜网耗时接近上限，建议把超时调到 " + (p.scanTimeoutMs * 3 / 2000) + "s");
            }
        } catch (Abort a) {
            throw a;
        } catch (Throwable t) {
            s.detail = "异常: " + t;
        } finally {
            // 恢复：回到详情页，重新打开自动选网
            try {
                if (!stopping) {
                    if (enteredSelect) {
                        A11y.back();
                        A11y.sleep(500);
                    }
                    for (int i = 0; i < 5 && !A11y.hasText(T_AUTO_SELECT); i++) {
                        A11y.back();
                        A11y.sleep(300);
                    }
                    Boolean auto = A11y.checked(T_AUTO_SELECT);
                    if (Boolean.FALSE.equals(auto)) A11y.clickSwitch(T_AUTO_SELECT);
                }
            } catch (Throwable ignore) { }
            s.seconds = (System.currentTimeMillis() - t0) / 1000.0;
        }
        return s;
    }

    private static class ScanResult {
        boolean entered = false;
        double seconds = 0;
        List<String> operators = new ArrayList<String>();
        String error = "";
    }

    /**
     * 关掉「自动选择网络」，等运营商列表出来。
     *
     * 判定列表稳定的方式：连续 3 帧文本快照完全一致。
     * 只等一帧不行——页面切换的过渡帧里可能只有标题没有列表，
     * 会被误判成「扫到 0 家」。
     */
    private ScanResult runScan() {
        ScanResult r = new ScanResult();
        if (!A11y.clickSwitch(T_AUTO_SELECT)) {
            r.error = "点击「" + T_AUTO_SELECT + "」失败";
            return r;
        }
        long start = System.currentTimeMillis();
        r.entered = A11y.waitText(T_CHOOSE_NET, 10000);
        checkStop();
        log("  选网页面进入=" + (r.entered ? "OK" : "FAIL") + "，开始计时");

        long deadline = start + Math.max(p.scanTimeoutMs, 10000);
        List<String> prev = null;
        int stable = 0;
        long lastReport = 0;
        boolean notified = false;

        while (System.currentTimeMillis() < deadline) {
            checkStop();
            List<AccessibilityNodeInfo> nodes = A11y.all();

            String err = null;
            for (AccessibilityNodeInfo n : nodes) {
                String tx = A11y.text(n);
                for (String k : SCAN_ERROR_WORDS) {
                    if (tx.contains(k)) {
                        err = tx;
                        break;
                    }
                }
                if (err != null) break;
            }
            if (err != null) {
                r.error = err;
                break;
            }

            boolean onPage = false;
            for (AccessibilityNodeInfo n : nodes) {
                if (T_CHOOSE_NET.equals(A11y.text(n)) || T_CHOOSE_NET.equals(A11y.desc(n))) {
                    onPage = true;
                    break;
                }
            }
            // 只靠开头那次 waitText 判定太脆：选网页初始化要 5~10s，
            // 循环里看到就算进去过，恢复时才不会漏掉 back
            if (onPage) r.entered = true;

            List<String> cands = new ArrayList<String>();
            if (onPage) {
                for (AccessibilityNodeInfo n : nodes) {
                    String tx = A11y.text(n);
                    if (tx.length() == 0) continue;
                    if (!A11y.visible(n)) continue;
                    // 只在标题栏以下收运营商名（标题、状态栏都在这条线以上）
                    if (A11y.bounds(n).top < screenH() * 0.12f) continue;
                    if (T_CHOOSE_NET.equals(tx) || "返回".equals(tx) || "搜索设置".equals(tx)) continue;
                    boolean bad = false;
                    for (String k : SCAN_ERROR_WORDS) if (tx.contains(k)) bad = true;
                    if (bad) continue;
                    if (cands.contains(tx)) continue;
                    cands.add(tx);
                }
            }

            if (onPage && !cands.isEmpty()) {
                if (prev != null && prev.equals(cands)) {
                    stable++;
                    if (stable >= 2) {
                        r.operators = cands;
                        break;
                    }
                } else {
                    stable = 0;
                }
                prev = cands;
            } else {
                prev = null;
                stable = 0;
                if (onPage && !notified) {
                    log("  已进入选网页，等待运营商列表…");
                    notified = true;
                }
            }

            long el = (System.currentTimeMillis() - start) / 1000;
            if (el - lastReport >= 15) {
                log("  搜网中… 已等待 " + el + "s");
                lastReport = el;
            }
            A11y.sleep(250);
        }
        r.seconds = (System.currentTimeMillis() - start) / 1000.0;
        return r;
    }

    // ============================================================ 3. SIM 停用/启用

    private Step testSimToggle(int sim) {
        long t0 = System.currentTimeMillis();
        Step s = new Step();
        s.name = "SIM" + sim + " 停用/启用";
        try {
            if (!openNetworkPage()) {
                s.detail = "无法进入网络设置页";
                return s;
            }
            if (!openSimDetail(sim)) {
                s.detail = "无法进入 SIM" + sim + " 详情页";
                return s;
            }

            Boolean initial = A11y.checked(T_SIM_USE);
            boolean readyBefore = simReady(sim);
            log("  初始：开关=" + initial + " SIM状态=" + simStateName(sim));

            // 基线：若当前是停用，先完整启用（走引导流程）
            if (Boolean.FALSE.equals(initial)) {
                A11y.clickSwitch(T_SIM_USE);
                handleOnboarding();
                if (!waitSimReady(sim, 30000)) {
                    s.detail = "基线启用失败，SIM 仍未就绪";
                    return s;
                }
                initial = Boolean.TRUE;
            }

            // 停用。若首击被转场吞掉（弹窗没出现且卡仍就绪），页面静置后再补一次。
            A11y.clickSwitch(T_SIM_USE);
            boolean confirmed = confirmDialog(CONFIRM_BUTTONS, 15000);
            if (!confirmed && simReady(sim)) {
                log("  停用弹窗未出现，页面稳定后重试一次");
                A11y.sleep(900);
                A11y.clickSwitch(T_SIM_USE);
                confirmed = confirmDialog(CONFIRM_BUTTONS, 8000);
            }
            boolean offOk = waitSimNotReady(sim, 30000);
            log("  停用：" + (offOk ? "已停用" : "未停用") + "（确认按钮=" + (confirmed ? "有" : "无") + "）");

            if (!offOk) {
                s.detail = "停用失败（开关=" + A11y.checked(T_SIM_USE)
                        + " 状态=" + simStateName(sim) + "）";
                s.pass = false;
                return s;
            }

            // 启用：点开关后会走 SIM 卡偏好设置引导
            A11y.clickSwitch(T_SIM_USE);
            handleOnboarding();
            boolean onOk = waitSimReady(sim, 45000);
            log("  启用：" + (onOk ? "已就绪" : "未就绪"));

            s.pass = readyBefore && offOk && onOk;
            s.detail = "停用=" + (offOk ? "OK" : "FAIL")
                    + " 启用=" + (onOk ? "OK" : "FAIL")
                    + " 状态=" + simStateName(sim);
        } catch (Abort a) {
            throw a;
        } catch (Throwable t) {
            s.detail = "异常: " + t;
        } finally {
            // 兜底：卡被停着不恢复，后面的搜网和制式测试全废
            if (!stopping && !simReady(sim)) {
                log("  兜底：SIM" + sim + " 仍处于停用态，尝试恢复");
                try {
                    if (!A11y.hasText(T_SIM_USE)) {
                        openNetworkPage();
                        openSimDetail(sim);
                    }
                    Boolean ck = A11y.checked(T_SIM_USE);
                    if (Boolean.FALSE.equals(ck)) {
                        A11y.clickSwitch(T_SIM_USE);
                        handleOnboarding();
                        waitSimReady(sim, 45000);
                    }
                } catch (Throwable ignore) { }
            }
            s.seconds = (System.currentTimeMillis() - t0) / 1000.0;
        }
        return s;
    }

    /**
     * 走完启用 SIM 后的「SIM 卡偏好设置」引导。
     *
     * 不写死页面标题：引导页数量随 ROM 和 SIM 数量变化（开始设置 → 加标签 →
     * 主 SIM 卡 → 可能还有后续页）。只认底部按钮文案，并且每次点完都等那一页
     * 真的翻过去，否则会在动画期间连点同一个按钮、把引导流程点崩。
     */
    private boolean handleOnboarding() {
        long deadline = System.currentTimeMillis() + 35000;
        int taps = 0;
        while (System.currentTimeMillis() < deadline && taps < 8) {
            checkStop();
            AccessibilityNodeInfo btn = A11y.findAny(ONBOARD_BUTTONS);
            // 只认屏幕下部 15% 以下的按钮，标题里的同名字不会误点。
            // 用屏幕高度比例而不是写死像素：同一个阈值在 720p 和 1440p 上差一倍。
            if (btn != null && A11y.bounds(btn).top < screenH() * 0.15f) btn = null;
            if (btn != null) {
                String tx = A11y.label(btn);
                A11y.click(btn);
                taps++;
                log("  引导流程点击「" + tx + "」（第 " + taps + " 次）");
                // 等这一页翻过去再判断
                long gone = System.currentTimeMillis() + 6000;
                while (System.currentTimeMillis() < gone) {
                    checkStop();
                    AccessibilityNodeInfo cur = A11y.findText(tx);
                    if (cur == null || Math.abs(A11y.bounds(cur).top - A11y.bounds(btn).top) > 60) break;
                    A11y.sleep(150);
                }
                A11y.sleep(300);
                continue;
            }
            if (allSimsReady()) return true;
            A11y.sleep(400);
        }
        return allSimsReady();
    }

    /** 点系统弹窗上的确认按钮；取 y 最大的匹配项，避免点到标题里的同名词 */
    private boolean confirmDialog(String[] labels, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        int taps = 0;
        while (System.currentTimeMillis() < deadline) {
            checkStop();
            AccessibilityNodeInfo target = null;
            int maxY = -1;
            for (String lb : labels) {
                AccessibilityNodeInfo n = A11y.findText(lb);
                if (n == null) continue;
                int y = A11y.bounds(n).top;
                if (y > maxY) {
                    maxY = y;
                    target = n;
                }
            }
            if (target == null) {
                if (taps > 0) return true;   // 点过且按钮已消失 = 动作已提交
                A11y.sleep(200);
                continue;
            }
            if (taps >= 3) break;
            A11y.click(target);
            taps++;
            log("  已点击确认「" + A11y.label(target) + "」"
                    + (taps > 1 ? "（第 " + taps + " 次）" : ""));
            // 弹窗没消失说明点击被过渡动画吞了，回到循环再点一次
            long gone = System.currentTimeMillis() + 4000;
            while (System.currentTimeMillis() < gone) {
                checkStop();
                A11y.sleep(150);
                boolean still = false;
                for (String lb : labels) if (A11y.hasText(lb)) still = true;
                if (!still) return true;
            }
        }
        if (taps > 0) log("  已点击确认 " + taps + " 次，弹窗仍未消失");
        return false;
    }

    // ============================================================ 4. 首选网络类型

    private Step testPrefType(int sim, String target) {
        long t0 = System.currentTimeMillis();
        Step s = new Step();
        s.name = "SIM" + sim + " 制式 → " + target;
        try {
            if (!openNetworkPage()) {
                s.detail = "无法进入网络设置页";
                return s;
            }
            if (!openSimDetail(sim)) {
                s.detail = "无法进入 SIM" + sim + " 详情页";
                return s;
            }
            if (!A11y.scrollTo(T_PREF, 14)) {
                s.detail = "未找到「" + T_PREF + "」（页面：" + A11y.dump() + "）";
                return s;
            }

            String cur = readPref();
            log("  SIM" + sim + " 当前制式：" + (cur.isEmpty() ? "未识别" : cur));
            if (cur.isEmpty()) {
                log("  [诊断] 详情页未见唯一制式：" + A11y.rawDump());
            }

            if (sameType(target, cur)) {
                s.pass = true;
                s.detail = "已是目标值 " + target + "（当前显示 " + cur + "），无需切换";
                return s;
            }

            boolean ok = false;
            for (int attempt = 1; attempt <= 2 && !ok; attempt++) {
                checkStop();
                AccessibilityNodeInfo row = A11y.find(T_PREF);
                if (row == null) break;
                A11y.click(row);                       // 打开选项页

                // 选项页上会出现多个制式文本，点目标那个
                long deadline = System.currentTimeMillis() + Math.max(p.prefSettleMs, 5000);
                boolean tapped = false;
                boolean unsupported = false;
                boolean capsSaved = false;
                while (System.currentTimeMillis() < deadline) {
                    checkStop();
                    AccessibilityNodeInfo opt = findPrefOption(target);
                    if (opt != null) {
                        log("  命中选项「" + A11y.text(opt) + "」@y=" + A11y.bounds(opt).top);
                        A11y.click(opt);
                        tapped = true;
                        break;
                    }
                    // 选项页已打开（页面上同时出现多个制式，readPref 返回空）
                    // 却没有目标项 —— 这台设备不支持该制式，比如没有 5G 选项
                    if (readPref().isEmpty()) {
                        if (!capsSaved) {
                            savePrefCaps(visiblePrefs());
                            capsSaved = true;
                        }
                        unsupported = true;
                        break;
                    }
                    // 还在详情页（只有一个制式文本）：说明点行没打开选项页，重新点
                    AccessibilityNodeInfo r2 = A11y.find(T_PREF);
                    if (r2 != null) A11y.click(r2);
                    A11y.sleep(250);
                }
                if (unsupported) {
                    // 不是失败：设备根本没有这个制式选项（比如没 5G 的机型）。
                    // 记成通过并注明跳过，免得批量报告里全是假的 FAIL。
                    // 必须直接 return：留在循环外会被末尾那句统一的
                    // s.detail = "已切换为 X" 覆盖，报告里就成了「没切也切成功」。
                    s.pass = true;
                    s.detail = "设备无「" + target + "」选项，已跳过（当前=" + cur + "）";
                    s.seconds = (System.currentTimeMillis() - t0) / 1000.0;
                    return s;
                }
                if (!tapped) {
                    log("  第 " + attempt + " 次：选项页未出现「" + target + "」");
                    backToSimDetail();
                    continue;
                }

                // 回到详情页并确认回显值
                backToSimDetail();
                long wait = System.currentTimeMillis() + 8000;
                while (System.currentTimeMillis() < wait) {
                    checkStop();
                    String now = readPref();
                    if (sameType(target, now)) {
                        ok = true;
                        break;
                    }
                    A11y.sleep(300);
                }
                if (!ok) log("  第 " + attempt + " 次：切换未生效，回显=" + readPref());
            }

            s.pass = ok;
            s.detail = ok ? ("已切换为 " + target) : ("切换失败，当前=" + readPref());
        } catch (Abort a) {
            throw a;
        } catch (Throwable t) {
            s.detail = "异常: " + t;
        } finally {
            s.seconds = (System.currentTimeMillis() - t0) / 1000.0;
        }
        return s;
    }

    /**
     * 详情页只有一个制式文本时即当前值；选项页（多个）返回空串。
     *
     * 前置「页面必须是 SIM 详情页」：否则在别的页面上（甚至状态栏、上一级列表）
     * 扫到的任意「5G」「3G」都会被当成当前制式，得出「没切也切成功」的假结果。
     */
    private String readPref() {
        if (!A11y.hasText(T_SIM_USE)) return "";
        List<String> hits = new ArrayList<String>();
        for (AccessibilityNodeInfo n : A11y.all()) {
            String tx = A11y.text(n);
            if (isPrefOption(tx)) hits.add(tx);
        }
        return hits.size() == 1 ? hits.get(0) : "";
    }

    /**
     * 是否是「首选网络类型」的取值。
     *
     * 用完整白名单而不是前缀匹配：设置页里以「5G」开头的其它文案不止一处
     * （如安全提示行），按前缀匹配会把它们当成当前制式，于是「切到 5G」
     * 明明没发生也判成功。各家 ROM 会带「（推荐）」后缀，所以每个制式收两三种写法。
     */
    private static boolean isPrefOption(String t) {
        if (t == null) return false;
        String s = t.trim();
        return s.equals("5G") || s.equals("5G（推荐）") || s.equals("5G(推荐)")
                || s.equals("LTE") || s.equals("LTE（推荐）") || s.equals("LTE(推荐)")
                || s.equals("4G")
                || s.equals("3G") || s.equals("3G（推荐）") || s.equals("3G(推荐)")
                || s.equals("2G") || s.equals("2G（推荐）") || s.equals("2G(推荐)");
    }

    private static boolean sameType(String want, String got) {
        if (got == null || got.length() == 0) return false;
        String key = want.startsWith("5G") ? "5G" : want;
        if ("LTE".equals(key)) return got.startsWith("LTE") || got.equals("4G");
        return got.startsWith(key) && isPrefOption(got);
    }

    /** 在选项页上找目标制式的节点 */
    private AccessibilityNodeInfo findPrefOption(String target) {
        String key = target.startsWith("5G") ? "5G" : target;
        for (AccessibilityNodeInfo n : A11y.all()) {
            String t = A11y.text(n);
            if (t == null || !A11y.visible(n)) continue;
            if (!isPrefOption(t)) continue;
            if ("LTE".equals(key) ? (t.startsWith("LTE") || t.equals("4G")) : t.startsWith(key)) {
                return n;
            }
        }
        return null;
    }

    /** 当前页面上出现的全部制式文本（选项页会有多个） */
    private List<String> visiblePrefs() {
        List<String> out = new ArrayList<String>();
        for (AccessibilityNodeInfo n : A11y.all()) {
            String t = A11y.text(n);
            if (t == null || !A11y.visible(n)) continue;
            if (!isPrefOption(t)) continue;
            if (!out.contains(t)) out.add(t);
        }
        return out;
    }

    /**
     * 记录本机型实际支持哪些制式，按型号分开存。
     *
     * 目的：换机器不用改代码。第一次在某型号上跑到选项页时把真实选项记下来，
     * 界面据此过滤掉不存在的制式（例如 CHAL1X 没有 5G 选项），换到 5G 机型
     * 自动就全放开。写死在代码里「CHAL1X = 4G」看着省事，但下次换机又得改。
     */
    private void savePrefCaps(List<String> caps) {
        if (caps == null || caps.isEmpty()) return;
        try {
            List<String> keys = new ArrayList<String>();
            for (String c : caps) {
                String key = c.startsWith("5G") ? "5G"
                        : (c.startsWith("LTE") || "4G".equals(c)) ? "LTE"
                        : c.startsWith("3G") ? "3G"
                        : c.startsWith("2G") ? "2G" : null;
                if (key != null && !keys.contains(key)) keys.add(key);
            }
            StringBuilder sb = new StringBuilder();
            for (String s : keys) {
                if (sb.length() > 0) sb.append(',');
                sb.append(s);
            }
            ctx.getSharedPreferences("nettest", Context.MODE_PRIVATE).edit()
                    .putString(capsKey(), sb.toString()).apply();
            log("  已记录本机制式能力：" + sb + "（" + Build.MODEL + "）");
        } catch (Throwable ignore) { }
    }

    static String capsKey() {
        return "caps_" + Build.MODEL;
    }

    /**
     * 若还停在选项页就退回详情页。
     *
     * 判据是「页面上有多个制式文本」→ readPref() 返回空 → 说明在选项页。
     * 不能用「首选网络类型这个标题在不在」判断：选项页的 ActionBar 标题
     * 也写「首选网络类型」，那个判据永远为真、一次都不会 back。
     */
    private void backToSimDetail() {
        for (int i = 0; i < 2; i++) {
            if (!readPref().isEmpty()) return;   // 已回到详情页（能读到唯一制式）
            // 连「首选网络类型」都没有了，说明已经退出这套页面（甚至回到桌面），
            // 再按返回只会退得更远
            if (!A11y.hasText(T_PREF)) return;
            A11y.back();
            A11y.sleep(600);
        }
    }

    // ============================================================ 页面导航

    /**
     * 回到设置首页。
     *
     * 判据用「网络和互联网」而不是「关于本机」：后者在 Android 12+ 的
     * Settings 里已经叫「关于手机」，且各家 ROM 文案不一；而「网络和互联网」
     * 是下一步必须点进去的入口，用它当标志既稳又省一次查找。
     *
     * 三轮重试而不是一条路走到黑：startActivity 在应用处于后台时可能被
     * Android 10+ 拦掉，此时只剩连按返回可走；而返回键在已经退回桌面时
     * 又拉不回设置——两种失效要互相兜底。
     */
    private boolean goSettingsHome() {
        for (int round = 0; round < 3; round++) {
            checkStop();
            log("  当前屏：" + A11y.dump());
            try {
                Intent i = new Intent(Settings.ACTION_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                ctx.startActivity(i);
            } catch (Throwable t) {
                log("  启动设置失败：" + t);
            }
            A11y.sleep(700);
            if (waitAtHome(4000)) return true;

            for (int i = 0; i < 6; i++) {
                checkStop();
                if (atSettingsHome()) return true;
                A11y.back();
                A11y.sleep(300);
            }
        }
        return atSettingsHome();
    }

    private boolean atSettingsHome() {
        return A11y.hasText(T_NET) || A11y.hasText("关于手机") || A11y.hasText(T_HOME);
    }

    private boolean waitAtHome(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            checkStop();
            if (atSettingsHome()) return true;
            A11y.sleep(150);
        }
        return atSettingsHome();
    }

    /**
     * 打开「互联网」面板（网络设置主页面）。
     *
     * 为什么不用「点设置首页 → 网络和互联网」这条路：这台 ROM 上那一步进的是
     * 带 ActionBar 的旧版布局，页面里只有『互联网 / SIM 卡 / 热点 / VPN』，
     * **没有飞行模式开关**（实测 dump 对照确认，另一种布局才带）。
     * 直接发 ACTION_AIRPLANE_MODE_SETTINGS 拿到的是新版 Internet 面板，
     * 飞行模式和 SIM 卡入口在同一页，一项开一次就够。
     */
    private boolean openNetworkPage() {
        if (atNetworkPage()) return true;
        try {
            Intent i = new Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            ctx.startActivity(i);
        } catch (Throwable t) {
            log("  打开网络设置失败：" + t);
        }
        long deadline = System.currentTimeMillis() + 9000;
        while (System.currentTimeMillis() < deadline) {
            checkStop();
            if (atNetworkPage()) return true;
            A11y.sleep(200);
        }
        // 兜底：ACTION 打不开（个别 ROM 会拦），退回「设置首页 → 网络和互联网」
        if (!atNetworkPage()) {
            log("  ACTION 打开失败，退回手动导航");
            if (goSettingsHome()) {
                AccessibilityNodeInfo n = A11y.find(T_NET);
                if (n != null) {
                    A11y.click(n);
                    A11y.sleep(1500);
                }
            }
        }
        return atNetworkPage();
    }

    private boolean atNetworkPage() {
        return A11y.hasText(T_SIM) || A11y.hasText(T_AIRPLANE);
    }

    /**
     * 网络页 → SIM 卡 → 第 idx 张卡的详情页。
     *
     * 停用的卡在列表里不显示号码、排序也会变，所以定位三级兜底：
     * 号码 → 手机号形状的文本按序号 → 「已停用」标记。
     */
    private boolean openSimDetail(int idx) {
        if (A11y.hasText(T_SIM_USE)) return true;   // 已经在某张卡的详情页

        AccessibilityNodeInfo simEntry = A11y.find(T_SIM);
        if (simEntry == null) simEntry = A11y.findContains("SIM");
        if (simEntry == null) {
            log("  找不到「SIM 卡」入口（页面：" + A11y.dump() + "）");
            return false;
        }
        A11y.click(simEntry);
        A11y.sleep(700);

        AccessibilityNodeInfo target = null;
        List<AccessibilityNodeInfo> phones = new ArrayList<AccessibilityNodeInfo>();
        List<AccessibilityNodeInfo> disabled = new ArrayList<AccessibilityNodeInfo>();
        for (AccessibilityNodeInfo n : A11y.all()) {
            String t = A11y.text(n);
            if (t.length() == 0) continue;
            if (t.startsWith("+") && t.matches("^\\+[\\d\\s\\-]{5,}$")) phones.add(n);
            if ("已停用".equals(t) || "已关闭".equals(t)) disabled.add(n);
        }
        if (phones.size() >= idx) {
            target = phones.get(idx - 1);
        } else if (!disabled.isEmpty()) {
            target = disabled.get(Math.min(idx, disabled.size()) - 1);
        } else if (phones.size() == 1 && idx == 1) {
            target = phones.get(0);
        }

        if (target == null) {
            log("  未找到第 " + idx + " 张 SIM 卡（页面：" + A11y.dump() + "）");
            return false;
        }
        A11y.click(target);
        if (!A11y.waitText(T_SIM_USE, 8000)) return false;
        checkStop();
        // Android 17 上页面文本比布局稳定出现得更早：waitText 刚返回就点
        // 「使用此 SIM 卡」，手势会被残留的转场动画吞掉——开关不翻、确认
        // 弹窗也不出现（真机实测，关掉系统动画后同一份代码立刻正常）。
        // 这里留一小段静置，让后续点击落在已经稳定的页面上。
        A11y.sleep(800);
        return true;
    }

    // ============================================================ 状态读取

    private boolean airplaneOn() {
        try {
            return Settings.Global.getInt(ctx.getContentResolver(),
                    Settings.Global.AIRPLANE_MODE_ON, 0) == 1;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 是否拿得到 WRITE_SECURE_SETTINGS（adb pm grant 授过才有） */
    boolean canWriteSecureSettings() {
        try {
            return ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 直写飞行模式。成功返回 true。
     *
     * 这条路的意义：这台 ROM 的无障碍树里读不到 Switch 控件（整页 0 个
     * checkable），靠点界面切飞行模式会直接失效；而写 Settings.Global 后
     * 系统的 AirplaneModeObserver 会自行响应，不需要碰界面，也快得多。
     */
    private boolean airplaneDirect(boolean on) {
        if (!canWriteSecureSettings()) return false;
        try {
            Settings.Global.putInt(ctx.getContentResolver(),
                    Settings.Global.AIRPLANE_MODE_ON, on ? 1 : 0);
        } catch (Throwable t) {
            log("  直写飞行模式失败：" + t);
            return false;
        }
        // 广播只是给不监听 ContentObserver 的 ROM 补一脚，发不出去无所谓：
        // ACTION_AIRPLANE_MODE 是保护广播，普通应用发它必然 SecurityException。
        // 早期版本把异常算成「写入失败」，导致明明写成功了还判 FAIL。
        try {
            Intent i = new Intent(Intent.ACTION_AIRPLANE_MODE_CHANGED);
            i.putExtra("state", on);
            ctx.sendBroadcast(i);
        } catch (Throwable ignore) { }
        return waitToggle(on, 5000);
    }

    /** 通过界面点开关（没有权限时的路径） */
    private boolean airplaneByUi(boolean on) {
        if (!openNetworkPage()) return false;
        if (!A11y.scrollTo(T_AIRPLANE, 6)) {
            log("  界面里找不到飞行模式开关");
            return false;
        }
        A11y.clickSwitch(T_AIRPLANE);
        return waitToggle(on, 8000);
    }

    private boolean waitToggle(boolean want, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            checkStop();
            if (airplaneOn() == want) return true;
            A11y.sleep(150);
        }
        return airplaneOn() == want;
    }

    private boolean waitChecked(String label, boolean want, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            checkStop();
            Boolean b = A11y.checked(label);
            if (b != null && b.booleanValue() == want) return true;
            A11y.sleep(200);
        }
        return false;
    }

    private TelephonyManager tm() {
        try {
            return (TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 按卡槽读 SIM 状态；slot 从 1 开始，内部转 0 基 */
    private int simState(int slot) {
        TelephonyManager tm = tm();
        if (tm == null) return TelephonyManager.SIM_STATE_UNKNOWN;
        try {
            if (Build.VERSION.SDK_INT >= 26) return tm.getSimState(slot - 1);
            return tm.getSimState();
        } catch (Throwable t) {
            return TelephonyManager.SIM_STATE_UNKNOWN;
        }
    }

    private boolean simReady(int slot) {
        return simState(slot) == TelephonyManager.SIM_STATE_READY;
    }

    private boolean waitSimReady(int slot, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            checkStop();
            if (simReady(slot)) return true;
            A11y.sleep(500);
        }
        return simReady(slot);
    }

    private boolean waitSimNotReady(int slot, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            checkStop();
            if (!simReady(slot)) return true;
            A11y.sleep(500);
        }
        return !simReady(slot);
    }

    private boolean allSimsReady() {
        int count = simSlots();
        for (int i = 1; i <= count; i++) {
            if (!simReady(i)) return false;
        }
        return true;
    }

    private int simSlots() {
        TelephonyManager tm = tm();
        if (tm == null) return 1;
        try {
            if (Build.VERSION.SDK_INT >= 30) return Math.max(tm.getActiveModemCount(), 1);
            return Math.max(tm.getPhoneCount(), 1);
        } catch (Throwable t) {
            return 1;
        }
    }

    /** 屏幕高度（px），用于把「标题栏以下」这类判定写成比例而不是写死像素 */
    private int screenH() {
        try {
            return ctx.getResources().getDisplayMetrics().heightPixels;
        } catch (Throwable t) {
            return 1920;
        }
    }

    private String simStateName(int slot) {
        switch (simState(slot)) {
            case TelephonyManager.SIM_STATE_READY: return "就绪";
            case TelephonyManager.SIM_STATE_ABSENT: return "无卡";
            case TelephonyManager.SIM_STATE_PIN_REQUIRED: return "需PIN";
            case TelephonyManager.SIM_STATE_PUK_REQUIRED: return "需PUK";
            case TelephonyManager.SIM_STATE_NETWORK_LOCKED: return "网络锁定";
            case TelephonyManager.SIM_STATE_NOT_READY: return "未就绪";
            case TelephonyManager.SIM_STATE_PERM_DISABLED: return "永久停用";
            case TelephonyManager.SIM_STATE_CARD_IO_ERROR: return "IO错误";
            case TelephonyManager.SIM_STATE_CARD_RESTRICTED: return "受限";
            default: return "未知(" + simState(slot) + ")";
        }
    }

    // ============================================================ 报告

    /** 报告里的版本号取 Manifest，别再写死 —— 之前硬编码 "3.2"，
     *  v3.3 跑出来的报告也标着 3.2，对不上号。 */
    private String appVersion() {
        try {
            return ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "unknown";
        }
    }

    private String writeReport(int pass, int fail, boolean stopped) {
        try {
            JSONObject root = new JSONObject();
            root.put("app", "ModemTest");
            root.put("version", appVersion());
            root.put("started", iso(startedAt));
            root.put("finished", iso(System.currentTimeMillis()));
            root.put("stopped", stopped);

            JSONObject dev = new JSONObject();
            dev.put("model", Build.MODEL);
            dev.put("brand", Build.BRAND);
            dev.put("sdk", Build.VERSION.SDK_INT);
            dev.put("release", Build.VERSION.RELEASE);
            dev.put("sim_slots", simSlots());
            root.put("device", dev);

            JSONObject pj = new JSONObject();
            pj.put("cycles", p.cycles);
            pj.put("gap_s", p.gapMs / 1000.0);
            pj.put("scan_timeout_s", p.scanTimeoutMs / 1000.0);
            pj.put("pref_settle_s", p.prefSettleMs / 1000.0);
            pj.put("airplane_on_hold_s", p.onHoldMs / 1000.0);
            pj.put("airplane_off_hold_s", p.offHoldMs / 1000.0);
            pj.put("test_airplane", p.tAirplane);
            pj.put("test_wifi", p.tWifi);
            pj.put("test_bt", p.tBt);
            pj.put("test_search", p.tSearch);
            pj.put("test_sim", p.tSim);
            pj.put("test_prefs", p.tPrefs);
            pj.put("sim_index", p.simIndex);
            JSONArray pt = new JSONArray();
            for (String s : p.prefTypes) pt.put(s);
            pj.put("pref_types", pt);
            root.put("params", pj);

            JSONArray arr = new JSONArray();
            for (Step s : steps) arr.put(s.toJson());
            root.put("steps", arr);

            JSONObject sum = new JSONObject();
            sum.put("pass", pass);
            sum.put("fail", fail);
            sum.put("total", pass + fail);
            root.put("summary", sum);

            File dir = reportDir();
            String name = "report_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                    .format(new Date()) + ".json";
            File f = new File(dir, name);
            FileOutputStream fos = new FileOutputStream(f);
            try {
                fos.write(root.toString(2).getBytes("UTF-8"));
            } finally {
                fos.close();
            }
            log("报告已保存：" + f.getAbsolutePath());
            return f.getAbsolutePath();
        } catch (Throwable t) {
            log("报告写入失败：" + t);
            return null;
        }
    }

    public File reportDir() {
        File d = ctx.getExternalFilesDir("reports");
        if (d == null) d = new File(ctx.getFilesDir(), "reports");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    // ============================================================ 杂项

    private void hold(long ms) {
        long deadline = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < deadline) {
            checkStop();
            A11y.sleep(Math.min(200, deadline - System.currentTimeMillis()));
        }
    }

    private void record(Step s) {
        steps.add(s);
        doneCount++;
        cb.onStep(s);
        if (!s.pass) {
            log("✗ " + s.name + " —— " + s.detail);
        } else {
            log("✓ " + s.name + " —— " + s.detail);
        }
        cb.onProgress(doneCount, totalCount, s.name);
    }

    private void progress(String label) {
        cb.onProgress(doneCount, totalCount, label);
    }

    private void log(String s) {
        // 同时进 logcat：跑测试时界面会被切成系统设置页，adb 上是唯一能看到
        // 引擎内部进展的地方，排查「卡在哪一步」全靠它
        android.util.Log.d("NetTest", s);
        cb.onLog(s);
    }

    private void finish(String path, int pass, int fail, boolean stopped) {
        cb.onProgress(doneCount, totalCount, "结束");
        cb.onFinished(path, pass, fail, stopped);
    }

    private static String fmt(double sec) {
        return String.format(Locale.US, "%.1f", sec);
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static String iso(long ms) {
        return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(new Date(ms));
    }
}
