package com.operit.lspfix.brightness;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Build;
import android.util.Base64;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/**
 * 亮度管理只读/预览写入接口（ContentProvider）
 *
 * 设计铁律：
 * 1) 开关默认关。关闭时本组件被 setComponentEnabledSetting 置为 DISABLED，
 *    从系统组件表移除，外部调用得到「找不到组件」——是真关闭，不是记个数字。
 * 2) 权限级别 dangerous，首次调用必须用户点「允许」。
 * 3) 白名单默认空，默认全拒。只有用户在 App 设置页里手动勾选的包名才放行。
 * 4) 只允许写「临时预览」(brightcurve_preview.conf)。永久配置只能从 App 界面改。
 * 5) 值域、点数、频率全部设限，防止合法 App 传坏数据把系统拖死。
 */
public class CurveProvider extends ContentProvider {

    public static final String AUTHORITY = "com.operit.lspfix.brightness.curve";
    public static final Uri URI_CURVE = Uri.parse("content://" + AUTHORITY + "/curve");
    public static final Uri URI_STATUS = Uri.parse("content://" + AUTHORITY + "/status");

    /** 临时预览文件：hook 按 mtime 自动重载，写它即生效，删它即还原 */
    private static final String PREVIEW = "/data/system/brightcurve_preview.conf";
    private static final String CONF = "/data/system/brightcurve.conf";
    private static final String API_LOG = "/data/system/brightcurve_api.log";

    /** 防护参数 */
    public static final float BRIGHT_MIN = 5f;      // 亮度下限：再低屏幕看不见，容易锁死
    private static final float BRIGHT_MAX = 255f;
    public static final int MAX_POINTS = 200;       // 点数上限
    private static final long MIN_INTERVAL_MS = 200L; // 两次写入最小间隔（≈5 次/秒）
    private static final int ABUSE_LIMIT = 50;        // 5 分钟内超过这么多次就熔断
    private static final long ABUSE_WINDOW_MS = 5L * 60L * 1000L;

    private static long lastWriteTs = 0L;
    private static long abuseWindowStart = 0L;
    private static int abuseCount = 0;
    private static boolean tripped = false;

    @Override
    public boolean onCreate() {
        return true;
    }

    // ---------------- 白名单 / 开关（状态存在 App 私有目录，只有 App 能改） ----------------

    private File prefsDir(Context c) { return new File(c.getFilesDir(), "api"); }

    private File whiteFile(Context c) { return new File(prefsDir(c), "whitelist.txt"); }

    /** 白名单：一行一个包名 */
    public static ArrayList<String> readWhitelist(Context c) {
        ArrayList<String> out = new ArrayList<String>();
        File f = new File(new File(c.getFilesDir(), "api"), "whitelist.txt");
        if (!f.exists()) return out;
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String l;
            while ((l = br.readLine()) != null) {
                l = l.trim();
                if (l.length() > 0 && !l.startsWith("#")) out.add(l);
            }
            br.close();
        } catch (Throwable ignored) {}
        return out;
    }

    public static void writeWhitelist(Context c, java.util.List<String> list) {
        try {
            File d = new File(c.getFilesDir(), "api");
            if (!d.exists()) d.mkdirs();
            StringBuilder sb = new StringBuilder();
            sb.append("# 亮度管理接口白名单：一行一个包名\n");
            for (String s : list) sb.append(s).append('\n');
            FileOutputStream o = new FileOutputStream(new File(d, "whitelist.txt"), false);
            o.write(sb.toString().getBytes("UTF-8"));
            o.close();
        } catch (Throwable ignored) {}
    }

    /** 接口开关状态：存 SharedPreferences，默认 false */
    public static boolean isApiEnabled(Context c) {
        return c.getSharedPreferences("api", Context.MODE_PRIVATE).getBoolean("enabled", false);
    }

    /** 切换接口开关：真正把组件从系统组件表里加上/去掉 */
    public static void setApiEnabled(Context c, boolean on) {
        c.getSharedPreferences("api", Context.MODE_PRIVATE).edit().putBoolean("enabled", on).commit();
        int state = on ? android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                : android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        try {
            c.getPackageManager().setComponentEnabledSetting(
                    new android.content.ComponentName(c, CurveProvider.class),
                    state, android.content.pm.PackageManager.DONT_KILL_APP);
        } catch (Throwable ignored) {}
    }

    /** 判断某个包名当前是否被系统认为「组件可用」（用于设置页显示真实状态） */
    public static boolean componentEnabled(Context c) {
        try {
            int st = c.getPackageManager().getComponentEnabledSetting(
                    new android.content.ComponentName(c, CurveProvider.class));
            return st == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    || st == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
        } catch (Throwable t) { return false; }
    }

    // ---------------- 审计日志 ----------------

    /**
     * 写审计日志。
     * 注意：App 进程 uid 无权直写 /data/system（实测 Permission denied，且异常会被吞掉），
     * 所以必须走 su。行内容先 base64，避免包名/参数里的特殊字符破坏 shell 命令。
     */
    static void log(String who, String op, String detail, boolean ok) {
        try {
            long ts = System.currentTimeMillis();
            String line = ts + " " + (who == null ? "unknown" : who) + " " + op + " "
                    + detail + " " + (ok ? "ok" : "REJECT") + "\n";
            String b64 = Base64.encodeToString(line.getBytes("UTF-8"), Base64.NO_WRAP);
            // 超过 256KB 先截留尾部 128KB，再追加，避免日志无限增长
            String cmd = "L=" + API_LOG + "; "
                    + "if [ -f $L ] && [ $(stat -c%s $L) -gt 262144 ]; then tail -c 131072 $L > $L.t && mv $L.t $L; fi; "
                    + "echo " + b64 + " | base64 -d >> $L; chmod 644 $L";
            runRoot(cmd);
        } catch (Throwable ignored) {}
    }

    static String tail(File f, int maxBytes) {
        try {
            long len = f.length();
            long from = len > maxBytes ? len - maxBytes : 0L;
            FileInputStream in = new FileInputStream(f);
            in.skip(from);
            byte[] buf = new byte[(int) (len - from)];
            int r = 0;
            while (r < buf.length) {
                int n = in.read(buf, r, buf.length - r);
                if (n <= 0) break;
                r += n;
            }
            in.close();
            return new String(buf, 0, r, "UTF-8");
        } catch (Throwable t) { return ""; }
    }

    /** 读最近 N 行日志，供设置页显示 */
    public static String readLogTail(Context c, int maxLines) {
        try {
            File f = new File(API_LOG);
            if (!f.exists()) return "";
            String all = tail(f, 64 * 1024);
            String[] ls = all.split("\n");
            int from = ls.length > maxLines ? ls.length - maxLines : 0;
            StringBuilder sb = new StringBuilder();
            for (int i = from; i < ls.length; i++) {
                if (ls[i].trim().length() == 0) continue;
                sb.append(ls[i]).append('\n');
            }
            return sb.toString();
        } catch (Throwable t) { return ""; }
    }

    // ---------------- 调用方校验 ----------------

    /** 返回调用方包名；无法确认时返回 null */
    private String caller() {
        try {
            String p = getCallingPackage();
            if (p != null && p.length() > 0) return p;
        } catch (Throwable ignored) {}
        // 部分系统版本 getCallingPackage 拿不到，退一步用 uid 反查
        try {
            int uid = android.os.Binder.getCallingUid();
            if (uid == android.os.Process.myUid()) return getContext().getPackageName();
            String[] ps = getContext().getPackageManager().getPackagesForUid(uid);
            if (ps != null && ps.length > 0) return ps[0];
        } catch (Throwable ignored) {}
        return null;
    }

    private boolean allowed(String pkg) {
        if (pkg == null) return false;
        Context c = getContext();
        if (c.getPackageName().equals(pkg)) return true;   // 自己永远能调
        ArrayList<String> wl = readWhitelist(c);
        for (String s : wl) if (s.equalsIgnoreCase(pkg)) return true;
        return false;
    }

    // ---------------- ContentProvider 接口实现 ----------------

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        Context c = getContext();
        String who = caller();
        if (!allowed(who)) {
            log(who == null ? "unknown" : who, "QUERY", uri.getLastPathSegment(), false);
            throw new SecurityException("未在白名单：" + who);
        }
        MatrixCursor cur = new MatrixCursor(new String[]{"key", "value"});
        try {
            String seg = uri.getLastPathSegment();
            if ("status".equals(seg)) {
                Map<String, String> kv = readConf(new File(CONF));
                cur.addRow(new Object[]{"enabled", kv.containsKey("enabled") ? kv.get("enabled") : "0"});
                cur.addRow(new Object[]{"mode", kv.containsKey("mode") ? kv.get("mode") : "abs"});
                cur.addRow(new Object[]{"lux_max", kv.containsKey("lux_max") ? kv.get("lux_max") : "4095.9"});
                cur.addRow(new Object[]{"points", kv.containsKey("points") ? kv.get("points") : ""});
                cur.addRow(new Object[]{"delta_points", kv.containsKey("delta_points") ? kv.get("delta_points") : ""});
                // 系统当前亮度
                String b = "-1";
                try {
                    b = String.valueOf(android.provider.Settings.System.getInt(
                            c.getContentResolver(), "screen_brightness"));
                } catch (Throwable ignored) {}
                cur.addRow(new Object[]{"screen_brightness", b});
                cur.addRow(new Object[]{"api_version", String.valueOf(verCode(c))});
            } else {
                Map<String, String> kv = readConf(new File(CONF));
                Map<String, String> pv = readConf(new File(PREVIEW));
                cur.addRow(new Object[]{"saved_mode", kv.containsKey("mode") ? kv.get("mode") : "abs"});
                cur.addRow(new Object[]{"saved_points", kv.containsKey("points") ? kv.get("points") : ""});
                cur.addRow(new Object[]{"saved_delta", kv.containsKey("delta_points") ? kv.get("delta_points") : ""});
                cur.addRow(new Object[]{"preview_active", pv.isEmpty() ? "0" : "1"});
                cur.addRow(new Object[]{"preview_delta", pv.containsKey("delta_points") ? pv.get("delta_points") : ""});
            }
            log(who, "QUERY", seg, true);
        } catch (SecurityException se) {
            throw se;
        } catch (Throwable t) {
            log(who == null ? "unknown" : who, "QUERY", uri.getLastPathSegment() + " err=" + t, false);
        }
        return cur;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        Context c = getContext();
        String who = caller();
        String seg = uri.getLastPathSegment();
        if (!allowed(who)) {
            log(who == null ? "unknown" : who, "INSERT", seg, false);
            throw new SecurityException("未在白名单：" + who);
        }
        if (tripped) {
            log(who, "INSERT", "已熔断", false);
            throw new SecurityException("接口已熔断（调用过于频繁），请重启设备恢复");
        }
        long now = System.currentTimeMillis();
        if (now - lastWriteTs < MIN_INTERVAL_MS) {
            log(who, "INSERT", "过频", false);
            throw new SecurityException("写入过快，请间隔 " + MIN_INTERVAL_MS + "ms 以上");
        }
        if (abuseWindowStart == 0L || now - abuseWindowStart > ABUSE_WINDOW_MS) {
            abuseWindowStart = now;
            abuseCount = 0;
        }
        if (++abuseCount > ABUSE_LIMIT) {
            tripped = true;
            log(who, "INSERT", "熔断 abuse=" + abuseCount, false);
            throw new SecurityException("5 分钟内调用超过 " + ABUSE_LIMIT + " 次，接口已熔断");
        }

        // 只允许写 preview：永久配置必须从 App 界面改
        if (!"preview".equals(seg)) {
            log(who, "INSERT", seg, false);
            throw new SecurityException("只支持写入 /preview（临时预览），永久配置请从 App 界面保存");
        }

        String delta = values == null ? null : values.getAsString("delta_points");
        if (delta == null || delta.trim().length() == 0) {
            log(who, "INSERT", "空 delta", false);
            throw new IllegalArgumentException("缺少 delta_points");
        }
        String checked = validateDelta(delta);
        if (checked == null) {
            log(who, "INSERT", "非法 delta=" + clamp(delta, 80), false);
            throw new IllegalArgumentException("delta_points 非法：需 至少2点、格式 x:y、x 递增、y 在 "
                    + (int) BRIGHT_MIN + ".." + (int) BRIGHT_MAX + "、最多 " + MAX_POINTS + " 点");
        }

        // 组合出完整预览配置：在原机曲线基础上叠加增量
        String conf = buildPreviewConf(checked);
        if (conf == null) {
            log(who, "INSERT", "构建配置失败", false);
            throw new IllegalStateException("读不到原机曲线，无法生成预览");
        }
        boolean ok = writeRoot(PREVIEW, conf);
        lastWriteTs = System.currentTimeMillis();
        log(who, "INSERT", "delta=" + clamp(checked, 80), ok);
        if (!ok) throw new IllegalStateException("写入失败：需要 root 权限");
        c.getContentResolver().notifyChange(uri, null);
        return uri;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("请使用 insert 写入 /preview");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        Context c = getContext();
        String who = caller();
        if (!allowed(who)) {
            log(who == null ? "unknown" : who, "DELETE", "撤销预览", false);
            throw new SecurityException("未在白名单：" + who);
        }
        // 删除 = 撤销预览，回到已保存配置
        boolean ok = rmRoot(PREVIEW);
        log(who, "DELETE", "撤销预览", ok);
        if (!ok) throw new IllegalStateException("删除失败：需要 root 权限");
        c.getContentResolver().notifyChange(uri, null);
        return ok ? 1 : 0;
    }

    @Override
    public String getType(Uri uri) {
        return "vnd.android.cursor.dir/vnd.curve.row";
    }

    // ---------------- 内部工具 ----------------

    private static String clamp(String s, int n) {
        if (s == null) return "null";
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }

    private static int verCode(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode; }
        catch (Throwable t) { return 0; }
    }

    /** 读 key=value 配置 */
    static Map<String, String> readConf(File f) {
        Map<String, String> m = new HashMap<String, String>();
        if (f == null || !f.exists()) return m;
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String l;
            while ((l = br.readLine()) != null) {
                l = l.trim();
                if (l.isEmpty() || l.startsWith("#")) continue;
                int eq = l.indexOf('=');
                if (eq <= 0) continue;
                m.put(l.substring(0, eq).trim().toLowerCase(), l.substring(eq + 1).trim());
            }
            br.close();
        } catch (Throwable ignored) {}
        return m;
    }

    /**
     * 校验并规范化 delta_points。
     * 规则：至少 2 点；每点 x:y；x>=0 严格递增；y 在 BRIGHT_MIN..BRIGHT_MAX；点数 <= MAX_POINTS。
     * 注意 x 允许为 0：原机曲线首点就是 1:0，0 lux 也有偏移是合理的。
     * 通过返回规范化字符串，不通过返回 null。
     */
    static String validateDelta(String raw) {
        String[] arr = raw.split(",");
        ArrayList<float[]> pts = new ArrayList<float[]>();
        for (String s : arr) {
            s = s.trim();
            if (s.isEmpty()) continue;
            int c = s.indexOf(':');
            if (c <= 0 || c >= s.length() - 1) return null;
            float x, y;
            try {
                x = Float.parseFloat(s.substring(0, c).trim());
                y = Float.parseFloat(s.substring(c + 1).trim());
            } catch (Throwable t) { return null; }
            if (Float.isNaN(x) || Float.isNaN(y) || Float.isInfinite(x) || Float.isInfinite(y)) return null;
            if (x < 0f) return null;
            if (y < BRIGHT_MIN || y > BRIGHT_MAX) return null;
            if (!pts.isEmpty() && x <= pts.get(pts.size() - 1)[0]) return null;
            pts.add(new float[]{x, y});
            if (pts.size() > MAX_POINTS) return null;
        }
        if (pts.size() < 2) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pts.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(fmt(pts.get(i)[0])).append(':').append(fmt(pts.get(i)[1]));
        }
        return sb.toString();
    }

    private static String fmt(float v) {
        if (Math.abs(v - Math.round(v)) < 1e-4f) return String.valueOf(Math.round(v));
        return String.format(java.util.Locale.US, "%.1f", v);
    }

    /** 以已保存的原机曲线为底，替换 delta_points，生成预览配置 */
    private String buildPreviewConf(String delta) {
        Map<String, String> kv = readConf(new File(CONF));
        String pts = kv.get("points");
        if (pts == null || pts.trim().length() == 0) return null;
        String luxMax = kv.containsKey("lux_max") ? kv.get("lux_max") : "4095.9";
        String viewMax = kv.containsKey("view_max") ? kv.get("view_max") : luxMax;
        StringBuilder sb = new StringBuilder();
        sb.append("enabled=1\n");
        sb.append("mode=delta\n");         // 预览固定偏移模式：增量叠加在原机曲线上
        sb.append("lux_max=").append(luxMax).append('\n');
        sb.append("view_max=").append(viewMax).append('\n');
        sb.append("points=").append(pts).append('\n');
        sb.append("delta_points=").append(delta).append('\n');
        return sb.toString();
    }

    // ---------------- root 写文件 ----------------

    static boolean writeRoot(String path, String content) {
        try {
            byte[] raw = content.getBytes("UTF-8");
            String b64 = Base64.encodeToString(raw, Base64.NO_WRAP);
            String cmd = "echo " + b64 + " | base64 -d > " + path + " && chmod 644 " + path;
            return runRoot(cmd) != null;
        } catch (Throwable t) { return false; }
    }

    static boolean rmRoot(String path) {
        return runRoot("rm -f " + path) != null;
    }

    /**
     * 执行 root 命令并等它结束。
     * 超时上限 8 秒：su 授权框未响应时不能把调用方（可能是别的 App 的 Binder 调用）无限挂住。
     */
    private static String runRoot(final String cmd) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            final Process fp = p;
            final StringBuilder sb = new StringBuilder();
            Thread reader = new Thread(new Runnable() {
                public void run() {
                    try {
                        BufferedReader br = new BufferedReader(new InputStreamReader(fp.getInputStream()));
                        String l;
                        while ((l = br.readLine()) != null) sb.append(l);
                        br.close();
                    } catch (Throwable ignored) {}
                }
            });
            reader.setDaemon(true);
            reader.start();
            boolean done = waitFor(p, 8000L);
            if (!done) {
                try { p.destroy(); } catch (Throwable ignored) {}
                return null;
            }
            reader.join(300L);
            return p.exitValue() == 0 ? sb.toString() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 带超时的等待，兼容 Java 8（API 26 上没有 Process.waitFor(timeout)） */
    private static boolean waitFor(Process p, long ms) {
        long t0 = System.currentTimeMillis();
        while (System.currentTimeMillis() - t0 < ms) {
            try { p.exitValue(); return true; } catch (Throwable running) {}
            try { Thread.sleep(20L); } catch (Throwable ignored) {}
        }
        try { p.exitValue(); return true; } catch (Throwable ignored) { return false; }
    }
}
