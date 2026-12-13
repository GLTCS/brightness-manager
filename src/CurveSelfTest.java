package com.operit.lspfix.brightness;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;

/**
 * 接口端到端自测。
 * 重点验证：写入预览后，屏幕亮度是否真的改变（不是只写进文件）。
 */
public class CurveSelfTest {

    private static final Uri U = Uri.parse("content://" + CurveProvider.AUTHORITY);

    public static String run(Context c) {
        StringBuilder sb = new StringBuilder();
        ContentResolver cr = c.getContentResolver();
        sb.append("开关=").append(CurveProvider.isApiEnabled(c))
          .append("  组件=").append(CurveProvider.componentEnabled(c)).append('\n');
        sb.append("白名单=").append(CurveProvider.readWhitelist(c)).append('\n');

        sb.append("\n【1】读 status\n");
        printCursor(sb, cr, U.toString() + "/status");

        sb.append("\n【2】读 curve（写入前）\n");
        printCursor(sb, cr, U.toString() + "/curve");

        int before = bright(c);
        sb.append("\n【3】写入预览：全段增量 200（写入前亮度=").append(before).append("）\n");
        boolean wrote = false;
        try {
            ContentValues v = new ContentValues();
            v.put("delta_points", "0:200,10:200,50:200,100:200,220:200,420:200,1500:200,3000:200,5000:200");
            cr.insert(Uri.parse(U.toString() + "/preview"), v);
            wrote = true;
            sb.append("写入成功\n");
        } catch (Throwable t) {
            sb.append("写入失败=").append(t.getMessage()).append('\n');
        }
        if (wrote) {
            int after = waitBright(c, 3000, 20);
            int mid = after < 0 ? before : after;
            sb.append("写入后亮度=").append(mid)
              .append(mid > before + 5 ? "  ✅ 屏幕确实变亮" : "  ❌ 亮度没变").append('\n');
            sb.append("预览文件内容：\n").append(readPreview()).append('\n');
            sb.append("\n【4】读 curve（写入后，应 preview_active=1）\n");
            printCursor(sb, cr, U.toString() + "/curve");

            sb.append("\n【5】撤销预览\n");
            try {
                int n = cr.delete(Uri.parse(U.toString() + "/preview"), null, null);
                sb.append("删除行数=").append(n).append('\n');
            } catch (Throwable t) {
                sb.append("异常=").append(t.getMessage()).append('\n');
            }
            int back = waitBright(c, 3000, 20);
            sb.append("撤销后亮度=").append(back < 0 ? -1 : back)
              .append(back >= 0 && Math.abs(back - before) <= 5 ? "  ✅ 已还原" : "  ⚠ 未完全还原").append('\n');
        }

        // 值域与数量校验（中间留足间隔，避免撞上频率限制）
        sleep(400);
        sb.append("\n【6】非法值（brightness=1 < 下限 5）\n");
        try {
            ContentValues v = new ContentValues();
            v.put("delta_points", "0:1,10:1,50:1");
            cr.insert(Uri.parse(U.toString() + "/preview"), v);
            sb.append("❌ 居然成功（校验失效）\n");
        } catch (Throwable t) {
            String m = String.valueOf(t.getMessage());
            sb.append(("下限".contains("x") || m.contains("非法")) ? "✅ 按预期被拒=" : "被拒=").append(m).append('\n');
        }

        sleep(400);
        sb.append("\n【7】点数超限（300 点 > 200）\n");
        try {
            StringBuilder many = new StringBuilder();
            for (int i = 0; i <= 300; i++) {
                if (i > 0) many.append(',');
                many.append(i).append(":50");
            }
            ContentValues v = new ContentValues();
            v.put("delta_points", many.toString());
            cr.insert(Uri.parse(U.toString() + "/preview"), v);
            sb.append("❌ 居然成功（校验失效）\n");
        } catch (Throwable t) {
            sb.append("✅ 按预期被拒\n");
        }

        sleep(400);
        sb.append("\n【8】x 非递增（10:50,5:50）\n");
        try {
            ContentValues v = new ContentValues();
            v.put("delta_points", "10:50,5:50");
            cr.insert(Uri.parse(U.toString() + "/preview"), v);
            sb.append("❌ 居然成功（校验失效）\n");
        } catch (Throwable t) {
            sb.append("✅ 按预期被拒\n");
        }

        sb.append("\n【9】调用日志尾部\n").append(CurveProvider.readLogTail(c, 10));
        return sb.toString();
    }

    private static void printCursor(StringBuilder sb, ContentResolver cr, String uri) {
        try {
            Cursor cur = cr.query(Uri.parse(uri), null, null, null, null);
            if (cur == null) { sb.append("返回 null（组件被禁用）\n"); return; }
            while (cur.moveToNext()) sb.append("  ").append(cur.getString(0)).append(" = ").append(cur.getString(1)).append('\n');
            cur.close();
        } catch (Throwable t) {
            sb.append("异常=").append(t.getMessage()).append('\n');
        }
    }

    private static String readPreview() {
        try {
            java.io.File f = new java.io.File("/data/system/brightcurve_preview.conf");
            if (!f.exists()) return "(文件不存在)";
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int r = in.read(b); in.close();
            return new String(b, 0, r, "UTF-8");
        } catch (Throwable t) { return "读失败：" + t; }
    }

    private static int bright(Context c) {
        try {
            return android.provider.Settings.System.getInt(c.getContentResolver(), "screen_brightness");
        } catch (Throwable t) { return -1; }
    }

    /**
     * 等亮度发生变化并稳定下来，返回最终值。
     * 关键：hook 的 watcher 每 1 秒才检查一次配置文件，所以不能“连续 3 次相同就算稳定”
     * （那时只过了 60 毫秒，hook 还没动，会误判成“亮度没变”）。
     * 先等值变化，变化后再等它连续 3 次不变，最多等 tryMs。
     */
    private static int waitBright(Context c, long tryMs, int stepMs) {
        int base = bright(c);
        long t0 = System.currentTimeMillis();
        int last = base;
        boolean changed = false;
        int stable = 0;
        while (System.currentTimeMillis() - t0 < tryMs) {
            sleep(stepMs);
            int v = bright(c);
            if (v != last) {
                changed = true;
                stable = 0;
                last = v;
            } else if (changed) {
                if (++stable >= 3) return v;
            }
        }
        return last;
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (Throwable ignored) {}
    }
}