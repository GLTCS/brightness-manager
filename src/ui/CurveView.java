package com.operit.lspfix.brightness;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;

/** 曲线视图：横轴 lux（对数），纵轴亮度值 0-255（或增量 -255..255）。 */
public class CurveView extends View {

    public interface Listener {
        void onDraft(float lux, float nits);
        void onReleased();
        void onSelect(int index);
        void onDoubleTap(int index);
        void onSingleMode(boolean on);
    }

    /** 刻度基数：每个十进制量级取 1、2、5，密度适中 */
    private static final float[] MANTISSA = {1f, 2f, 5f};

    private final Paint pGrid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pAxis = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pCurve = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pPoint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pSel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pLive = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float[] xs = {0f, 10f, 50f, 100f, 220f, 420f, 1500f, 3000f, 5000f};
    private float[] ys = {10f, 60f, 96f, 118f, 127f, 145f, 159f, 199f, 255f};
    private float[] ms = null;

    private boolean delta = false;
    private boolean locked = false;   // 保留字段，现不再冻结
    private float flatVal = 100f;     // 增量模式的统一增量值

    private float luxMax = 4095.9f;
    private float luxLoV = 1f;         // 可视下界（智能量程）
    private float viewMax = 0f;        // 自适应可视上界，0=自动
    private boolean segLin = false;   // 当前段表是否为线性
    /** 刻度分段方式试验开关：0=对数压缩(现状) 1=对数等宽 2=线性均分 */
    private int segStyle = 0;
    /** 基准刻度值（增量模式下画在 Y=baseLevel），NaN 表示未知按 0 处理 */
    private float baseLevel = Float.NaN;
    public void setBaseLevel(float v) { baseLevel = v; invalidate(); }
    /** 已保存的绝对曲线（曲线模式的基准，跟随 lux 变化） */
    private float[] baseXs = null, baseYs = null;
    private float[] baseMs = null;
    public void setBaseCurve(float[] xs, float[] ys) {
        baseXs = xs; baseYs = ys;
        baseMs = (xs != null && ys != null && xs.length >= 2) ? pchipSlopesStatic(xs, ys) : null;
        invalidate();
    }

    /** 2026-12-20：当前生效配置的完整亮度曲线（暗黄实线）。
     *  = hook 正在执行的 brightness.conf 解析结果（abs 曲线 或 原机+已保存增量），
     *  由 App 在载入/保存配置后传入。横线只能表达单点，这条才是「当前曲线」。 */
    private float[] curXs = null, curYs = null;
    private float[] curMs = null;
    public void setCurrentCurve(float[] xs, float[] ys) {
        curXs = xs; curYs = ys;
        curMs = (xs != null && ys != null && xs.length >= 2) ? pchipSlopesStatic(xs, ys) : null;
        invalidate();
    }

    // ---- 学习模式（只读图表：保存曲线 + 学习曲线 + 手动调整点） ----
    private boolean learnMode = false;
    private float[] learnXs = null, learnYs = null, learnMs = null;
    private float[] lrnPtLux = null, lrnPtTgt = null;
    public void setLearnMode(boolean b) {
        learnMode = b;
        locked = b;
        if (b) sel = -1;
        invalidate();
    }
    public boolean isLearnMode() { return learnMode; }
    public float learnCurveAt(float lux) {
        if (learnXs == null || learnYs == null || learnXs.length < 2) return Float.NaN;
        return evalSpline(learnXs, learnYs, learnMs, lux);
    }
    public void setLearnCurve(float[] xs, float[] ys) {
        learnXs = xs; learnYs = ys;
        learnMs = (xs != null && ys != null && xs.length >= 2) ? pchipSlopesStatic(xs, ys) : null;
        invalidate();
    }
    public void setLearnPoints(float[] lux, float[] tgt) {
        lrnPtLux = lux; lrnPtTgt = tgt; invalidate();
    }

    /** 基准曲线在给定 lux 的值：偏移模式恒为已保存增量，曲线模式为已保存曲线插值 */
    private float baseValAt(float lux) {
        if (delta) return getBaseLevel();
        if (baseXs == null || baseYs == null || baseXs.length < 2) return Float.NaN;
        return evalSpline(baseXs, baseYs, null, lux);
    }
    public float getBaseLevel() { return Float.isNaN(baseLevel) ? 0f : baseLevel; }
    public int getSegStyle() { return segStyle; }
    public void setSegStyle(int v) {
        if (v < 0 || v > 2) v = 0;
        if (segStyle == v) return;
        segStyle = v;
        segLo = null;
        rebuildDensity();
        invalidate();
    }
    private int viewMode = 0;          // 0自动 1窄 2全(对数) 3固定线性(1~量程上限均分)
    private float tickLux = 0f;
    private float curLux = -1f;
    // 与系统自动亮度同节拍的"已定值"环境光：
    // 变化幅度不足 10% 视为同一级（系统 mAmbientBrighteningPercentages 最小 10%），
    // 超过后需持续一段时间才采纳（亮变 2000ms / 暗变 5000ms，取自 DisplayDeviceConfig）
    private float heldLux = -1f;
    private float pendingLux = -1f;
    private long pendingSince = 0L;
    private static final long DEBOUNCE_UP_MS = 2000L;
    private static final long DEBOUNCE_DOWN_MS = 5000L;
    private float curTarget = -1f;   // 曲线在当前 lux 的目标档位
    private float expectBright = -1f; // 偏移模式：预期亮度 = 原机 + 增量（用于画预期线）
    private float sysBright = -1f;   // 系统当前实际亮度档位（0~255，黄横线）
    // 偏移模式图表上方的大号数字：预期亮度（由 Activity 传入，= 原机 + 增量）
    private float bigExpect = Float.NaN;
    private boolean showBigDelta = false;
    public void setBigDelta(boolean show, float expect) {
        showBigDelta = show; bigExpect = expect; invalidate();
    }
    private int sel = -1;
    /** 底板模式：只画网格与坐标轴，不画任何曲线、点、标签。
     *  用于「自动」页把图表区当底板放规则卡片。 */
    private boolean boardOnly = false;

    private float padL, padR, padT, padB, plotW, plotH, dp;

    // 分段对数轴：每段一个十进制量级，段宽权重不同（左段压缩）
    private float[] segLo = null, segHi = null, segW = null, segCum = null;
    private static final float SEG_W_FIRST = 0.45f;   // 最左段宽权重
    private static final float SEG_W_LAST = 0.85f;    // 最右段宽权重

    // 实测样本（环境光 -> 系统实际亮度）
    private float[] sLux = null;
    private float[] sBright = null;
    private float[] sDensity = null;
    private float[] rawLux = null;
    private float[] rawBright = null;
    private float sLuxMin = 0f, sLuxMax = 0f;
    private float sP01 = 0f, sP99 = 0f;
    private int sBinCount = 0;
    private float sMaxCount = 0f;
    private float[] sBinLux = null;    // 每柱样本的平均 lux（用于按时段上色）
    private float[] sBinBright = null; // 每柱样本的平均亮度档位
    private int sampleTotal = 0;
    private final Paint pMeasure = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pSys = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pBase = new Paint(Paint.ANTI_ALIAS_FLAG);   // 已保存 / 偏移度数
    private final Paint pNat = new Paint(Paint.ANTI_ALIAS_FLAG);    // 原生亮度（未偏移）
    // 系统原生曲线（本机 framework 的 lux -> 亮度档位）
    private static final float[] SYS_X = {0f, 10f, 50f, 100f, 220f, 420f, 1500f, 3000f, 5000f};
    private static final float[] SYS_Y = {10f, 60f, 96f, 118f, 127f, 145f, 159f, 199f, 255f};
    private static final float[] SYS_M = pchipSlopesStatic(SYS_X, SYS_Y);
    private boolean showSys = true;
    private float resetProgress = 0f;   // 0..1，长按重置进度
    private String resetHint = "";
    private String resetText = "";
    private final Paint pRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean showMeasure = true;

    private Listener listener;
    private final android.os.Handler handler = new android.os.Handler();
    private Runnable longPress;
    private float downX, downY;
    private boolean moved;
    private long lastTapTs;
    private int lastTapIdx = -1;

    public CurveView(Context c) {
        super(c);
        dp = getResources().getDisplayMetrics().density;
        padL = 34 * dp; padR = 10 * dp; padT = 22 * dp; padB = 56 * dp;
        pGrid.setColor(0x12FFFFFF); pGrid.setStrokeWidth(1f);
        pAxis.setColor(0x55FFFFFF); pAxis.setStrokeWidth(1.2f * dp);
        pCurve.setColor(0xFF5B9DFF); pCurve.setStrokeWidth(3f * dp); pCurve.setStyle(Paint.Style.STROKE);
        pPoint.setColor(0xFF5B9DFF); pPoint.setStyle(Paint.Style.FILL);
        pSel.setColor(0xFFFFFFFF); pSel.setStyle(Paint.Style.STROKE); pSel.setStrokeWidth(2.2f * dp);
        pText.setColor(0x99FFFFFF); pText.setTextSize(9.5f * dp); pText.setTypeface(android.graphics.Typeface.MONOSPACE);
        pLive.setColor(0xFFFFC65C); pLive.setStrokeWidth(1.6f * dp);
        pMeasure.setColor(0xFFFFC65C); pMeasure.setStrokeWidth(2.2f * dp);
        pMeasure.setStyle(Paint.Style.STROKE);
        pMeasure.setAlpha(0xCC);
        pSys.setColor(0xFF7A8699); pSys.setStrokeWidth(1.4f * dp);   // 原生：灰实线
        pBase.setColor(0xFF8C6BFF); pBase.setStrokeWidth(1.4f * dp); // 已保存/偏移度数：紫虚线
        pBase.setStyle(Paint.Style.STROKE);
        pBase.setPathEffect(new android.graphics.DashPathEffect(new float[]{8 * dp, 6 * dp}, 0));
        pNat.setColor(0xFF7A8699); pNat.setStrokeWidth(1.4f * dp);   // 原机亮度：灰虚线（与曲线模式原机曲线同色）
        pNat.setStyle(Paint.Style.STROKE);
        pNat.setPathEffect(new android.graphics.DashPathEffect(new float[]{8 * dp, 6 * dp}, 0));
        pSys.setStyle(Paint.Style.STROKE);
        pRing.setColor(0xFF5B9DFF); pRing.setStrokeWidth(3f * dp);
        pRing.setStyle(Paint.Style.STROKE);
        pRing.setStrokeCap(Paint.Cap.ROUND);
        setBackgroundColor(0xFF0C0E12);
        build();
    }

    // ---------- 外部接口 ----------
    public void setListener(Listener l) { listener = l; }
    public void setDelta(boolean d) { delta = d; locked = false; invalidate(); }
    /** 进入/退出底板模式。进入时一并锁定编辑，避免拖到空底板改坏曲线 */
    public void setBoardOnly(boolean v) {
        if (boardOnly == v) return;
        boardOnly = v;
        if (v) { locked = true; sel = -1; }
        else { locked = false; }   // 退出底板/自动页必须解锁，否则整张图点不动
        invalidate();
    }
    public boolean isBoardOnly() { return boardOnly; }
    public boolean isDelta() { return delta; }
    public boolean isLocked() { return locked; }
    public void setLuxMax(float v) { if (v > 1f) luxMax = v; invalidate(); }
    public float getLuxMax() { return luxMax; }
    public void setTickLux(float v) { tickLux = v; invalidate(); }
    public float getTickLux() { return tickLux; }
    public void setCurLux(float v) {
        curLux = v; curTarget = -1f;
        tickHeldLux(v);
        invalidate();
    }

    /** 传感器每来一个值就调用；由 tickHeldLux 决定是否采纳 */
    private void tickHeldLux(float v) {
        if (v < 0f) return;
        if (heldLux < 0f) { heldLux = v; pendingLux = v; pendingSince = 0L; return; }
        float ref = Math.max(1f, heldLux);
        if (Math.abs(v - heldLux) / ref < 0.10f) {
            // 同一级：直接吸收，避免小抖动让蓝线来回跳
            heldLux = v; pendingLux = v; pendingSince = 0L;
            return;
        }
        boolean up = v > heldLux;
        long need = up ? DEBOUNCE_UP_MS : DEBOUNCE_DOWN_MS;
        long now = android.os.SystemClock.uptimeMillis();
        boolean sameDir = (pendingLux > 0f) && ((pendingLux > heldLux) == up);
        if (pendingSince == 0L || !sameDir) {
            pendingLux = v; pendingSince = now; return;
        }
        pendingLux = v;
        if (now - pendingSince >= need) { heldLux = v; pendingSince = 0L; }
    }

    /** 由界面定时器每秒推动一次：传感器停更时也能按时采纳待定值 */
    public void pumpHeldLux() {
        if (pendingLux < 0f || pendingSince == 0L || heldLux < 0f) return;
        long need = (pendingLux > heldLux) ? DEBOUNCE_UP_MS : DEBOUNCE_DOWN_MS;
        if (android.os.SystemClock.uptimeMillis() - pendingSince >= need) {
            heldLux = pendingLux; pendingSince = 0L; invalidate();
        }
    }

    /** 给图例/蓝线用：系统节拍下的环境光 */
    public float getHeldLux() { return heldLux; }
    public void setCurTarget(float v) { curTarget = v; invalidate(); }
    /** 偏移模式的预期亮度横线；传负数表示不画 */
    public void setExpectBright(float v) { expectBright = v; invalidate(); }
    public void setSysBright(float v) { sysBright = v; invalidate(); }

    /** 读取当前系统实际亮度档位（-1 表示未知），图例用 */
    public float readSysBright() { return sysBright; }

    /** 画标签：以 cx 为中心，above=true 贴线上方，false 贴线下方；文字用指定色 */
    private void drawTag(Canvas c, String t, float cx, float lineY, int color, boolean above) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setTextSize(pText.getTextSize());
        p.setTypeface(pText.getTypeface());
        float tw = p.measureText(t);
        float tx = cx - tw / 2f;
        if (tx < padL + 2 * dp) tx = padL + 2 * dp;
        if (tx + tw > padL + plotW - 2 * dp) tx = padL + plotW - 2 * dp - tw;
        float ty = above ? lineY - 5 * dp : lineY + 11 * dp;
        if (ty < padT + 10 * dp) ty = lineY + 11 * dp;
        if (ty > padT + plotH - 2 * dp) ty = lineY - 5 * dp;
        c.drawText(t, tx, ty, p);
    }

    /**
     * 多标签绘制：above[i]=true 表示文字贴在该线段的「上方」，false 贴下方（不压线）。
     * 防重叠策略：先按目标位置从下往上依次锁定，若与下一条太近则往上推开，
     * 所以标签始终待在自己线上方，又不会互相盖住。
     */
    private void drawTags(Canvas c, String[] texts, float[] lineYs, int[] cols,
                          float cx, boolean[] above) {
        float[] cxs = new float[texts.length];
        for (int i = 0; i < cxs.length; i++) cxs[i] = cx;
        drawTagsAt(c, texts, lineYs, cols, cxs, above);
    }

    /** 同上，每个标签可选自己的水平错点（用于跟随环境光竖线） */
    private void drawTagsAt(Canvas c, String[] texts, float[] lineYs, int[] cols,
                            float[] cxs, boolean[] above) {
        int n = texts.length;
        if (n == 0) return;
        float gap = 15f * dp;
        float top = padT + 8 * dp, bot = padT + plotH - 4 * dp;

        float[] by = new float[n];
        for (int i = 0; i < n; i++) {
            // 基线：上方标签基线在线段上方 8dp（字底离线约 5dp，不压线），
            // 下方标签基线在线下 15dp
            by[i] = above[i] ? (lineYs[i] - 8 * dp) : (lineYs[i] + 15 * dp);
        }
        // 按 y 降序（从下往上）求顺序
        int[] ord = new int[n];
        boolean[] used = new boolean[n];
        for (int k = 0; k < n; k++) {
            int best = -1;
            for (int i = 0; i < n; i++) {
                if (used[i]) continue;
                if (best < 0 || by[i] > by[best]) best = i;
            }
            ord[k] = best;
            used[best] = true;
        }
        // 从下往上依次锁定：贴底的先定位，后一个若离得太近就再往上推
        for (int k = 0; k < n; k++) {
            int i = ord[k];
            if (by[i] > bot) by[i] = bot;
            if (by[i] < top) by[i] = top;
            if (k > 0) {
                int pv = ord[k - 1];
                if (by[i] > by[pv] - gap) by[i] = by[pv] - gap;
            }
        }
        // 若整体越出顶部，则整体上收后再重排
        float minY = by[ord[0]];
        for (int k = 1; k < n; k++) minY = Math.min(minY, by[ord[k]]);
        if (minY < top) {
            float push = top - minY;
            for (int i = 0; i < n; i++) by[i] += push;
        }
        for (int i = 0; i < n; i++) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(cols[i]);
            p.setTextSize(pText.getTextSize());
            p.setTypeface(pText.getTypeface());
            float tw = p.measureText(texts[i]);
            float tx = cxs[i] - tw / 2f;
            if (tx < padL + 2 * dp) tx = padL + 2 * dp;
            if (tx + tw > padL + plotW - 2 * dp) tx = padL + plotW - 2 * dp - tw;
            c.drawText(texts[i], tx, by[i], p);
        }
    }

    /**
     * 带引线的标签：在文字靠近曲线的那一侧画一条细横线（等于文字宽度），
     * 再从横线上离曲线取样点最近的一端接一条斜细线，指到它代表的那条曲线上。
     * anchor[i] = {x, y} 为曲线取样点。横线/斜线均 0.8dp 半透明，颜色取各自线色。
     */
    /** 学习模式只读绘制：灰虚线=保存曲线（基底），蓝实线=学习曲线，橙点=手动调整记录 */
    private void drawLearn(Canvas c) {
        float lo = luxLo(), hi = effMax();
        if (hi <= lo) return;
        int N = Math.max(160, (int) plotW);
        double llo = Math.log10(lo), lhi = Math.log10(hi);

        Paint gp = new Paint(Paint.ANTI_ALIAS_FLAG);
        gp.setStyle(Paint.Style.STROKE);
        gp.setColor(0xFF7A8699);
        gp.setStrokeWidth(1.4f * dp);
        gp.setPathEffect(new android.graphics.DashPathEffect(new float[]{8 * dp, 6 * dp}, 0));
        Path bp = new Path();
        for (int i = 0; i <= N; i++) {
            double lg = llo + (lhi - llo) * i / N;
            float lx = (float) Math.pow(10, lg);
            float y = Y(clamp01to255(savedAt(lx)));
            if (i == 0) bp.moveTo(X(lx), y); else bp.lineTo(X(lx), y);
        }
        c.drawPath(bp, gp);

        if (learnXs != null && learnYs != null && learnXs.length >= 2) {
            Paint lp = new Paint(Paint.ANTI_ALIAS_FLAG);
            lp.setStyle(Paint.Style.STROKE);
            lp.setColor(0xFF5B9DFF);
            lp.setStrokeWidth(2.2f * dp);
            Path cp = new Path();
            for (int i = 0; i <= N; i++) {
                double lg = llo + (lhi - llo) * i / N;
                float lx = (float) Math.pow(10, lg);
                float y = Y(clamp01to255(evalSpline(learnXs, learnYs, learnMs, lx)));
                if (i == 0) cp.moveTo(X(lx), y); else cp.lineTo(X(lx), y);
            }
            c.drawPath(cp, lp);
        }

        if (lrnPtLux != null && lrnPtTgt != null) {
            for (int i = 0; i < lrnPtLux.length; i++) {
                float lx = lrnPtLux[i];
                if (lx < lo || lx > hi) continue;
                boolean last = (i == lrnPtLux.length - 1);
                Paint ap = new Paint(Paint.ANTI_ALIAS_FLAG);
                ap.setColor(last ? 0xFFFFC65C : 0xCCFF8A65);
                c.drawCircle(X(lx), Y(clamp01to255(lrnPtTgt[i])), (last ? 6f : 4f) * dp, ap);
            }
        }
    }

    private void drawTagsWithLeader(Canvas c, String[] texts, float[] lineYs, int[] cols,
                                    float[] cxs, boolean[] above, float[][] anchor) {
        int n = texts.length;
        if (n == 0) return;
        float gap = 15f * dp;
        float top = padT + 8 * dp, bot = padT + plotH - 4 * dp;

        float[] by = new float[n];
        for (int i = 0; i < n; i++) {
            by[i] = above[i] ? (lineYs[i] - 8 * dp) : (lineYs[i] + 15 * dp);
        }
        int[] ord = new int[n];
        boolean[] used = new boolean[n];
        for (int k = 0; k < n; k++) {
            int best = -1;
            for (int i = 0; i < n; i++) {
                if (used[i]) continue;
                if (best < 0 || by[i] > by[best]) best = i;
            }
            ord[k] = best;
            used[best] = true;
        }
        for (int k = 0; k < n; k++) {
            int i = ord[k];
            if (by[i] > bot) by[i] = bot;
            if (by[i] < top) by[i] = top;
            if (k > 0) {
                int pv = ord[k - 1];
                if (by[i] > by[pv] - gap) by[i] = by[pv] - gap;
            }
        }
        float minY = by[ord[0]];
        for (int k = 1; k < n; k++) minY = Math.min(minY, by[ord[k]]);
        if (minY < top) {
            float push = top - minY;
            for (int i = 0; i < n; i++) by[i] += push;
        }

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTextSize(pText.getTextSize());
        p.setTypeface(pText.getTypeface());

        Paint lead = new Paint(Paint.ANTI_ALIAS_FLAG);
        lead.setStyle(Paint.Style.STROKE);
        lead.setStrokeWidth(0.8f * dp);

        for (int i = 0; i < n; i++) {
            p.setColor(cols[i]);
            float tw = p.measureText(texts[i]);
            float tx = cxs[i] - tw / 2f;
            if (tx < padL + 2 * dp) tx = padL + 2 * dp;
            if (tx + tw > padL + plotW - 2 * dp) tx = padL + plotW - 2 * dp - tw;
            c.drawText(texts[i], tx, by[i], p);

            // ---- 细横线 + 斜引线 ----
            lead.setColor(cols[i]);
            lead.setAlpha(170);
            float barY = above[i] ? (by[i] + 4.5f * dp) : (by[i] - 11.5f * dp);
            c.drawLine(tx, barY, tx + tw, barY, lead);
            if (anchor != null && anchor[i] != null) {
                float ax = anchor[i][0], ay = anchor[i][1];
                // 斜线起点：取横线上离取样点更近的那一端
                float startX = (Math.abs(ax - tx) <= Math.abs(ax - (tx + tw))) ? tx : (tx + tw);
                c.drawLine(startX, barY, ax, ay, lead);
            }
        }
    }

    /** 对外：系统原生曲线在给定 lux 的亮度档位（0~255），供黄字算式使用 */
    public float sysBase(float lux) {
        float b = sysEval(lux);
        return b < 0f ? 0f : b;
    }
    public float getCurLux() { return curLux; }

    /**
     * 在偏移模式下，当前正在执行的曲线 = 原生曲线 + 偏移插值。
     * 曲线模式要显示它，才是「现在真正生效的那条」。
     */
    private float[] dlXs = null, dlYs = null;
    private float[] dlMs = null;
    public void setSavedDelta(float[] dxs, float[] dys) {
        if (dxs != null && dys != null && dxs.length >= 2 && dxs.length == dys.length) {
            dlXs = dxs.clone(); dlYs = dys.clone();
            dlMs = pchipSlopesStatic(dlXs, dlYs);
        } else {
            dlXs = null; dlYs = null; dlMs = null;
        }
        invalidate();
    }
    public boolean hasSavedDelta() { return dlXs != null; }
    private float deltaAt(float lux) {
        if (dlXs == null) return 0f;
        return evalSpline(dlXs, dlYs, dlMs, lux);
    }

    /**
     * 状态条判定的唯一依据：把当前编辑线（蓝线）与「已保存线」逐点比对。
     * 偏移模式比「已偏移度数」，曲线模式比「保存曲线」；与 conf 里的 mode 字段无关。
     */
    public boolean matchesSaved(float[] cx, float[] cy) {
        if (cx == null || cy == null || cx.length < 2) return false;
        if (delta) {
            if (dlXs == null || dlYs == null) {
                // 没有任何已保存偏移：基准视为全 0
                for (int i = 0; i < cx.length; i++) {
                    if (Math.abs(cy[i]) > 0.5f) return false;
                }
                return true;
            }
            for (int i = 0; i < cx.length; i++) {
                if (Math.abs(deltaAt(cx[i]) - cy[i]) > 0.5f) return false;
            }
            return true;
        }
        if (!hasSavedCurve()) return false;
        for (int i = 0; i < cx.length; i++) {
            // 亮度只在 0..255 内有效，两边都要 clamp 才能对得上
            float sv = savedAt(cx[i]);
            if (sv < 0f) sv = 0f; else if (sv > 255f) sv = 255f;
            if (Math.abs(sv - cy[i]) > 0.5f) return false;
        }
        return true;
    }

    /** 对外：曲线模式「已保存」线在给定 lux 的值（偏移配置时为 原生+偏移） */
    public float savedAt(float lux) {
        if (baseXs != null && baseYs != null && baseXs.length >= 2)
            return evalSpline(baseXs, baseYs, baseMs, lux);
        if (hasSavedDelta()) return sysEval(lux) + deltaAt(lux);
        return 0f;
    }
    public boolean hasSavedCurve() {
        return (baseXs != null && baseXs.length >= 2) || hasSavedDelta();
    }

    /** 对外：已保存基准曲线在给定 lux 的值（曲线模式图例用） */
    public float baseCurveAt(float lux) {
        if (baseXs == null || baseYs == null || baseXs.length < 2) return 0f;
        return evalSpline(baseXs, baseYs, baseMs, lux);
    }

    public void setShowMeasure(boolean b) { showMeasure = b; invalidate(); }
    public boolean isShowMeasure() { return showMeasure; }
    public void setShowSys(boolean b) { showSys = b; invalidate(); }
    public void setResetProgress(float p) { resetProgress = p; invalidate(); }
    public void setResetProgress(float p, String text) { resetProgress = p; resetText = text; invalidate(); }
    public float getResetProgress() { return resetProgress; }
    public boolean isShowSys() { return showSys; }

    /** 传入原始样本，统计每个 lux 分箱的样本密度，用于底部密度条 */
    public void setSamples(float[] luxes, float[] brights) {
        if (luxes == null || luxes.length < 1) {
            rawLux = null; rawBright = null;
            sLux = null; sBright = null; sDensity = null;
            sBinLux = null; sBinBright = null;
            sLuxMin = 0f; sLuxMax = 0f; sP01 = 0f; sP99 = 0f; sampleTotal = 0;
            invalidate(); return;
        }
        rawLux = luxes.clone();
        rawBright = brights.clone();
        rebuildDensity();
    }

    /** 量程变化时用原始样本重算密度（保证密度条随横轴实时响应） */
    public void rebuildDensity() {
        if (rawLux == null || rawBright == null || rawLux.length < 1) { invalidate(); return; }
        if (plotW <= 0f) return;   // 尺寸未就绪，等 onSizeChanged 再算
        float[] luxes = rawLux, brights = rawBright;
        int BINS = 140;
        float lo = luxLo(), hi = effMax();
        if (hi <= lo) { invalidate(); return; }
        double llo = Math.log10(lo), lhi = Math.log10(hi);
        float[] cnt = new float[BINS];
        float[] sb = new float[BINS];
        for (int i = 0; i < luxes.length; i++) {
            int bi = pxBin(X(luxes[i]), padL, plotW, BINS);
            cnt[bi] += 1f;
            sb[bi] += brights[i];
        }
        float maxc = 0f;
        for (float v : cnt) if (v > maxc) maxc = v;
        float lmin = 0f, lmax = 0f;
        for (int i = 0; i < luxes.length; i++) {
            float a = luxes[i];
            if (a <= 0f) continue;
            if (lmin <= 0f || a < lmin) lmin = a;
            if (a > lmax) lmax = a;
        }
        sLuxMin = lmin; sLuxMax = lmax;

        // 用直方图累计算 p1 / p99
        float tot = 0f;
        for (int i = 0; i < BINS; i++) tot += cnt[i];
        float cdf = 0f, p01 = 0f, p99 = 0f;
        for (int i = 0; i < BINS; i++) {
            cdf += cnt[i];
            float center = (float) Math.pow(10, llo + (i + 0.5) / BINS * (lhi - llo));
            if (p01 <= 0f && cdf >= tot * 0.01f) p01 = center;
            if (cdf >= tot * 0.99f) { p99 = center; break; }
        }
        sP01 = p01 > 0f ? p01 : lmin;
        sP99 = p99 > 0f ? p99 : lmax;

        if (maxc <= 0f) { sDensity = null; invalidate(); return; }
        float[] bl = new float[BINS];
        float[] bb = new float[BINS];
        for (int i = 0; i < BINS; i++) {
            if (cnt[i] <= 0f) { bl[i] = -1f; bb[i] = -1f; continue; }
            bl[i] = (float) Math.pow(10, llo + (i + 0.5) / BINS * (lhi - llo));
            bb[i] = sb[i] / cnt[i];
        }
        sBinLux = bl;
        sBinBright = bb;
        float[] d = new float[BINS];
        // 用平方根压缩：保留「谁多谁少」的真实顺序，同时让小柱子也看得出高低
        // （线性归一会被单根高峰压平，其余柱子全挤在底部）
        for (int i = 0; i < BINS; i++) d[i] = (float) Math.sqrt(cnt[i] / maxc);
        sDensity = d;
        sBinCount = BINS;
        sMaxCount = maxc;
        sampleTotal = luxes.length;
        invalidate();
    }

    public float sampleLuxMin() { return sLuxMin; }
    public float sampleLuxMax() { return sLuxMax; }
    public float sampleP01() { return sP01; }
    public float sampleP99() { return sP99; }
    public int sampleCount() { return sampleTotal; }
    public int pointCount() { return xs.length; }
    public int selected() { return sel; }
    public float[] copyX() { return xs.clone(); }
    public float[] copyY() { return ys.clone(); }
    public float getFlat() { return flatVal; }
    public void setFlat(float v) { flatVal = v; invalidate(); }
    public void setPoints(float[] nx, float[] ny) {
        if (nx.length != ny.length || nx.length < 2) return;
        xs = nx; ys = ny; build(); sel = -1; invalidate();
    }

    public boolean setPointValue(int i, float lux, float val) {
        if (i < 0 || i >= xs.length) return false;
        xs[i] = clampLux(i, lux);
        float stored = delta ? (val - sysEval(xs[i])) : val;
        ys[i] = Math.max(-255f, Math.min(255f, stored));
        build(); invalidate();
        return true;
    }

    public boolean addPoint(float lux, float val) {
        if (xs.length >= 32) return false;
        float[] nx = new float[xs.length + 1];
        float[] ny = new float[ys.length + 1];
        int i = 0;
        while (i < xs.length && xs[i] < lux) i++;
        for (int k = 0; k < xs.length + 1; k++) {
            if (k < i) { nx[k] = xs[k]; ny[k] = ys[k]; }
            else if (k == i) { nx[k] = lux; ny[k] = val; }
            else { nx[k] = xs[k - 1]; ny[k] = ys[k - 1]; }
        }
        xs = nx; ys = ny; build(); sel = i; invalidate();
        return true;
    }

    public void removeSelected() {
        if (sel < 0 || xs.length <= 2) return;
        float[] nx = new float[xs.length - 1];
        float[] ny = new float[ys.length - 1];
        for (int i = 0, k = 0; i < xs.length; i++) {
            if (i == sel) continue;
            nx[k] = xs[i]; ny[k] = ys[i]; k++;
        }
        xs = nx; ys = ny; build(); sel = -1; invalidate();
    }

    public float evalCurve(float lux) {
        if (ms == null || xs.length < 2) return 0f;
        int n = xs.length;
        if (lux <= xs[0]) return ys[0];
        if (lux >= xs[n - 1]) return ys[n - 1];
        int lo = 0, hi = n - 1;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            if (xs[mid] <= lux) lo = mid; else hi = mid;
        }
        float h = xs[hi] - xs[lo];
        if (h <= 0f) return ys[lo];
        float t = (lux - xs[lo]) / h;
        float t2 = t * t, t3 = t2 * t;
        return (2 * t3 - 3 * t2 + 1) * ys[lo]
                + (t3 - 2 * t2 + t) * h * ms[lo]
                + (-2 * t3 + 3 * t2) * ys[hi]
                + (t3 - t2) * h * ms[hi];
    }

    /** 相邻点至少相差 1.4 倍（对数轴上恒定像素宽度），防止低 lux 端拖不动或点重叠 */
    /** 对外：第 i 个点允许的 lux 上下限（与拖动同一道墙） */
    public float[] luxBounds(int i) {
        if (i < 0 || i >= xs.length) return null;
        float minRatio = 1.4f;
        float lo = i > 0 ? xs[i - 1] * minRatio : 1f;
        float hi = i < xs.length - 1 ? xs[i + 1] / minRatio : Math.max(luxMax, luxLo() * 10f);
        if (lo > hi) return new float[]{xs[i], xs[i]};
        return new float[]{lo, hi};
    }

    private float clampLux(int i, float lux) {
        float minRatio = 1.4f;
        float lo = i > 0 ? xs[i - 1] * minRatio : 1f;
        float hi = i < xs.length - 1 ? xs[i + 1] / minRatio : Math.max(luxMax, luxLo() * 10f);
        if (lo > hi) return xs[i];   // 邻点已太近，只允许上下调
        if (lux < lo) return lo;
        if (lux > hi) return hi;
        return lux;
    }

    /** 静态 PCHIP 斜率（用于系统原生曲线），与 Android MonotoneCubicSpline 同算法 */
    static float[] pchipSlopesStatic(float[] xs, float[] ys) {
        int n = xs.length;
        if (n < 2) return null;
        float[] h = new float[n - 1];
        float[] d = new float[n - 1];
        for (int i = 0; i < n - 1; i++) {
            h[i] = Math.max(1e-6f, xs[i + 1] - xs[i]);
            d[i] = (ys[i + 1] - ys[i]) / h[i];
        }
        float[] m = new float[n];
        m[0] = d[0];
        m[n - 1] = d[n - 2];
        for (int i = 1; i < n - 1; i++) {
            if (d[i - 1] * d[i] <= 0f) m[i] = 0f;
            else {
                float w1 = 2 * h[i] + h[i - 1];
                float w2 = h[i] + 2 * h[i - 1];
                m[i] = (w1 + w2) / (w1 / d[i - 1] + w2 / d[i]);
            }
        }
        for (int i = 0; i < n - 1; i++) {
            if (d[i] == 0f) { m[i] = 0f; m[i + 1] = 0f; }
            else {
                float a = m[i] / d[i], b = m[i + 1] / d[i];
                float s2 = a * a + b * b;
                if (s2 > 9f) {
                    float tt = 3f / (float) Math.sqrt(s2);
                    m[i] = tt * a * d[i];
                    m[i + 1] = tt * b * d[i];
                }
            }
        }
        return m;
    }

    /** 系统原生：lux -> 亮度档位 */
    public static float sysEval(float lux) {
        return evalSpline(SYS_X, SYS_Y, SYS_M, lux);
    }

    static float evalSpline(float[] xs, float[] ys, float[] ms, float x) {
        int n = xs.length;
        if (ms == null || n < 2) return 0f;
        if (x <= xs[0]) return ys[0];
        if (x >= xs[n - 1]) return ys[n - 1];
        int lo = 0, hi = n - 1;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            if (xs[mid] <= x) lo = mid; else hi = mid;
        }
        float h = xs[hi] - xs[lo];
        if (h <= 0f) return ys[lo];
        float t = (x - xs[lo]) / h;
        float t2 = t * t, t3 = t2 * t;
        return (2 * t3 - 3 * t2 + 1) * ys[lo]
                + (t3 - 2 * t2 + t) * h * ms[lo]
                + (-2 * t3 + 3 * t2) * ys[hi]
                + (t3 - t2) * h * ms[hi];
    }

    private void build() {
        int n = xs.length;
        if (n < 2) { ms = null; return; }
        float[] h = new float[n - 1];
        float[] d = new float[n - 1];
        for (int i = 0; i < n - 1; i++) {
            h[i] = Math.max(1e-3f, xs[i + 1] - xs[i]);
            d[i] = (ys[i + 1] - ys[i]) / h[i];
        }
        float[] m = new float[n];
        m[0] = d[0];
        m[n - 1] = d[n - 2];
        for (int i = 1; i < n - 1; i++) {
            if (d[i - 1] * d[i] <= 0f) m[i] = 0f;
            else {
                float w1 = 2 * h[i] + h[i - 1];
                float w2 = h[i] + 2 * h[i - 1];
                m[i] = (w1 + w2) / (w1 / d[i - 1] + w2 / d[i]);
            }
        }
        for (int i = 0; i < n - 1; i++) {
            if (d[i] == 0f) { m[i] = 0f; m[i + 1] = 0f; }
            else {
                float a = m[i] / d[i], b = m[i + 1] / d[i];
                float s = a * a + b * b;
                if (s > 9f) {
                    float tt = 3f / (float) Math.sqrt(s);
                    m[i] = tt * a * d[i];
                    m[i + 1] = tt * b * d[i];
                }
            }
        }
        ms = m;
    }

    // ---------- 坐标（横轴对数） ----------
    /** 供外部（量程滑块）对齐图表横轴左右边界 */
    public float getPadL() { return padL; }
    public float getPadR() { return padR; }

    private float luxLo() { return luxLoV; }
    /** 智能量程：同时设置可视下界与上界 */
    public void setLuxRange(float lo, float hi) {
        boolean changed = false;
        if (lo > 0.5f && Math.abs(lo - luxLoV) > 1e-6f) { luxLoV = lo; changed = true; }
        if (hi > luxLoV * 1.2f && Math.abs(hi - viewMax) > 1e-6f) { viewMax = hi; changed = true; }
        if (changed) rebuildDensity();
        invalidate();
    }
    public float getLuxLo() { return luxLoV; }
    private float yMin() { return delta ? -50f : 0f; }
    private float yMax() { return 255f; }

    private float effMax() {
        if (viewMax > 0f) return viewMax;
        return Math.max(luxMax, luxLo() * 10f);
    }

    public void setViewMax(float v) { viewMax = v; invalidate(); }
    public float getViewMax() { return viewMax; }
    public int getViewMode() { return viewMode; }
    public void setViewMode(int m) { viewMode = m; invalidate(); }

    /** 构建分段：每段一个十进制量级，最左/最右段按权重压缩 */
    private void buildSegments() {
        float lo = luxLo(), hi = effMax();
        if (hi <= lo) { segLo = null; return; }

        // 线性均分模式：把 lo~hi 均分成等宽段，屏幕上每段等宽
        if (segStyle == 2) {
            if (segLo != null && segLin && segLo.length > 0
                    && Math.abs(segLo[0] - lo) < 1e-4f
                    && Math.abs(segHi[segHi.length - 1] - hi) < 1e-4f) return;
            int n = 8;
            segLo = new float[n]; segHi = new float[n];
            segW = new float[n]; segCum = new float[n + 1];
            float step = (hi - lo) / n;
            for (int i = 0; i < n; i++) {
                segLo[i] = lo + step * i;
                segHi[i] = lo + step * (i + 1);
                segW[i] = 1f / n;
                segCum[i] = (float) i / n;
            }
            segCum[n] = 1f;
            segLin = true;
            return;
        }
        segLin = false;
        if (segLo != null && segLo.length > 0
                && Math.abs(segLo[0] - lo) < 1e-4f
                && Math.abs(segHi[segHi.length - 1] - hi) < 1e-4f) return;

        java.util.ArrayList<Float> b = new java.util.ArrayList<Float>();
        b.add(lo);
        int k = (int) Math.ceil(Math.log10(lo) - 1e-6);
        double v = Math.pow(10, k);
        while (v < hi - 1e-6) {
            if (v > lo * 1.0001) b.add((float) v);
            k++; v = Math.pow(10, k);
        }
        b.add(hi);

        int n = b.size() - 1;
        if (n < 1) { segLo = null; return; }
        segLo = new float[n]; segHi = new float[n];
        segW = new float[n]; segCum = new float[n + 1];
        float tot = 0f;
        for (int i = 0; i < n; i++) {
            segLo[i] = b.get(i); segHi[i] = b.get(i + 1);
            double span = Math.log10(segHi[i] / segLo[i]);
            float f = 1f;
            if (segStyle == 0) {
                if (n > 1 && i == 0) f = SEG_W_FIRST;
                if (n > 1 && i == n - 1) f = SEG_W_LAST;
            }
            segW[i] = (float) (span * f);
            if (segW[i] < 1e-6f) segW[i] = 1e-6f;
            tot += segW[i];
        }
        segCum[0] = 0f;
        for (int i = 0; i < n; i++) {
            segW[i] = segW[i] / tot;
            segCum[i + 1] = segCum[i] + segW[i];
        }
    }

    private float X(float lux) {
        float lo = luxLo(), hi = effMax();
        if (plotW <= 0f) return padL;
        if (lux <= lo) return padL;
        if (lux >= hi) return padL + plotW;
        buildSegments();
        if (segLo == null) return padL;
        if (segLin) {
            float t = (lux - lo) / Math.max(1e-6f, hi - lo);
            return padL + plotW * Math.max(0f, Math.min(1f, t));
        }
        double lg = Math.log10(lux);
        int n = segLo.length;
        for (int i = 0; i < n; i++) {
            if (lux <= segHi[i] + 1e-6f || i == n - 1) {
                double a = Math.log10(segLo[i]), c = Math.log10(segHi[i]);
                double t = (lg - a) / Math.max(1e-9, c - a);
                if (t < 0) t = 0; if (t > 1) t = 1;
                return (float) (padL + (segCum[i] + segW[i] * t) * plotW);
            }
        }
        return padL + plotW;
    }

    private float luxOf(float px) {
        float lo = luxLo(), hi = effMax();
        if (plotW <= 0f) return lo;
        double t = (px - padL) / plotW;
        if (t < 0) t = 0;
        if (t > 1) t = 1;
        buildSegments();
        if (segLo == null) return lo;
        if (segLin) return (float) (lo + (hi - lo) * t);
        int n = segLo.length;
        for (int i = 0; i < n; i++) {
            if (t <= segCum[i + 1] + 1e-9 || i == n - 1) {
                double u = (t - segCum[i]) / Math.max(1e-9, segW[i]);
                if (u < 0) u = 0; if (u > 1) u = 1;
                double a = Math.log10(segLo[i]), c = Math.log10(segHi[i]);
                return (float) Math.pow(10, a + (c - a) * u);
            }
        }
        return hi;
    }

    /** 把所有样本按当前分段轴映射到密度分箱（保证密度条与曲线对齐） */
    private static int pxBin(float px, float padL, float plotW, int BINS) {
        float u = (px - padL) / Math.max(1e-6f, plotW);
        int bi = (int) (u * (BINS - 1));
        if (bi < 0) bi = 0;
        if (bi >= BINS) bi = BINS - 1;
        return bi;
    }

    private float Y(float v) {
        return padT + plotH - ((v - yMin()) / (yMax() - yMin())) * plotH;
    }

    private float valOf(float py) {
        float v = yMin() + (padT + plotH - py) / plotH * (yMax() - yMin());
        return Math.max(yMin(), Math.min(yMax(), v));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        plotW = Math.max(1, w - padL - padR);
        plotH = Math.max(1, h - padT - padB);
        segLo = null;              // 宽度变了，分段重算
        rebuildDensity();
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);

        // 竖网格：按 segStyle 选刻度生成方式
        float lastX = -1e9f;
        float lo0 = luxLo(), hi0 = effMax();
        if (segStyle == 2) {
            // 线性均分：按 8 段等宽，刻度取整到 1/2/5×10^n
            for (int i = 0; i <= 8; i++) {
                float t = lo0 + (hi0 - lo0) * i / 8f;
                if (t < lo0 - 1e-6f || t > hi0 + 1e-6f) continue;
                float x = X(t);
                c.drawLine(x, padT, x, padT + plotH, pGrid);
                String s = fmt(t);
                float tw = pText.measureText(s);
                if (i == 0 || i == 8 || x - tw / 2f > lastX + 4 * dp) {
                    float tx = x - tw / 2f;
                    if (tx < padL) tx = padL;
                    if (tx + tw > padL + plotW) tx = padL + plotW - tw;
                    c.drawText(s, tx, padT + plotH + 20 * dp, pText);
                    lastX = x + tw / 2f;
                }
            }
        } else {
            // 对数刻度（segStyle 0 / 1 均为对数，仅段宽是否压缩不同）
            for (int dec = -3; dec <= 6; dec++) {
                float mul = (float) Math.pow(10, dec);
                for (float m : MANTISSA) {
                    float t = m * mul;
                    if (t < lo0 - 1e-6f || t > hi0 + 1e-6f) continue;
                    float x = X(t);
                    c.drawLine(x, padT, x, padT + plotH, pGrid);
                    String s = fmt(t);
                    float tw = pText.measureText(s);
                    if (x - tw / 2f > lastX + 14 * dp) {
                        float tx = x - tw / 2f;
                        if (tx < padL) tx = padL;
                        if (tx + tw > padL + plotW) tx = padL + plotW - tw;
                        c.drawText(s, tx, padT + plotH + 20 * dp, pText);
                        lastX = tx + tw;
                    }
                }
            }
        }

        // 横网格 + 纵轴刻度
        // 底版模式（自动页拿这块当背景）不画左侧数字，避免和正文重叠；lux 分布等内容照常
        int yDiv = 5;
        for (int i = 0; i <= yDiv; i++) {
            float v = yMin() + (yMax() - yMin()) * i / yDiv;
            float y = Y(v);
            c.drawLine(padL, y, padL + plotW, y, pGrid);
            if (boardOnly) continue;
            String s = fmt(v);
            c.drawText(s, padL - 6 * dp - pText.measureText(s), y + 3.5f * dp, pText);
        }

        // 底板模式：网格与坐标轴已经画完，到这里就结束，
        // 后面的曲线、点、标签、高亮全部跳过（自动页把这块当底版用）
        if (boardOnly) return;

        if (learnMode) { drawLearn(c); return; }

        {
            if (ms != null) {
                Path path = new Path();
                int steps = Math.max(160, (int) plotW);
                float lo = luxLo();
                for (int i = 0; i <= steps; i++) {
                    float t = (float) i / steps;
                    double lg = Math.log10(lo) + t * (Math.log10(effMax()) - Math.log10(lo));
                    float lux = (float) Math.pow(10, lg);
                    float val = evalCurve(lux);
                    float y = Y(val);
                    if (i == 0) path.moveTo(X(lux), y); else path.lineTo(X(lux), y);
                }
                c.drawPath(path, pCurve);

                // 曲线下方面积填充（最初的蓝色渐变）
                Path area = new Path(path);
                area.lineTo(X(luxMax), padT + plotH);
                area.lineTo(X(luxLo()), padT + plotH);
                area.close();
                Paint ap = new Paint(Paint.ANTI_ALIAS_FLAG);
                android.graphics.LinearGradient lg = new android.graphics.LinearGradient(
                        0, padT, 0, padT + plotH,
                        0x405B9DFF, 0x00000000, android.graphics.Shader.TileMode.CLAMP);
                ap.setShader(lg);
                ap.setStyle(Paint.Style.FILL);
                c.drawPath(area, ap);
            }
            for (int i = 0; i < xs.length; i++) {
                float x = X(xs[i]), y = Y(ys[i]);
                c.drawCircle(x, y, (i == sel ? 7.5f : 5.5f) * dp, pPoint);
                if (i == sel) {
                    c.drawCircle(x, y, 10.5f * dp, pSel);
                    if (singleMode) c.drawCircle(x, y, 14f * dp, pSel);
                }
            }
        }

        // 基准线层
        if (delta) {
            // 三条基准线全部跟随各自函数走曲线，不再画水平线：
            //   紫 = 已偏移度数（已保存增量 deltaAt）
            //   灰 = 原机亮度（系统原生 sysEval）
            //   青 = 预期亮度（原生 + 当前编辑增量 evalCurve）
            int bsteps = Math.max(160, (int) plotW);
            float blo = luxLo(), bhi = effMax();
            double bllo = Math.log10(blo), blhi = Math.log10(bhi);
            if (blhi <= bllo) blhi = bllo + 1e-3;
            Path pD = new Path();
            Path pG = new Path();
            Path pE = new Path();
            Paint pEp = new Paint(Paint.ANTI_ALIAS_FLAG);
            pEp.setColor(0xFF4FD1C5);
            pEp.setStrokeWidth(1.4f * dp);
            pEp.setStyle(Paint.Style.STROKE);
            pEp.setPathEffect(new android.graphics.DashPathEffect(new float[]{9 * dp, 5 * dp}, 0));
            for (int i = 0; i <= bsteps; i++) {
                double lg = bllo + (double) i / bsteps * (blhi - bllo);
                float lx = (float) Math.pow(10, lg);
                float x = X(lx);
                float yd = Y(deltaAt(lx));
                float yg = Y(sysEval(lx));
                float ye = Y(clamp01to255(sysEval(lx) + evalCurve(lx)));
                if (i == 0) { pD.moveTo(x, yd); pG.moveTo(x, yg); pE.moveTo(x, ye); }
                else { pD.lineTo(x, yd); pG.lineTo(x, yg); pE.lineTo(x, ye); }
            }
            c.drawPath(pG, pNat);
            c.drawPath(pD, pBase);
            c.drawPath(pE, pEp);

            // 【已偏移度数 / 原机亮度】位置保持原样：锚在图横向 0.6 处，标签在锚点左右各 40dp。
            // 这两个标签本次不动。
            float tl2 = (float) Math.pow(10, bllo + (blhi - bllo) * 0.6);
            if (tl2 < blo) tl2 = blo;
            if (tl2 > bhi) tl2 = bhi;
            float ax2 = X(tl2);
            float yDl = Y(deltaAt(tl2));
            float ySy = Y(sysEval(tl2));
            float xl2 = Math.max(padL + 34 * dp, ax2 - 40 * dp);
            float xr2 = Math.min(padL + plotW - 34 * dp, ax2 + 40 * dp);
            drawTagsWithLeader(c, new String[]{"已偏移度数", "原机亮度"},
                    new float[]{yDl, ySy},
                    new int[]{0xFF8C6BFF, 0xFF7A8699},
                    new float[]{xl2, xr2},
                    new boolean[]{yDl <= ySy, !(yDl <= ySy)},
                    new float[][]{{ax2, yDl}, {ax2, ySy}});

            // 【预期亮度】单独处理：不跟黄线（当前环境光）走，而是跟着当前选中的编辑点。
            //   锚点 = (该编辑点的 lux, 该 lux 处的预期值)  -> 引线自然对齐该点的纵向位置；
            //   文字 = "196 预期亮度"（带数值）；
            //   未选中任何点时，落在图横向 0.55 处，文字不带数值。
            {
                float eLux;
                float eVal;
                boolean hasSel = (sel >= 0 && sel < xs.length
                        && xs[sel] >= blo && xs[sel] <= bhi);
                if (hasSel) {
                    eLux = xs[sel];
                    eVal = clamp01to255(sysEval(eLux) + evalCurve(eLux));
                } else {
                    eLux = (float) Math.pow(10, bllo + (blhi - bllo) * 0.55);
                    if (eLux < blo) eLux = blo;
                    if (eLux > bhi) eLux = bhi;
                    eVal = clamp01to255(sysEval(eLux) + evalCurve(eLux));
                }
                float eX = X(eLux);
                float eY = Y(eVal);
                String es = hasSel ? (fmt(eVal) + " 预期亮度") : "预期亮度";
                // 横向避开锚点正上方（蓝点就在那里），靠边时反向偏
                float eCx = eX + (eX < padL + plotW * 0.5f ? 62 * dp : -62 * dp);
                if (eCx < padL + 52 * dp) eCx = padL + 52 * dp;
                if (eCx > padL + plotW - 52 * dp) eCx = padL + plotW - 52 * dp;
                drawTagsWithLeader(c, new String[]{es},
                        new float[]{eY},
                        new int[]{0xFF4FD1C5},
                        new float[]{eCx},
                        new boolean[]{true},
                        new float[][]{{eX, eY}});
            }
        } else if (hasSavedDelta()) {
            // 配置里存的是偏移：曲线模式的「已保存」= 原生曲线 + 偏移
            // 这条才是「当前正在生效」的曲线，必然与原生相差一个偏移量
            Path cp = new Path();
            int csteps = Math.max(160, (int) plotW);
            float clo = luxLo(), chi = effMax();
            double cllo = Math.log10(clo), clhi = Math.log10(chi);
            for (int i = 0; i <= csteps; i++) {
                double lg = cllo + (double) i / csteps * (clhi - cllo);
                float lx = (float) Math.pow(10, lg);
                float vv = sysEval(lx) + deltaAt(lx);
                float yy = Y(vv);
                if (i == 0) cp.moveTo(X(lx), yy); else cp.lineTo(X(lx), yy);
            }
            c.drawPath(cp, pBase);
        } else if (baseXs != null && baseYs != null && baseXs.length >= 2) {
            // 曲线模式：已保存曲线，紫虚线。必须用样条插值，不能点表直连，否则与蓝线曲率不一致
            Path bp = new Path();
            int bsteps = Math.max(160, (int) plotW);
            float blo = luxLo(), bhi = effMax();
            double bllo = Math.log10(blo), blhi = Math.log10(bhi);
            for (int i = 0; i <= bsteps; i++) {
                double lg = bllo + (double) i / bsteps * (blhi - bllo);
                float lux = (float) Math.pow(10, lg);
                float y = Y(evalSpline(baseXs, baseYs, baseMs, lux));
                if (i == 0) bp.moveTo(X(lux), y); else bp.lineTo(X(lux), y);
            }
            c.drawPath(bp, pBase);
        }

        // 系统原生曲线（曲线模式）：灰实线
        if (showSys && !delta) {
            Path sp = new Path();
            int steps = Math.max(160, (int) plotW);
            float lo = luxLo(), hi = Math.max(luxMax, lo * 10f);
            double llo = Math.log10(lo), lhi = Math.log10(hi);
            for (int i = 0; i <= steps; i++) {
                double lg = llo + (double) i / steps * (lhi - llo);
                float lux = (float) Math.pow(10, lg);
                float x = X(lux), y = Y(sysEval(lux));
                if (i == 0) sp.moveTo(x, y); else sp.lineTo(x, y);
            }
            c.drawPath(sp, pSys);
        }

        // 曲线模式标签：只有文字，不加数值；各自贴在自己那条线上
        if (!delta && hasSavedCurve()) {
            float tl = (float) Math.pow(10,
                    Math.log10(luxLo()) + (Math.log10(effMax()) - Math.log10(luxLo())) * 0.6);
            if (tl < luxLo()) tl = luxLo();
            if (tl > effMax()) tl = effMax();
            float savedV = savedAt(tl);
            float natV = sysEval(tl);
            float yS = Y(savedV), yN = Y(natV);
            float ax = X(tl);
            if (showSys) {
                // 两条线贴一起时靠上下/左右一起错开
                boolean sAbove = yS <= yN;
                float off = 40 * dp;
                float xl = Math.max(padL + 34 * dp, ax - off);
                float xr = Math.min(padL + plotW - 34 * dp, ax + off);
                drawTagsWithLeader(c, new String[]{"保存曲线", "原机曲线"},
                        new float[]{yS, yN}, new int[]{0xFF8C6BFF, 0xFF7A8699},
                        new float[]{xl, xr}, new boolean[]{sAbove, !sAbove},
                        new float[][]{{ax, yS}, {ax, yN}});
            } else {
                drawTagsWithLeader(c, new String[]{"保存曲线"}, new float[]{yS},
                        new int[]{0xFF8C6BFF}, new float[]{ax}, new boolean[]{true},
                        new float[][]{{ax, yS}});
            }
        }

        // 底部环境光密度条（高矮 + 深浅双重表达频次）
        if (showMeasure && sDensity != null && sBinCount > 0) {
            float minH = 4 * dp, maxH = 35 * dp;
            float baseY = padT + plotH;
            for (int i = 0; i < sBinCount; i++) {
                float d = sDensity[i];
                if (d <= 0f) continue;
                float x0 = padL + plotW * i / sBinCount;
                float x1 = padL + plotW * (i + 1) / sBinCount;
                float h = minH + (maxH - minH) * d;
                Paint bp = new Paint();
                bp.setColor(densityColor(sBinBright != null ? sBinBright[i] : -1f));
                bp.setAlpha((int) (30 + 200 * d));
                c.drawRect(x0, baseY - h, x1 + 0.6f, baseY, bp);
            }
            String dlab = "lux 光照分布";
            c.drawText(dlab, padL + plotW / 2f - pText.measureText(dlab) / 2f,
                    baseY - maxH - 5 * dp, pText);
        }


        // 长按重置进度环
        if (resetProgress > 0f) {
            float cx = padL + plotW / 2f;
            float cy = padT + plotH / 2f;
            float r = 34 * dp;
            Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
            bg.setColor(0x66000000);
            bg.setStyle(Paint.Style.FILL);
            c.drawCircle(cx, cy, r + 10 * dp, bg);
            Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
            track.setColor(0x33FFFFFF);
            track.setStrokeWidth(3f * dp);
            track.setStyle(Paint.Style.STROKE);
            c.drawCircle(cx, cy, r, track);
            android.graphics.RectF oval = new android.graphics.RectF(cx - r, cy - r, cx + r, cy + r);
            c.drawArc(oval, -90f, 360f * resetProgress, false, pRing);
            pText.setTextSize(11 * dp);
            String t = resetText != null && resetText.length() > 0
                    ? resetText : ("重置中 " + Math.round(resetProgress * 100) + "%");
            c.drawText(t, cx - pText.measureText(t) / 2f, cy + 4 * dp, pText);
            pText.setTextSize(9.5f * dp);
        }

        // 暗黄虚线：当前生效配置的完整亮度曲线（brightness.conf 的解析结果）。
        // 2026-12-20 用户要求：颜色更淡、虚线；「当前亮度」标签挂这条曲线（随 curLux 点）。
        // 曲线模式（delta=false）不画：蓝线本身就是当前曲线，避免重复
        if (delta && curXs != null && curYs != null && curXs.length >= 2 && !boardOnly) {
            Paint pc = new Paint(Paint.ANTI_ALIAS_FLAG);
            pc.setColor(0x99D4B84A);            // 更淡：半透明暗金
            pc.setStrokeWidth(1.6f * dp);
            pc.setStyle(Paint.Style.STROKE);
            pc.setPathEffect(new android.graphics.DashPathEffect(
                    new float[]{6 * dp, 5 * dp}, 0));
            Path cc = new Path();
            int cst = Math.max(160, (int) plotW);
            float clo = luxLo(), chi = effMax();
            double cll = Math.log10(clo), clh = Math.log10(chi);
            for (int i = 0; i <= cst; i++) {
                double lg = cll + (double) i / cst * (clh - cll);
                float lx = (float) Math.pow(10, lg);
                float vv = evalSpline(curXs, curYs, curMs, lx);
                if (Float.isNaN(vv)) continue;
                float yy = Y(vv);
                if (cc.isEmpty()) cc.moveTo(X(lx), yy); else cc.lineTo(X(lx), yy);
            }
            c.drawPath(cc, pc);

            // 「当前亮度」标签：纯文字（无数值），像「原机亮度」一样带引线钉在这条曲线上。
            // 锚点 lux 固定在图横向 0.72 处，纵向取曲线上该 lux 的值：
            // 曲线不变→标签不动；配置变了曲线整体变→锚点跟着曲线重算，标签跟着线走。
            {
                float cLux = (float) Math.pow(10, cll + (clh - cll) * 0.72);
                if (cLux < clo) cLux = clo;
                if (cLux > chi) cLux = chi;
                float cvv = evalSpline(curXs, curYs, curMs, cLux);
                if (!Float.isNaN(cvv)) {
                    float cX = X(cLux);
                    float cY = Y(cvv);
                    float cCx = cX + (cX < padL + plotW * 0.5f ? 58 * dp : -58 * dp);
                    if (cCx < padL + 46 * dp) cCx = padL + 46 * dp;
                    if (cCx > padL + plotW - 46 * dp) cCx = padL + plotW - 46 * dp;
                    // 避让「预期亮度」标签：锚点取选中编辑点（同其逻辑），无选中则 0.55 处
                    float eLx = (sel >= 0 && sel < xs.length) ? xs[sel]
                            : (float) Math.pow(10, cll + (clh - cll) * 0.55);
                    if (eLx < clo) eLx = clo;
                    if (eLx > chi) eLx = chi;
                    float eY0 = Y(clamp01to255(sysEval(eLx) + evalCurve(eLx)));
                    float cYl = cY;
                    if (Math.abs(cY - eY0) < 16 * dp) {
                        cYl = cY + (cY <= eY0 ? 18 * dp : -18 * dp);
                        if (cYl > padT + plotH - 6 * dp) cYl = cY - 18 * dp;
                        if (cYl < padT + 14 * dp) cYl = cY + 18 * dp;
                    }
                    drawTagsWithLeader(c, new String[]{"当前亮度"},
                            new float[]{cYl},
                            new int[]{0xFFD4B84A},
                            new float[]{cCx},
                            new boolean[]{true},
                            new float[][]{{cX, cY}});
                }
            }
        }

        // 当前环境光：黄色虚线十字（竖线=lux，横线=目标档位）
        if (curLux >= 0f) {
            Paint cross = new Paint(Paint.ANTI_ALIAS_FLAG);
            cross.setColor(0xFFFFC65C);
            cross.setStrokeWidth(1.5f * dp);
            cross.setStyle(Paint.Style.STROKE);
            cross.setPathEffect(new android.graphics.DashPathEffect(
                    new float[]{5 * dp, 4 * dp}, 0));

            float x = X(curLux);
            c.drawLine(x, padT, x, padT + plotH, cross);

            // 2026-12-20（用户要求）：黄十字交点必须落在绿线（预期亮度=原机+增量）上。
            // 黄横线 = 预期亮度（abs 模式=曲线值；delta 模式=原机+增量）。
            float tv;
            if (delta) {
                float base = sysEval(curLux);
                tv = clamp01to255(base + evalCurve(curLux));
            } else {
                tv = (curTarget >= 0f) ? curTarget : evalCurve(curLux);
            }
            float y = Y(tv);
            c.drawLine(padL, y, padL + plotW, y, cross);

            // 黄十字的标签用与十字同色，不再是灰白
            Paint yl = new Paint(Paint.ANTI_ALIAS_FLAG);
            yl.setColor(0xFFFFC65C);
            yl.setTextSize(pText.getTextSize());
            yl.setTypeface(pText.getTypeface());

            // 竖线顶端：lux
            String ls = fmt(curLux) + " lux";
            float tx = x + 6 * dp;
            if (tx + yl.measureText(ls) > padL + plotW) tx = x - 6 * dp - yl.measureText(ls);
            c.drawText(ls, tx, padT + 11 * dp, yl);

            // 横线右端：目标档位
            String vs = fmt(tv) + (delta ? " 预期亮度" : " 档");
            float vw = yl.measureText(vs);
            float vx = padL + plotW - vw - 2 * dp;
            float vy = y - 5 * dp;
            if (vy < padT + 11 * dp) vy = y + 13 * dp;
            c.drawText(vs, vx, vy, yl);

        }

        // 偏移模式：图上部两行处的厚重数字（只显示 +增量 → 预期亮度）
        if (showBigDelta) {
            float bl = getBaseLevel();
            String t1 = (bl > 0f ? "+" : "") + fmt(bl);
            String t2 = Float.isNaN(bigExpect) ? "--" : String.valueOf(Math.round(bigExpect));
            String t = t1 + " → " + t2;

            Paint pb = new Paint(Paint.ANTI_ALIAS_FLAG);
            pb.setColor(0xFFFFC65C);
            pb.setTextSize(27f * dp);
            pb.setTypeface(android.graphics.Typeface.create(
                    android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
            pb.setFakeBoldText(true);
            pb.setShadowLayer(6f * dp, 0f, 2f * dp, 0xAA000000);

            float tw2 = pb.measureText(t);
            float txc = padL + plotW / 2f - tw2 / 2f;
            float tyc = padT + 59 * dp;   // 相对黄十字再下移一个字高（27dp）
            c.drawText(t, txc, tyc, pb);
        }
    }

    /**
     * 柱状图着色：按该柱的平均亮度档位分三段（照明场景），不按时钟。
     * 暗（夜间/弱光）蓝紫、中（室内）橙红、亮（白天/户外）暖黄。
     * 这样一眼看出暗场景占比，比按时钟更有诊断价值。
     */
    private int densityColor(float avgBright) {
        if (avgBright < 0f) return 0xFFFFC65C;              // 未知，用默认黄
        if (avgBright <= 60f) return 0xFF6C7CE0;            // 暗：蓝紫
        if (avgBright <= 130f) return 0xFFFF7A45;           // 中：橙红
        return 0xFFE9A23B;                                  // 亮：暖黄
    }

    private float clamp01to255(float v) {
        if (v < 0f) return 0f;
        if (v > 255f) return 255f;
        return v;
    }

    /** 绘制用的值：绝对模式直接取值，增量模式叠加系统曲线 */
    /** 拖动/编辑时的反算：屏幕坐标即存储值 */
    public float storeValAt(int i, float lux, float screenVal) {
        return screenVal;
    }

    private String fmt(float v) {
        if (Math.abs(v - Math.round(v)) < 0.005f) return String.valueOf(Math.round(v));
        float a = Math.abs(v);
        if (a >= 100f) return String.valueOf(Math.round(v));
        if (a >= 10f) return String.format(java.util.Locale.US, "%.1f", v);
        if (a >= 1f) return String.format(java.util.Locale.US, "%.2f", v);
        return String.format(java.util.Locale.US, "%.3f", v);
    }

    private int hit(float x, float y) {
        int best = -1;
        float bestD = 34 * dp;
        for (int i = 0; i < xs.length; i++) {
            float d = (float) Math.hypot(X(xs[i]) - x, Y(ys[i]) - y);
            if (d < bestD) { bestD = d; best = i; }
        }
        return best;
    }

    private boolean singleMode = false;   // 长按1秒后置true，只动单点
    private float downVal = 0f;
    private float[] snapY = null;

    // 双指捏合缩放
    private boolean pinching = false;
    private float pinchStartDist = 0f;
    private float pinchStartLo = 0f, pinchStartHi = 0f;
    private float pinchCenterLux = 0f;
    private float pinchDownCx = 0f;   // 双指重心的初始屏幕 x（用于左右平移）
    /** 双指手势首动锁定：0=待判定 1=只缩放 2=只平移 */
    private int pinchLock = 0;

    /** 两指间距 */
    private float dist(MotionEvent e) {
        if (e.getPointerCount() < 2) return 0f;
        float dx = e.getX(0) - e.getX(1);
        float dy = e.getY(0) - e.getY(1);
        return (float) Math.hypot(dx, dy);
    }

    public interface Listener2 {
        void onPinch(float lo, float hi);
        void onPinchEnd(float lo, float hi);
    }

    private Listener2 listener2;
    public void setPinchListener(Listener2 l) { listener2 = l; }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (locked) return true;
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_POINTER_DOWN: {
                // 第二根手指落下：进入捏合模式，不再拖点
                if (e.getPointerCount() >= 2) {
                    pinching = true;
                    moved = true;      // 阻止拖点
                    cancelLp();
                    pinchStartDist = dist(e);
                    pinchStartLo = luxLoV;
                    pinchStartHi = effMax();
                    float cx = (e.getX(0) + e.getX(1)) / 2f;
                    pinchDownCx = cx;
                    pinchLock = 0;              // 新手势：重置首动判定
                    pinchCenterLux = luxOf(Math.max(padL, Math.min(padL + plotW, cx)));
                    if (sel >= 0) { sel = -1; invalidate(); }
                }
                return true;
            }
            case MotionEvent.ACTION_DOWN: {
                moved = false;
                singleMode = false;
                pinching = false;
                downX = x; downY = y;
                downVal = valOf(y);
                int h = hit(x, y);
                long now = System.currentTimeMillis();
                if (h >= 0) {
                    // 双击已有点：打开编辑点设置（第二击落在同一个点上才算）
                    boolean dblHit = (now - lastTapTs) < 320 && lastTapIdx == h;
                    lastTapTs = now;
                    lastTapIdx = dblHit ? -1 : h;
                    sel = h;
                    snapY = ys.clone();
                    invalidate();
                    if (dblHit) {
                        cancelLp();
                        if (listener != null) listener.onDoubleTap(h);
                    } else {
                        if (listener != null) listener.onSelect(h);
                        if (delta) armSingle(h);
                    }
                } else {
                    boolean dbl = (now - lastTapTs) < 300;
                    lastTapTs = now;
                    lastTapIdx = -1;
                    if (dbl) {
                        float lv = luxOf(x);
                        if (addPoint(lv, valOf(y)) && listener != null) listener.onReleased();
                    } else {
                        sel = -1;
                        invalidate();
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (pinching && e.getPointerCount() >= 2) {
                    float d = dist(e);
                    if (pinchStartDist > 1f && d > 1f) {
                        float cxNow = (e.getX(0) + e.getX(1)) / 2f;
                        float w0 = Math.max(1f, plotW);
                        float rd = Math.abs(d - pinchStartDist) / pinchStartDist;
                        float rp = Math.abs(cxNow - pinchDownCx) / w0;
                        // 首动锁定：前一段距离内看谁占优，锁定后本次手势不可逆
                        if (pinchLock == 0) {
                            float gate = 8 * dp / w0;
                            if (rd > gate || rp > gate) {
                                if (rd > rp * 1.5f) pinchLock = 1;        // 只缩放
                                else if (rp > rd * 1.5f) pinchLock = 2;   // 只平移
                                else pinchLock = (rd >= rp) ? 1 : 2;
                            } else {
                                return true;   // 还没越过判定门限，不动
                            }
                        }
                        float k = 1f, panLog = 0f;
                        if (pinchLock == 1) {
                            // 只缩放：以捏合重心 lux 为锚
                            k = pinchStartDist / d;
                        } else {
                            // 只平移：按重心位移换算 log 偏移，缩放冻结
                            panLog = -((cxNow - pinchDownCx) / w0)
                                    * (float) (Math.log10(Math.max(1e-3f, pinchStartHi))
                                    - Math.log10(Math.max(1e-3f, pinchStartLo)));
                        }
                        float lL = (float) Math.log10(Math.max(1e-3f, pinchStartLo)) + panLog;
                        float lH = (float) Math.log10(Math.max(1e-3f, pinchStartHi)) + panLog;
                        float lC = (float) Math.log10(Math.max(1e-3f, pinchCenterLux));
                        float nL = lC + (lL - lC) * k;
                        float nH = lC + (lH - lC) * k;
                        float lo = (float) Math.pow(10, nL);
                        float hi = (float) Math.pow(10, nH);
                        if (lo < 1f) lo = 1f;
                        if (hi > luxMax) hi = luxMax;
                        if (hi > lo * 1.5f && lo >= 1f) {
                            luxLoV = lo;
                            viewMax = hi;
                            rebuildDensity();
                            invalidate();
                            if (listener2 != null) listener2.onPinch(lo, hi);
                        }
                    }
                    return true;
                }
                if (Math.abs(x - downX) > 6 * dp || Math.abs(y - downY) > 6 * dp) {
                    if (!moved) cancelLp();   // 一旦移动就取消长按单点判定
                    moved = true;
                }
                if (sel < 0 || !moved) return true;

                if (singleMode || !delta) {
                    // 单点：水平+垂直都跟手
                    float lux = clampLux(sel, luxOf(x));
                    xs[sel] = lux;
                    ys[sel] = valOf(y);
                } else {
                    // 整条曲线垂直平移
                    float dv = valOf(y) - downVal;
                    if (snapY != null) {
                        for (int i = 0; i < ys.length; i++) {
                            float nv = snapY[i] + dv;
                            ys[i] = Math.max(yMin(), Math.min(yMax(), nv));
                        }
                    }
                }
                build();
                invalidate();
                if (listener != null) listener.onDraft(xs[sel], ys[sel]);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                cancelLp();
                if (pinching) {
                    pinching = false;
                    pinchLock = 0;
                    moved = false;
                    if (listener2 != null) listener2.onPinchEnd(luxLoV, effMax());
                    return true;
                }
                if (moved && sel >= 0 && listener != null) listener.onReleased();
                moved = false;
                if (singleMode && listener != null) listener.onSingleMode(false);
                singleMode = false;
                snapY = null;
                return true;
            }
        }
        return super.onTouchEvent(e);
    }

    private void armSingle(final int idx) {
        cancelLp();
        longPress = new Runnable() {
            public void run() {
                singleMode = true;
                sel = idx;
                if (listener != null) listener.onSingleMode(true);
                if (snapY != null && !moved) snapY = ys.clone();
                android.os.Vibrator v = (android.os.Vibrator) getContext().getSystemService(android.content.Context.VIBRATOR_SERVICE);
                if (v != null) {
                    try { v.vibrate(20); } catch (Throwable ignored) {}
                }
                invalidate();
            }
        };
        handler.postDelayed(longPress, 1000L);
    }

    private void cancelLp() {
        if (longPress != null) handler.removeCallbacks(longPress);
        longPress = null;
    }
}
