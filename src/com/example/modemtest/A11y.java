package com.example.modemtest;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;

/**
 * 控件树操作层：把「读屏幕 → 找控件 → 点它」封装成同步原语。
 *
 * 这一层替代 PC 版的 `adb shell uiautomator dump` + `input tap`：
 *   - dump 每次 2.5s    → 这里 getRootInActiveWindow() 直接拿内存树，毫秒级
 *   - input tap         → performAction(ACTION_CLICK)，失败再退到 dispatchGesture
 *
 * 所有方法都自吞异常返回 false/null：屏上正处在过渡动画、节点已失效、
 * 服务刚被系统杀掉，这些都属于「正常工况」，不该把异常抛进测试流程。
 */
final class A11y {

    private A11y() { }

    /** 同行的判定容差（px）：y 区间有重叠就算同一行，不要求和 label 完全对齐 */
    private static final int ROW_SLOP = 6;

    /**
     * 停止信号：网络测试引擎 stop() 时置 true，waitText / waitGone / scrollTo
     * 的轮询会立刻返回 false，不再把整段超时等完。引擎 start() 和跑完时
     * 都会清回 false，避免毒到拨号页后续的等待。
     */
    public static volatile boolean abortWaits = false;

    static AccessibilityService svc() {
        return HangupService.service();
    }

    static boolean ready() {
        return svc() != null;
    }

    static AccessibilityNodeInfo root() {
        AccessibilityService s = svc();
        if (s == null) return null;
        try {
            return s.getRootInActiveWindow();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 当前前台应用的根节点（+ 系统窗口用于识别弹窗）。
     *
     * 不能把所有窗口一股脑合并：合并后会把**自己应用后台页面**的控件也读进来。
     * 实测踩过——制式切换时在设置页的选项里找不到「5G」，却匹配到了
     * ModemTest 后台界面上的「5G」筛选按钮，于是判成「切换成功」。
     *
     * 规则：应用窗口只取 isActive（真正在前台的那个）；系统窗口（确认弹窗）
     * 一律保留，否则停用 SIM 的「关闭」按钮就找不到了。
     */
    static List<AccessibilityNodeInfo> roots() {
        return roots(false);
    }

    /**
     * includeSys=true 时把 TYPE_SYSTEM 窗口也并进来。
     *
     * 只给「快捷设置面板 / 互联网面板」这类必须读系统窗口的场景用。
     * 默认不并，是因为状态栏也属于 TYPE_SYSTEM，里面带着当前网络的「5G」
     * 字样，并进来会被当成「首选网络类型」的取值（实测把 LTE 误判成已切成 5G）。
     */
    static List<AccessibilityNodeInfo> roots(boolean includeSys) {
        List<AccessibilityNodeInfo> appNodes = new ArrayList<AccessibilityNodeInfo>();
        List<AccessibilityNodeInfo> sysNodes = new ArrayList<AccessibilityNodeInfo>();
        AccessibilityNodeInfo activeApp = null;

        AccessibilityService s = svc();
        if (s != null) {
            try {
                List<android.view.accessibility.AccessibilityWindowInfo> ws = s.getWindows();
                for (int i = ws.size() - 1; i >= 0; i--) {
                    android.view.accessibility.AccessibilityWindowInfo w = ws.get(i);
                    if (w == null) continue;
                    AccessibilityNodeInfo r;
                    try {
                        r = w.getRoot();
                    } catch (Throwable t) {
                        continue;
                    }
                    if (r == null) continue;
                    int type;
                    try {
                        type = w.getType();
                    } catch (Throwable t) {
                        type = android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION;
                    }
                    if (type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) {
                        boolean act = false;
                        try {
                            act = w.isActive();
                        } catch (Throwable ignore) { }
                        if (act) activeApp = r;
                        else appNodes.add(r);
                    } else if (type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM
                            || type == android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) {
                        sysNodes.add(r);
                    }
                }
            } catch (Throwable ignore) { }
        }

        List<AccessibilityNodeInfo> out = new ArrayList<AccessibilityNodeInfo>();
        if (activeApp != null) {
            out.add(activeApp);
        } else if (!appNodes.isEmpty()) {
            out.add(appNodes.get(appNodes.size() - 1));
        }
        // 本项目遇到的确认弹窗都是独立 Activity（ToggleSubscriptionDialogActivity），
        // 类型是 APPLICATION，不需要靠系统窗口兜。
        if (out.isEmpty()) {
            AccessibilityNodeInfo r = root();
            if (r != null) out.add(r);
        }
        // 面板窗口压在应用之上，排在后面；all() 会再按屏坐标统一重排
        if (includeSys) out.addAll(sysNodes);
        return out;
    }

    // ---------------------------------------------------------------- 读树

    /**
     * 扁平化当前窗口全部节点，按屏幕上→下、左→右排序。
     *
     * 平铺的意义：系统设置页层级很深，按「父容器里找兄弟」的方式找开关，
     * 会栽在不同 ROM 的包装层差异上；平铺后按几何位置匹配，与层级无关。
     */
    static List<AccessibilityNodeInfo> all() {
        return all(false);
    }

    static List<AccessibilityNodeInfo> all(boolean includeSys) {
        List<AccessibilityNodeInfo> out = new ArrayList<AccessibilityNodeInfo>(192);
        for (AccessibilityNodeInfo r : roots(includeSys)) {
            Deque<AccessibilityNodeInfo> st = new ArrayDeque<AccessibilityNodeInfo>();
            st.push(r);
            while (!st.isEmpty()) {
                AccessibilityNodeInfo n = st.pop();
                if (n == null) continue;
                out.add(n);
                int c;
                try {
                    c = n.getChildCount();
                } catch (Throwable t) {
                    continue;
                }
                for (int i = c - 1; i >= 0; i--) {
                    try {
                        st.push(n.getChild(i));
                    } catch (Throwable ignore) { }
                }
            }
        }
        if (out.isEmpty()) return out;
        Collections.sort(out, new Comparator<AccessibilityNodeInfo>() {
            public int compare(AccessibilityNodeInfo a, AccessibilityNodeInfo b) {
                Rect ra = bounds(a), rb = bounds(b);
                if (ra.top != rb.top) return ra.top - rb.top;
                return ra.left - rb.left;
            }
        });
        return out;
    }

    static Rect bounds(AccessibilityNodeInfo n) {
        Rect r = new Rect();
        if (n == null) return r;
        try {
            n.getBoundsInScreen(r);
        } catch (Throwable ignore) { }
        return r;
    }

    static String text(AccessibilityNodeInfo n) {
        if (n == null) return "";
        try {
            CharSequence t = n.getText();
            if (t != null && t.length() > 0) return t.toString().trim();
        } catch (Throwable ignore) { }
        return "";
    }

    static String desc(AccessibilityNodeInfo n) {
        if (n == null) return "";
        try {
            CharSequence d = n.getContentDescription();
            if (d != null && d.length() > 0) return d.toString().trim();
        } catch (Throwable ignore) { }
        return "";
    }

    /** text 优先，空了取 contentDescription —— 设置页两种写法都很常见 */
    static String label(AccessibilityNodeInfo n) {
        String t = text(n);
        return t.length() > 0 ? t : desc(n);
    }

    /**
     * 节点是否「看得见」。
     *
     * 不能只信 isVisibleToUser()：实测在 Android 16 + 定制 Settings 上，
     * 「飞行模式」「已关闭」这类 TextView 明明在屏幕上，isVisibleToUser 却返回
     * false（父容器透明/无背景时判定会失真）。只信它会把整页关键控件漏掉，
     * 表现为「页面上明明有这个词，程序说找不到」。
     *
     * 所以改成：有尺寸 + 落在屏幕范围内，就算可见；isVisibleToUser 为 true 时
     * 直接放行。两者是「或」关系。
     */
    static boolean visible(AccessibilityNodeInfo n) {
        if (n == null) return false;
        Rect r = bounds(n);
        if (r.width() <= 0 || r.height() <= 0) return false;
        try {
            if (n.isVisibleToUser()) return true;
        } catch (Throwable ignore) { }
        android.util.DisplayMetrics dm =
                android.content.res.Resources.getSystem().getDisplayMetrics();
        return r.bottom > 0 && r.top < dm.heightPixels
                && r.right > 0 && r.left < dm.widthPixels;
    }

    /** 屏幕上有没有这段文字（精确） */
    static boolean hasText(String s) {
        return findText(s) != null;
    }

    /** 精确匹配 text 或 desc，includeSys 决定是否连系统窗口（面板）一起找 */
    static AccessibilityNodeInfo findLabel(String exact, boolean includeSys) {
        if (exact == null) return null;
        for (AccessibilityNodeInfo n : all(includeSys)) {
            if (exact.equals(label(n)) && visible(n)) return n;
        }
        return null;
    }

    /**
     * 按资源 id 后缀找节点，如 wifi_toggle / done_button。
     *
     * 面板里的开关靠 id 定位比靠文字稳：同一个「WLAN」在快捷设置磁贴和
     * 互联网面板里各出现一次，按文字找会命中错的那个。
     */
    static AccessibilityNodeInfo findByViewId(String idSuffix, boolean includeSys) {
        if (idSuffix == null) return null;
        for (AccessibilityNodeInfo n : all(includeSys)) {
            String vid = null;
            try {
                vid = n.getViewIdResourceName();
            } catch (Throwable ignore) { }
            if (vid == null) continue;
            if ((vid.equals(idSuffix) || vid.endsWith("/" + idSuffix)) && visible(n)) return n;
        }
        return null;
    }

    // ---------------------------------------------------------------- 查找

    static AccessibilityNodeInfo findText(String exact) {
        if (exact == null) return null;
        for (AccessibilityNodeInfo n : all()) {
            if (exact.equals(text(n)) && visible(n)) return n;
        }
        return null;
    }

    static AccessibilityNodeInfo findDesc(String exact) {
        if (exact == null) return null;
        for (AccessibilityNodeInfo n : all()) {
            if (exact.equals(desc(n)) && visible(n)) return n;
        }
        return null;
    }

    /** 精确匹配 text 或 desc，label 统一比对 */
    static AccessibilityNodeInfo find(String exact) {
        if (exact == null) return null;
        for (AccessibilityNodeInfo n : all()) {
            if (exact.equals(label(n)) && visible(n)) return n;
        }
        return null;
    }

    static AccessibilityNodeInfo findContains(String sub) {
        if (sub == null || sub.length() == 0) return null;
        for (AccessibilityNodeInfo n : all()) {
            String l = label(n);
            if (l.length() > 0 && l.contains(sub) && visible(n)) return n;
        }
        return null;
    }

    /** 命中任意一个就算（用于「开始设置/继续/完成」这类多候选按钮） */
    static AccessibilityNodeInfo findAny(String[] candidates) {
        if (candidates == null) return null;
        for (AccessibilityNodeInfo n : all()) {
            String l = label(n);
            if (l.length() == 0) continue;
            for (String c : candidates) {
                if (c.equals(l) && visible(n)) return n;
            }
        }
        return null;
    }

    /** 屏幕上的全部文本（去重、去空、按位置序），用于日志与运营商列表 */
    static List<String> labels() {
        List<String> out = new ArrayList<String>();
        for (AccessibilityNodeInfo n : all()) {
            String l = label(n);
            if (l.length() == 0) continue;
            if (!visible(n)) continue;
            if (!out.contains(l)) out.add(l);
        }
        return out;
    }

    // ---------------------------------------------------------------- 开关

    /**
     * 找到 label 这一行上的开关控件。
     *
     * 三级定位，逐级放宽：
     *   1) 同父容器里找 checkable / switch          —— AOSP 与大多数 ROM
     *   2) 按 viewId 含 switch_widget 找同行节点     —— 设置页通用 id
     *   3) 全局按几何位置找同行最靠右的 checkable    —— 层级被打散的 ROM
     *
     * 第 3 级是 PC 版没有的：PC 版靠固定坐标筛（y<650、x>700），
     * 换个分辨率就崩；这里按相对位置算，与屏幕尺寸无关。
     */
    static AccessibilityNodeInfo switchFor(String label) {
        AccessibilityNodeInfo lb = find(label);
        if (lb == null) return null;
        Rect lr = bounds(lb);

        // 1) 同父容器
        AccessibilityNodeInfo p = lb;
        for (int up = 0; up < 4 && p != null; up++) {
            try {
                p = p.getParent();
            } catch (Throwable t) {
                p = null;
            }
            if (p == null) break;
            AccessibilityNodeInfo hit = checkableIn(p);
            if (hit != null) return hit;
        }

        // 2) viewId 兜底
        for (AccessibilityNodeInfo n : all()) {
            if (!n.isCheckable()) continue;
            if (!sameRow(bounds(n), lr)) continue;
            String vid = null;
            try {
                vid = n.getViewIdResourceName();
            } catch (Throwable ignore) { }
            if (vid != null && vid.contains("switch")) return n;
        }

        // 3) 几何兜底：同行、在 label 右侧、距离最近
        AccessibilityNodeInfo best = null;
        int bestDx = Integer.MAX_VALUE;
        for (AccessibilityNodeInfo n : all()) {
            if (!n.isCheckable()) continue;
            Rect r = bounds(n);
            if (!sameRow(r, lr)) continue;
            int dx = Math.abs(r.centerX() - lr.centerX());
            if (r.centerX() >= lr.centerX() && dx < bestDx) {
                bestDx = dx;
                best = n;
            }
        }
        return best;
    }

    private static AccessibilityNodeInfo checkableIn(AccessibilityNodeInfo p) {
        Deque<AccessibilityNodeInfo> st = new ArrayDeque<AccessibilityNodeInfo>();
        st.push(p);
        int guard = 0;
        while (!st.isEmpty() && guard++ < 200) {
            AccessibilityNodeInfo n = st.pop();
            if (n == null) continue;
            try {
                if (n.isCheckable()) return n;
            } catch (Throwable ignore) { }
            int c;
            try {
                c = n.getChildCount();
            } catch (Throwable t) {
                continue;
            }
            for (int i = c - 1; i >= 0; i--) {
                try {
                    st.push(n.getChild(i));
                } catch (Throwable ignore) { }
            }
        }
        return null;
    }

    private static boolean sameRow(Rect a, Rect b) {
        return a.top < b.bottom + ROW_SLOP && a.bottom + ROW_SLOP > b.top;
    }

    /** 读开关状态；找不到返回 null（调用方必须区分「关着」和「没找到」） */
    static Boolean checked(String label) {
        AccessibilityNodeInfo sw = switchFor(label);
        if (sw == null) return null;
        try {
            return sw.isChecked();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 直接读某个节点自己的 checked 状态（面板里的 Switch 用这个） */
    static Boolean checkedNode(AccessibilityNodeInfo n) {
        if (n == null) return null;
        try {
            return n.isChecked();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 点 label 这一行的开关 */
    static boolean clickSwitch(String label) {
        AccessibilityNodeInfo sw = switchFor(label);

        // 拿到 Switch 就按它的中心坐标点。
        // 不走「往上找可点击父节点」那条路：系统 Switch 自己 clickable=false，
        // 往上 6 层很容易点到整块列表容器，结果是点了个寂寞还带副作用。
        if (sw != null) {
            Rect sr = bounds(sw);
            if (sr.width() > 0 && sr.height() > 0) {
                if (tap(sr.centerX(), sr.centerY())) return true;
            }
            if (click(sw)) return true;
        }

        AccessibilityNodeInfo lb = find(label);
        if (lb == null) return false;
        Rect r = bounds(lb);
        if (r.width() > 0 && r.height() > 0) {
            android.util.DisplayMetrics dm =
                    android.content.res.Resources.getSystem().getDisplayMetrics();
            if (tap((int) (dm.widthPixels * 0.87f), r.centerY())) return true;
        }
        return click(lb);
    }

    // ---------------------------------------------------------------- 点击

    /**
     * 三级点击兜底：
     *   1) 节点自己可点 → ACTION_CLICK
     *   2) 往上 6 层找可点的父容器 → ACTION_CLICK
     *   3) 手势点中心坐标 → dispatchGesture
     *
     * 第 2 级很关键：设置页的开关文字节点本身不可点，可点的 often 是外层
     * android.widget.LinearLayout 或 Switch 的容器，直接对文字 performAction 无反应。
     */
    static boolean click(AccessibilityNodeInfo n) {
        if (n == null) return false;
        if (actionClick(n)) return true;
        AccessibilityNodeInfo p = n;
        for (int i = 0; i < 6; i++) {
            try {
                p = p.getParent();
            } catch (Throwable t) {
                p = null;
            }
            if (p == null) break;
            if (actionClick(p)) return true;
        }
        Rect r = bounds(n);
        if (r.width() > 0 && r.height() > 0) return tap(r.centerX(), r.centerY());
        return false;
    }

    private static boolean actionClick(AccessibilityNodeInfo n) {
        try {
            if (!n.isEnabled()) return false;
            if (!n.isClickable()) return false;
            return n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean tap(int x, int y) {
        AccessibilityService s = svc();
        if (s == null || Build.VERSION.SDK_INT < 24) return false;
        try {
            Path path = new Path();
            path.moveTo(x, y);
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(path, 0, 60);
            GestureDescription g = new GestureDescription.Builder().addStroke(stroke).build();
            return s.dispatchGesture(g, null, null);
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean back() {
        AccessibilityService s = svc();
        if (s == null) return false;
        try {
            return s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 回桌面（最后一个兜底：HOME 一定能收起快捷设置面板） */
    static boolean home() {
        AccessibilityService s = svc();
        if (s == null) return false;
        try {
            return s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
        } catch (Throwable t) {
            return false;
        }
    }

    // ---------------------------------------------------------------- 滚动

    /**
     * 向下滚直到出现目标文本。
     *
     * 优先用 scrollable 节点的 ACTION_SCROLL_FORWARD；拿不到可滚节点时退化成
     * 手势上滑。这台 ROM 的设置页里 ScrollView 常常不出现在无障碍树里
     * （整页 0 个 scrollable），只用 action 会一步都滚不动，看起来像「控件不存在」。
     */
    static boolean scrollTo(String target, int maxSwipes) {
        if (hasText(target)) return true;
        for (int i = 0; i < maxSwipes; i++) {
            if (abortWaits) return false;
            // 手势优先：设置页的 recycler 有嵌套滚动，对它发 ACTION_SCROLL_FORWARD
            // 常常返回 true 但页面纹丝不动（事件被内层消费掉了）。手势是直接注入
            // 触摸，与 adb input swipe 等价，实测才推得动。
            boolean moved = swipeUp();
            if (!moved) {
                AccessibilityNodeInfo sc = scrollable();
                if (sc != null) {
                    try {
                        sc.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
                    } catch (Throwable ignore) { }
                }
            }
            sleep(450);
            if (hasText(target)) return true;
        }
        return hasText(target);
    }

    /** 从屏幕偏下方向上滑一屏的一半（不滑到底，避免把列表甩过头） */
    static boolean swipeUp() {
        AccessibilityService s = svc();
        if (s == null || Build.VERSION.SDK_INT < 24) return false;
        try {
            android.util.DisplayMetrics dm =
                    android.content.res.Resources.getSystem().getDisplayMetrics();
            int x = dm.widthPixels / 2;
            int fromY = (int) (dm.heightPixels * 0.75f);
            int toY = (int) (dm.heightPixels * 0.28f);
            Path path = new Path();
            path.moveTo(x, fromY);
            path.lineTo(x, toY);
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(path, 0, 320);
            GestureDescription g = new GestureDescription.Builder().addStroke(stroke).build();
            return s.dispatchGesture(g, null, null);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 从屏幕顶部往下拉（展开通知栏 / 快捷设置用） */
    static boolean swipeDown() {
        AccessibilityService s = svc();
        if (s == null || Build.VERSION.SDK_INT < 24) return false;
        try {
            android.util.DisplayMetrics dm =
                    android.content.res.Resources.getSystem().getDisplayMetrics();
            int x = dm.widthPixels / 2;
            int fromY = (int) (dm.heightPixels * 0.12f);
            int toY = (int) (dm.heightPixels * 0.90f);
            Path path = new Path();
            path.moveTo(x, fromY);
            path.lineTo(x, toY);
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(path, 0, 300);
            GestureDescription g = new GestureDescription.Builder().addStroke(stroke).build();
            return s.dispatchGesture(g, null, null);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 展开快捷设置面板（Android 12+ 只拉开通知栏，需再补一次下滑到完整 QS） */
    static boolean quickSettings() {
        AccessibilityService s = svc();
        if (s == null) return false;
        try {
            return s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 收起快捷设置 / 通知面板。
     *
     * GLOBAL_ACTION_BACK 只能关掉面板里的详情页，收不起整个面板
     * （实测第二次 BACK 无效）；反射调 StatusBarManager.collapsePanels()
     * 才干净，需要 EXPAND_STATUS_BAR 权限（normal 级，装完就有）。
     */
    /** 上一次 collapsePanel 失败的原因，给日志用 */
    static String lastPanelErr = "";

    static boolean collapsePanel() {
        AccessibilityService s = svc();
        if (s == null) {
            lastPanelErr = "无障碍服务没连上";
            return false;
        }
        try {
            Object sb = s.getSystemService("statusbar");
            if (sb == null) {
                lastPanelErr = "拿不到 statusbar 服务";
                return false;
            }
            java.lang.reflect.Method m = sb.getClass().getMethod("collapsePanels");
            m.invoke(sb);
            lastPanelErr = "";
            return true;
        } catch (Throwable t) {
            lastPanelErr = t.getClass().getSimpleName() + ": " + t.getMessage();
            return false;
        }
    }

    static AccessibilityNodeInfo scrollable() {
        for (AccessibilityNodeInfo n : all()) {
            try {
                if (n.isScrollable() && visible(n)) return n;
            } catch (Throwable ignore) { }
        }
        return null;
    }
    /** 页面已经滑到底时 ACTION_SCROLL_FORWARD 返回 false，据此判断到底没有 */
    static boolean canScrollForward() {
        AccessibilityNodeInfo sc = scrollable();
        if (sc == null) return false;
        try {
            return sc.isScrollable();
        } catch (Throwable t) {
            return false;
        }
    }

    // ---------------------------------------------------------------- 等待

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 轮询等文本出现 */
    static boolean waitText(String target, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (abortWaits) return false;
            if (hasText(target)) return true;
            sleep(120);
        }
        return hasText(target);
    }

    /** 轮询等文本消失（用于判断弹窗已关闭、页面已翻过去） */
    static boolean waitGone(String target, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (abortWaits) return false;
            if (!hasText(target)) return true;
            sleep(120);
        }
        return !hasText(target);
    }

    /**
     * 等页面「稳定」：连续两帧的文本快照一致。
     *
     * 原生读树很快（几十毫秒），点完立刻看还是旧画面，会出现「点了但没生效」
     * 其实是点击被页面过渡动画吞了。PC 版靠 dump 慢天然避开了这个问题，
     * 这里的等效手段就是等稳定。
     */
    static List<String> stableLabels(int tries) {
        List<String> prev = null;
        int stable = 0;
        for (int i = 0; i < Math.max(tries, 2) * 2; i++) {
            List<String> cur = labels();
            if (prev != null && prev.equals(cur)) {
                stable++;
                if (stable >= 1) return cur;
            } else {
                stable = 0;
            }
            prev = cur;
            sleep(140);
        }
        return prev == null ? Collections.<String>emptyList() : prev;
    }

    /** 某一页是否已经打开（按页面标题） */
    static boolean onPage(String title) {
        return hasText(title);
    }

    /** 诊断：服务连没连上、能看到几个窗口、active 窗口的根节点能不能读 */
    static String diag() {
        StringBuilder sb = new StringBuilder();
        try {
            AccessibilityService s = svc();
            sb.append("svc=").append(s != null);
            if (s != null) {
                java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = s.getWindows();
                sb.append(" windows=").append(ws == null ? "null" : String.valueOf(ws.size()));
                if (ws != null) {
                    for (int i = 0; i < ws.size(); i++) {
                        android.view.accessibility.AccessibilityWindowInfo w = ws.get(i);
                        if (w == null) continue;
                        sb.append(" [t=").append(w.getType())
                                .append(" act=").append(w.isActive())
                                .append(" root=").append(w.getRoot() != null).append("]");
                    }
                }
            }
            sb.append(" activeRoot=").append(root() != null);
        } catch (Throwable t) {
            sb.append(" err=").append(t);
        }
        return sb.toString();
    }

    /** 调试用：把当前屏上文本拼成一行，日志里能看到到底停在哪 */
    static String dump() {
        List<String> ls = labels();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ls.size() && i < 40; i++) {
            if (i > 0) sb.append(" | ");
            sb.append(ls.get(i));
        }
        return sb.toString();
    }

    /** 诊断用：不做可见性过滤，把树里所有带文本 / 可勾选的节点连同 y 坐标列出来 */
    static String rawDump() {
        List<AccessibilityNodeInfo> all = all();
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (AccessibilityNodeInfo n : all) {
            String l = label(n);
            String cls = "";
            boolean ck = false, clk = false;
            try {
                CharSequence cn = n.getClassName();
                cls = cn == null ? "?" : cn.toString().replace("android.widget.", "")
                        .replace("android.view.", "");
                if (cls.length() > 6) cls = cls.substring(0, 6);
            } catch (Throwable ignore) { }
            try {
                ck = n.isCheckable();
            } catch (Throwable ignore) { }
            try {
                clk = n.isClickable();
            } catch (Throwable ignore) { }
            if (l.length() == 0 && !ck) continue;
            if (shown >= 60) break;
            Rect r = bounds(n);
            sb.append(l.length() == 0 ? "_" : l)
                    .append('/').append(cls)
                    .append(ck ? "*" : "")
                    .append(clk ? "+" : "")
                    .append('@').append(r.top).append(' ');
            shown++;
        }
        return "[n=" + all.size() + "] " + sb;
    }
}
