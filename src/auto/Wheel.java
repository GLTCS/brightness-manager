package com.operit.lspfix.brightness.auto;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.widget.Scroller;

/**
 * 竖直滚轮选择器：上下拖动选值，松手自动吸附到最近一项，正中一项加粗高亮。
 *
 * 用法：
 *   Wheel w = new Wheel(ctx);
 *   w.setItems(new String[]{"0","1","2"}, 1);   // 设列表与初始索引
 *   w.setOnPick(...);                            // 停稳后回调
 *   w.setOnTap(...);                             // 轻点（没拖动）回调，用于弹手动输入
 */
public class Wheel extends View {

    public interface OnPick { void onPick(int index); }
    public interface OnTap { void onTap(); }

    private String[] items = new String[0];
    private int index = 0;
    private float offsetPx = 0f;
    private int itemH = 0;
    private int visibleRows = 5;

    private final Scroller scroller;
    private VelocityTracker vt;
    private boolean dragging = false;
    private boolean moved = false;
    private boolean needSnap = false;
    private float lastY = 0f;
    private float downY = 0f;

    private final Paint pSel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pDim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pBox = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF boxRect = new RectF();

    private OnPick onPick;
    private OnTap onTap;

    public Wheel(Context c) {
        super(c);
        scroller = new Scroller(c);
        pSel.setColor(0xFFE8ECF2);
        pSel.setTextSize(sp(20));
        pSel.setTypeface(Typeface.DEFAULT_BOLD);
        pSel.setTextAlign(Paint.Align.CENTER);
        pDim.setColor(0xFF8A93A3);
        pDim.setTextSize(sp(14));
        pDim.setTextAlign(Paint.Align.CENTER);
        pBox.setColor(0xFF20242D);
        pBox.setStyle(Paint.Style.FILL);
        itemH = dp(40);
        setClickable(true);
    }

    public void setOnPick(OnPick l) { onPick = l; }
    public void setOnTap(OnTap l) { onTap = l; }

    public void setItems(String[] list, int start) {
        items = list == null ? new String[0] : list;
        index = clamp(start);
        offsetPx = index * itemH;
        invalidate();
    }

    public int getIndex() { return index; }

    /** 外部直接设定值（不会回调 onPick） */
    public void setIndex(int v) {
        index = clamp(v);
        offsetPx = index * itemH;
        if (!scroller.isFinished()) scroller.abortAnimation();
        invalidate();
    }

    private int clamp(int v) {
        if (items.length == 0) return 0;
        if (v < 0) return 0;
        if (v > items.length - 1) return items.length - 1;
        return v;
    }

    private float pos() {
        return itemH == 0 ? 0f : offsetPx / itemH;
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = (int) pSel.measureText("0000") + dp(24);
        int h = itemH * visibleRows;
        setMeasuredDimension(resolveSize(w, wSpec), resolveSize(h, hSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        float cy = h / 2f;
        float p = pos();

        // 中间选中框
        boxRect.set(dp(2), cy - itemH * 0.5f, w - dp(2), cy + itemH * 0.5f);
        canvas.drawRoundRect(boxRect, dp(8), dp(8), pBox);

        int from = (int) Math.floor(p) - visibleRows;
        int to = (int) Math.ceil(p) + visibleRows;
        for (int i = from; i <= to; i++) {
            if (i < 0 || i >= items.length) continue;
            float iy = cy + (i - p) * itemH;
            if (iy < -itemH || iy > h + itemH) continue;
            float d = Math.abs(iy - cy) / itemH;
            Paint pt = d < 0.5f ? pSel : pDim;
            int alpha = d < 0.5f ? 255 : (int) Math.max(45, 210 - d * 60);
            pt.setAlpha(alpha);
            float base = iy - (pt.ascent() + pt.descent()) / 2f;
            canvas.drawText(items[i], w / 2f, base, pt);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            // 关键：父级 ScrollView / 弹窗会抢竖直滑动，必须在这里就申请不被拦截
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            if (!scroller.isFinished()) scroller.abortAnimation();
            needSnap = false;
            dragging = true;
            moved = false;
            lastY = ev.getY();
            downY = lastY;
            if (vt == null) vt = VelocityTracker.obtain(); else vt.clear();
            vt.addMovement(ev);
            return true;
        } else if (act == MotionEvent.ACTION_MOVE) {
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            float y = ev.getY();
            float dy = y - lastY;
            lastY = y;
            if (Math.abs(y - downY) > dp(8)) moved = true;
            offsetPx -= dy;
            float lo = -itemH;
            float hi = (items.length - 1) * itemH + itemH;
            if (offsetPx < lo) offsetPx = lo + (offsetPx - lo) * 0.35f;
            if (offsetPx > hi) offsetPx = hi + (offsetPx - hi) * 0.35f;
            if (vt != null) vt.addMovement(ev);
            invalidate();
            return true;
        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            dragging = false;
            float vy = 0f;
            if (vt != null) {
                vt.addMovement(ev);
                vt.computeCurrentVelocity(1000);
                vy = vt.getYVelocity();
            }
            needSnap = true;
            if (!moved) {
                // 轻点：交给上层弹手动输入
                if (onTap != null) onTap.onTap();
                invalidate();
                return true;
            }
            if (Math.abs(vy) > 900f) {
                scroller.fling(0, (int) offsetPx, 0, (int) -vy,
                        0, 0, -itemH * 2, (items.length - 1) * itemH + itemH * 2);
                postInvalidateOnAnimation();
                return true;
            }
            // 无惯性：直接吸附
            snap();
            return true;
        }
        return super.onTouchEvent(ev);
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            offsetPx = scroller.getCurrY();
            postInvalidateOnAnimation();
            return;
        }
        if (needSnap && !dragging) {
            snap();
        }
    }

    private void snap() {
        int t = Math.round(pos());
        // 越界回弹到首尾
        if (t < 0) t = 0;
        if (items.length > 0 && t > items.length - 1) t = items.length - 1;
        int dest = t * itemH;
        int cur = (int) offsetPx;
        if (cur != dest) {
            scroller.startScroll(0, cur, 0, dest - cur, 200);
            postInvalidateOnAnimation();
            return;
        }
        needSnap = false;
        if (t != index) {
            index = t;
            if (onPick != null) onPick.onPick(index);
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v,
                getResources().getDisplayMetrics());
    }
}
