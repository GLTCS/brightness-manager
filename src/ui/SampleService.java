package com.operit.lspfix.brightness;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.IBinder;
import android.provider.Settings;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;

/** 前台服务：持续采集环境光 lux 与系统实际亮度，写入 samples.csv。 */
public class SampleService extends Service implements SensorEventListener {

    public static final String CH_ID = "brightcurve_sample";
    public static final String FILE_NAME = "samples.csv";
    private static final long MAX_BYTES = 6L * 1024 * 1024;
    /** 累计活跃时长窗口：24 小时（熄屏不计，用间隔阈值区分） */
    public static final long ACTIVE_WINDOW_MS = 24L * 60L * 60L * 1000L;
    /** 相邻样本间隔超过此值视为“不在使用”，不计入活跃时长 */
    public static final long ACTIVE_GAP_MS = 12000L;

    private SensorManager sm;
    private Sensor light;
    private File file;
    private float lastLux = -1f;
    private int lastB = -1;
    private long lastTs = 0L;

    public static File sampleFile(android.content.Context c) {
        return new File(c.getFilesDir(), FILE_NAME);
    }

    @Override
    public IBinder onBind(Intent i) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        file = sampleFile(this);

        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(CH_ID, "亮度采样", NotificationManager.IMPORTANCE_MIN);
        ch.setShowBadge(false);
        if (nm != null) nm.createNotificationChannel(ch);

        Notification n = new Notification.Builder(this, CH_ID)
                .setContentTitle("亮度曲线采集中")
                .setContentText("记录环境光与系统亮度")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setOngoing(true)
                .build();
        startForeground(0x2A, n);

        sm = (SensorManager) getSystemService(SENSOR_SERVICE);
        light = sm != null ? sm.getDefaultSensor(Sensor.TYPE_LIGHT) : null;
        if (light != null) sm.registerListener(this, light, SensorManager.SENSOR_DELAY_UI);
    }

    @Override
    public void onStart(Intent intent, int flags) { }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) { return START_STICKY; }

    @Override
    public void onDestroy() {
        if (sm != null) sm.unregisterListener(this);
        super.onDestroy();
    }

    @Override
    public void onSensorChanged(SensorEvent e) {
        try {
            long now = System.currentTimeMillis();
            float lux = e.values[0];
            int b = Settings.System.getInt(getContentResolver(), "screen_brightness", -1);
            int mode = Settings.System.getInt(getContentResolver(), "screen_brightness_mode", 0);
            if (b < 0 || lux <= 0f) return;

            // 去抖：lux 变化不到 ±3% 且亮度没变，不记
            if (lastLux > 0f && now - lastTs < 400) {
                float r = lux / lastLux;
                if (r > 0.97f && r < 1.03f && b == lastB) return;
            }
            lastLux = lux;
            lastB = b;
            lastTs = now;

            append(lux, b, mode);
        } catch (Throwable ignored) {
        }
    }

    private void append(float lux, int b, int mode) throws Exception {
        // 原来「超过 6MB 就每次采样全量重写 4MB」——重写跑在传感器回调线程上，
        // 与界面叠加后会把 Activity 拖进 ANR。改为每 4000 条才真正检查/修剪一次。
        if (++trimTick % 4000 == 0) truncateByWindow();
        FileOutputStream out = new FileOutputStream(file, true);
        String line = String.format(java.util.Locale.US, "%.2f,%d,%d,%d\n",
                lux, b, mode, System.currentTimeMillis());
        out.write(line.getBytes("UTF-8"));
        out.close();
    }

    private int trimTick = 0;

    /**
     * 按“累计活跃 24 小时”修剪：从尾部往前累加间隔，间隔>12s 视为不在使用不计，
     * 累满 24 小时为止，之前的全部丢弃。这样窗口是实际使用时长，不是墙钟时间。
     */
    private void truncateByWindow() {
        try {
            List<String> lines = new ArrayList<String>();
            BufferedReader br = new BufferedReader(new FileReader(file));
            String l;
            while ((l = br.readLine()) != null) lines.add(l);
            br.close();
            int n = lines.size();
            if (n < 100) return;

            long acc = 0L;
            long prev = -1L;
            int keepFrom = 0;
            for (int i = n - 1; i >= 0; i--) {
                long ts = tsOf(lines.get(i));
                if (ts <= 0L) { keepFrom = i; continue; }
                if (prev > 0L && ts < prev) {
                    long gap = prev - ts;
                    if (gap <= ACTIVE_GAP_MS) acc += gap;
                }
                prev = ts;
                keepFrom = i;
                if (acc >= ACTIVE_WINDOW_MS) break;
            }
            if (keepFrom <= 0) return;   // 不用裁

            FileOutputStream out = new FileOutputStream(file, false);
            for (int i = keepFrom; i < n; i++) {
                out.write((lines.get(i) + "\n").getBytes("UTF-8"));
            }
            out.close();
        } catch (Throwable ignored) {
        }
    }

    /** 取一行末列的时间戳 */
    private long tsOf(String line) {
        try {
            int c = line.lastIndexOf(',');
            if (c <= 0) return -1L;
            return Long.parseLong(line.substring(c + 1).trim());
        } catch (Throwable t) {
            return -1L;
        }
    }

    private void truncateHalf() {
        try {
            List<String> lines = new ArrayList<String>();
            BufferedReader br = new BufferedReader(new FileReader(file));
            String l;
            while ((l = br.readLine()) != null) lines.add(l);
            br.close();
            int from = lines.size() / 2;
            FileOutputStream out = new FileOutputStream(file, false);
            for (int i = from; i < lines.size(); i++) {
                out.write((lines.get(i) + "\n").getBytes("UTF-8"));
            }
            out.close();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onAccuracyChanged(Sensor s, int a) { }
}
