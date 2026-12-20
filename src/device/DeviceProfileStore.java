package com.operit.lspfix.brightness.device;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;

/**
 * 机型档案的采集与缓存。
 * 采集失败不抛异常（返回部分档案），由调用方决定哪些功能可用。
 */
public class DeviceProfileStore {

    /** 档案缓存路径（App 私有目录） */
    public static File file(File filesDir) {
        return new File(filesDir, "device_profile.json");
    }

    /** 读缓存档案；没有返回 null */
    public static DeviceProfile load(File filesDir) {
        File f = file(filesDir);
        if (!f.exists()) return null;
        try {
            String text = read(f);
            DeviceProfile p = new DeviceProfile();
            org.json.JSONObject o = new org.json.JSONObject(text);
            p.model = o.optString("device", "");
            p.brand = o.optString("brand", "");
            p.android = o.optString("android", "");
            p.sensorMaxRange = (float) o.optDouble("sensorMaxRange", -1);
            p.sensor = o.optString("sensor", "");
            p.systemCurve = o.optString("system_curve", "");
            p.curveSource = o.optString("curve_source", "");
            p.nameZh = o.optString("name_zh", "");
            p.nameEn = o.optString("name_en", "");
            p.notesZh = o.optString("notes_zh", "");
            p.notesEn = o.optString("notes_en", "");
            p.verified = o.optBoolean("verified", false);
            return p;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 保存档案（本地） */
    public static boolean save(File filesDir, DeviceProfile p) {
        try {
            FileOutputStream o = new FileOutputStream(file(filesDir), false);
            o.write(p.toJson().getBytes("UTF-8"));
            o.close();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 本机采集（App 侧；hook 导出的原厂曲线从 /data/system/brightness_system.conf 读）。
     * 这一步只读系统状态，不改任何东西。
     */
    public static DeviceProfile collect(android.content.Context ctx) {
        DeviceProfile p = new DeviceProfile();
        p.model = android.os.Build.MODEL == null ? "" : android.os.Build.MODEL;
        p.brand = android.os.Build.BRAND == null ? "" : android.os.Build.BRAND;
        p.android = String.valueOf(android.os.Build.VERSION.SDK_INT);
        try {
            android.hardware.SensorManager sm = (android.hardware.SensorManager)
                    ctx.getSystemService(android.content.Context.SENSOR_SERVICE);
            android.hardware.Sensor s = sm.getDefaultSensor(android.hardware.Sensor.TYPE_LIGHT);
            if (s != null) {
                p.sensorMaxRange = s.getMaximumRange();
                p.sensor = s.getName() == null ? "" : s.getName();
            }
        } catch (Throwable ignored) {}
        try {
            File exported = new File("/data/system/brightness_system.conf");
            if (exported.exists() && exported.canRead()) {
                String text = read(exported);
                for (String line : text.split("\n")) {
                    line = line.trim();
                    if (line.startsWith("points=")) {
                        p.systemCurve = line.substring(7).trim();
                        p.curveSource = "hook";
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return p;
    }

    /** 拉社区库同机型 JSON（网络失败返回 null，档案照用） */
    public static org.json.JSONObject fetchCommunity(String url) {
        try {
            java.net.URL u = new java.net.URL(url);
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) u.openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(5000);
            c.setRequestProperty("User-Agent", "brightness-manager");
            if (c.getResponseCode() != 200) return null;
            BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = br.readLine()) != null) sb.append(l).append('\n');
            br.close();
            return new org.json.JSONObject(sb.toString());
        } catch (Throwable t) {
            return null;
        }
    }

    private static String read(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        StringBuilder sb = new StringBuilder();
        byte[] b = new byte[4096];
        int n;
        while ((n = in.read(b)) > 0) sb.append(new String(b, 0, n, "UTF-8"));
        in.close();
        return sb.toString();
    }
}
