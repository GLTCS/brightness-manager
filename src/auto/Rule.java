package com.operit.lspfix.brightness.auto;

import java.util.ArrayList;
import java.util.List;

/**
 * 一条自动化规则 = 条件列表 + 动作列表 + 优先级 + 开关。
 *
 * 设计意图：规则本身不知道任何具体条件或动作的类型，
 * 只用 id + 参数的形式存，解释工作交给 Registry。
 * 这样以后新增一种条件/动作，Rule 类一个字都不用改。
 */
public class Rule {
    /** 唯一标识，形如 r1 / r2。用于界面操作和配置持久化 */
    public String id = "";
    /** 用户可改的名字，空则界面自动生成 */
    public String name = "";
    /** 启用开关 */
    public boolean enabled = true;
    /** 数值越大越优先。同时命中时取大者 */
    public int priority = 0;
    /** 条件之间是「且」还是「或」 */
    public boolean matchAll = true;

    public final List<Cond> conds = new ArrayList<Cond>();
    public final List<Act> acts = new ArrayList<Act>();

    /** 一个条件实例：类型 id + 参数表（如 start=22:00, end=06:00） */
    public static class Cond {
        public String type = "";
        public final List<String[]> params = new ArrayList<String[]>();

        public Cond() {}
        public Cond(String type) { this.type = type; }

        public String get(String key) {
            for (String[] p : params) if (p.length >= 2 && key.equals(p[0])) return p[1];
            return null;
        }

        public String get(String key, String def) {
            String v = get(key);
            return v == null ? def : v;
        }

        public void set(String key, String value) {
            for (String[] p : params) {
                if (p.length >= 2 && key.equals(p[0])) { p[1] = value; return; }
            }
            params.add(new String[]{key, value});
        }
    }

    /** 一个动作实例：类型 id + 参数表（如 slot=2 或 target=200） */
    public static class Act {
        public String type = "";
        public final List<String[]> params = new ArrayList<String[]>();

        public Act() {}
        public Act(String type) { this.type = type; }

        public String get(String key) {
            for (String[] p : params) if (p.length >= 2 && key.equals(p[0])) return p[1];
            return null;
        }

        public String get(String key, String def) {
            String v = get(key);
            return v == null ? def : v;
        }

        public int getInt(String key, int def) {
            try { return Integer.parseInt(get(key)); } catch (Throwable t) { return def; }
        }

        public float getFloat(String key, float def) {
            try { return Float.parseFloat(get(key)); } catch (Throwable t) { return def; }
        }

        public void set(String key, String value) {
            for (String[] p : params) {
                if (p.length >= 2 && key.equals(p[0])) { p[1] = value; return; }
            }
            params.add(new String[]{key, value});
        }
    }

    public boolean isEmpty() { return conds.isEmpty() && acts.isEmpty(); }
}
