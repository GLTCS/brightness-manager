package com.operit.lspfix.brightness;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import java.util.Calendar;

/**
 * 学习模式图：
 *   横轴 = 一天 0~24 时
 *   纵轴 = 环境光 lux（对数）
 *   点的颜色 = 用户当时手动调到的亮度（0~255，暗紫→亮黄）
 *   两条曲线 = 按小时聚类出的「暗场景平均 lux」「亮场景平均 lux」
 * 数据来源：learn.csv（手动调整记录）+ samples.csv（历史 lux 样本，算两条平均线）
 */
public class LearnView extends View {

    private float[][] pts = null;      // [n] = {ts, lux, base, tgt}
    private float[] lowLux = null;     // [24] 暗簇平均 lux，NaN=无数据
    private float[] highLux = null;    // [24] 亮簇平均 lux
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pGrid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pAxis = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float padL, padR, padT, padB, plotW, plotH;
    private float yMinLog = 0f;    // log10(lux)
    private float yMaxLog = 4f;

    public LearnView(Context c) {
        super(c);
        pText.setColor(0xFF8A93A3);
        pText.setTextSize(dp(9f));
        pGrid.setColor(0xFF20242D);
        pGrid.setStrokeWidth(dp(1f));
        pAxis.setColor(0xFF3A4150);
        pAxis.setStrokeWidth(dp(1.2f));
    }

    private float dp(float v) { return v * getResources().getDisplayMetrics().density; }

    public void setData(float[][] points, float[] low, float[] high) {
        pts = points;
        lowLux = low;
        highLux = high;
        // 纵轴范围：1 lux 起，上限取数据最大值（至少 1000）
        float mx = 1000f;
        if (points != null) {
            for (int i = 0; i < points.length; i++) {
                if (points[i][1] > mx) mx = points[i][1];
            }
        }
        if (low != null) for (int i = 0; i < 24; i++) if (!Float.isNaN(low[i]) && low[i] > mx) mx = low[i];
        if (high != null) for (int i = 0; i < 24; i++) if (!Float.isNaN(high[i]) && high[i] > mx) mx = high[i];
        yMinLog = 0f;
        yMaxLog = (float) Math.ceil(Math.log10(Math.max(1000f, mx)));
        invalidate();
    }

    private float px(float hour) { return padL + plotW * (hour / 24f); }
    private float py(float lux) {
        if (lux < 1f) lux = 1f;
        float lg = (float) Math.log10(lux);
        if (lg < yMinLog) lg = yMinLog;
        if (lg > yMaxLog) lg = yMaxLog;
        float t = (lg - yMinLog) / (yMaxLog - yMinLog);
        return padT + plotH * (1f - t);
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int W = getWidth(), H = getHeight();
        padL = dp(34); padR = dp(12); padT = dp(18); padB = dp(24);
        plotW = W - padL - padR;
        plotH = H - padT - padB;
        if (plotW <= 0 || plotH <= 0) return;

        // 网格
        for (int h = 0; h <= 24; h += 3) {
            float x = px(h);
            c.drawLine(x, padT, x, padT + plotH, pGrid);
            c.drawText(h + "时", x - pText.measureText(h + "时") / 2f,
                    padT + plotH + dp(13), pText);
        }
        for (int e = (int) yMinLog; e <= (int) yMaxLog; e++) {
            float y = py((float) Math.pow(10, e));
            c.drawLine(padL, y, padL + plotW, y, pGrid);
            String s = e == 0 ? "1" : String.valueOf((long) Math.pow(10, e));
            c.drawText(s, padL - dp(4) - pText.measureText(s), y + dp(3), pText);
        }

        // 两条平均 lux 线
        drawSeries(c, lowLux, 0xFF4FD1C5);
        drawSeries(c, highLux, 0xFFFFB74D);

        // 散点：颜色 = 用户调到的亮度
        if (pts != null) {
            for (int i = 0; i < pts.length; i++) {
                float ts = pts[i][0], lux = pts[i][1], tgt = pts[i][3];
                if (lux <= 0f) continue;
                Calendar cal = Calendar.getInstance();
                cal.setTimeInMillis((long) ts);
                float hour = cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60f
                        + cal.get(Calendar.SECOND) / 3600f;
                float b = Math.max(0f, Math.min(255f, tgt));
                float hue = 260f - (b / 255f) * 210f;   // 260 紫 -> 50 黄
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setColor(Color.HSVToColor(new float[]{hue, 1f, 1f}));
                c.drawCircle(px(hour), py(lux), dp(4.5f), p);
            }
        }

        // 当前时间竖线
        Calendar now = Calendar.getInstance();
        float nh = now.get(Calendar.HOUR_OF_DAY) + now.get(Calendar.MINUTE) / 60f;
        Paint pc = new Paint(Paint.ANTI_ALIAS_FLAG);
        pc.setColor(0x66FFC65C);
        pc.setStrokeWidth(dp(1f));
        c.drawLine(px(nh), padT, px(nh), padT + plotH, pc);

        // 顶部说明
        Paint tip = new Paint(Paint.ANTI_ALIAS_FLAG);
        tip.setColor(0xFF9AA3B8);
        tip.setTextSize(dp(9f));
        c.drawText("横轴=时间  纵轴=lux  点色=你调到的亮度（紫暗黄亮）", padL, dp(11), tip);
    }

    private void drawSeries(Canvas c, float[] arr, int color) {
        if (arr == null) return;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setColor(color);
        p.setStrokeWidth(dp(1.8f));
        Path path = new Path();
        boolean started = false;
        float lastX = -1f;
        for (int h = 0; h < 24; h++) {
            float v = arr[h];
            if (Float.isNaN(v)) { started = false; continue; }
            float x = px(h + 0.5f), y = py(v);
            if (!started || x - lastX > plotW / 24f * 3f) {
                path.moveTo(x, y);
                started = true;
            } else {
                path.lineTo(x, y);
            }
            lastX = x;
        }
        c.drawPath(path, p);
    }
}
