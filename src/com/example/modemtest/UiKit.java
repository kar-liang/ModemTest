package com.example.modemtest;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * M3 Expressive 主题 + 控件工厂（v3.0）。
 *
 * 只回答「长什么样」。任何拨号 / 挂断 / SIM 相关的判断都不许进来，
 * 换皮肤、调色阶、改圆角都只动这一个文件。
 *
 * 与 v2.9 的差别：
 *  - 配色从 GitHub Dark 换成 Material 3 深色 tonal 色阶（紫 primary）；
 *  - 按钮全部 pill（圆角 999）；卡片圆角 24dp；
 *  - 新增 {@link Segmented}（三段互斥选择器）—— 纯代码 UI 没有现成组件，这里自己拼；
 *  - 新增 {@link M3Progress}（圆角进度条）—— 系统 ProgressBar 改不了圆角，只能自绘。
 *
 * 约束：Java 8、不用 lambda、不引第三方库（工程靠 aapt+javac+d8 手工链构建）。
 */
final class UiKit {

    // ============================================================ M3 深色色阶
    static final int PRIMARY              = 0xFFD0BCFF;
    static final int ON_PRIMARY           = 0xFF381E72;
    static final int PRIMARY_CONTAINER    = 0xFF4F378B;
    static final int ON_PRIMARY_CONTAINER = 0xFFEADDFF;
    static final int SEC_CONTAINER        = 0xFF4A4458;
    static final int ON_SEC_CONTAINER     = 0xFFE8DEF8;
    static final int TERTIARY             = 0xFFEFB8C8;

    static final int SURFACE              = 0xFF141218;  // 页面底
    static final int SURFACE_LOWEST       = 0xFF0F0D13;  // 日志凹陷区
    static final int SURFACE_C            = 0xFF211F26;  // 卡片
    static final int SURFACE_HIGH         = 0xFF2B2930;  // 卡片内次级面
    static final int SURFACE_HIGHEST      = 0xFF36343B;  // 进度条空槽 / 按下态

    static final int ON_SURFACE           = 0xFFE6E0E9;
    static final int ON_SURFACE_VAR       = 0xFFCAC4D0;
    static final int OUTLINE              = 0xFF938F99;
    static final int OUTLINE_VAR          = 0xFF49454F;

    static final int ERROR                = 0xFFF2B8B5;
    static final int ON_ERROR             = 0xFF370B0A;
    static final int OK                   = 0xFFB7E4A0;

    private final Activity a;
    private final float d;

    UiKit(Activity a) {
        this.a = a;
        this.d = a.getResources().getDisplayMetrics().density;
    }

    int dp(float v) { return (int) (v * d + 0.5f); }

    // ============================================================ 容器

    /** M3 卡片：24dp 圆角，surface-container 面。 */
    LinearLayout card() {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(SURFACE_C);
        g.setCornerRadius(dp(24));
        c.setBackground(g);
        int p = dp(18);
        c.setPadding(p, dp(16), p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(12);
        c.setLayoutParams(lp);
        return c;
    }

    void cardTitle(LinearLayout card, String title, String sub) {
        TextView t = new TextView(a);
        t.setText(title);
        t.setTextSize(15f);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setTextColor(ON_SURFACE);
        card.addView(t);
        if (sub != null && sub.length() > 0) {
            TextView s = new TextView(a);
            s.setText(sub);
            s.setTextSize(12f);
            s.setTextColor(ON_SURFACE_VAR);
            s.setPadding(0, dp(3), 0, 0);
            card.addView(s);
        }
    }

    LinearLayout row() {
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    /** 两端对齐：左撑满，右 wrap。 */
    void spread(LinearLayout row, View left, View right) {
        row.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(right, new LinearLayout.LayoutParams(-2, -2));
    }

    // ============================================================ 文本

    TextView h1(String s) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(32f);
        t.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        t.setTextColor(ON_SURFACE);
        return t;
    }

    TextView tag(String s) { return tag(s, ON_SURFACE_VAR); }

    TextView tag(String s, int color) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(12f);
        t.setTextColor(color);
        return t;
    }

    TextView mono(float size, int color) {
        TextView t = new TextView(a);
        t.setTextSize(size);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextColor(color);
        return t;
    }

    /** 状态药丸（无障碍开/关）。 */
    TextView chip(String text, int color) {
        TextView t = new TextView(a);
        t.setTextSize(11.5f);
        t.setSingleLine(true);
        int ph = dp(13), pv = dp(5);
        t.setPadding(ph, pv, ph, pv);
        chipStyle(t, text, color);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(6);
        t.setLayoutParams(lp);
        return t;
    }

    void chipStyle(TextView t, String text, int color) {
        t.setText(text);
        t.setTextColor(color);
        GradientDrawable g = new GradientDrawable();
        g.setColor(blend(SURFACE, color, 0.13f));
        g.setCornerRadius(dp(10));
        g.setStroke(1, blend(SURFACE, color, 0.5f));
        t.setBackground(g);
    }

    // ============================================================ Segmented Button

    /** 选中回调。 */
    interface OnSegment {
        void onSegment(int index);
    }

    /**
     * M3 三段式分段按钮（互斥选择）。
     *
     * 为什么要自己拼：纯代码 UI 里没有这个组件，而原来的两个 CheckBox 可以让用户同时勾上
     * 「轮流」和「双卡绑定」—— 那是个逻辑冲突，互斥选择器从根上消掉它。
     */
    static class Segmented extends LinearLayout {
        private final TextView[] items;
        private final UiKit k;
        private int selected;
        private OnSegment listener;
        private final float radius;

        Segmented(Context c, UiKit k, String[] labels, int def) {
            super(c);
            this.k = k;
            this.selected = def;
            this.radius = k.dp(999);
            setOrientation(HORIZONTAL);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0x00000000);
            bg.setCornerRadius(radius);
            bg.setStroke(1, OUTLINE_VAR);
            setBackground(bg);

            items = new TextView[labels.length];
            for (int i = 0; i < labels.length; i++) {
                final int idx = i;
                TextView t = new TextView(c);
                t.setText(labels[i]);
                t.setTextSize(13f);
                t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                t.setGravity(Gravity.CENTER);
                t.setSingleLine(true);
                t.setOnClickListener(new OnClickListener() {
                    public void onClick(View v) { setSelected(idx, true); }
                });
                items[i] = t;
                addView(t, new LinearLayout.LayoutParams(0, k.dp(48), 1f));
            }
            apply();
        }

        void setOnSegment(OnSegment l) { this.listener = l; }

        int getSelected() { return selected; }

        /** 外部预设（不触发回调）。 */
        void select(int i) { setSelected(i, false); }

        void setSelected(int i, boolean notify) {
            if (i < 0 || i >= items.length || i == selected) return;
            selected = i;
            apply();
            if (notify && listener != null) listener.onSegment(i);
        }

        private void apply() {
            int last = items.length - 1;
            for (int i = 0; i < items.length; i++) {
                boolean on = i == selected;
                TextView t = items[i];
                t.setTextColor(on ? ON_SEC_CONTAINER : ON_SURFACE);
                GradientDrawable g = new GradientDrawable();
                if (on) {
                    g.setColor(SEC_CONTAINER);
                    // 选中段两端跟随容器圆角，中间段保持直角 —— 整条看起来是一个胶囊被填了一段
                    float l = (i == 0) ? radius : 0f;
                    float r = (i == last) ? radius : 0f;
                    g.setCornerRadii(new float[]{l, l, r, r, r, r, l, l});
                } else {
                    g.setColor(0x00000000);
                }
                t.setBackground(g);
            }
        }
    }

    // ============================================================ 输入

    /**
     * Outlined 输入框 + 上方小标签。
     *
     * 说明：M3 标准的浮动标签（label 从框内升到边框上）要监听焦点和文字变化去挪 label，
     * 纯代码实现多出两套状态监听、且跟键盘遮挡容易打架。这里用 M3 另一种合法形态
     * ——「标签在框外上方」，视觉层次一致，行为更可靠。
     */
    LinearLayout field(String label, EditText et) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        if (label != null) {
            TextView l = new TextView(a);
            l.setText(label);
            l.setTextSize(11.5f);
            l.setTextColor(ON_SURFACE_VAR);
            l.setPadding(dp(4), 0, 0, dp(5));
            box.addView(l);
        }
        box.addView(et, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(12);
        box.setLayoutParams(lp);
        return box;
    }

    EditText input(String value, String hint, int inputType) {
        EditText e = new EditText(a);
        e.setText(value == null ? "" : value);
        e.setTextColor(ON_SURFACE);
        // hint 要比 label 更淡：往卡片面方向压，不是往正文色提亮（第一版混反了，空框看着像已填）
        e.setHintTextColor(blend(ON_SURFACE_VAR, SURFACE_C, 0.32f));
        e.setTextSize(16f);
        if (hint != null) e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(inputType | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0x00000000);
        g.setCornerRadius(dp(12));
        g.setStroke(dp(1), OUTLINE);
        e.setBackground(g);
        int ph = dp(16), pv = dp(14);
        e.setPadding(ph, pv, ph, pv);
        e.setMinHeight(dp(56));
        e.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        return e;
    }

    EditText phoneInput(String value, String hint) {
        return input(value, hint, InputType.TYPE_CLASS_PHONE);
    }

    EditText numberInput(String value, String hint) {
        EditText e = input(value, hint, InputType.TYPE_CLASS_NUMBER);
        e.setGravity(Gravity.CENTER);
        e.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return e;
    }

    // ============================================================ 按钮

    /**
     * M3 圆角胶囊按钮。bg == 0 表示透明底，此时按 outlined 变体处理（描边）。
     */
    TextView button(String text, int bg, int fg, int heightDp) {
        return button(text, bg, fg, heightDp, 999);
    }

    /** 同上，但可以指定圆角（56dp 见方的 FAB 用 18dp，全圆角会变成一颗正圆）。 */
    TextView button(String text, int bg, int fg, int heightDp, float radiusDp) {
        TextView b = new TextView(a);
        b.setText(text);
        b.setTextColor(fg);
        b.setTextSize(15f);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setClickable(true);
        b.setBackground(pill(bg, fg, radiusDp));
        int ph = dp(10), pv = dp(8);
        b.setPadding(ph, pv, ph, pv);
        b.setMinHeight(dp(heightDp));
        b.setMinimumHeight(dp(heightDp));
        b.setLayoutParams(new LinearLayout.LayoutParams(-2, dp(heightDp)));
        return b;
    }

    /** 加进横向行并等分，自动补左边距。 */
    void addCell(LinearLayout row, View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        if (row.getChildCount() > 0) lp.leftMargin = dp(10);
        row.addView(v, lp);
    }

    /** 纯文字按钮。 */
    TextView textButton(String text, View.OnClickListener l) {        TextView b = new TextView(a);
        b.setText(text);
        b.setTextColor(PRIMARY);
        b.setTextSize(13f);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setGravity(Gravity.CENTER);
        int ph = dp(14), pv = dp(10);
        b.setPadding(ph, pv, ph, pv);
        b.setOnClickListener(l);
        b.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        return b;
    }

    /**
     * 运行时换底色（主按钮「开始 / 停止」两态切换需要）。
     * 返回同一套三态胶囊背景，只是填充色不同。
     */
    StateListDrawable buttonBg(int bg) { return pill(bg, bg, 999); }

    /**
     * 胶囊三态背景。
     * bg != 0 → 实心填充；bg == 0 → 透明 + 描边（outlined 变体）。
     */
    private StateListDrawable pill(int bg, int fg, float radiusDp) {
        float r = dp(radiusDp);
        boolean outlined = (bg == 0);

        GradientDrawable n = new GradientDrawable();
        n.setCornerRadius(r);
        if (outlined) {
            n.setColor(0x00000000);
            n.setStroke(dp(1), OUTLINE);
        } else {
            n.setColor(bg);
        }

        GradientDrawable p = new GradientDrawable();
        p.setCornerRadius(r);
        if (outlined) {
            p.setColor(blend(SURFACE, fg, 0.10f));
            p.setStroke(dp(1), fg);
        } else {
            p.setColor(blend(bg, 0xFFFFFFFF, 0.18f));
        }

        // 禁用：M3 规范是 on-surface 12% 底 + 38% 字
        GradientDrawable dd = new GradientDrawable();
        dd.setCornerRadius(r);
        dd.setColor(0x1FE6E0E9);

        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[]{-android.R.attr.state_enabled}, dd);
        sl.addState(new int[]{android.R.attr.state_pressed}, p);
        sl.addState(new int[]{}, n);
        return sl;
    }

    /**
     * M3 开关（自绘）。
     *
     * 为什么不用系统 Switch：setTrackTintList 在部分 ROM / API 26 上不生效，
     * 实测轨道完全看不见，只剩一个孤零零的圆点（android-15 模拟器复现）。
     * 自己画 52×32 的轨道 + 24 的圆点，颜色和圆角都完全可控。
     */
    static class M3Switch extends View {
        interface OnChecked { void onChecked(boolean v); }

        private boolean checked;
        private OnChecked listener;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final float d;
        private final int trackW, trackH, pad;

        M3Switch(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
            trackW = (int) (52 * d + 0.5f);
            trackH = (int) (32 * d + 0.5f);
            pad = (int) (2 * d + 0.5f);
            setClickable(true);
        }

        void setChecked(boolean v) { checked = v; invalidate(); }

        boolean isChecked() { return checked; }

        void setOnChecked(OnChecked l) { this.listener = l; }

        @Override public boolean performClick() {
            checked = !checked;
            invalidate();
            if (listener != null) listener.onChecked(checked);
            return true;
        }

        @Override protected void onMeasure(int w, int h) {
            setMeasuredDimension(trackW, trackH);
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = trackW, h = trackH, r = h / 2f;
            float thumbR = h * 0.375f;          // 24dp 直径
            float cy = h / 2f;

            paint.setColor(checked ? PRIMARY_CONTAINER : OUTLINE_VAR);
            rect.set(0, 0, w, h);
            canvas.drawRoundRect(rect, r, r, paint);

            float cx = checked ? (w - thumbR - pad) : (thumbR + pad);
            paint.setColor(checked ? ON_PRIMARY_CONTAINER : ON_SURFACE_VAR);
            canvas.drawCircle(cx, cy, thumbR, paint);
        }
    }

    M3Switch switchView(boolean checked) {
        M3Switch s = new M3Switch(a);
        s.setChecked(checked);
        return s;
    }

    /** 「标签 —— 开关」一整行，点击整行也能切换。 */
    LinearLayout switchRow(String label, final M3Switch sw) {
        LinearLayout r = row();
        TextView t = new TextView(a);
        t.setText(label);
        t.setTextSize(14f);
        t.setTextColor(ON_SURFACE);
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = dp(12);
        r.addView(sw, lp);
        r.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { sw.performClick(); }
        });
        return r;
    }

    /** 凹陷的内容块（日志），heightDp > 0 时固定高度。 */
    LinearLayout well(int heightDp) {
        LinearLayout w = new LinearLayout(a);
        w.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(SURFACE_LOWEST);
        g.setCornerRadius(dp(16));
        w.setBackground(g);
        int p = dp(13);
        w.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(-1, heightDp > 0 ? dp(heightDp) : -2);
        lp.topMargin = dp(12);
        w.setLayoutParams(lp);
        return w;
    }

    // ============================================================ 自绘进度条

    /** M3 圆角进度条。系统 ProgressBar 的 drawable 换不掉圆角，只能自己画。 */
    static class M3Progress extends View {
        private float ratio = 0f;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        M3Progress(Context c) {
            super(c);
            paint.setStyle(Paint.Style.FILL);
        }

        void setRatio(float r) {
            ratio = Math.max(0f, Math.min(1f, r));
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight(), rad = h / 2f;
            paint.setColor(SURFACE_HIGHEST);
            rect.set(0, 0, w, h);
            canvas.drawRoundRect(rect, rad, rad, paint);
            if (ratio > 0.001f) {
                paint.setColor(PRIMARY);
                // 至少画成一颗圆点，避免极小值时圆角变形
                rect.set(0, 0, Math.max(w * ratio, h), h);
                canvas.drawRoundRect(rect, rad, rad, paint);
            }
        }
    }

    // ============================================================ v3.3 双页结构组件

    /** 状态主角卡：primary-container 填充，24dp 圆角，和普通卡片拉开层级。 */
    LinearLayout heroCard() {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(PRIMARY_CONTAINER);
        g.setCornerRadius(dp(24));
        c.setBackground(g);
        int p = dp(18);
        c.setPadding(p, dp(12), p, dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(12);
        c.setLayoutParams(lp);
        return c;
    }

    /** 底部导航回调。 */
    interface OnNav {
        void onNav(int index);
    }

    /**
     * 两页共用的底部导航 dock（拨号测试 / 网络测试）。
     *
     * 返回的是整条底栏（surface 底 + 内嵌胶囊），调用方把它贴在 FrameLayout 底部即可。
     * 选中项 primary-container 填充，未选中透明。
     */
    LinearLayout navDock(int selected, final OnNav listener) {
        LinearLayout dock = new LinearLayout(a);
        dock.setOrientation(LinearLayout.VERTICAL);
        dock.setBackgroundColor(SURFACE);
        dock.setPadding(dp(20), dp(8), dp(20), dp(16));

        LinearLayout pill = new LinearLayout(a);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(SURFACE_C);
        bg.setCornerRadius(dp(999));
        pill.setBackground(bg);
        pill.setPadding(dp(6), dp(6), dp(6), dp(6));
        dock.addView(pill, new LinearLayout.LayoutParams(-1, -2));

        String[] icons = {"☎", "⌁"};
        String[] labels = {"拨号测试", "网络测试"};
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            boolean on = i == selected;
            LinearLayout item = new LinearLayout(a);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            if (on) {
                GradientDrawable ig = new GradientDrawable();
                ig.setColor(PRIMARY_CONTAINER);
                ig.setCornerRadius(dp(999));
                item.setBackground(ig);
            }
            item.setClickable(true);
            item.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { if (listener != null) listener.onNav(idx); }
            });
            TextView ic = new TextView(a);
            ic.setText(icons[i]);
            ic.setTextSize(16f);
            ic.setGravity(Gravity.CENTER);
            ic.setTextColor(on ? ON_PRIMARY_CONTAINER : ON_SURFACE_VAR);
            item.addView(ic);
            TextView lb = new TextView(a);
            lb.setText(labels[i]);
            lb.setTextSize(11f);
            lb.setGravity(Gravity.CENTER);
            lb.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            lb.setTextColor(on ? ON_PRIMARY_CONTAINER : ON_SURFACE_VAR);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-2, -2);
            llp.topMargin = dp(2);
            item.addView(lb, llp);
            pill.addView(item, new LinearLayout.LayoutParams(0, dp(54), 1f));
        }
        return dock;
    }

    /**
     * 填充式数字块输入：surface-high 底、14dp 圆角、居中等宽数字。
     * 和 outlined 的 {@link #numberInput} 并存，参数区用这个（平时是展示，点进去才编辑）。
     */
    EditText blockInput(String value, String hint) {
        EditText e = new EditText(a);
        e.setText(value == null ? "" : value);
        e.setTextColor(ON_SURFACE);
        e.setHintTextColor(blend(ON_SURFACE_VAR, SURFACE_HIGH, 0.32f));
        e.setTextSize(16f);
        if (hint != null) e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setGravity(Gravity.CENTER);
        e.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
        GradientDrawable g = new GradientDrawable();
        g.setColor(SURFACE_HIGH);
        g.setCornerRadius(dp(14));
        e.setBackground(g);
        int pv = dp(12);
        e.setPadding(dp(8), pv, dp(8), pv);
        e.setMinHeight(dp(52));
        e.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        return e;
    }

    /** 并排入口小卡（日志 / 报告），标题 + 一行小字说明。 */
    LinearLayout entryCard(String title, String sub) {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(SURFACE_C);
        g.setCornerRadius(dp(18));
        c.setBackground(g);
        int p = dp(14);
        c.setPadding(p, p, p, p);
        TextView t = new TextView(a);
        t.setText(title);
        t.setTextSize(13.5f);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setTextColor(ON_SURFACE);
        c.addView(t);
        TextView s = new TextView(a);
        s.setText(sub);
        s.setTextSize(11f);
        s.setTextColor(ON_SURFACE_VAR);
        s.setPadding(0, dp(3), 0, 0);
        c.addView(s);
        return c;
    }

    // ============================================================ 绘形工具

    static int blend(int a, int b, float t) {
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        int r = (int) (ar + (br - ar) * t);
        int g = (int) (ag + (bg - ag) * t);
        int bl = (int) (ab + (bb - ab) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    static boolean isLight(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return (0.299 * r + 0.587 * g + 0.114 * b) > 150;
    }
}
