package com.operit.lspfix.brightness;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;

import com.operit.lspfix.brightness.auto.AutoEngine;
import com.operit.lspfix.brightness.auto.AutoRuntime;
import com.operit.lspfix.brightness.auto.AutoState;
import com.operit.lspfix.brightness.auto.Rule;
import com.operit.lspfix.brightness.auto.RuleStore;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 自动亮度曲线接管：lux -> nits 多点曲线（PCHIP 平滑），支持 abs / delta 两种模式。
 * 配置文件（纯文本，首个可读即生效）：
 *   /data/system/brightness.conf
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

    private static final String PREVIEW = "/data/system/brightness_preview.conf";

    /**
     * 配置查找顺序：新名优先，旧名当兜底。
     * 旧名是为「升级后 App 还没来得及跑迁移」这一小段窗口准备的，
     * 迁移完成后旧文件会被删掉，这几项自然失效，不留长期垃圾。
     */
    private static final String[] CONFS = new String[]{
            "/data/system/brightness.conf",
            "/data/system/brightcurve.conf",          // 旧名兜底，迁移后消失
            "/data/local/tmp/brightcurve.conf",       // 历史手工调试路径
            "/data/adb/lspfix/brightcurve.conf"       // 历史 Magisk 路径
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

    /** 自动化规则引擎。每轮 watcher 驱动一次 */
    private static final AutoEngine AUTO = new AutoEngine();
    /** 上一轮规则是否命中过（用于判定需要重算） */
    private static volatile boolean AUTO_APPLIED_LAST = false;


    private static final String HEARTBEAT = "/data/system/brightness_hook.txt";
    private static final String HIT = "/data/system/brightness_hit.txt";
    private static final String CONF_MAIN = "/data/system/brightness.conf";
    /** 方案槽目录，由界面导出 slotN.conf */
    private static final String SLOT_DIR = "/data/system/brightness_slots";
    /** 旧槽目录，仅作兼容兜底；迁移后即空 */
    private static final String SLOT_DIR_OLD = "/data/system/brightcurve_slots";
    /** 上一个已载入的方案槽，-1 表示当前用的是主方案 */
    private static volatile int lastSlot = -1;
    private static volatile long lastHitTs = 0L;

    // ---- 学习模式（独立模式）：不控曲线，只在用户手动调亮度时记样本并即时按样本偏移输出 ----
    private static final String LEARN_CONF = "/data/system/brightness_learn.conf";
    private static final String LEARN_CSV = "/data/system/brightness_learn.csv";
    private static volatile boolean LEARN_ON = false;
    private static volatile boolean LEARN_PAUSED = false;
    private static volatile long learnConfMtime = Long.MIN_VALUE;
    private static final java.util.ArrayList<float[]> LEARN_SAMPLES = new java.util.ArrayList<float[]>();
    private static volatile float lastOut255 = -1f;
    private static volatile long lastLearnWrite = 0L;
    private static volatile float learnPendTgt = -1f;
    private static volatile long learnPendSince = 0L;
    private static volatile float learnLastAdj = 0f;
    private static volatile boolean learnAdjInit = false;
    private static volatile float learnPendAdj = Float.NaN;
    private static volatile long learnPendAdjSince = 0L;
    private static volatile boolean learnPendChanged = false;
    private static volatile float learnPreview255 = -1f;
    private static volatile float learnLastSb = -1f;
    private static volatile float watchAdjLast = 0f;
    private static volatile boolean watchAdjInit = false;
    private static volatile int learnAppMiss = 0;
    private static volatile long learnAppCheckTs = 0L;

    // ---- 学习模式 v2（9.13）：自主动态学习并控亮度 ----
    private static final String LEARN_ROUTE = "/data/system/brightness_learn_route.conf";
    private static final String LEARN_SNAPSHOT = "/data/system/brightness_snapshot.conf";
    private static final String LEARN_STATE = "/data/system/brightness_learn_state.txt";
    private static volatile long learnRouteMt = Long.MIN_VALUE;
    private static volatile float[] ROUTE_LOW = null, ROUTE_HIGH = null;
    private static volatile long learnSnapMt = Long.MIN_VALUE;
    private static volatile float[] SNAP_X = null, SNAP_Y = null, SNAP_M = null;
    private static final java.util.ArrayList<String> LEARN_APPS = new java.util.ArrayList<String>();
    private static volatile long learnDragTs = 0L;          // 最近一次用户拖 adj 的时间
    private static volatile boolean learnTakeoverPending = false; // 拖动结束后等待接管
    private static volatile float learnLastSbSeen = -1f;    // 上一轮屏幕亮度（当"拖前亮度"快照）
    private static volatile float learnDragPrevSb = -1f;    // 本次拖动的拖前亮度
    private static volatile long learnQuietSince = 0L;      // 安静开始（可记满意样本）的时间
    private static volatile int learnEvalMin = -1;         // 上次重算的分钟键
    private static volatile float learnEvalLux = -1f;      // 上次重算的 lux
    private static volatile long learnStateWrTs = 0L;
    private static final long LEARN_SAT_MS = 30L * 60L * 1000L;
    private static final double LEARN_HALF_LIFE_DAYS = 14.0;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!"android".equals(lpparam.packageName)) return;
        if (hooked) return;
        hooked = true;

        writeHeartbeat("loadPackage");
        reloadConfig(true);

        final String cn = "com.android.server.display.AutomaticBrightnessController";
        int hookedCount = 0;
        // 跨 ROM / 跨版本候选列表：哪个存在挂哪个，新版本类名变化时在这里追加
        String[] hookTargets = new String[]{
                cn,
                "com.android.server.display.brightness.strategy.AutomaticBrightnessStrategy",
                "com.android.server.display.BrightnessMappingStrategy",
                "com.android.server.display.brightness.BrightnessMapper"};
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
                                    Object inst2 = ABC_INST != null ? ABC_INST : param.thisObject;
                                    if (exportSystemCurve(inst2) == null) loadSysCurve(inst2);
                                }
                                maybeReload();
                                ensureLearnLoaded();
                                if (LEARN_ON) {
                                    // 学习模式 v2：完全替代系统自动亮度输出（拖动保护期内不接管）
                                    try {
                                        float lux0 = readLux(param.thisObject);
                                        if (lux0 >= 0f) lastLuxLogged = lux0;
                                        Object aobj = pickActive();
                                        if (aobj == null) aobj = param.thisObject;
                                        float outL = learnOutNow(aobj, System.currentTimeMillis());
                                        if (!Float.isNaN(outL)) param.setResult(clamp01(outL / 255f));
                                    } catch (Throwable ignored) {}
                                    return;
                                }
                                if (!ENABLED || !HAS_CURVE) return;
                                // 规则层可能要求暂停模块或交还原生亮度，这两种都不覆盖系统值
                                AutoRuntime AR = AutoRuntime.I;
                                if (AR.disabled || !AR.intervene) return;
                                Object r = param.getResult();
                                if (!(r instanceof Float)) return;
                                float v = (Float) r;
                                // NaN 表示“系统无有效值”，此时强行接管会让屏幕全黑（Display Brightness=-1.0）。
                                // 只覆盖有效值：0~1 之间（含 1.0，修掉之前满格不接管的死锁）。
                                if (Float.isNaN(v)) return;
                                float lux = readLux(param.thisObject);
                                if (lux < 0f) return;
                                float out;
                                // 规则可以强行指定模式，优先于配置文件
                                boolean useAbs = ABS;
                                if (AR.modeOverride() == 1) useAbs = false;
                                else if (AR.modeOverride() == 0) useAbs = true;
                                if (useAbs) {
                                    out = evalCurve(lux) / 255f;
                                } else {
                                    // 偏移必须基于真机曲线，拿不到就放弃本次接管（保持系统值）
                                    if (!offsetUsable()) {
                                        return;
                                    }
                                    float dv = HAS_DELTA ? evalDelta(lux) : DELTA_VALUE;
                                    if (dv < -50f) dv = -50f;
                                    if (dv > 255f) dv = 255f;
                                    // 基准用系统原生曲线值，不用被 mAutoBrightnessAdjustment 污染的系统输出
                                    float base = sysBaseBrightness(lux);
                                    out = base + dv / 255f;
                                }
                                if (out < 0f) out = 0f;
                                if (out > 1f) out = 1f;
                                // 规则加工：固定亮度 / 叠加偏移 / 夹上下限。
                                // 这一层必须与触发重算那条路径保持一致，
                                // 否则系统每次自适应重算都会把规则值覆盖掉。
                                float shaped = AR.shape(out * 255f);
                                out = shaped / 255f;
                                // 用户拖系统亮度滑块（screen_auto_brightness_adj）：叠加到输出上，滑块才有效
                                out = applyAdj01(out, readAdj());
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
        if (hookedCount == 0) {
            XposedBridge.log(TAG + ": WARN no target method");
            // 诊断辅助：把 display 包里实际存在的类 dump 到 dbg，远程报障一眼定位新类名
            StringBuilder found = new StringBuilder("no-target found-classes:");
            String[] probes = {
                    "com.android.server.display.AutomaticBrightnessController",
                    "com.android.server.display.BrightnessMappingStrategy",
                    "com.android.server.display.brightness.BrightnessMapper",
                    "com.android.server.display.brightness.strategy.AutomaticBrightnessStrategy",
                    "com.android.server.display.DisplayPowerController",
                    "com.android.server.display.DisplayPowerController2"};
            for (String probe : probes) {
                try { XposedHelpers.findClass(probe, lpparam.classLoader); found.append(' ').append(probe); }
                catch (Throwable absent) { found.append(" !").append(probe.substring(probe.lastIndexOf('.') + 1)); }
            }
            dbg(found.toString());
        }

        writeHeartbeat(hookedCount > 0 ? ("hooked-" + hookedCount) : "hooked-nomethod");
        startWatcher();
    }

    // ---------- 学习模式 ----------
    static void ensureLearnLoaded() {
        try {
            long mt = lastMtimeOf(LEARN_CONF);
            if (mt != learnConfMtime) {
                learnConfMtime = mt;
                boolean on = false;
                boolean paused = false;
                String t = readAllText(LEARN_CONF);
                if (t != null) {
                    for (String line : t.split("\n")) {
                        line = line.trim();
                        if (line.startsWith("enabled=")) {
                            String v = line.substring(8).trim();
                            on = !("0".equals(v) || "false".equalsIgnoreCase(v));
                        } else if (line.startsWith("paused=")) {
                            String v = line.substring(7).trim();
                            paused = ("1".equals(v) || "true".equalsIgnoreCase(v));
                        }
                    }
                }
                LEARN_PAUSED = paused;
                if (on != LEARN_ON) {
                    LEARN_ON = on;
                    dbg("learn mode " + (on ? "ON" : "OFF"));
                }
                if (on) {
                    loadLearnSamples();   // 每次开关/初始化都重读样本（文件不在则清空）
                    ensureLearnAuxLoaded();
                    learnPreview255 = -1f;
                    learnPendChanged = false;
                    learnPendAdj = Float.NaN;
                    learnAdjInit = false;
                    learnLastSbSeen = -1f;
                    learnDragPrevSb = -1f;
                    learnQuietSince = System.currentTimeMillis();
                    learnEvalMin = -1;
                    learnEvalLux = -1f;
                    learnDragTs = 0L;
                    learnTakeoverPending = false;
                }
            }
        } catch (Throwable ignored) {}
    }

    private static String readAllText(String path) {
        try {
            java.io.File f = new java.io.File(path);
            if (!f.exists() || f.length() <= 0) return null;
            long len = Math.min(f.length(), 512 * 1024L);
            byte[] b = new byte[(int) len];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            in.close();
            return new String(b, 0, off, "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 新格式：ts,lux,prev,tgt,app,kind   （kind: m=手动 / s=满意样本）
     * 旧格式：ts,lux,base,tgt[,app]      （旧样本保留参与：prev 缺失，kind=m）
     * 样本数组：{ts(秒), lux, prev, tgt, kind(0手动/1满意)}，app 存平行列表。
     * 只保留 30 天内、最多 500 条。
     */
    private static void loadLearnSamples() {
        try {
            LEARN_SAMPLES.clear();
            LEARN_APPS.clear();
            String t = readAllText(LEARN_CSV);
            if (t == null) { dbg("learn samples loaded 0 (no file)"); return; }
            double nowSec = System.currentTimeMillis() / 1000.0;
            for (String line : t.split("\n")) {
                String[] p = line.trim().split(",");
                if (p.length < 4) continue;
                try {
                    float t0 = Float.parseFloat(p[0]);
                    if (t0 > 1e11f) t0 = t0 / 1000f;   // 老格式是毫秒，统一成秒
                    if (nowSec - t0 > 30.0 * 86400.0) continue;   // 30 天外丢弃
                    float lux = Float.parseFloat(p[1]);
                    if (p.length >= 6) {
                        String k = p[5].trim();
                        int kind = ("s".equalsIgnoreCase(k) || "sat".equalsIgnoreCase(k)) ? 1 : 0;
                        LEARN_SAMPLES.add(new float[]{t0, lux,
                                Float.parseFloat(p[2]), Float.parseFloat(p[3]), kind});
                        LEARN_APPS.add(p.length > 4 ? p[4].trim() : "");
                    } else {
                        // 旧格式：第 3 列是保存曲线值（不用），prev 未知
                        LEARN_SAMPLES.add(new float[]{t0, lux, -1f,
                                Float.parseFloat(p[3]), 0});
                        LEARN_APPS.add(p.length > 4 ? p[4].trim() : "");
                    }
                } catch (Throwable ignored) {}
            }
            if (LEARN_SAMPLES.size() > 500) {
                while (LEARN_SAMPLES.size() > 500) { LEARN_SAMPLES.remove(0); LEARN_APPS.remove(0); }
            }
            dbg("learn samples loaded " + LEARN_SAMPLES.size());
        } catch (Throwable ignored) {}
    }

    private static String learnAppOf(int i) {
        return (i >= 0 && i < LEARN_APPS.size()) ? LEARN_APPS.get(i) : "";
    }

    /** 读两条路线锚线（每小时暗/亮平均 lux，App 从 samples.csv 算好写来）和首启快照曲线 */
    private static void ensureLearnAuxLoaded() {
        try {
            long m = lastMtimeOf(LEARN_ROUTE);
            if (m != learnRouteMt) {
                learnRouteMt = m;
                float[] lo = new float[24], hi = new float[24];
                for (int i = 0; i < 24; i++) { lo[i] = Float.NaN; hi[i] = Float.NaN; }
                String t = readAllText(LEARN_ROUTE);
                if (t != null) {
                    for (String line : t.split("\n")) {
                        String l = line.trim();
                        if (l.length() == 0 || l.startsWith("#")) continue;
                        String[] p = l.split(",");
                        if (p.length < 3) continue;
                        try {
                            int h = Integer.parseInt(p[0].trim());
                            if (h < 0 || h > 23) continue;
                            float a = Float.parseFloat(p[1].trim());
                            float b = Float.parseFloat(p[2].trim());
                            if (a > 0f) lo[h] = a;
                            if (b > 0f) hi[h] = b;
                        } catch (Throwable ignored) {}
                    }
                }
                ROUTE_LOW = lo; ROUTE_HIGH = hi;
                dbg("learn routes loaded mt=" + m);
            }
            long m2 = lastMtimeOf(LEARN_SNAPSHOT);
            if (m2 != learnSnapMt) {
                learnSnapMt = m2;
                float[] sx = null, sy = null;
                String t = readAllText(LEARN_SNAPSHOT);
                if (t != null) {
                    for (String line : t.split("\n")) {
                        String l = line.trim();
                        if (!l.startsWith("points=")) continue;
                        String[] arr = l.substring(7).split(",");
                        java.util.ArrayList<Float> alx = new java.util.ArrayList<Float>();
                        java.util.ArrayList<Float> aly = new java.util.ArrayList<Float>();
                        for (int i = 0; i < arr.length; i++) {
                            String[] kv = arr[i].split(":");
                            if (kv.length < 2) continue;
                            try {
                                alx.add(Float.parseFloat(kv[0].trim()));
                                aly.add(Float.parseFloat(kv[1].trim()));
                            } catch (Throwable ignored) {}
                        }
                        int n = alx.size();
                        if (n >= 2) {
                            sx = new float[n]; sy = new float[n];
                            for (int i = 0; i < n; i++) { sx[i] = alx.get(i); sy[i] = aly.get(i); }
                        }
                        break;
                    }
                }
                if (sx != null) {
                    SNAP_X = sx; SNAP_Y = sy; SNAP_M = pchipSlopes(sx, sy);
                    dbg("learn snapshot loaded n=" + sx.length);
                } else {
                    SNAP_X = null; SNAP_Y = null; SNAP_M = null;
                }
            }
        } catch (Throwable ignored) {}
    }

    private static float hourFloatOf(long ms) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(ms);
        return c.get(java.util.Calendar.HOUR_OF_DAY)
                + c.get(java.util.Calendar.MINUTE) / 60f
                + c.get(java.util.Calendar.SECOND) / 3600f;
    }

    private static int dowOf(long ms) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(ms);
        return c.get(java.util.Calendar.DAY_OF_WEEK);
    }

    /** 按该小时的两条 lux 锚线判定路线：0=暗簇 1=亮簇 -1=该小时无锚线（不分路线） */
    private static int routeOf(float hour, float lux) {
        float[] lo = ROUTE_LOW, hi = ROUTE_HIGH;
        if (lo == null || hi == null || lux <= 0f) return -1;
        int h = (int) Math.floor(hour);
        if (h < 0) h = 0;
        if (h > 23) h = 23;
        float L = lo[h], H = hi[h];
        boolean hasL = L > 0f && !Float.isNaN(L);
        boolean hasH = H > 0f && !Float.isNaN(H);
        if (!hasL && !hasH) return -1;
        double lg = Math.log10(lux);
        double dl = hasL ? Math.abs(lg - Math.log10(L)) : 1e9;
        double dh = hasH ? Math.abs(lg - Math.log10(H)) : 1e9;
        return dl <= dh ? 0 : 1;
    }

    /** 学习模式的兜底基线：首启快照曲线（0~255）；没有快照时退系统原生曲线 → 保存曲线 */
    private static float snapCurve255(float lux) {
        float v;
        if (SNAP_X != null && SNAP_Y != null && SNAP_M != null && SNAP_X.length >= 2) {
            v = evalCurveArr(SNAP_X, SNAP_Y, SNAP_M, lux);
        } else if (SYS_X != null && SYS_Y != null && SYS_M != null && SYS_X.length >= 2) {
            v = evalCurveArr(SYS_X, SYS_Y, SYS_M, lux) * 255f;
        } else {
            v = savedCurve255(lux);
        }
        return clamp0255(v);
    }

    private static float clamp01(float v) { return v < 0f ? 0f : (v > 1f ? 1f : v); }
    private static float clamp0255(float v) { return v < 0f ? 0f : (v > 255f ? 255f : v); }

    /** 保存曲线在当前 lux 处的亮度值（0~255） */
    private static float savedCurve255(float lux) {
        float v;
        if (ABS) {
            v = evalCurve(lux);
        } else {
            float base = sysBaseBrightness(lux);
            if (base < 0f) { v = evalCurve(lux); }
            else {
                float dv = HAS_DELTA ? evalDelta(lux) : DELTA_VALUE;
                v = base * 255f + dv;
            }
        }
        return clamp0255(v);
    }

    /** App 进程是否存活（cmdline 匹配）。学习模式依赖 App 开关，App 被杀后应自动退出 */
    private static boolean appProcessAlive() {
        try {
            java.io.File d = new java.io.File("/proc");
            java.io.File[] ps = d.listFiles();
            if (ps == null) return true;
            for (int i = 0; i < ps.length; i++) {
                String nm = ps[i].getName();
                if (nm.length() == 0 || nm.charAt(0) < '0' || nm.charAt(0) > '9') continue;
                String cl = readSmallText("/proc/" + nm + "/cmdline");
                if (cl != null && cl.contains("com.operit.lspfix.brightness")) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static volatile long learnAppAliveTs = 0L;

    private static boolean isScreenOn() {
        try {
            Object at = XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.app.ActivityThread", null),
                    "currentActivityThread");
            Object ctx = XposedHelpers.callMethod(at, "getSystemContext");
            Object pm = XposedHelpers.callMethod(ctx, "getSystemService", "power");
            Object r = XposedHelpers.callMethod(pm, "isInteractive");
            if (r instanceof Boolean) return (Boolean) r;
        } catch (Throwable ignored) {}
        return true;
    }

    private static String fgPkg() {
        return AutoRuntime.FG_PKG == null ? "" : AutoRuntime.FG_PKG;
    }

    /** 记一条样本：sat=false 手动 / true 满意样本 */
    private static void recordLearnSample(long nowMs, float lux, float prev, float tgt, String app, boolean sat) {
        if (app == null) app = "";
        float[] smp = new float[]{nowMs / 1000f, lux, prev, tgt, sat ? 1f : 0f};
        LEARN_SAMPLES.add(smp);
        LEARN_APPS.add(app);
        while (LEARN_SAMPLES.size() > 500) { LEARN_SAMPLES.remove(0); LEARN_APPS.remove(0); }
        appendLearnSample(nowMs, lux, prev, tgt, app, sat);
        dbg("learn sample " + (sat ? "SAT" : "MAN") + " lux=" + fmtNum(lux)
                + " prev=" + fmtNum(prev) + " tgt=" + fmtNum(tgt) + " app=" + app);
    }

    /**
     * 学习模式 v2（9.13）采样：
     *  - 手动样本：拖系统亮度条（adj 变）→ 稳定 4 秒 → 记 (ts,lux,拖前亮度,拖后亮度,app,m)；8 秒限一条；
     *  - 满意样本：30 分钟无新拖动/无新样本 → 记当前亮度为满意样本（权重 ×0.5，kind=s）；
     *  - 只在亮屏 + 自动亮度开时记录；暂停只停记录（输出由 triggerRecompute 继续按已学模型算）。
     */
    private static void learnTick() {
        try {
            if (!LEARN_ON) {
                learnPendTgt = -1f; learnLastSb = -1f;
                learnPendAdj = Float.NaN; learnAdjInit = false;
                learnPendChanged = false;
                learnLastSbSeen = -1f;
                learnQuietSince = 0L;
                return;
            }
            int bm = readBrightnessMode();
            if (bm != 1) {
                learnPendAdj = Float.NaN; learnPendChanged = false;
                learnAdjInit = false; learnPendTgt = -1f;
                learnLastSbSeen = -1f;
                learnQuietSince = 0L;
                return;
            }
            float sbNow = currentBrightness();
            float adj = readAdj();
            if (!learnAdjInit) {
                learnAdjInit = true; learnLastAdj = adj; learnPendAdj = adj;
                learnPendChanged = false;
                learnLastSbSeen = sbNow;
                learnQuietSince = System.currentTimeMillis();
                return;
            }
            long now = System.currentTimeMillis();
            if (Math.abs(adj - learnLastAdj) > 0.002f) {
                boolean wasPend = learnPendChanged;
                learnLastAdj = adj;
                learnPendAdj = adj;
                learnPendAdjSince = now;
                learnPendChanged = true;
                if (!wasPend) {
                    // 一次连续拖动只记"首次变化前"的屏幕亮度作拖前值，避免后面被中途值覆盖
                    learnDragPrevSb = learnLastSbSeen >= 0f ? learnLastSbSeen : sbNow;
                }
                learnDragTs = now;
                learnTakeoverPending = true;
                learnLastSbSeen = sbNow;
                learnQuietSince = now;
                return;
            }
            if (LEARN_PAUSED) {
                learnLastSbSeen = sbNow;
                learnQuietSince = now;      // 暂停期间不算满意时长
                learnPendChanged = false;
                learnPendAdj = Float.NaN;
                return;
            }
            if (learnPendChanged) {
                if (Math.abs(adj - learnPendAdj) > 0.002f) {
                    learnPendAdj = adj; learnPendAdjSince = now;
                } else if (now - learnPendAdjSince >= 4000L && now - lastLearnWrite >= 8000L) {
                    Object abc = pickActive();
                    float lux = abc != null ? readLux(abc) : -1f;
                    if (lux < 0f) lux = lastLuxLogged;
                    if (lux > 0f && sbNow >= 0f && isScreenOn()) {
                        float prev = learnDragPrevSb >= 0f ? learnDragPrevSb : sbNow;
                        recordLearnSample(now, lux, clamp0255(prev), clamp0255(sbNow), fgPkg(), false);
                        lastLearnWrite = now;
                        learnQuietSince = now;
                    }
                    learnPendChanged = false;
                    learnPendAdj = Float.NaN;
                    triggerRecompute();   // 用刚记的样本重算并接管
                }
            }
            // 满意样本：30 分钟没有新拖动、没有被记样本
            if (learnQuietSince > 0L && now - learnQuietSince >= LEARN_SAT_MS && isScreenOn()) {
                Object abc = pickActive();
                float lux = abc != null ? readLux(abc) : -1f;
                if (lux < 0f) lux = lastLuxLogged;
                if (lux > 0f && sbNow >= 0f) {
                    recordLearnSample(now, lux, clamp0255(sbNow), clamp0255(sbNow), fgPkg(), true);
                    lastLearnWrite = now;
                }
                learnQuietSince = now;
            }
            learnLastSbSeen = sbNow;
        } catch (Throwable ignored) {}
        return;
    }

    private static volatile float lastLuxLogged = -1f;

    private static void appendLearnSample(long ts, float lux, float prev, float tgt, String app, boolean sat) {
        try {
            if (app == null) app = "";
            java.io.FileOutputStream o = new java.io.FileOutputStream(LEARN_CSV, true);
            o.write((ts + "," + fmtNum(lux) + "," + fmtNum(prev) + "," + fmtNum(tgt) + ","
                    + app + "," + (sat ? "s" : "m") + "\n").getBytes("UTF-8"));
            o.getFD().sync();
            o.close();
            try { Runtime.getRuntime().exec(new String[]{"chmod", "644", LEARN_CSV}).waitFor(); } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    // ---------- 学习模式 v2：核加权模型 ----------
    private static class LearnEval {
        float out, base, sw;
        boolean fallback;
        String[] hitLines = new String[6];
        int hitCount = 0;
        int totalHits = 0;
    }

    /**
     * 算当前学习输出（0~255）：
     *   权重 = K_lux(±0.5 十进位硬截断 + 高斯) × K_时刻(24h 环形 σ=1.5h) × K_星期(7 天环形 σ=1天)
     *        × K_新旧(半衰期 14 天) × K_app(同 App ×1.3) × K_类型(满意样本 ×0.5)
     *   路线：按当前小时的暗/亮两条锚线归类，样本与查询同路线才参与；
     *   总权重 < 1.0 → 兜底首启快照曲线；否则输出 = Σw·tgt / Σw。
     */
    private static LearnEval evalLearn(float lux, long nowMs, String app) {
        LearnEval r = new LearnEval();
        float base = snapCurve255(lux);
        r.base = base; r.out = base; r.fallback = true; r.sw = 0f;
        if (lux <= 0f) return r;
        ensureLearnAuxLoaded();
        float hNow = hourFloatOf(nowMs);
        int dNow = dowOf(nowMs);
        int routeQ = routeOf(hNow, lux);
        double nowSec = nowMs / 1000.0;
        double lgNow = Math.log10(lux);
        double sw = 0, sv = 0;
        java.util.ArrayList<float[]> ord = new java.util.ArrayList<float[]>();
        java.util.ArrayList<String> hitA = new java.util.ArrayList<String>();
        int n = LEARN_SAMPLES.size();
        for (int i = 0; i < n; i++) {
            float[] s = LEARN_SAMPLES.get(i);
            float sLux = s[1], sTgt = s[3];
            int kind = (int) s[4];
            if (sLux <= 0f || sTgt < 0f) continue;
            double ageDays = (nowSec - s[0]) / 86400.0;
            if (ageDays < 0) ageDays = 0;
            if (ageDays > 30.0) continue;
            double dLux = Math.abs(Math.log10(sLux) - lgNow);
            if (dLux > 0.5) continue;   // 3 倍内，超了不要
            long sMs = (long) (s[0] * 1000.0);
            float hS = hourFloatOf(sMs);
            if (routeQ >= 0) {
                int rs = routeOf(hS, sLux);
                if (rs >= 0 && rs != routeQ) continue;
            }
            double dh = Math.abs(hNow - hS);
            if (dh > 12) dh = 24 - dh;
            double wT = Math.exp(-0.5 * (dh / 1.5) * (dh / 1.5));
            int dS = dowOf(sMs);
            int dd = Math.abs(dNow - dS);
            if (dd > 3) dd = 7 - dd;
            double wW = Math.exp(-0.5 * (dd / 1.0) * (dd / 1.0));
            double wAge = Math.pow(0.5, ageDays / LEARN_HALF_LIFE_DAYS);
            double wLux = Math.exp(-0.5 * (dLux / 0.5) * (dLux / 0.5));
            double wApp = 1.0;
            if (app != null && app.length() > 0 && app.equals(learnAppOf(i))) wApp = 1.3;
            double wKind = kind == 1 ? 0.5 : 1.0;
            double w = wLux * wT * wW * wAge * wApp * wKind;
            if (w <= 1e-4) continue;
            sw += w;
            sv += w * sTgt;
            r.totalHits++;
            ord.add(new float[]{(float) w, ord.size()});
            hitA.add(sMs + "," + fmtNum(sLux) + "," + fmtNum(sTgt) + "," + fmtNum((float) w)
                    + "," + learnAppOf(i) + "," + (kind == 1 ? "s" : "m"));
        }
        java.util.Collections.sort(ord, new java.util.Comparator<float[]>() {
            public int compare(float[] a, float[] b) {
                return a[0] < b[0] ? 1 : (a[0] > b[0] ? -1 : 0);
            }
        });
        int hn = Math.min(6, ord.size());
        for (int k = 0; k < hn; k++) r.hitLines[k] = hitA.get((int) ord.get(k)[1]);
        r.hitCount = hn;
        r.sw = (float) sw;
        if (sw >= 1.0) {
            r.out = clamp0255((float) (sv / sw));
            r.fallback = false;
        }
        return r;
    }

    private static void writeLearnState(float lux, LearnEval r, long nowMs) {
        if (nowMs - learnStateWrTs < 1000L) return;
        learnStateWrTs = nowMs;
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("ts=").append(nowMs).append('\n');
            sb.append("lux=").append(fmtNum(lux)).append('\n');
            sb.append("out=").append(fmtNum(r.out)).append('\n');
            sb.append("base=").append(fmtNum(r.base)).append('\n');
            sb.append("fallback=").append(r.fallback ? 1 : 0).append('\n');
            sb.append("sw=").append(fmtNum(r.sw)).append('\n');
            sb.append("hits=").append(r.totalHits).append('\n');
            for (int i = 0; i < r.hitCount; i++) sb.append("hit=").append(r.hitLines[i]).append('\n');
            java.io.FileOutputStream o = new java.io.FileOutputStream(LEARN_STATE, false);
            o.write(sb.toString().getBytes("UTF-8"));
            o.close();
            try { Runtime.getRuntime().exec(new String[]{"chmod", "644", LEARN_STATE}).waitFor(); } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    /** 学习输出 0~255；拖动中（<4s）或非自动亮度返回 NaN 表示本轮不接管 */
    private static float learnOutNow(Object abc, long nowMs) {
        try {
            if (readBrightnessMode() != 1) return Float.NaN;
            if (nowMs - learnDragTs < 4000L) return Float.NaN;
            float lux = abc != null ? readLux(abc) : -1f;
            if (lux < 0f) lux = lastLuxLogged;
            if (lux <= 0f) return Float.NaN;
            LearnEval r = evalLearn(lux, nowMs, fgPkg());
            writeLearnState(lux, r, nowMs);
            return r.out;
        } catch (Throwable t) { return Float.NaN; }
    }

    /** 学习模式完全替代：直接写 mScreenAutoBrightness 并下发（0~255 入） */
    private static void learnForce(Object abc, float out255) {
        try {
            float out = clamp01(out255 / 255f);
            XposedHelpers.setFloatField(abc, "mScreenAutoBrightness", out);
            Object cb = XposedHelpers.getObjectField(abc, "mCallbacks");
            if (cb != null) XposedHelpers.callMethod(cb, "updateBrightness");
            lastOut255 = out255;
            dbg("learn force out=" + fmtNum(out255));
        } catch (Throwable t) { dbg("learn force fail " + t); }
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
                    + "\nsyscurve=" + (SYS_READY ? "real" : "builtin") + "\n";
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
        if (XS == null || YS == null || MS == null) return 0f;
        return evalCurveArr(XS, YS, MS, x);
    }

    /** 通用 PCHIP 求值（给配置曲线 / 首启快照 / 系统原生曲线共用） */
    private static float evalCurveArr(float[] xs, float[] ys, float[] ms, float x) {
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
     * 写 /data/system/brightness_system.conf 供 UI 生成快照，并直接设为 SYS_*。
     *
     * 回传：成功时返回 {xs, ys}（ys 为 0~255 档位），失败返回 null。
     */
    /**
     * 读取真实系统亮度曲线（lux -> 0~1 亮度）。
     *
     * 历史问题（本次修正）：
     *   旧实现反射 DisplayDeviceConfig 的静态字段 mDisplayDeviceConfig，
     *   但 AOSP 14/15/16 均不存在该字段（只有 create() 系列静态工厂），
     *   因此这段代码在包括本机在内的所有机型上必定失败。
     *   叠加 loadSysCurve 把 getCurve() 返回的 Pair 当成 float[] 解包，
     *   两条路全断，模块一直在用内置兜底表算偏移基准。
     *
     * 现策略：从 AutomaticBrightnessController.mCurrentBrightnessMapper 取
     * BrightnessConfiguration.getCurve()，正确解包 Pair(lux[], nits[])，
     * 再把 nits 转成 0~1 亮度。三个版本的类/方法均实测存在。
     *
     * 返回 {lux[], brightness[]}（亮度 0~1），失败返回 null。
     */
    private static float[][] exportSystemCurve(Object abc) {
        try {
            Object mapper = null;
            if (abc != null) {
                try { mapper = XposedHelpers.getObjectField(abc, "mCurrentBrightnessMapper"); }
                catch (Throwable ignored) {}
            }
            if (mapper == null && ABC_INST != null) {
                try { mapper = XposedHelpers.getObjectField(ABC_INST, "mCurrentBrightnessMapper"); }
                catch (Throwable ignored) {}
            }
            if (mapper == null) return null;

            Object def = XposedHelpers.callMethod(mapper, "getDefaultConfig");
            if (def == null) return null;
            Object cvObj = XposedHelpers.callMethod(def, "getCurve");
            if (cvObj == null) return null;

            float[] lux = null, nits = null;
            // 正牌返回：android.util.Pair<float[], float[]>，first=lux，second=nits
            try {
                Object f = XposedHelpers.getObjectField(cvObj, "first");
                Object sec = XposedHelpers.getObjectField(cvObj, "second");
                if (f instanceof float[] && sec instanceof float[]) {
                    lux = (float[]) f;
                    nits = (float[]) sec;
                }
            } catch (Throwable ignored) {}
            // 兼容极少数直接返回一维交错数组的实现 {lux0,nits0,lux1,nits1,...}
            if ((lux == null || nits == null) && cvObj instanceof float[]) {
                float[] flat = (float[]) cvObj;
                if (flat.length >= 4 && flat.length % 2 == 0) {
                    int m = flat.length / 2;
                    lux = new float[m];
                    nits = new float[m];
                    for (int i = 0; i < m; i++) {
                        lux[i] = flat[i * 2];
                        nits[i] = flat[i * 2 + 1];
                    }
                }
            }
            if (lux == null || nits == null || lux.length < 2 || lux.length != nits.length) return null;

            int n = lux.length;
            // 先尝试类自带的 nits -> 亮度换算，失败再按最大 nits 归一
            float maxNits = 0f;
            for (int i = 0; i < n; i++) if (nits[i] > maxNits) maxNits = nits[i];
            if (maxNits <= 0f) return null;

            float[] ys = new float[n];
            for (int i = 0; i < n; i++) {
                float v = nitsToBrightness01(mapper, nits[i]);
                if (v < 0f) v = nits[i] / maxNits;
                ys[i] = Math.max(0f, Math.min(1f, v));
            }

            float[] mm = pchipSlopes(lux, ys);
            if (mm == null) return null;
            SYS_X = lux.clone();
            SYS_Y = ys;
            SYS_M = mm;
            SYS_READY = true;

            // 让内置 nits 表跟着真机数据走，避免其它换算再用错基准
            if (maxNits > 0f) {
                RN = new float[]{0f, maxNits};
                RB = new float[]{0f, 1f};
            }

            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < n; i++) {
                if (i > 0) sb.append(',');
                sb.append(fmtNum(lux[i])).append(':').append(fmtNum(ys[i] * 255f));
            }
            try {
                java.io.FileOutputStream out = new java.io.FileOutputStream(
                        "/data/system/brightness_system.conf", false);
                out.write(("points=" + sb + "\n").getBytes("UTF-8"));
                out.close();
                Runtime.getRuntime().exec(new String[]{"chmod", "644", "/data/system/brightness_system.conf"}).waitFor();
            } catch (Throwable ignored) {}
            XposedBridge.log(TAG + ": sysCurve(mapper) " + sb);
            return new float[][]{lux.clone(), ys};
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": export system curve fail " + t);
            return null;
        }
    }

    /**
     * nits -> 0~1 亮度。
     * Android 14 方法名是 convertToFloatScale，15/16 改名为 getBrightnessFromNits，
     * 两版都试，避免因版本差异拿不到曲线。失败返回 -1。
     */
    private static float nitsToBrightness01(Object mapper, float nits) {
        String[] names = new String[]{"convertToFloatScale", "getBrightnessFromNits"};
        for (int i = 0; i < names.length; i++) {
            try {
                Object o = XposedHelpers.callMethod(mapper, names[i], nits);
                if (o instanceof Number) {
                    float v = ((Number) o).floatValue();
                    if (!Float.isNaN(v) && v >= 0f && v <= 2f) return v;
                }
            } catch (Throwable ignored) {}
        }
        return -1f;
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
    private static long dbgSizeTs = 0L;
    private static boolean dbgAppendOk = true;   // append 失败过的 ROM 退回覆写模式

    private static void dbg(String msg) {
        try {
            // 9.12v：原来每行都整读 200KB+覆写+fsync，I/O 浪费。
            // 改为平时纯 append；每 30 秒查一次大小，超 180KB 才整文件截断。
            // 2026-12-20 发现部分 ROM SELinux 对 system_server append 静默失败，
            // append 写完复读不到该行时自动退回旧覆写模式（dbgAppendOk=false）。
            String path = "/data/system/brightness_dbg.txt";
            String line = System.currentTimeMillis() + " " + msg + "\n";
            boolean ok = false;
            if (dbgAppendOk) {
                try {
                    java.io.FileOutputStream o = new java.io.FileOutputStream(path, true);
                    o.write(line.getBytes("UTF-8"));
                    o.close();   // append 模式不 fsync（丢一行日志无妨）
                    ok = true;
                } catch (Throwable t) { dbgAppendOk = false; }
            }
            if (!ok) {
                String old = "";
                try {
                    java.io.FileInputStream in = new java.io.FileInputStream(path);
                    byte[] b = new byte[200000];
                    int n = in.read(b);
                    in.close();
                    if (n > 0) old = new String(b, 0, n, "UTF-8");
                } catch (Throwable ignored) {}
                if (old.length() > 180000) old = old.substring(old.length() - 100000);
                java.io.FileOutputStream o = new java.io.FileOutputStream(path, false);
                o.write((old + line).getBytes("UTF-8"));
                o.getFD().sync();
                o.close();
            }
            long now = System.currentTimeMillis();
            if (now - dbgSizeTs > 30000L) {
                dbgSizeTs = now;
                try {
                    java.io.File f = new java.io.File(path);
                    if (f.length() > 180000L) {
                        String old = "";
                        try {
                            java.io.FileInputStream in = new java.io.FileInputStream(path);
                            byte[] b = new byte[200000];
                            int n = in.read(b);
                            in.close();
                            if (n > 0) old = new String(b, 0, n, "UTF-8");
                        } catch (Throwable ignored) {}
                        if (old.length() > 100000) old = old.substring(old.length() - 100000);
                        java.io.FileOutputStream o = new java.io.FileOutputStream(path, false);
                        o.write(old.getBytes("UTF-8"));
                        o.close();
                    }
                } catch (Throwable ignored) {}
                try { Runtime.getRuntime().exec(new String[]{"chmod", "644", path}).waitFor(); } catch (Throwable ignored) {}
            }
        } catch (Throwable t) { dbgFail(t); }
    }

    /** dbg 失败时把异常写进心跳文件（心跳覆写模式已验证可写），供远程诊断 */
    private static void dbgFail(Throwable t) {
        try {
            java.io.FileOutputStream o = new java.io.FileOutputStream("/data/system/brightness_hook.txt", true);
            o.write(("dbg-err=" + t + "\n").getBytes("UTF-8"));
            o.close();
        } catch (Throwable ignored) {}
    }

    private static float getF(Object o, String f) {
        try {
            Object v = XposedHelpers.getObjectField(o, f);
            return (v instanceof Float) ? (Float) v : Float.NaN;
        } catch (Throwable t) { return Float.NaN; }
    }

    // ---- 防振荡冷却（9.12s）：force set 后 2 秒内，若 lux/adj 没变就不再覆盖。
    // 根因：每秒 watcher 反复 force set，与系统侧 adj 叠加互相打架，亮度来回跳。
    private static volatile long lastForceSetTs = 0L;
    private static volatile float lastForceLux = -1f, lastForceAdj = 0f;

    private static void triggerRecompute() {
        Object abc = pickActive();
        if (abc == null) { dbg("recompute: abc=null"); return; }
        ensureLearnLoaded();
        if (LEARN_ON) {
            // 学习模式 v2：自主动态学习并控亮度（完全替代）；拖动保护期 / 非自动亮度不接管
            try {
                float luxL = readLux(abc);
                if (luxL >= 0f) lastLuxLogged = luxL;
            } catch (Throwable ignored) {}
            float outL = learnOutNow(abc, System.currentTimeMillis());
            if (!Float.isNaN(outL)) learnForce(abc, outL);
            else dbg("learn skip (drag or auto off)");
            return;
        }
        // 规则里可能把模块暂停，或者把亮度交还原生。这两种都不再写字段
        AutoRuntime AR = AutoRuntime.I;
        if (AR.disabled) { dbg("recompute: 规则暂停模块，跳过"); return; }
        if (!AR.intervene) { dbg("recompute: 规则要求交还原生亮度，跳过"); return; }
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
        // valid=false 但 lux 可读时也要接管：暗环境（<5 lux）系统会置 mAmbientLuxValid=false
        // 且 mScreenAutoBrightness=NaN，留着它屏幕会全黑（实测 brightness=-1.0）。
        // 只要 lux>=0 就用曲线兜底写出有效值。
        if (lux >= 0f) {
            try {
                float out;
                // 规则可以强行指定模式，优先于配置文件
                boolean useAbs = ABS;
                if (AR.modeOverride() == 1) useAbs = false;
                else if (AR.modeOverride() == 0) useAbs = true;
                if (useAbs) {
                    out = evalCurve(lux) / 255f;
                } else {
                    float dv = HAS_DELTA ? evalDelta(lux) : DELTA_VALUE;
                    if (dv < -50f) dv = -50f;
                    if (dv > 255f) dv = 255f;
                    out = sysBaseBrightness(lux) + dv / 255f;
                }
                if (out < 0f) out = 0f;
                if (out > 1f) out = 1f;
                // 规则加工：固定亮度 / 叠加偏移 / 夹上下限。
                // 24 日新增：这一层不碰任何系统设置，只改模块自己算出来的值
                float shaped = AR.shape(out * 255f);
                if (shaped != out * 255f) {
                    dbg("规则加工 " + (out * 255f) + " -> " + shaped
                            + " fixed=" + AR.fixed + " offset=" + AR.offset);
                    out = shaped / 255f;
                }
                float adjNow = readAdj();
                long nowFs = System.currentTimeMillis();
                // 冷却：刚写过且 lux/adj 均未变 → 跳过本轮覆盖，让系统稳定
                if (nowFs - lastForceSetTs < 2000L
                        && Math.abs(adjNow - lastForceAdj) < 0.002f
                        && Math.abs(lux - lastForceLux) < 0.5f) {
                    dbg("force set skipped (cooldown) lux=" + lux + " adj=" + adjNow);
                    return;
                }
                out = applyAdj01(out, adjNow);
                XposedHelpers.setFloatField(abc, "mScreenAutoBrightness", out);
                lastForceSetTs = nowFs;
                lastForceLux = lux;
                lastForceAdj = adjNow;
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

    // ---- 自动规则按需：没有启用规则就不采集状态/不评估 ----
    private static volatile long autoRulesMt = Long.MIN_VALUE;
    private static volatile boolean autoRulesActive = false;

    private static boolean hasEnabledRules() {
        try {
            long mt = lastMtimeOf(RuleStore.CONF_RULES);
            if (mt != autoRulesMt) {
                autoRulesMt = mt;
                boolean any = false;
                if (mt > 0L) {
                    java.util.List<Rule> rs = RuleStore.load(RuleStore.CONF_RULES);
                    if (rs != null) {
                        for (int i = 0; i < rs.size(); i++) {
                            if (rs.get(i).enabled && !rs.get(i).conds.isEmpty()) { any = true; break; }
                        }
                    }
                }
                autoRulesActive = any;
                dbg("auto rules active=" + any);
            }
            return autoRulesActive;
        } catch (Throwable t) { return false; }
    }

    /** 守护线程：每秒 stat 配置 mtime，变化就主动重算（不能依赖被 hook 方法被调用） */
    private static boolean WATCH_STARTED = false;

    /**
     * 自动化规则的状态采集：前台包名 / 充电 / 电池 / 方向。
     * 每轮 watcher 触发一次；任何失败都吞掉，绝不影响亮度主流程。
     */
    private static void pollAutoState() {
        try {
            // 充电与电量：读 sysfs，避免在 system_server 里注册 receiver
            try {
                String vs = readSmallText("/sys/class/power_supply/battery/voltage_now");
                String cs = readSmallText("/sys/class/power_supply/battery/current_now");
                if (vs != null && cs != null) {
                    // 正电流=放电、负电流=充电（各厂商符号不一，用电压+电流估算不可靠），
                    // 改用 status 文件
                }
            } catch (Throwable ignored) {}
            try {
                String st = readSmallText("/sys/class/power_supply/battery/status");
                if (st != null) {
                    String s = st.trim();
                    AutoRuntime.CHARGING = s.equals("Charging") || s.equals("Full")
                            || s.equals("Fast charge") || s.equals("Trickle charging");
                }
            } catch (Throwable ignored) {}
            try {
                String cap = readSmallText("/sys/class/power_supply/battery/capacity");
                if (cap != null) {
                    AutoRuntime.BATTERY_PCT = Integer.parseInt(cap.trim());
                }
            } catch (Throwable ignored) {}
            // 方向：读 system_server 进程的资源配置不现实，用 display rotation 近似
            try {
                Object dm = XposedHelpers.callStaticMethod(
                        XposedHelpers.findClass("android.view.IWindowManager$Stub", null),
                        "asInterface", XposedHelpers.callStaticMethod(
                                XposedHelpers.findClass("android.os.ServiceManager", null),
                                "getService", "window"));
                int rot = (Integer) XposedHelpers.callMethod(dm, "getDefaultDisplayRotation");
                AutoRuntime.setLandscape(rot == 1 || rot == 3);
            } catch (Throwable ignored) {}
            // 前台包名：读 activity 服务的栈顶（1 秒一次，成本可接受）
            try {
                Object am = XposedHelpers.callStaticMethod(
                        XposedHelpers.findClass("android.os.ServiceManager", null),
                        "getService", "activity");
                Object atm = XposedHelpers.callStaticMethod(
                        XposedHelpers.findClass("android.app.IActivityManager$Stub", null),
                        "asInterface", am);
                Object task = null;
                try {
                    task = XposedHelpers.callMethod(atm, "getFocusedRootTaskInfo");
                } catch (Throwable t14) {
                    // Android 12 以下没有 RootTaskInfo，退回旧 API
                    try {
                        java.util.List<?> tasks = (java.util.List<?>) XposedHelpers.callMethod(
                                atm, "getAllTasks");
                        if (tasks != null && !tasks.isEmpty()) task = tasks.get(0);
                    } catch (Throwable ignored) {}
                }
                Object ti = XposedHelpers.callMethod(task, "getTopActivity");
                if (ti != null) {
                    String pkg = (String) XposedHelpers.callMethod(ti, "getPackageName");
                    if (pkg != null && pkg.length() > 0) AutoRuntime.FG_PKG = pkg;
                }
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    /** C1: hook（uid 1000 system）直写配置文件。
     *  前提：App 侧已 chown system:system。失败返回 false（静默，不致命）。 */
    private static boolean writeConfText(String text) {
        java.io.FileOutputStream o = null;
        try {
            o = new java.io.FileOutputStream(confPath, false);
            o.write(text.getBytes("UTF-8"));
            o.getFD().sync();
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try { if (o != null) o.close(); } catch (Throwable ignored) {}
        }
    }

    private static String readSmallText(String path) {
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(path);
            byte[] b = new byte[64];
            int n = in.read(b);
            in.close();
            return n > 0 ? new String(b, 0, n, "UTF-8") : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 读系统亮度模式：1=自动，0=手动；失败返回 -1（未知） */
    private static int readBrightnessMode() {
        try {
            Object at = XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.app.ActivityThread", null),
                    "currentActivityThread");
            Object ctx = XposedHelpers.callMethod(at, "getSystemContext");
            Object cr = XposedHelpers.callMethod(ctx, "getContentResolver");
            Object v = XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.provider.Settings$System", null),
                    "getIntForUser", cr, "screen_brightness_mode", 0, -2);
            if (v instanceof Integer) return (Integer) v;
        } catch (Throwable ignored) {}
        return -1;
    }

    /** 读系统「自动亮度调整量」screen_auto_brightness_adj（-1..1，滑块写的值）；失败返回 0 */
    private static float readAdj() {
        try {
            Object at = XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.app.ActivityThread", null),
                    "currentActivityThread");
            Object ctx = XposedHelpers.callMethod(at, "getSystemContext");
            Object cr = XposedHelpers.callMethod(ctx, "getContentResolver");
            Object v = XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.provider.Settings$System", null),
                    "getFloatForUser", cr, "screen_auto_brightness_adj", 0f, -2);
            if (v instanceof Float) {
                float f = (Float) v;
                if (f > 1f) f = 1f;
                if (f < -1f) f = -1f;
                return f;
            }
        } catch (Throwable ignored) {}
        return 0f;
    }

    /** 系统滑块 adj 的有效幅度：满格 ±1 只允许推动 35% 的余量，避免一下顶到 255/0 */
    private static final float ADJ_GAIN = 0.35f;

    /** 把系统滑块调整量叠加到 0~1 输出上：adj>0 变亮、adj<0 变暗（线性、单调、有上限） */
    private static float applyAdj01(float out, float adj) {
        if (adj > 1f) adj = 1f;
        if (adj < -1f) adj = -1f;
        if (Math.abs(adj) < 0.002f) return out;
        if (adj > 0f) return out + adj * ADJ_GAIN * (1f - out);
        return out + adj * ADJ_GAIN * out;
    }

    /** applyAdj01 的反函数：已知调整后的输出，反推调整前的模型值 */
    private static float invAdj01(float out, float adj) {
        if (adj > 1f) adj = 1f;
        if (adj < -1f) adj = -1f;
        if (Math.abs(adj) < 0.002f) return out;
        float a = adj * ADJ_GAIN;
        if (adj > 0f) {
            float d = 1f - a;
            if (d < 1e-4f) return out;
            return (out - a) / d;
        }
        return out / (1f + a);
    }

    /** 当前亮度档位（0~255），拿不到返回 -1。
     *  首选：system_server 的 SystemContext ContentResolver 读 settings 表；
     *  兜底：ABC 的 mDisplayPowerRequest.screenBrightness。
     *  之前只走 DisplayPowerRequest 字段，部分 ROM 上字段不存在导致恒 -1，亮度条件永不命中。 */
    private static float currentBrightness() {
        // 兜底 1：settings 表
        try {
            Object at = XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.app.ActivityThread", null),
                    "currentActivityThread");
            Object ctx = XposedHelpers.callMethod(at, "getSystemContext");
            Object cr = XposedHelpers.callMethod(ctx, "getContentResolver");
            int v = (Integer) XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.provider.Settings$System", null),
                    "getIntForUser", cr,
                    XposedHelpers.getStaticObjectField(
                            XposedHelpers.findClass("android.provider.Settings$System", null),
                            "SCREEN_BRIGHTNESS"),
                    0, -2);
            return v;
        } catch (Throwable t1) {
            // 兜底 2：DisplayPowerRequest
            try {
                Object abc = pickActive();
                if (abc == null) return -1f;
                Object disp = XposedHelpers.getObjectField(abc, "mDisplayPowerRequest");
                if (disp == null) return -1f;
                Object scr = XposedHelpers.getObjectField(disp, "screenBrightness");
                if (!(scr instanceof Float)) return -1f;
                float f = (Float) scr;
                if (f < 0f || f > 1.01f) return -1f;
                return f * 255f;
            } catch (Throwable t2) {
                return -1f;
            }
        }
    }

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
                            if (exportSystemCurve(abc) == null) loadSysCurve(abc);
                        }
                        // 用户拖系统亮度滑块：adj 变了就主动重算，滑块立刻见效
                        try {
                            float adjNow = readAdj();
                            if (!watchAdjInit) { watchAdjInit = true; watchAdjLast = adjNow; }
                            else if (Math.abs(adjNow - watchAdjLast) > 0.002f) {
                                watchAdjLast = adjNow;
                                if (LEARN_ON) {
                                    learnDragTs = System.currentTimeMillis();
                                    learnTakeoverPending = true;
                                }
                                triggerRecompute();
                            }
                        } catch (Throwable ignored) {}
                        // 学习模式：观察用户手动调整并记样本（未开启时立即返回）
                        try { ensureLearnLoaded(); if (LEARN_ON) learnTick(); } catch (Throwable ignored) {}
                        // 学习模式控亮度：每秒查一次，环境光（±5%）或分钟跨了才重算
                        try {
                            if (LEARN_ON) {
                                long nowL = System.currentTimeMillis();
                                java.util.Calendar calL = java.util.Calendar.getInstance();
                                calL.setTimeInMillis(nowL);
                                int minKey = calL.get(java.util.Calendar.HOUR_OF_DAY) * 60
                                        + calL.get(java.util.Calendar.MINUTE);
                                float lxL = readLux(abc);
                                boolean luxChg = false;
                                if (lxL >= 0f) {
                                    if (learnEvalLux <= 0f) luxChg = true;
                                    else {
                                        float rt = lxL / learnEvalLux;
                                        if (rt > 1.05f || rt < 0.95f) luxChg = true;
                                    }
                                }
                                boolean due = (minKey != learnEvalMin || luxChg);
                                if (learnTakeoverPending && nowL - learnDragTs >= 4000L) {
                                    learnTakeoverPending = false;
                                    due = true;   // 拖动结束满 4 秒 → 接管
                                }
                                if (due) {
                                    learnEvalMin = minKey;
                                    learnEvalLux = lxL;
                                    triggerRecompute();
                                }
                            }
                        } catch (Throwable ignored) {}
                        // 自动规则按需：没有启用中的规则 → 不采集状态、不评估
                        // 学习模式期间：曲线/偏移/自动规则全部冻结（不评估、不切方案）
                        boolean autoChanged = false;
                        if (!LEARN_ON) {
                        if (hasEnabledRules()) {
                            // 规则条件的状态采集（异常全吞，不影响主流程）
                            pollAutoState();
                            // 驱动自动化规则。变化了就立刻重算，不用等配置变
                            try {
                                AutoState st = AutoRuntime.snapshot(readLux(abc), currentBrightness());
                                autoChanged = AUTO.tick(st, AutoRuntime.I, RuleStore.CONF_RULES);
                                if (autoChanged) {
                                    AutoRuntime R = AutoRuntime.I;
                                    dbg("auto changed rules=" + AUTO.rules().size()
                                            + " disabled=" + R.disabled + " intervene=" + R.intervene
                                            + " offset=" + R.offset + " fixed=" + R.fixed
                                            + " lo=" + R.clampLo + " hi=" + R.clampHi
                                            + " mode=" + R.modeOverride());
                                }
                            } catch (Throwable t) { dbg("auto tick fail " + t); }
                        }
                        // 切方案：命中集合变化后，把对应槽文件载入生效配置。
                        // 早期只把槽号记在 AutoRuntime.slot 里，没有真正的加载动作，
                        // 导致「切方案」永远不会生效。
                        try {
                            int want = AutoRuntime.I.slot;
                            if (want != lastSlot) {
                                if (want >= 0) {
                                    // 读槽文件、在内存里应用；C1 之后配置文件已 chown system:system，
                                    // hook（uid 1000）可以回写磁盘持久化，重启不丢。
                                    String conf = AutoRuntime.readSlotAsConf(want, SLOT_DIR);
                                    if (conf == null) conf = AutoRuntime.readSlotAsConf(want, SLOT_DIR_OLD);
                                    boolean ok = false;
                                    if (conf != null) {
                                        try {
                                            parseConfText(conf);
                                            // 让 reloadConfig 知道内存已换过，避免下一轮被磁盘旧内容覆盖
                                            confMtime = Long.MIN_VALUE;
                                            // C1 回写：磁盘上的 brightness.conf 同步成槽内容（失败不致命）
                                            boolean w = writeConfText(conf);
                                            dbg("切方案 slot=" + want + " 回写=" + w);
                                            ok = true;
                                        } catch (Throwable t) { dbg("切方案解析失败 " + t); }
                                    }
                                    lastSlot = ok ? want : -1;
                                    dbg("切方案 slot=" + want + " ok=" + ok);
                                } else {
                                    lastSlot = -1;
                                    // 规则不再命中：把内存强制拉回磁盘配置。
                                    // 只把 confMtime 置 MIN_VALUE 让下面 reload 走一遍即可，
                                    // reloadConfig 会重读磁盘并覆盖内存。
                                    if (confMtime != Long.MIN_VALUE) {
                                        confMtime = Long.MIN_VALUE;
                                        dbg("切方案还原：规则不再命中，重读磁盘配置");
                                    }
                                }
                            }
                        } catch (Throwable t) { dbg("slot load fail " + t); }
                        // 切方案成功时 confMtime 已被置为 MIN_VALUE，
                        // reloadConfig 会重新从磁盘读一遍把内存覆盖掉，这里要避免：
                        // 若刚切过方案，本轮跳过 reload，保持槽内容生效。
                        boolean changed = false;
                        if (confMtime != Long.MIN_VALUE) {
                            changed = reloadConfig(false);
                        } else {
                            // 从下一轮开始恢复正常磁盘监听：把 mtime 重新对齐磁盘
                            confMtime = lastMtimeOf(CONF_MAIN);
                        }
                        if (autoChanged && !changed) {
                            dbg("规则命中变化，主动重算");
                            triggerRecompute();
                        }
                        if (changed) {
                            dbg("watch reload changed confPath=" + confPath + " mtime=" + confMtime + " delta=" + HAS_DELTA + " curve=" + HAS_CURVE + " mode=" + (ABS?"abs":"delta"));
                            triggerRecompute();
                        }
                        } // end !LEARN_ON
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
    /**
     * 偏移模式是否可用。
     *
     * 偏移的语义是“在系统原生亮度上加一个量”，基数必须来自真机曲线。
     * 拿不到真机曲线时若退到内置表，基数完全不对（不同机型 lux->亮度 差异极大），
     * 用户会得到一个“看起来正常、实际静默算错”的亮度。
     * 因此宁可不做：读不到就不偏移，并在心跳里标 builtin 供排查。
     */
    private static boolean offsetUsable() {
        return SYS_X != null && SYS_Y != null && SYS_M != null && SYS_READY;
    }

    private static float sysBaseBrightness(float lux) {
        float[] xs = SYS_X, ys = SYS_Y, ms = SYS_M;
        if (xs == null || ys == null || ms == null || xs.length < 2) {
            // 不应走到这里：偏移前已用 offsetUsable() 拦过。
            // 保留 -1 作为“无法计算”的显式信号，避免静默套用别的机型的表。
            return -1f;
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

    /** 兼容旧调用点：统一走 exportSystemCurve，避免两份实现各自失修 */
    private static void loadSysCurve(Object abc) {
        exportSystemCurve(abc);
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

    /** 取文件最后修改时间；读不到返回 0 */
    private static long lastMtimeOf(String path) {
        try {
            File f = new File(path);
            return f.exists() ? f.lastModified() : 0L;
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static void parseConf(File f) {
        StringBuilder sb = new StringBuilder();
        try {
            BufferedReader br = new BufferedReader(new FileReader(f));
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            br.close();
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": parse read fail " + t);
            return;
        }
        parseConfText(sb.toString());
    }

    /**
     * 解析配置文本。切方案时槽内容只存在于内存，不落盘，所以必须有这个入口。
     */
    private static void parseConfText(String text) {
        boolean enabled = false;
        boolean abs = true;
        ArrayList<Float> xs = new ArrayList<Float>();
        ArrayList<Float> ys = new ArrayList<Float>();
        ArrayList<Float> dxs = new ArrayList<Float>();
        ArrayList<Float> dys = new ArrayList<Float>();
        try {
            String[] lines = text == null ? new String[0] : text.split("\n");
            for (String raw : lines) {
                String line = raw.trim();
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
        XposedBridge.log(TAG + ": reload ok enabled=" + enabled
                + " mode=" + (abs ? "abs" : "delta") + " points=" + a.length);
    }
}
