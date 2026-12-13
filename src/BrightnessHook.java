package com.operit.lspfix.brightness;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 自动亮度曲线接管：lux -> nits 多点曲线（PCHIP 平滑），支持 abs / delta 两种模式。
 * 配置文件（纯文本，首个可读即生效）：
 *   /data/system/brightcurve.conf
 *   /data/local/tmp/brightcurve.conf
 *   /data/adb/lspfix/brightcurve.conf
 * 格式：
 *   enabled=1
 *   mode=abs            # abs=绝对曲线  delta=增量曲线
 *   lux_max=65535
 *   points=0:4.2,10:23.64,50:60.13
 */
public class BrightnessHook implements IXposedHookLoadPackage {

    private static final String TAG = "LSPBrightFix";

    private static final String PREVIEW = "/data/system/brightcurve_preview.conf";

    private static final String[] CONFS = new String[]{
            "/data/system/brightcurve.conf",
            "/data/local/tmp/brightcurve.conf",
            "/data/adb/lspfix/brightcurve.conf"
    };

    // 本机 displayconfig 校准表（brightness -> nits），反射失败时的兜底
    private static final float[] MAP_B = new float[]{
            0.000f, 0.008f, 0.020f, 0.039f, 0.059f, 0.078f, 0.098f, 0.118f, 0.137f, 0.157f,
            0.176f, 0.196f, 0.216f, 0.235f, 0.255f, 0.275f, 0.294f, 0.314f, 0.333f, 0.353f,
            0.373f, 0.392f, 0.412f, 0.431f, 0.451f, 0.471f, 0.490f, 0.510f, 0.529f, 0.549f,
            0.569f, 0.588f, 0.608f, 0.627f, 0.647f, 0.667f, 0.686f, 0.706f, 0.725f, 0.745f,
            0.765f, 0.784f, 0.804f, 0.824f, 0.843f, 0.863f, 0.882f, 0.902f, 0.922f, 0.941f,
            0.961f, 0.980f, 1.000f
    };
    private static final float[] MAP_N = new float[]{
            0.0f, 3.2f, 3.7f, 4.2f, 4.6f, 5.1f, 6.1f, 7.5f, 9.3f, 11.2f,
            13.3f, 16.4f, 19.9f, 23.5f, 26.9f, 31.8f, 36.4f, 42.8f, 47.1f, 54.2f,
            59.5f, 66.4f, 75.2f, 85.1f, 93.5f, 102.1f, 111.8f, 125.4f, 135.9f, 146.1f,
            157.1f, 168.8f, 180.5f, 194.1f, 207.5f, 222.3f, 237.8f, 253.1f, 269.5f, 284.9f,
            300.1f, 318.8f, 336.6f, 351.4f, 375.1f, 394.5f, 414.5f, 434.2f, 456.5f, 479.2f,
            500.4f, 522.9f, 549.2f
    };

    private static volatile boolean ENABLED = false;
    private static volatile boolean ABS = true;
    private static volatile float[] XS = null;
    private static volatile float[] YS = null;
    private static volatile float[] MS = null;
    private static volatile boolean HAS_CURVE = false;
    private static volatile float DELTA_VALUE = 0f;
    private static volatile float[] DXS = null;
    private static volatile float[] DYS = null;
    private static volatile float[] DMS = null;
    private static volatile boolean HAS_DELTA = false;
    private static volatile long confMtime = Long.MIN_VALUE;
    private static volatile long lastStatTs = 0L;
    private static final long STAT_INTERVAL_MS = 1500L;
    private static volatile long lastHbTs = 0L;
    private static final long HB_INTERVAL_MS = 60000L;
    private static volatile String confPath = null;

    // 反射得到的真表（优先），失败则用内置表
    private static volatile float[] RB = null;
    private static volatile float[] RN = null;

    private static boolean hooked = false;

    // 保存 AutomaticBrightnessController 实例，用于配置变化时主动触发重算
    private static volatile Object ABC_INST = null;
    // 9.7：系统存在多个 AutomaticBrightnessController（不同 display），
    // 只记第一个会抓到非活跃实例（其 mAmbientLux 标记 old/invalid），
    // 导致 valid 恒为 false、强制写入被永久跳过。改为登记全部并按活跃度挑选。
    private static final java.util.ArrayList<Object> ABC_ALL = new java.util.ArrayList<Object>();
    // 系统原生曲线（取自 BrightnessConfiguration.getDefaultConfig，不含用户调整量）
    private static volatile float[] SYS_X = null;
    private static volatile float[] SYS_Y = null;
    private static volatile float[] SYS_M = null;
    private static volatile boolean SYS_READY = false;

    // 内置兜底：系统原生九点曲线（实测 framework-res，lux -> 亮度档位）
    private static final float[] NATIVE_LUX = new float[]{0f, 10f, 50f, 100f, 220f, 420f, 1500f, 3000f, 5000f};
    private static final float[] NATIVE_BRI = new float[]{10f, 60f, 96f, 118f, 127f, 145f, 159f, 199f, 255f};

    private static final String HEARTBEAT = "/data/system/brightcurve_hook.txt";
    private static final String HIT = "/data/system/brightcurve_hit.txt";
    private static final String CONF_MAIN = "/data/system/brightcurve.conf";
    private static volatile long lastHitTs = 0L;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!"android".equals(lpparam.packageName)) return;
        if (hooked) return;
        hooked = true;

        writeHeartbeat("loadPackage");
        reloadConfig(true);

        final String cn = "com.android.server.display.AutomaticBrightnessController";
        int hookedCount = 0;
        String[] hookTargets = new String[]{cn, "com.android.server.display.brightness.strategy.AutomaticBrightnessStrategy"};
        for (String target : hookTargets) {
            try {
                Class<?> c = XposedHelpers.findClass(target, lpparam.classLoader);
                for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                    if (!"getAutomaticScreenBrightness".equals(m.getName())) continue;
                    if (m.getReturnType() != float.class) continue;
                    Class<?>[] pts = m.getParameterTypes();
                    // Android 14 实际被调用的是 (BrightnessEvent) 重载，无参版仅转手调用；两者都挂
                    if (pts.length > 1) continue;
                    if (pts.length == 1 && !"com.android.server.display.brightness.BrightnessEvent".equals(pts[0].getName())) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                // 只认 AutomaticBrightnessController 实例：
                                // 另一个 hook 目标是 AutomaticBrightnessStrategy，它没有 updateAutoBrightness，
                                // 一旦被它覆盖，主动重算就会静默失败（实测现象：改配置屏幕不动）。
                                if (param.thisObject != null
                                        && "com.android.server.display.AutomaticBrightnessController"
                                        .equals(param.thisObject.getClass().getName())) {
                                    ABC_INST = param.thisObject;
                                    registerAbc(param.thisObject);
                                } else if (ABC_INST == null) {
                                    ABC_INST = param.thisObject;
                                }
                                if (!SYS_READY) {
                                    if (exportSystemCurve() == null)
                                        loadSysCurve(ABC_INST != null ? ABC_INST : param.thisObject);
                                }
                                maybeReload();
                                if (!ENABLED || !HAS_CURVE) return;
                                Object r = param.getResult();
                                if (!(r instanceof Float)) return;
                                float v = (Float) r;
                                // NaN 表示“系统无有效值”，此时强行接管会让屏幕全黑（Display Brightness=-1.0）。
                                // 只覆盖有效值：0~1 之间（含 1.0，修掉之前满格不接管的死锁）。
                                if (Float.isNaN(v)) return;
                                float lux = readLux(param.thisObject);
                                if (lux < 0f) return;
                                float out;
                                if (ABS) {
                                    out = evalCurve(lux) / 255f;
                                } else {
                                    float dv = HAS_DELTA ? evalDelta(lux) : DELTA_VALUE;
                                    if (dv < -50f) dv = -50f;
                                    if (dv > 255f) dv = 255f;
                                    // 基准用系统原生曲线值，不用被 mAutoBrightnessAdjustment 污染的系统输出
                                    float base = sysBaseBrightness(lux);
                                    out = base + dv / 255f;
                                }
                                if (out < 0f) out = 0f;
                                if (out > 1f) out = 1f;
                                param.setResult(out);
                                writeHit(lux, v, out);
                            } catch (Throwable t) {
                                // 任何异常一律返回系统原值，绝不抛给 system_server
                            }
                        }
                    });
                    hookedCount++;
                    XposedBridge.log(TAG + ": hooked " + target + "#" + m.getName() + "(" + pts.length + ")");
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": findClass fail " + target + " " + t);
            }
        }
        if (hookedCount == 0) XposedBridge.log(TAG + ": WARN no target method");

        writeHeartbeat(hookedCount > 0 ? ("hooked-" + hookedCount) : "hooked-nomethod");
        startWatcher();
    }

    /** 心跳：用文件落盘的方式证明 hook 真的跑过（LSPosed 自身日志不可靠） */
    private static void writeHeartbeat(String stage) {
        try {
            String s = "stage=" + stage
                    + "\ntime=" + System.currentTimeMillis()
                    + "\npid=" + android.os.Process.myPid()
                    + "\nconf=" + (confPath != null ? confPath : "?")
                    + "\nenabled=" + ENABLED
                    + "\nmode=" + (ABS ? "abs" : "delta")
                    + "\ncurve=" + HAS_CURVE
                    + "\ndelta=" + HAS_DELTA
                    + "\n";
            java.io.FileOutputStream out = new java.io.FileOutputStream(HEARTBEAT, false);
            out.write(s.getBytes("UTF-8"));
            out.close();
            try { Runtime.getRuntime().exec(new String[]{"chmod", "644", HEARTBEAT}).waitFor(); } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    /** 记录最近一次实际接管（证明 hook 真的改变了输出） */
    private static void writeHit(float lux, float in, float out) {
        try {
            long now = System.currentTimeMillis();
            if (now - lastHitTs < 1000L) return;   // 每秒最多写一次，避免狂写盘
            lastHitTs = now;
            String s = "lux=" + lux
                    + "\nin=" + in
                    + "\nout=" + out
                    + "\ntime=" + now
                    + "\n";
            java.io.FileOutputStream f = new java.io.FileOutputStream(HIT, false);
            f.write(s.getBytes("UTF-8"));
            f.close();
            try { Runtime.getRuntime().exec(new String[]{"chmod", "644", HIT}).waitFor(); } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    // ---------- 环境光 ----------
    /** 登记一个 ABC 实例（去重，上限 8 个防泄漏） */
    private static void registerAbc(Object inst) {
        if (inst == null) return;
        synchronized (ABC_ALL) {
            for (int i = 0; i < ABC_ALL.size(); i++) {
                if (ABC_ALL.get(i) == inst) return;
            }
            ABC_ALL.add(inst);
            while (ABC_ALL.size() > 8) ABC_ALL.remove(0);
        }
    }

    /**
     * 某实例的环境光是否有效。
     * 优先读 mAmbientLuxValid；字段不存在/类型不符时用 mLastObservedLuxTime 兜底，
     * 避免"读字段抛异常 → valid 恒 false → 永远跳过"这种静默失效。
     */
    private static boolean luxValidOf(Object abc) {
        if (abc == null) return false;
        try {
            return XposedHelpers.getBooleanField(abc, "mAmbientLuxValid");
        } catch (Throwable ignored) {}
        // 兜底：能读到观测时间且 lux 可读，认为有效
        try {
            Object t = XposedHelpers.getObjectField(abc, "mLastObservedLuxTime");
            if (t instanceof Number && ((Number) t).longValue() > 0L) return true;
        } catch (Throwable ignored) {}
        return false;
    }

    /** 选出当前活跃的 ABC 实例：优先 lux 有效且可读，其次第一个登记过的 */
    private static Object pickActive() {
        Object first = null;
        synchronized (ABC_ALL) {
            for (int i = 0; i < ABC_ALL.size(); i++) {
                Object o = ABC_ALL.get(i);
                if (first == null) first = o;
                if (luxValidOf(o) && readLux(o) >= 0f) return o;
            }
        }
        return first != null ? first : ABC_INST;
    }

    /** 诊断：把登记到的实例逐个写进日志，便于核对是不是抓错了 */
    private static void dbgAbcPool(String where) {
        StringBuilder sb = new StringBuilder();
        synchronized (ABC_ALL) {
            sb.append(where).append(" pool=").append(ABC_ALL.size());
            for (int i = 0; i < ABC_ALL.size(); i++) {
                Object o = ABC_ALL.get(i);
                sb.append(" [").append(i)
                  .append(" id=").append(Integer.toHexString(System.identityHashCode(o)))
                  .append(" valid=").append(luxValidOf(o))
                  .append(" lux=").append(readLux(o))
                  .append("]");
            }
        }
        Object act = pickActive();
        sb.append(" -> active=").append(act == null ? "null" : Integer.toHexString(System.identityHashCode(act)));
        dbg(sb.toString());
    }

    private static float readLux(Object abc) {
        if (abc == null) return -1f;
        String[] names = new String[]{"mAmbientLux", "mLastAmbientLux", "mAmbientLuxFiltered"};
        for (String n : names) {
            try {
                Object o = XposedHelpers.getObjectField(abc, n);
                if (o instanceof Float) return (Float) o;
                if (o instanceof Number) return ((Number) o).floatValue();
            } catch (Throwable ignored) {
            }
        }
        return -1f;
    }

    // ---------- nits <-> brightness ----------
    private static float[] tb() { return RB != null ? RB : MAP_B; }
    private static float[] tn() { return RN != null ? RN : MAP_N; }

    private static float brightToNits(float b) {
        float[] xs = tb();
        float[] ys = tn();
        int n = xs.length;
        if (b <= xs[0]) return ys[0];
        if (b >= xs[n - 1]) return ys[n - 1];
        int lo = 0, hi = n - 1;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            if (xs[mid] <= b) lo = mid; else hi = mid;
        }
        float x0 = xs[lo], x1 = xs[hi];
        if (x1 == x0) return ys[lo];
        return ys[lo] + (ys[hi] - ys[lo]) * (b - x0) / (x1 - x0);
    }

    private static float nitsToBright(float nits) {
        float[] xs = tn();
        float[] ys = tb();
        int n = xs.length;
        if (nits <= xs[0]) return ys[0];
        if (nits >= xs[n - 1]) return ys[n - 1];
        int lo = 0, hi = n - 1;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            if (xs[mid] <= nits) lo = mid; else hi = mid;
        }
        float x0 = xs[lo], x1 = xs[hi];
        if (x1 == x0) return ys[lo];
        return ys[lo] + (ys[hi] - ys[lo]) * (nits - x0) / (x1 - x0);
    }

    // ---------- PCHIP 曲线 ----------
    private static float evalCurve(float x) {
        float[] xs = XS, ys = YS, ms = MS;
        if (xs == null || ys == null || ms == null) return 0f;
        int n = xs.length;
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
        float h00 = 2 * t3 - 3 * t2 + 1;
        float h10 = t3 - 2 * t2 + t;
        float h01 = -2 * t3 + 3 * t2;
        float h11 = t3 - t2;
        return h00 * ys[lo] + h10 * h * ms[lo] + h01 * ys[hi] + h11 * h * ms[hi];
    }

    private static void buildPchip(float[] xs, float[] ys) {
        int n = xs.length;
        float[] h = new float[n - 1];
        float[] d = new float[n - 1];
        for (int i = 0; i < n - 1; i++) {
            h[i] = xs[i + 1] - xs[i];
            if (h[i] <= 0f) h[i] = 1e-3f;
            d[i] = (ys[i + 1] - ys[i]) / h[i];
        }
        float[] m = new float[n];
        if (n == 2) {
            m[0] = d[0];
            m[1] = d[0];
        } else {
            m[0] = d[0];
            m[n - 1] = d[n - 2];
            for (int i = 1; i < n - 1; i++) {
                if (d[i - 1] * d[i] <= 0f) {
                    m[i] = 0f;
                } else {
                    float w1 = 2 * h[i] + h[i - 1];
                    float w2 = h[i] + 2 * h[i - 1];
                    m[i] = (w1 + w2) / (w1 / d[i - 1] + w2 / d[i]);
                }
            }
        }
        // Fritsch-Carlson 限制，防止过冲
        for (int i = 0; i < n - 1; i++) {
            if (d[i] == 0f) {
                m[i] = 0f;
                m[i + 1] = 0f;
            } else {
                float a = m[i] / d[i];
                float b = m[i + 1] / d[i];
                float s = a * a + b * b;
                if (s > 9f) {
                    float tt = 3f / (float) Math.sqrt(s);
                    m[i] = tt * a * d[i];
                    m[i + 1] = tt * b * d[i];
                }
            }
        }
        XS = xs;
        YS = ys;
        MS = m;
        HAS_CURVE = true;
    }

    // ---------- 增量曲线 ----------
    private static float evalDelta(float x) {
        if (DMS == null || DXS == null || DYS == null || DXS.length < 2) return DELTA_VALUE;
        float[] xs = DXS, ys = DYS, ms = DMS;
        int n = xs.length;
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

    private static void buildDelta(float[] xsIn, float[] ysIn) {
        DXS = xsIn;
        DYS = ysIn;
        DMS = pchipSlopes(xsIn, ysIn);
        HAS_DELTA = DMS != null;
    }

    private static float[] pchipSlopes(float[] xs, float[] ys) {
        int n = xs.length;
        if (n < 2) return null;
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


    /**
     * 从 DisplayDeviceConfig 读真实的 lux->brightness 曲线（真机曲线，不是内置兜底表），
     * 写 /data/system/brightcurve_system.conf 供 UI 生成快照，并直接设为 SYS_*。
     *
     * 回传：成功时返回 {xs, ys}（ys 为 0~255 档位），失败返回 null。
     */
    private static float[][] exportSystemCurve() {
        try {
            Class<?> ddc = XposedHelpers.findClass("com.android.server.display.DisplayDeviceConfig", null);
            Object inst = XposedHelpers.getStaticObjectField(ddc, "mDisplayDeviceConfig");
            if (inst == null) return null;

            float[] lux = (float[]) XposedHelpers.getObjectField(inst, "mBrightnessLevelsLux");
            float[] nits = (float[]) XposedHelpers.getObjectField(inst, "mBrightnessLevelsNits");
            if (lux == null || nits == null || lux.length < 2) return null;

            // nits -> brightness 查表
            float[] mapB = (float[]) XposedHelpers.getObjectField(inst, "mBrightness");
            float[] mapN = (float[]) XposedHelpers.getObjectField(inst, "mNits");
            if (mapB == null || mapN == null) return null;

            int n = lux.length;
            float[] bb = new float[n];
            StringBuilder sb = new StringBuilder();
            sb.append("points=");
            for (int i = 0; i < n; i++) {
                if (i > 0) sb.append(',');
                float b = nitsToBrightVia(nits[i], mapN, mapB) * 255f;
                bb[i] = b;
                sb.append(fmtNum(lux[i])).append(':').append(fmtNum(b));
            }
            sb.append('\n');

            java.io.FileOutputStream out = new java.io.FileOutputStream(
                    "/data/system/brightcurve_system.conf", false);
            out.write(sb.toString().getBytes("UTF-8"));
            out.close();
            try {
                Runtime.getRuntime().exec(new String[]{"chmod", "644", "/data/system/brightcurve_system.conf"}).waitFor();
            } catch (Throwable ignored) {}
            // 真机曲线才是权威：直接明文设为 SYS_*，内置表只做后备
            float[] mm = pchipSlopes(lux, bb);
            if (mm != null) {
                SYS_X = lux.clone();
                SYS_Y = bb;
                SYS_M = mm;
                SYS_READY = true;
            }
            XposedBridge.log(TAG + ": exported system curve " + sb.toString().trim());
            return new float[][]{lux.clone(), bb};
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": export system curve fail " + t);
            return null;
        }
    }

    private static float nitsToBrightVia(float nits, float[] mapN, float[] mapB) {
        int n = mapN.length;
        if (nits <= mapN[0]) return mapB[0];
        if (nits >= mapN[n - 1]) return mapB[n - 1];
        int lo = 0, hi = n - 1;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            if (mapN[mid] <= nits) lo = mid; else hi = mid;
        }
        float x0 = mapN[lo], x1 = mapN[hi];
        if (x1 == x0) return mapB[lo];
        return mapB[lo] + (mapB[hi] - mapB[lo]) * (nits - x0) / (x1 - x0);
    }

    private static String fmtNum(float v) {
        if (Math.abs(v - Math.round(v)) < 0.005f) return String.valueOf(Math.round(v));
        return String.format(java.util.Locale.US, "%.2f", v);
    }

    // ---------- 配置 ----------
    private static void maybeReload() {
        long now = System.currentTimeMillis();
        if (now - lastStatTs < STAT_INTERVAL_MS) return;
        lastStatTs = now;
        if (reloadConfig(false)) {
            dbg("maybeReload changed confPath=" + confPath);
            // 配置真的变了：主动让 system_server 重算一次，不等环境光变化
            triggerRecompute();
        }
        // 心跳定期刷新，否则 App 侧“10 分钟内更新”会误判为未注入
        if (now - lastHbTs > HB_INTERVAL_MS) {
            lastHbTs = now;
            writeHeartbeat("alive");
        }
    }

    /**
     * 主动请求重算亮度。
     * 关键：updateAutoBrightness(boolean, boolean) 的第二个参数是 forced，
     * 传 false 时会被滞后阈值拦截（实测改了配置也不生效），必须传 true。
     */
    private static void dbg(String msg) {
        try {
            java.io.FileOutputStream o = new java.io.FileOutputStream("/data/system/brightcurve_dbg.txt", true);
            o.write((System.currentTimeMillis() + " " + msg + "\n").getBytes("UTF-8"));
            o.close();
        } catch (Throwable ignored) {}
    }

    private static float getF(Object o, String f) {
        try {
            Object v = XposedHelpers.getObjectField(o, f);
            return (v instanceof Float) ? (Float) v : Float.NaN;
        } catch (Throwable t) { return Float.NaN; }
    }

    private static void triggerRecompute() {
        Object abc = pickActive();
        if (abc == null) { dbg("recompute: abc=null"); return; }
        // 9.7：用 luxValidOf 而非裸 getBooleanField，并记录实例池，防止抓错实例后静默失效
        boolean valid = luxValidOf(abc);
        float lux = readLux(abc);
        dbgAbcPool("recompute");
        dbg("recompute start valid=" + valid + " lux=" + lux + " mScreenAuto=" + getF(abc, "mScreenAutoBrightness"));
        // 先让系统自己重算一次（能兼固走系统流程）
        try {
            XposedHelpers.callMethod(abc, "updateAutoBrightness", true, true);
            dbg("updateAutoBrightness ok mScreenAuto=" + getF(abc, "mScreenAutoBrightness"));
        } catch (Throwable t) { dbg("updateAutoBrightness fail " + t); }
        // 关键：强制写 mScreenAutoBrightness 并下发。
        // updateAutoBrightness 在 mAmbientLuxValid=false 时会直接 return，
        // 也会被暗变/亮变阈值拦住，所以必须自己写字段。
        if (valid && lux >= 0f) {
            try {
                float out;
                if (ABS) {
                    out = evalCurve(lux) / 255f;
                } else {
                    float dv = HAS_DELTA ? evalDelta(lux) : DELTA_VALUE;
                    if (dv < -50f) dv = -50f;
                    if (dv > 255f) dv = 255f;
                    out = sysBaseBrightness(lux) + dv / 255f;
                }
                if (out < 0f) out = 0f;
                if (out > 1f) out = 1f;
                XposedHelpers.setFloatField(abc, "mScreenAutoBrightness", out);
                dbg("force set mScreenAutoBrightness=" + out);
                Object cb = XposedHelpers.getObjectField(abc, "mCallbacks");
                if (cb != null) {
                    XposedHelpers.callMethod(cb, "updateBrightness");
                    dbg("cb.updateBrightness ok");
                } else dbg("cb=null");
            } catch (Throwable t) { dbg("force path fail " + t); }
        } else {
            dbg("force path skipped: valid=" + valid + " lux=" + lux);
        }
    }

    /** 守护线程：每秒 stat 配置 mtime，变化就主动重算（不能依赖被 hook 方法被调用） */
    private static boolean WATCH_STARTED = false;

    private static void startWatcher() {
        if (WATCH_STARTED) return;
        WATCH_STARTED = true;
        Thread t = new Thread(new Runnable() {
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(1000L);
                        Object abc = pickActive();
                        if (abc == null) {
                            // 拿不到实例时也要报活，否则外部无从判断 hook 是死了还是在等
                            long n0 = System.currentTimeMillis();
                            if (n0 - lastHbTs > HB_INTERVAL_MS) {
                                lastHbTs = n0;
                                writeHeartbeat("wait-abc");
                            }
                            continue;
                        }
                        if (!SYS_READY) {
                            // 优先级：DisplayDeviceConfig 真机曲线 > 反射 mapper 默认配置 > 内置表
                            if (exportSystemCurve() == null) loadSysCurve(abc);
                        }
                        boolean changed = reloadConfig(false);
                        if (changed) {
                            dbg("watch reload changed confPath=" + confPath + " mtime=" + confMtime + " delta=" + HAS_DELTA + " curve=" + HAS_CURVE + " mode=" + (ABS?"abs":"delta"));
                            triggerRecompute();
                        }
                        long now = System.currentTimeMillis();
                        if (now - lastHbTs > HB_INTERVAL_MS) {
                            lastHbTs = now;
                            writeHeartbeat("alive");
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }, "BrightFixWatch");
        t.setDaemon(true);
        t.start();
        XposedBridge.log(TAG + ": watcher started");
    }

    /** 系统原生曲线在 lux 处的亮度（0~1），不含用户调整量 */
    private static float sysBaseBrightness(float lux) {
        float[] xs = SYS_X, ys = SYS_Y, ms = SYS_M;
        if (xs == null || ys == null || ms == null || xs.length < 2) {
            // 反射拿不到时用内置原生表兜底，保证偏移模式基数不被系统学习量污染
            int n0 = NATIVE_LUX.length;
            if (lux <= NATIVE_LUX[n0 - 1]) {
                for (int i = 0; i < n0 - 1; i++) {
                    if (lux <= NATIVE_LUX[i + 1]) {
                        float t = (lux - NATIVE_LUX[i]) / Math.max(1e-3f, NATIVE_LUX[i + 1] - NATIVE_LUX[i]);
                        float b = NATIVE_BRI[i] + (NATIVE_BRI[i + 1] - NATIVE_BRI[i]) * t;
                        return Math.max(0f, Math.min(1f, b / 255f));
                    }
                }
            }
            return 1f;
        }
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
        float val = (2 * t3 - 3 * t2 + 1) * ys[lo]
                + (t3 - 2 * t2 + t) * h * ms[lo]
                + (-2 * t3 + 3 * t2) * ys[hi]
                + (t3 - t2) * h * ms[hi];
        if (val < 0f) val = 0f;
        if (val > 1f) val = 1f;
        return val;
    }

    /** 读系统默认亮度配置曲线（nits 域），再用 convertToFloatScale 转成 0~1 亮度 */
    private static void loadSysCurve(Object abc) {
        try {
            Object mapper = XposedHelpers.getObjectField(abc, "mCurrentBrightnessMapper");
            if (mapper == null) return;
            Object def = XposedHelpers.callMethod(mapper, "getDefaultConfig");
            if (def == null) return;
            Object cvObj = XposedHelpers.callMethod(def, "getCurve");
            if (!(cvObj instanceof float[])) return;
            float[] curve = (float[]) cvObj;
            if (curve.length < 4) return;
            int n = curve.length / 2;
            float[] xs = new float[n];
            float[] ys = new float[n];
            for (int i = 0; i < n; i++) {
                xs[i] = curve[i * 2];
                float nits = curve[i * 2 + 1];
                float b = -1f;
                try {
                    Object o = XposedHelpers.callMethod(mapper, "convertToFloatScale", nits);
                    if (o instanceof Float) b = (Float) o;
                } catch (Throwable ignored) {}
                ys[i] = (b >= 0f) ? b : (nits / 549.2f);
            }
            float[] ms = pchipSlopes(xs, ys);
            if (ms == null) return;
            SYS_X = xs;
            SYS_Y = ys;
            SYS_M = ms;
            SYS_READY = true;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < n; i++) {
                if (i > 0) sb.append(',');
                sb.append(fmtNum(xs[i])).append(':').append(fmtNum(ys[i] * 255f));
            }
            XposedBridge.log(TAG + ": sysCurve " + sb);
            try {
                java.io.FileOutputStream out = new java.io.FileOutputStream(
                        "/data/system/brightcurve_system.conf", false);
                out.write(("points=" + sb + "\n").getBytes("UTF-8"));
                out.close();
                Runtime.getRuntime().exec(new String[]{"chmod", "644", "/data/system/brightcurve_system.conf"}).waitFor();
            } catch (Throwable ignored) {}
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": loadSysCurve fail " + t);
        }
    }

    private static boolean reloadConfig(boolean force) {
        // 候选：preview（UI 拖动预览）与已保存 conf（保存应用）。
        // 旧逻辑“preview 存在就无条件优先”有致命问题：preview 残留会让已保存的 conf 永久不生效
        // （实测：点保存后屏幕不变）。改为取 mtime 最新的那个。
        File pick = null;
        long bestMt = Long.MIN_VALUE;
        File[] cands = new File[]{
                new File(PREVIEW),
                new File(CONF_MAIN)
        };
        for (File f : cands) {
            try {
                if (f.exists() && f.canRead() && f.length() > 0) {
                    long mt = f.lastModified();
                    if (mt > bestMt) { bestMt = mt; pick = f; }
                }
            } catch (Throwable ignored) {}
        }
        if (pick == null) {
            for (String p : CONFS) {
                File f = new File(p);
                if (f.exists() && f.canRead()) { pick = f; bestMt = f.lastModified(); break; }
            }
        }
        if (pick == null) {
            if (force) XposedBridge.log(TAG + ": no config readable, disabled");
            return false;
        }
        try {
            if (!force && pick.getPath().equals(confPath) && bestMt == confMtime) return false;
        } catch (Throwable ignored) {}
        confPath = pick.getPath();
        confMtime = bestMt;
        parseConf(pick);
        return true;
    }

    private static void parseConf(File f) {
        boolean enabled = false;
        boolean abs = true;
        ArrayList<Float> xs = new ArrayList<Float>();
        ArrayList<Float> ys = new ArrayList<Float>();
        ArrayList<Float> dxs = new ArrayList<Float>();
        ArrayList<Float> dys = new ArrayList<Float>();
        try {
            BufferedReader br = new BufferedReader(new FileReader(f));
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim().toLowerCase();
                String val = line.substring(eq + 1).trim();
                if ("enabled".equals(k)) {
                    enabled = !("0".equals(val) || "false".equalsIgnoreCase(val));
                } else if ("delta_value".equals(k)) {
                    try { DELTA_VALUE = Float.parseFloat(val); } catch (Throwable ignored) {}
                } else if ("mode".equals(k)) {
                    abs = !"delta".equalsIgnoreCase(val);
                } else if ("delta_points".equals(k)) {
                    String[] arr = val.split(",");
                    for (String s : arr) {
                        s = s.trim();
                        if (s.isEmpty()) continue;
                        int c = s.indexOf(':');
                        if (c <= 0) continue;
                        try {
                            dxs.add(Float.parseFloat(s.substring(0, c).trim()));
                            dys.add(Float.parseFloat(s.substring(c + 1).trim()));
                        } catch (Throwable ignored) {
                        }
                    }
                } else if ("points".equals(k)) {
                    String[] arr = val.split(",");
                    for (String s : arr) {
                        s = s.trim();
                        if (s.isEmpty()) continue;
                        int c = s.indexOf(':');
                        if (c <= 0) continue;
                        try {
                            float x = Float.parseFloat(s.substring(0, c).trim());
                            float y = Float.parseFloat(s.substring(c + 1).trim());
                            xs.add(x);
                            ys.add(y);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
            br.close();
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": parse fail " + t);
            return;
        }

        // 排序 + 去重
        int n = xs.size();
        Integer[] idx = new Integer[n];
        for (int i = 0; i < n; i++) idx[i] = i;
        final ArrayList<Float> fx = xs, fy = ys;
        java.util.Arrays.sort(idx, new java.util.Comparator<Integer>() {
            public int compare(Integer a, Integer b) {
                return Float.compare(fx.get(a), fx.get(b));
            }
        });
        ArrayList<Float> tx = new ArrayList<Float>();
        ArrayList<Float> ty = new ArrayList<Float>();
        for (int i = 0; i < n; i++) {
            float x = fx.get(idx[i]);
            float y = fy.get(idx[i]);
            if (!tx.isEmpty() && Math.abs(tx.get(tx.size() - 1) - x) < 1e-4f) {
                ty.set(ty.size() - 1, y);
            } else {
                tx.add(x);
                ty.add(y);
            }
        }
        if (tx.size() < 2) {
            ENABLED = false;
            XposedBridge.log(TAG + ": points<2, disabled");
            return;
        }
        float[] a = new float[tx.size()];
        float[] b = new float[ty.size()];
        for (int i = 0; i < a.length; i++) {
            a[i] = tx.get(i);
            b[i] = ty.get(i);
        }
        buildPchip(a, b);

        // 增量曲线
        int dn = dxs.size();
        if (dn >= 2) {
            Integer[] didx = new Integer[dn];
            for (int i = 0; i < dn; i++) didx[i] = i;
            final ArrayList<Float> fdx = dxs, fdy = dys;
            java.util.Arrays.sort(didx, new java.util.Comparator<Integer>() {
                public int compare(Integer x, Integer y) {
                    return Float.compare(fdx.get(x), fdx.get(y));
                }
            });
            float[] da = new float[dn];
            float[] db = new float[dn];
            for (int i = 0; i < dn; i++) { da[i] = fdx.get(didx[i]); db[i] = fdy.get(didx[i]); }
            buildDelta(da, db);
        } else {
            HAS_DELTA = false;
        }

        ABS = abs;
        ENABLED = enabled;
        XposedBridge.log(TAG + ": reload ok path=" + f.getPath() + " enabled=" + enabled
                + " mode=" + (abs ? "abs" : "delta") + " points=" + a.length);
    }
}
