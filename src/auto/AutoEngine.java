package com.operit.lspfix.brightness.auto;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 规则评估引擎。
 *
 * 职责只有三件：
 *   1. 拿当前快照判定哪些规则命中
 *   2. 按优先级选出最终生效的那些
 *   3. 把命中集合交给 ActCtx 应用；没有命中的就回默认
 *
 * 它不直接改任何系统状态，全部通过 ActCtx 接口转手，
 * 这样同一套引擎既能在 hook 里用，也能在 App 里做预演。
 */
public class AutoEngine {

    /** 当前生效的规则 id 集合，用于判断是否需要重新应用 */
    private String appliedKey = "";
    private long lastRuleMtime = -1L;
    private List<Rule> cached = new ArrayList<Rule>();

    /**
     * 每轮驱动。由 hook 的 watcher 每秒调用。
     * 返回 true 表示本轮的生效结果与上轮不同（供外部决定是否重算亮度）。
     */
    public boolean tick(AutoState s, AutoRegistry.ActCtx ctx, String confPath) {
        // 配置变了就重读，否则用缓存，避免每秒读磁盘
        // 用 时间戳 + 长度 做指纹，避免同一秒内改内容时漏读
        long mt = -1L;
        try {
            File f = new File(confPath);
            mt = f.exists() ? (f.lastModified() * 1000L + f.length()) : -1L;
        } catch (Throwable ignored) {}
        if (mt != lastRuleMtime) {
            lastRuleMtime = mt;
            cached = RuleStore.load(confPath);
        }

        // 用户手动改过亮度：所有规则让位，但不修改用户保存的方案
        if (s.userManual) {
            if (!"|manual|".equals(appliedKey)) {
                appliedKey = "|manual|";
                ctx.applyReset();
                return true;
            }
            return false;
        }

        List<Rule> hit = new ArrayList<Rule>();
        for (Rule r : cached) {
            if (AutoRegistry.matches(r, s)) hit.add(r);
        }

        // 按优先级降序，同优先级保持原顺序（稳定）
        java.util.Collections.sort(hit, new java.util.Comparator<Rule>() {
            public int compare(Rule a, Rule b) {
                return b.priority - a.priority;
            }
        });

        StringBuilder key = new StringBuilder("|");
        for (Rule r : hit) key.append(sig(r)).append(';');
        String newKey = key.toString();

        if (newKey.equals(appliedKey)) return false;   // 没变化，不动
        appliedKey = newKey;

        // 先回到默认，再把命中的动作按优先级从低到高依次叠加
        // 这样高优先级的动作最后写入，自然覆盖低优先级
        ctx.applyReset();
        for (int i = hit.size() - 1; i >= 0; i--) {
            for (Rule.Act a : hit.get(i).acts) applyAct(a, ctx);
        }
        return true;
    }

    /**
     * 规则的完整签名：id + 优先级 + 全部动作及其参数。
     *
     * 早期只比较 id，会漏掉「规则没换但参数改了」这种情况：
     * 用户在界面上把固定亮度从 100 改成 120，命中集合没变，
     * 引擎误判为“无变化”直接返回，新参数永远不生效。
     */
    private static String sig(Rule r) {
        StringBuilder b = new StringBuilder(r.id);
        b.append('#').append(r.priority);
        for (Rule.Act a : r.acts) {
            b.append('|').append(a.type);
            for (String[] p : a.params) {
                if (p.length >= 2) b.append(',').append(p[0]).append('=').append(p[1]);
            }
        }
        return b.toString();
    }

    /** 把单个动作交给执行环境 */
    private void applyAct(Rule.Act a, AutoRegistry.ActCtx ctx) {
        if (a == null || a.type.length() == 0) return;
        if ("slot".equals(a.type)) {
            ctx.applySlot(a.getInt("slot", 0));
        } else if ("disable".equals(a.type)) {
            ctx.applyDisabled(true);
        } else if ("offset".equals(a.type)) {
            ctx.applyOffset(a.getFloat("delta", 0f));
        } else if ("fixed".equals(a.type)) {
            ctx.applyFixed(a.getFloat("target", 120f));
        } else if ("clamp".equals(a.type)) {
            ctx.applyClamp(a.getFloat("lo", 0f), a.getFloat("hi", 0f));
        } else if ("mode".equals(a.type)) {
            ctx.applyMode("1".equals(a.get("delta", "1")));
        } else if ("auto".equals(a.type)) {
            ctx.applyAutoIntervene("1".equals(a.get("on", "1")));
        }
        // 未知类型忽略，保证以后降级安装不会崩
    }

    /** 配置被外部改动后强制下轮重读 */
    public void invalidate() {
        lastRuleMtime = -1L;
        appliedKey = "";
    }

    public List<Rule> rules() { return cached; }
}
