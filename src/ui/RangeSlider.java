package com.operit.lspfix.brightness;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * 类似 AE 时间轴的双手柄量程滑块（对数轴）。
 *
 * 交互：
 *   - 拖左手柄/右手柄：改量程下界/上界
 *   - 按住中间拖动：整段平移，跨度不变
 *   - 按住手柄时向上/下拉：微调（1px 横向 ≈ 0.4% log，纵向拖动把灵敏度降到 1/8）
 *   - 双击复位为全量程
 */
public class RangeSlider extends View {

    public interface Listener {
        void onRangeChanged(float lo, float hi, boolean finish);
        /** 双击：切换量程模式（自动 / 全量程） */
        void onDoubleTap();
    }

    private float absMin = 1f;        // 轴绝对下界
    private float absMax = 4095.9f;   // 轴绝对上界

    private float lo = 1f;
    private float hi = 4095.9f;

    private Listener listener;
    private float dp;

    private static final int DRAG_NONE = 0;
    private static final int DRAG_LO = 1;
    private static final int DRAG_HI = 2;
    private static final int DRAG_MID = 3;

    private int dragMode = DRAG_NONE;
    private long lastTapTs;
    private float downRawX, downY;
    private float downLo, downHi;

    private final Paint pTrack = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pActive = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pKnob = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pKnobIn = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pTick = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF rTrack = new RectF();

    public RangeSlider(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;

        pTrack.setColor(0xFF2A3142);
        pTrack.setStyle(Paint.Style.FILL);

        pActive.setColor(0x665B9DFF);
        pActive.setStyle(Paint.Style.FILL);

        pKnob.setColor(0xFF5B9DFF);
        pKnob.setStyle(Paint.Style.FILL);

        pKnobIn.setColor(0xFF0E1118);
        pKnobIn.setStyle(Paint.Style.FILL);

        pTick.setColor(0x33FFFFFF);
        pTick.setStrokeWidth(1f * dp);
    }

    public void setListener(Listener l) { listener = l; }

    /** 设置轴的绝对范围（传感器量程） */
    public void setAbsRange(float min, float max) {
        if (min > 0f) absMin = min;
        if (max > absMin * 2f) absMax = max;
        invalidate();
    }

    /** 外部设定当前量程（如智能量程算出后回填） */
    public void setRange(float newLo, float newHi) {
        if (newLo > 0f) lo = Math.max(absMin, Math.min(absMax, newLo));
        if (newHi > 0f) hi = Math.max(absMin, Math.min(absMax, newHi));
        if (hi < lo * 1.5f) hi = Math.min(absMax, lo * 1.5f);
        invalidate();
    }

    public float getLo() { return lo; }
    public float getHi() { return hi; }

    private float logLo() { return (float) Math.log10(Math.max(absMin, 1e-3f)); }
    private float logHi() { return (float) Math.log10(Math.max(absMax, absMin * 1.001f)); }

    /** lux -> 屏幕 x */
    private float xOfLux(float lux) {
        float l0 = logLo(), l1 = logHi();
        float v = (float) Math.log10(Math.max(absMin, lux));
        float t = (v - l0) / Math.max(1e-4f, l1 - l0);
        return rTrack.left + rTrack.width() * Math.max(0f, Math.min(1f, t));
    }

    /** 屏幕 x -> lux */
    private float luxOfX(float x) {
        float l0 = logLo(), l1 = logHi();
        float t = (x - rTrack.left) / Math.max(1f, rTrack.width());
        t = Math.max(0f, Math.min(1f, t));
        return (float) Math.pow(10, l0 + t * (l1 - l0));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        // 用 View 自身的 padding 对齐图表横轴（外部设置）
        float pl = getPaddingLeft() > 0 ? getPaddingLeft() : 14 * dp;
        float pr = getPaddingRight() > 0 ? getPaddingRight() : 14 * dp;
        pl += 8 * dp;   // 手柄半径补偿，避免超出可拖区
        pr += 8 * dp;
        float cy = h / 2f;
        rTrack.set(pl, cy - 3 * dp, w - pr, cy + 3 * dp);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        float cy = getHeight() / 2f;
        float r = 3 * dp;
        c.drawRoundRect(rTrack, r, r, pTrack);

        float xLo = xOfLux(lo), xHi = xOfLux(hi);
        if (xHi > xLo) {
            RectF act = new RectF(xLo, rTrack.top, xHi, rTrack.bottom);
            float rr = 3 * dp;
            c.drawRoundRect(act, rr, rr, pActive);
        }

        // 十倍程刻度小点
        float l0 = logLo(), l1 = logHi();
        for (int e = (int) Math.ceil(l0); e <= (int) Math.floor(l1); e++) {
            float lx = (float) Math.pow(10, e);
            if (lx < absMin || lx > absMax) continue;
            float x = xOfLux(lx);
            c.drawLine(x, rTrack.bottom + 2 * dp, x, rTrack.bottom + 5 * dp, pTick);
        }

        // 手柄
        drawKnob(c, xLo, cy, true);
        drawKnob(c, xHi, cy, false);
    }

    private void drawKnob(Canvas c, float x, float cy, boolean left) {
        float R = 8 * dp;
        c.drawCircle(x, cy, R, pKnob);
        c.drawCircle(x, cy, R * 0.42f, pKnobIn);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                float xLo = xOfLux(lo), xHi = xOfLux(hi);
                float hit = 22 * dp;
                downRawX = x;
                downY = y;
                long now = System.currentTimeMillis();
                if (now - lastTapTs < 320) {
                    // 双击手柄区域：切换量程模式，不进入拖动
                    lastTapTs = 0;
                    dragMode = DRAG_NONE;
                    if (listener != null) listener.onDoubleTap();
                    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                    return true;
                }
                lastTapTs = now;
                downLo = lo;
                downHi = hi;
                if (Math.abs(x - xLo) <= hit) dragMode = DRAG_LO;
                else if (Math.abs(x - xHi) <= hit) dragMode = DRAG_HI;
                else if (x > xLo && x < xHi) dragMode = DRAG_MID;
                else {
                    // 点击空白：就近吸附
                    dragMode = (Math.abs(x - xLo) < Math.abs(x - xHi)) ? DRAG_LO : DRAG_HI;
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                float dx = x - downRawX;

                float l0 = logLo(), l1 = logHi();
                float logSpan = Math.max(1e-4f, l1 - l0);
                float w = Math.max(1f, rTrack.width());
                float dLog = (dx / w) * logSpan;

                if (dragMode == DRAG_LO) {
                    float nv = (float) Math.pow(10, Math.log10(Math.max(absMin, downLo)) + dLog);
                    nv = Math.max(absMin, Math.min(hi / 1.5f, nv));
                    lo = nv;
                } else if (dragMode == DRAG_HI) {
                    float nv = (float) Math.pow(10, Math.log10(Math.max(absMin, downHi)) + dLog);
                    nv = Math.min(absMax, Math.max(lo * 1.5f, nv));
                    hi = nv;
                } else if (dragMode == DRAG_MID) {
                    float baseLo = (float) Math.pow(10, Math.log10(Math.max(absMin, downLo)) + dLog);
                    float baseHi = (float) Math.pow(10, Math.log10(Math.max(absMin, downHi)) + dLog);
                    if (baseLo < absMin) {
                        float k = Math.min(absMin / baseLo, absMax / baseHi);
                        baseLo *= k; baseHi *= k;
                    }
                    if (baseHi > absMax) {
                        float k = Math.min(absMax / baseHi, baseLo / absMin);
                        baseLo *= k; baseHi *= k;
                    }
                    lo = Math.max(absMin, baseLo);
                    hi = Math.min(absMax, baseHi);
                }
                if (listener != null) listener.onRangeChanged(lo, hi, false);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (listener != null) listener.onRangeChanged(lo, hi, true);
                dragMode = DRAG_NONE;
                return true;
            }
        }
        return super.onTouchEvent(e);
    }
}
