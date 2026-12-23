package com.operit.lspfix.brightness;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 学习模式 v2 面板（9.13）：
 *   只显示三样：命中的历史样本；当前推算亮度 vs 原机曲线；已回退原机曲线提示。
 *   数据来自 hook 写的 /data/system/brightness_learn_state.txt（LearnView.State）。
 *   旧的「时间×lux 散点 + 两条平均 lux 线」已移除（9.13 按用户要求去掉）。
 */
public class LearnView extends View {

    public static class Hit {
        public long ts;
        public float lux, tgt, w;
        public String app;
        public boolean sat;
    }

    public static class State {
        public long ts;
        public float lux, out, base, sw;
        public boolean fallback;
        public int hitsTotal = 0;
        public Hit[] hits = new Hit[0];
    }

    private static final int C_TEXT = 0xFFE8ECF2;
    private static final int C_DIM = 0xFF8A93A3;
    private static final int C_ACCENT = 0xFF5B9DFF;
    private static final int C_WARN = 0xFFFFB74D;
    private static final int C_HL = 0x225B9DFF;
    private static final int C_LINE = 0xFF20242D;

    private State st = null;
    private boolean paused = false;

    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pLine = new Paint(Paint.ANTI_ALIAS_FLAG);

    public LearnView(Context c) {
        super(c);
    }

    private float dp(float v) { return v * getResources().getDisplayMetrics().density; }

    public void setState(State s) { st = s; invalidate(); }
    public void setPaused(boolean p) { paused = p; invalidate(); }

    private void drawText(Canvas c, String s, float x, float y, float size, int color, boolean bold) {
        pText.setTextSize(dp(size));
        pText.setColor(color);
        pText.setFakeBoldText(bold);
        c.drawText(s, x, y, pText);
    }

    private String fmtLux(float v) {
        if (v >= 1000f) return String.format(Locale.US, "%.0f", v);
        if (v >= 10f) return String.format(Locale.US, "%.1f", v);
        return String.format(Locale.US, "%.2f", v);
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int W = getWidth(), H = getHeight();
        if (W <= 0 || H <= 0) return;
        float pad = dp(14f);
        float y = dp(24f);

        // 顶部：当前环境光
        if (st == null) {
            drawText(c, "等待学习状态…", pad, y + dp(8f), 12f, C_DIM, false);
            drawText(c, "（需 system_server 重启后新 hook 生效）", pad, y + dp(30f), 11f, C_DIM, false);
            return;
        }

        String top = "环境光 " + fmtLux(st.lux) + " lux  ·  命中 " + st.hitsTotal + " 条"
                + (paused ? "  ·  已暂停（不记样本，继续输出）" : "");
        drawText(c, top, pad, y, 12f, C_DIM, false);
        y += dp(22f);

        // 推算 vs 原机曲线
        float colW = (W - pad * 2) / 2f;
        drawText(c, "推算亮度", pad, y, 11f, C_DIM, false);
        drawText(c, Math.round(st.out) + "", pad, y + dp(34f), 30f, C_ACCENT, true);
        drawText(c, "原机曲线（首启快照）", pad + colW + dp(6f), y, 11f, C_DIM, false);
        drawText(c, Math.round(st.base) + "", pad + colW + dp(6f), y + dp(34f), 30f, C_DIM, true);
        y += dp(44f);

        // 回退提示
        if (st.fallback) {
            pFill.setColor(0x33FFB74D);
            c.drawRoundRect(new RectF(pad, y - dp(12f), W - pad, y + dp(20f)), dp(8f), dp(8f), pFill);
            drawText(c, "数据弱（权重 " + String.format(Locale.US, "%.2f", st.sw)
                    + " < 1）· 已回退原机曲线", pad + dp(10f), y + dp(4f), 12f, C_WARN, true);
            y += dp(32f);
        } else {
            drawText(c, "权重 " + String.format(Locale.US, "%.2f", st.sw) + "（≥1，按已学样本输出）",
                    pad, y, 11f, C_DIM, false);
            y += dp(22f);
        }

        // 命中样本
        drawText(c, "命中的历史样本（按权重）", pad, y, 11f, C_ACCENT, false);
        y += dp(14f);
        if (st.hits.length == 0) {
            drawText(c, "没有命中的历史样本", pad, y + dp(4f), 11f, C_DIM, false);
            return;
        }

        pLine.setColor(C_LINE);
        pLine.setStrokeWidth(dp(1f));
        SimpleDateFormat df = new SimpleDateFormat("MM-dd HH:mm", Locale.US);
        int maxRows = Math.min(st.hits.length, 6);
        float rowH = dp(30f);
        for (int i = 0; i < maxRows; i++) {
            Hit h = st.hits[i];
            if (y + rowH > H - dp(4f)) break;
            pFill.setColor(C_HL);
            c.drawRoundRect(new RectF(pad, y, W - pad, y + rowH - dp(4f)), dp(7f), dp(7f), pFill);
            String t = df.format(new Date(h.ts));
            String line1 = t + "  " + fmtLux(h.lux) + " lux → " + Math.round(h.tgt)
                    + "  ·  权 " + String.format(Locale.US, "%.2f", h.w)
                    + (h.sat ? "  ·  满意" : "  ·  手动");
            drawText(c, line1, pad + dp(8f), y + dp(13f), 11f, C_TEXT, false);
            if (h.app != null && h.app.length() > 0 && y + dp(27f) < H) {
                drawText(c, h.app, pad + dp(8f), y + dp(25f), 9.5f, C_DIM, false);
            }
            y += rowH;
        }
        if (st.hitsTotal > maxRows) {
            drawText(c, "… 共 " + st.hitsTotal + " 条，只列出权重最高的 " + maxRows + " 条",
                    pad, y + dp(10f), 10f, C_DIM, false);
        }
    }
}
