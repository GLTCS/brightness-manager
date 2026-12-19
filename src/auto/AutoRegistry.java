package com.operit.lspfix.brightness.auto;

import java.util.ArrayList;
import java.util.List;

/**
 * 条件与动作的唯一登记表。
 *
 * 模块化的核心就在这里：新增一种条件或动作时，
 * 只需要在下方静态块里多写一个 entry，界面会自动出现这个选项，
 * 评估引擎也会自动用上，主流程一个字不改。
 */
public class AutoRegistry {

    /** 一种条件的声明 + 判定逻辑 */
    public interface CondDef {
        String type();
        /** 界面显示名 */
        String label();
        /** 需要哪些参数，逗号分隔说明用；仅作界面提示 */
        String paramHint();
        boolean match(Rule.Cond c, AutoState s);
        /** 一句话描述这条条件，用于卡片上显示 */
        String describe(Rule.Cond c);
    }

    /** 一种动作的声明。实际执行交给 ActCtx，Registry 只负责描述 */
    public interface ActDef {
        String type();
        String label();
        String paramHint();
        /** 是否改系统设置。这里全部为 false，作为硬约束写下 */
        boolean touchesSystem();
        String describe(Rule.Act a);
    }

    /** 动作执行环境：由 hook 侧实现，App 侧不需要实现 */
    public interface ActCtx {
        /** 切换到某个方案槽，slot 0~4 */
        void applySlot(int slot);
        /** 临时禁用模块 */
        void applyDisabled(boolean disabled);
        /** 整体叠加偏移，正值变亮 */
        void applyOffset(float delta);
        /** 固定亮度，目标 1~255 */
        void applyFixed(float target);
        /** 限定上下限，0 表示不限 */
        void applyClamp(float lo, float hi);
        /** 切换模式，true=偏移模式 false=曲线模式 */
        void applyMode(boolean delta);
        /** 模拟开关自动亮度：false 表示模块不再干预亮度写入 */
        void applyAutoIntervene(boolean on);
        /** 回到无规则生效的默认状态 */
        void applyReset();
    }

    private static final List<CondDef> CONDS = new ArrayList<CondDef>();
    private static final List<ActDef> ACTS = new ArrayList<ActDef>();

    static {
        // ---- C1 时间段 ----
        reg(new CondDef() {
            public String type() { return "time"; }
            public String label() { return "时间段"; }
            public String paramHint() { return "从几点到几点"; }
            public boolean match(Rule.Cond c, AutoState s) {
                int a = parseHM(c.get("start", "22:00"));
                int b = parseHM(c.get("end", "06:00"));
                return s.inTimeRange(a, b);
            }
            public String describe(Rule.Cond c) {
                return c.get("start", "22:00") + " - " + c.get("end", "06:00");
            }
        });

        // ---- C2 星期 ----
        reg(new CondDef() {
            public String type() { return "weekday"; }
            public String label() { return "星期"; }
            public String paramHint() { return "哪几天生效"; }
            public boolean match(Rule.Cond c, AutoState s) {
                String v = c.get("days", "");
                if (v.length() == 0) return true;
                String[] arr = v.split(",");
                for (String p : arr) {
                    try { if (Integer.parseInt(p.trim()) == s.weekday) return true; } catch (Throwable ignored) {}
                }
                return false;
            }
            public String describe(Rule.Cond c) {
                String d = c.get("days", "1,2,3,4,5,6,7");
                if (d == null) d = "";
                d = d.trim();
                if (d.length() == 0 || "*".equals(d)) return "每天";
                String[] nm = {"周一", "周二", "周三", "周四", "周五", "周六", "周日"};
                StringBuilder sb = new StringBuilder();
                for (String it : d.split(",")) {
                    int i = -1;
                    try { i = Integer.parseInt(it.trim()); } catch (Throwable t) { }
                    if (i < 1 || i > 7) continue;
                    if (sb.length() > 0) sb.append(' ');
                    sb.append(nm[i - 1]);
                }
                if (sb.length() == 0) return "每天";
                if ("周一 周二 周三 周四 周五 周六 周日".equals(sb.toString())) return "每天";
                return sb.toString();
            }
        });

        // ---- C3 前台应用 ----
        reg(new CondDef() {
            public String type() { return "app"; }
            public String label() { return "前台应用"; }
            public String paramHint() { return "哪个应用在前台时"; }
            public boolean match(Rule.Cond c, AutoState s) {
                String p = c.get("pkg", "");
                return p.length() > 0 && p.equals(s.fgPkg);
            }
            public String describe(Rule.Cond c) { return c.get("pkg", "未选"); }
        });

        // ---- C5 环境光区间 ----
        reg(new CondDef() {
            public String type() { return "lux"; }
            public String label() { return "环境光"; }
            public String paramHint() { return "起作用的亮度区间"; }
            public boolean match(Rule.Cond c, AutoState s) {
                if (s.lux < 0f) return false;
                float lo = f(c.get("min"), 0f);
                float hi = f(c.get("max"), 1e9f);
                return s.lux >= lo && s.lux <= hi;
            }
            public String describe(Rule.Cond c) {
                return c.get("min", "0") + "~" + c.get("max", "∞") + " lux";
            }
        });

        // ---- C6 亮度区间 ----
        reg(new CondDef() {
            public String type() { return "bright"; }
            public String label() { return "屏幕亮度"; }
            public String paramHint() { return "起作用的亮度区间"; }
            public boolean match(Rule.Cond c, AutoState s) {
                if (s.bright < 0f) return false;
                float lo = f(c.get("min"), 0f);
                float hi = f(c.get("max"), 255f);
                return s.bright >= lo && s.bright <= hi;
            }
            public String describe(Rule.Cond c) {
                return c.get("min", "0") + "~" + c.get("max", "255");
            }
        });

        // ---- C7 充电状态 ----
        reg(new CondDef() {
            public String type() { return "charging"; }
            public String label() { return "充电状态"; }
            public String paramHint() { return "充电时或不充电时"; }
            public boolean match(Rule.Cond c, AutoState s) {
                return (c.get("want", "1").equals("1")) == s.charging;
            }
            public String describe(Rule.Cond c) {
                return c.get("want", "1").equals("1") ? "正在充电" : "未充电";
            }
        });

        // ---- C8 屏幕方向 ----
        reg(new CondDef() {
            public String type() { return "orientation"; }
            public String label() { return "屏幕方向"; }
            public String paramHint() { return "横屏或竖屏"; }
            public boolean match(Rule.Cond c, AutoState s) {
                return (c.get("land", "1").equals("1")) == s.landscape;
            }
            public String describe(Rule.Cond c) {
                return c.get("land", "1").equals("1") ? "横屏" : "竖屏";
            }
        });

        // ---- A1 切方案槽 ----
        act(new ActDef() {
            public String type() { return "slot"; }
            public String label() { return "切换到方案"; }
            public String paramHint() { return "选一个方案"; }
            public boolean touchesSystem() { return false; }
            public String describe(Rule.Act a) { return "方案槽 " + (a.getInt("slot", 0) + 1); }
        });

        // ---- A2 临时禁用模块 ----
        act(new ActDef() {
            public String type() { return "disable"; }
            public String label() { return "暂停模块"; }
            public String paramHint() { return "无参数"; }
            public boolean touchesSystem() { return false; }
            public String describe(Rule.Act a) { return "暂停模块干预"; }
        });

        // ---- A3 叠加偏移 ----
        act(new ActDef() {
            public String type() { return "offset"; }
            public String label() { return "叠加偏移"; }
            public String paramHint() { return "负值变暗，正值变亮"; }
            public boolean touchesSystem() { return false; }
            public String describe(Rule.Act a) {
                float d = a.getFloat("delta", 0f);
                return "偏移 " + (d >= 0 ? "+" : "") + (int) d;
            }
        });

        // ---- A4 固定亮度 ----
        act(new ActDef() {
            public String type() { return "fixed"; }
            public String label() { return "固定亮度"; }
            public String paramHint() { return "固定到第几档"; }
            public boolean touchesSystem() { return false; }
            public String describe(Rule.Act a) { return "固定 " + a.getInt("target", 120); }
        });

        // ---- A5 限定上下限 ----
        act(new ActDef() {
            public String type() { return "clamp"; }
            public String label() { return "限制亮度范围"; }
            public String paramHint() { return "最低和最高亮度"; }
            public boolean touchesSystem() { return false; }
            public String describe(Rule.Act a) {
                int lo = a.getInt("lo", 0), hi = a.getInt("hi", 0);
                return "范围 " + (lo == 0 ? "不限" : lo) + "~" + (hi == 0 ? "不限" : hi);
            }
        });

        // ---- A6 切换模式 ----
        act(new ActDef() {
            public String type() { return "mode"; }
            public String label() { return "切换模式"; }
            public String paramHint() { return "曲线模式或偏移模式"; }
            public boolean touchesSystem() { return false; }
            public String describe(Rule.Act a) {
                return a.get("delta", "1").equals("1") ? "偏移模式" : "曲线模式";
            }
        });

        // ---- A7 模拟开关自动亮度 ----
        act(new ActDef() {
            public String type() { return "auto"; }
            public String label() { return "模块亮度接管"; }
            public String paramHint() { return "接管或交还原生"; }
            public boolean touchesSystem() { return false; }
            public String describe(Rule.Act a) {
                return a.get("on", "1").equals("1") ? "模块接管亮度" : "交还原生亮度";
            }
        });
    }

    private static void reg(CondDef d) { CONDS.add(d); }
    private static void act(ActDef d) { ACTS.add(d); }

    public static List<CondDef> conds() { return CONDS; }
    public static List<ActDef> acts() { return ACTS; }

    public static CondDef condDef(String type) {
        for (CondDef d : CONDS) if (d.type().equals(type)) return d;
        return null;
    }

    public static ActDef actDef(String type) {
        for (ActDef d : ACTS) if (d.type().equals(type)) return d;
        return null;
    }

    /** 条件描述，界面卡片直接用。找不到对应类型时退回类型名 */
    public static String condDesc(Rule.Cond c) {
        if (c == null) return "";
        CondDef d = condDef(c.type);
        return d == null ? c.type : d.describe(c);
    }

    /** 动作描述，界面卡片直接用 */
    public static String actDesc(Rule.Act a) {
        if (a == null) return "";
        ActDef d = actDef(a.type);
        return d == null ? a.type : d.describe(a);
    }

    /** 判定一条规则是否命中 */
    public static boolean matches(Rule r, AutoState s) {
        if (!r.enabled || r.conds.isEmpty()) return false;
        if (r.matchAll) {
            for (Rule.Cond c : r.conds) {
                CondDef d = condDef(c.type);
                if (d == null || !d.match(c, s)) return false;
            }
            return true;
        }
        for (Rule.Cond c : r.conds) {
            CondDef d = condDef(c.type);
            if (d != null && d.match(c, s)) return true;
        }
        return false;
    }

    private static int parseHM(String hm) {
        try {
            int c = hm.indexOf(':');
            int h = Integer.parseInt(hm.substring(0, c).trim());
            int m = Integer.parseInt(hm.substring(c + 1).trim());
            return h * 60 + m;
        } catch (Throwable t) { return 0; }
    }

    private static float f(String s, float def) {
        if (s == null) return def;
        try { return Float.parseFloat(s.trim()); } catch (Throwable t) { return def; }
    }
}
