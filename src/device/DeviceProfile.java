package com.operit.lspfix.brightness.device;

import org.json.JSONObject;

/**
 * 本机机型档案（C2 核心）。
 *
 * 设计原则（2026-12-20 与用户确认）：
 *  - 本机自采是第一数据源：传感器量程 / 原厂曲线 / nits 表，全部本机可采，
 *    不上报也全功能可用。
 *  - 社区库（config/devices/<MODEL>.json）只是补充：调优建议（notes）与
 *    本机读不到时的兜底曲线。
 *  - 档案存 App 私有目录，全部字段可查看可复制；上报永远自愿。
 *
 * 字段与 config/devices/*.json 保持同一 schema，方便直接上报。
 */
public class DeviceProfile {

    // ---- 本机自采（一定有）----
    public String model = "";            // Build.MODEL
    public String brand = "";            // Build.BRAND
    public String android = 0 + "";      // SDK 版本
    public float sensorMaxRange = -1f;   // 光传感器量程
    public String sensor = "";           // 传感器型号
    public String systemCurve = "";      // 原厂曲线 "x:y,..."（hook 读 DisplayDeviceConfig）
    public String curveSource = "";      // hook / builtin / ""（读不到）

    // ---- 社区库补充（可有可无）----
    public String nameZh = "";
    public String nameEn = "";
    public String notesZh = "";          // ROM 坑与调优建议
    public String notesEn = "";
    public boolean verified = false;     // 社区已收录并人工确认
    public String communityCurve = "";   // 社区库曲线（仅本机读不到时兜底）

    /** 本机采集成功、足以全功能运行的最低要求 */
    public boolean localComplete() {
        return sensorMaxRange > 0f && systemCurve.length() > 0;
    }

    /** 序列化成本地档案 JSON（= 上报内容 = 可复制核对的内容） */
    public String toJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("device", model);
            o.put("brand", brand);
            o.put("android", android);
            o.put("sensorMaxRange", sensorMaxRange);
            o.put("sensor", sensor);
            o.put("system_curve", systemCurve);
            o.put("curve_source", curveSource);
            if (nameZh.length() > 0) o.put("name_zh", nameZh);
            if (nameEn.length() > 0) o.put("name_en", nameEn);
            if (notesZh.length() > 0) o.put("notes_zh", notesZh);
            if (notesEn.length() > 0) o.put("notes_en", notesEn);
            o.put("verified", verified);
            return o.toString(2);
        } catch (Throwable t) {
            return "{}";
        }
    }

    /** 从社区库 JSON 合并（本地字段优先，社区只补 notes/name/verified/兜底曲线） */
    public void mergeCommunity(JSONObject o) {
        if (o == null) return;
        try {
            if (o.has("name_zh")) nameZh = o.getString("name_zh");
            if (o.has("name_en")) nameEn = o.getString("name_en");
            if (o.has("notes_zh")) notesZh = o.getString("notes_zh");
            if (o.has("notes_en")) notesEn = o.getString("notes_en");
            verified = o.optBoolean("verified", false);
            Object sc = o.opt("system_curve");
            if (sc != null) communityCurve = sc.toString();
        } catch (Throwable ignored) {}
    }

    /** 生成给用户 AI 看的指导文档（用户复制给自己的 AI，AI 按此生成/修改档案） */
    public String aiGuide() {
        StringBuilder sb = new StringBuilder();
        sb.append("# brightness-manager 机型档案修改指导\n\n");
        sb.append("你是用户的配置助手。请按下面的 JSON schema 检查/生成机型配置文件。\n");
        sb.append("输出一个合法 JSON 即可，用户会导入 brightness-manager App 验证。\n\n");
        sb.append("## schema\n");
        sb.append("- device: string, 必填, Build.MODEL（如 NX769J）\n");
        sb.append("- brand: string, 可选\n");
        sb.append("- android: string, 可选, 如 \"14\"\n");
        sb.append("- sensorMaxRange: number, 必填, 光传感器最大量程(lux)\n");
        sb.append("- sensor: string, 可选, 传感器型号\n");
        sb.append("- system_curve: string, 必填, 格式 \"lux:brightness,lux:brightness,...\"\n");
        sb.append("  从暗到亮 3~9 个点，单调不减，brightness 范围 0~255\n");
        sb.append("- notes_zh / notes_en: string, 可选, 该机型的已知问题与调优建议\n");
        sb.append("- verified: boolean, 填 false（由维护者确认后改 true）\n\n");
        sb.append("## 本机当前档案（可直接作为起点）\n");
        sb.append(toJson()).append('\n');
        sb.append("\n## 校验规则（AI 生成前自检）\n");
        sb.append("1. system_curve 的 lux 必须严格递增\n");
        sb.append("2. brightness 值在 0~255 之间\n");
        sb.append("3. sensorMaxRange > 0\n");
        sb.append("4. 不要发明本机没有的信息；不确定的字段留空\n");
        sb.append("\n## 上报\n");
        sb.append("改好后用户可以选择：在 App 设置页上报到 GitHub Issue，或仅本地使用。\n");
        return sb.toString();
    }
}
