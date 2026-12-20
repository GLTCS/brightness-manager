package com.operit.lspfix.brightness.auto;

import java.io.File;
import java.util.Calendar;

/**
 * hook 侧的动作执行环境与状态采集。
 *
 * 铁律：所有动作都不写系统设置（screen_brightness_mode 一律不碰），
 * 只改模块内部的三个变量（偏移 / 固定亮度 / 上下限）与一个开关。
 * 这样模块一旦卸载或未加载，系统亮度回原生行为，不会把屏幕锁死。
 */
public class AutoRuntime implements AutoRegistry.ActCtx {

    /** 单例，hook 侧直接用 */
    public static final AutoRuntime I = new AutoRuntime();

    /** false = 不干预亮度写入，交还原生自动亮度 */
    public volatile boolean intervene = true;
    /** 整体叠加偏移，单位档位（-50~50），换算时除以 255 */
    public volatile float offset = 0f;
    /** 固定亮度 1~255，负值表示不固定 */
    public volatile float fixed = -1f;
    /** 亮度上下限，负值表示不限 */
    public volatile float clampLo = -1f;
    public volatile float clampHi = -1f;
    /** 模式覆盖：-1 不覆盖，1 偏移，0 曲线 */
    public volatile int modeOverride = -1;
    /** 暂停整个模块的亮度干预（比 intervene 更强，连算都不算） */
    public volatile boolean disabled = false;
    /** 当前生效的方案槽，-1 表示无。只记录，真正载入由 hook 侧处理 */
    public volatile int slot = -1;

    /** 前台应用包名，由 hook 侧另外的钩子写入 */
    public static volatile String FG_PKG = "";
    /** 充电状态，由 hook 侧写 */
    public static volatile boolean CHARGING = false;
    public static volatile int BATTERY_PCT = 100;
    /** 横屏标记，由 hook 侧写 */
    private static volatile boolean LANDSCAPE = false;

    public static void setLandscape(boolean v) { LANDSCAPE = v; }

    // ---------- ActCtx 实现 ----------
    public void applySlot(int s) { slot = s; }
    public void applyDisabled(boolean d) { disabled = d; }
    public void applyOffset(float delta) { offset += delta; }
    public void applyFixed(float target) {
        if (target > 0f) fixed = Math.max(1f, Math.min(255f, target));
    }
    public void applyClamp(float lo, float hi) {
        if (lo > 0f) clampLo = clampLo < 0f ? lo : Math.max(clampLo, lo);
        if (hi > 0f) clampHi = clampHi < 0f ? hi : Math.min(clampHi, hi);
    }
    public void applyMode(boolean delta) { modeOverride = delta ? 1 : 0; }
    public void applyAutoIntervene(boolean on) { intervene = on; }

    /** 回到无规则状态。每轮重算前必调 */
    public void applyReset() {
        intervene = true;
        offset = 0f;
        fixed = -1f;
        clampLo = -1f;
        clampHi = -1f;
        modeOverride = -1;
        disabled = false;
        slot = -1;
    }

    /**
     * 对算出来的亮度档位做最后一道加工。
     * 顺序：先固定值覆盖，再叠加偏移，最后夹到上下限。
     */
    public float shape(float bright) {
        float v = bright;
        if (fixed > 0f) v = fixed;
        if (offset != 0f) v += offset;
        if (clampLo > 0f && v < clampLo) v = clampLo;
        if (clampHi > 0f && v > clampHi) v = clampHi;
        if (v < 0f) v = 0f;
        if (v > 255f) v = 255f;
        return v;
    }

    /** 是否需要规则接管模式（返回 -1 表示不动） */
    public int modeOverride() { return modeOverride; }

    // ---------- 状态采集 ----------
    /**
     * 采一份当前快照。
     * lux 与 bright 由 hook 侧传入（它才有那两个字段），其余在这里取。
     */
    public static AutoState snapshot(float lux, float bright) {
        AutoState s = new AutoState();
        Calendar c = Calendar.getInstance();
        s.hour = c.get(Calendar.HOUR_OF_DAY);
        s.minute = c.get(Calendar.MINUTE);
        s.minuteOfDay = s.hour * 60 + s.minute;
        int w = c.get(Calendar.DAY_OF_WEEK);
        // Calendar：周日=1 … 周六=7；这里统一成 周一=1 … 周日=7
        s.weekday = (w == Calendar.SUNDAY) ? 7 : (w - 1);
        s.lux = lux;
        s.bright = bright;
        s.fgPkg = FG_PKG == null ? "" : FG_PKG;
        s.charging = CHARGING;
        s.batteryPct = BATTERY_PCT;
        s.landscape = LANDSCAPE;
        s.userManual = false;
        return s;
    }

    /** 把方案槽内容载入到生效配置。slotFile 是 App 导出的槽文件 */
    /**
     * 读取第 s 个方案槽，翻译成「生效配置」的文本形式。
     *
     * 为什么返回文本而不是直接写文件：hook 跑在 system_server（uid=1000），
     * 而 /data/system/brightness.conf 属主 root、权限 644，system 写不进去。
     * 所以这里只负责读出+翻译，由调用方决定怎么用（hook 就直接解析进内存）。
     *
     * 槽文件字段：name / mode / points / delta / luxmax / viewmax
     * 生效配置字段：enabled / mode / lux_max / view_max / points / delta_points
     * 两者不同名，必须翻译。
     */
    public static String readSlotAsConf(int s, String slotDir) {
        java.io.File f = new java.io.File(slotDir, "slot" + s + ".conf");
        if (!f.exists() || !f.canRead()) return null;
        try {
            java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(f));
            String mode = "delta", points = "", delta = "", luxmax = "", viewmax = "";
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim().toLowerCase();
                String v = line.substring(eq + 1).trim();
                if ("mode".equals(k)) mode = v;
                else if ("points".equals(k)) points = v;
                else if ("delta".equals(k)) delta = v;
                else if ("luxmax".equals(k)) luxmax = v;
                else if ("viewmax".equals(k)) viewmax = v;
            }
            br.close();
            if (points.length() == 0 && delta.length() == 0) return null;

            StringBuilder sb = new StringBuilder();
            sb.append("enabled=1\n");
            sb.append("mode=").append(mode).append('\n');
            if (luxmax.length() > 0) sb.append("lux_max=").append(luxmax).append('\n');
            if (viewmax.length() > 0) sb.append("view_max=").append(viewmax).append('\n');
            sb.append("points=").append(points).append('\n');
            sb.append("delta_points=").append(delta).append('\n');
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }
}
