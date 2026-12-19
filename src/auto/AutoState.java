package com.operit.lspfix.brightness.auto;

/**
 * 一次评估的输入快照。
 *
 * 铁律：条件类不得自己去读系统。所有需要的值都从这份快照拿。
 * 原因有三：一处采集多处复用、便于离线自测、避免每个条件各自开销。
 */
public class AutoState {
    /** 当前时刻：时、分、星期（1=周一 … 7=周日） */
    public int hour = 0;
    public int minute = 0;
    public int weekday = 1;
    /** 当前分钟数 0~1439，方便时间区间比较 */
    public int minuteOfDay = 0;

    /** 前台应用包名，拿不到为空串 */
    public String fgPkg = "";

    /** 环境光 lux，拿不到为负 */
    public float lux = -1f;

    /** 当前屏幕亮度档位 0~255，拿不到为负 */
    public float bright = -1f;

    /** 电池：是否充电、电量百分比 */
    public boolean charging = false;
    public int batteryPct = 100;

    /** 屏幕是否横屏 */
    public boolean landscape = false;

    /**
     * 用户刚手动调过亮度时为 true。
     * 用途：所有规则都退让，不抢用户的手动操作。
     */
    public boolean userManual = false;

    public AutoState() {}

    /** 取当前分钟数（把时间换算成 0~1439） */
    public static int toMinuteOfDay(int h, int m) {
        return h * 60 + m;
    }

    /**
     * 判断当前时间是否落在区间内，支持跨零点。
     * 例：22:00~06:00 这种跨夜的区间要能正确命中。
     */
    public boolean inTimeRange(int startMin, int endMin) {
        if (startMin == endMin) return false;
        if (startMin < endMin) return minuteOfDay >= startMin && minuteOfDay < endMin;
        // 跨零点：22:00~06:00
        return minuteOfDay >= startMin || minuteOfDay < endMin;
    }
}
