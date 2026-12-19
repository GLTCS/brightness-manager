package com.operit.lspfix.brightness.auto;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.List;

/**
 * 规则的落盘与读取。
 *
 * 格式沿用现有 profiles.conf 的朴素风格（一行一个键值），不引入 JSON：
 * 安卓系统环境里自己写 JSON 解析容易出新坑，而这个格式已经跑了很多版本。
 *
 * 行格式：
 *   rule=r1                         开始一条规则
 *   name=夜间
 *   enabled=1
 *   priority=10
 *   match=all                       条件之间 且/或
 *   cond=time|start=22:00|end=06:00  一个条件
 *   act=slot|slot=1                 一个动作
 */
public class RuleStore {

    public static final String CONF_RULES = "/data/system/brightness_rules.conf";

    /** 读全部规则。文件不存在返回空表，不抛异常。仅 hook 侧可用 */
    public static List<Rule> load(String path) {
        List<Rule> out = new ArrayList<Rule>();
        File f = new File(path);
        if (!f.exists() || !f.canRead()) return out;
        try {
            BufferedReader br = new BufferedReader(new FileReader(f));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            br.close();
            return parse(sb.toString());
        } catch (Throwable t) {
            return out;
        }
    }

    /**
     * 从文本解析规则。
     * App 侧读不到 /data/system，只能 root 抓文本过来，所以解析必须能独立调。
     */
    public static List<Rule> parse(String text) {
        List<Rule> out = new ArrayList<Rule>();
        if (text == null) return out;
        Rule cur = null;
        try {
            String[] lines = text.split("\n");
            for (String raw : lines) {
                String line = raw.trim();
                if (line.length() == 0 || line.startsWith("#")) continue;
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim().toLowerCase();
                String v = line.substring(eq + 1).trim();

                if ("rule".equals(k)) {
                    cur = new Rule();
                    cur.id = v;
                    out.add(cur);
                    continue;
                }
                if (cur == null) continue;

                if ("name".equals(k)) cur.name = v;
                else if ("enabled".equals(k)) cur.enabled = !("0".equals(v) || "false".equalsIgnoreCase(v));
                else if ("priority".equals(k)) { try { cur.priority = Integer.parseInt(v); } catch (Throwable ignored) {} }
                else if ("match".equals(k)) cur.matchAll = !"any".equalsIgnoreCase(v);
                else if ("cond".equals(k)) {
                    Rule.Cond c = parseCond(v);
                    if (c != null) cur.conds.add(c);
                } else if ("act".equals(k)) {
                    Rule.Act a = parseAct(v);
                    if (a != null) cur.acts.add(a);
                }
            }
        } catch (Throwable t) {
            // 读失败就当空表，不能让一条坏行拖死整个模块
        }
        return out;
    }

    private static Rule.Cond parseCond(String v) {
        String[] seg = v.split("\\|");
        if (seg.length == 0 || seg[0].trim().length() == 0) return null;
        Rule.Cond c = new Rule.Cond(seg[0].trim());
        for (int i = 1; i < seg.length; i++) {
            int eq = seg[i].indexOf('=');
            if (eq <= 0) continue;
            c.set(seg[i].substring(0, eq).trim(), seg[i].substring(eq + 1).trim());
        }
        return c;
    }

    private static Rule.Act parseAct(String v) {
        String[] seg = v.split("\\|");
        if (seg.length == 0 || seg[0].trim().length() == 0) return null;
        Rule.Act a = new Rule.Act(seg[0].trim());
        for (int i = 1; i < seg.length; i++) {
            int eq = seg[i].indexOf('=');
            if (eq <= 0) continue;
            a.set(seg[i].substring(0, eq).trim(), seg[i].substring(eq + 1).trim());
        }
        return a;
    }

    /**
     * 把规则序列化成文本。
     * 单独抽出来是因为 App 侧没有 /data/system 的写权限，
     * 只能拿到文本后走 root 写入，不能直接调 save()。
     */
    public static String dump(List<Rule> rules) {
        StringBuilder sb = new StringBuilder();
        sb.append("# 亮度管理 自动化规则，由 App 生成\n");
        for (Rule r : rules) {
            sb.append("rule=").append(r.id).append('\n');
            sb.append("name=").append(r.name).append('\n');
            sb.append("enabled=").append(r.enabled ? 1 : 0).append('\n');
            sb.append("priority=").append(r.priority).append('\n');
            sb.append("match=").append(r.matchAll ? "all" : "any").append('\n');
            for (Rule.Cond c : r.conds) sb.append("cond=").append(flat(c.type, c.params)).append('\n');
            for (Rule.Act a : r.acts) sb.append("act=").append(flat(a.type, a.params)).append('\n');
            sb.append('\n');
        }
        return sb.toString();
    }

    /** 写全部规则。失败返回 false，不抛异常。仅 hook 侧（system_server）可用 */
    public static boolean save(String path, List<Rule> rules) {
        String text = dump(rules);
        FileOutputStream os = null;
        try {
            os = new FileOutputStream(path, false);
            os.write(text.getBytes("UTF-8"));
            os.close();
            return true;
        } catch (Throwable t) {
            try { if (os != null) os.close(); } catch (Throwable ignored) {}
            return false;
        }
    }

    private static String flat(String type, List<String[]> params) {
        StringBuilder sb = new StringBuilder(type);
        for (String[] p : params) {
            if (p.length < 2) continue;
            sb.append('|').append(p[0]).append('=').append(p[1]);
        }
        return sb.toString();
    }

    /** 生成一个新的规则 id，保证不与现有重复 */
    public static String newId(List<Rule> rules) {
        int max = 0;
        for (Rule r : rules) {
            String id = r.id;
            if (id != null && id.startsWith("r")) {
                try {
                    int n = Integer.parseInt(id.substring(1));
                    if (n > max) max = n;
                } catch (Throwable ignored) {}
            }
        }
        return "r" + (max + 1);
    }
}
