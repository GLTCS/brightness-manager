package com.operit.lspfix.brightness;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Locale;

import com.operit.lspfix.brightness.auto.AutoRegistry;
import com.operit.lspfix.brightness.auto.Rule;
import com.operit.lspfix.brightness.auto.RuleStore;
import com.operit.lspfix.brightness.auto.RuleEditDialog;

public class CurveActivity extends Activity implements CurveView.Listener, SensorEventListener {

    private static final int C_BG = 0xFF0C0E12;
    private static final int C_CARD = 0xFF171A21;
    private static final int C_ACCENT = 0xFF5B9DFF;
    private static final int C_TEXT = 0xFFE8ECF2;
    private static final int C_DIM = 0xFF8A93A3;
    private static final int C_RED = 0xFFFF5252;

    private static final String REPO = "GLTCS/brightness-manager";
    private static final String LATEST_URL = "https://raw.githubusercontent.com/" + REPO + "/main/config/latest.json";
    private static final String DEVICES_URL = "https://raw.githubusercontent.com/" + REPO + "/main/config/devices/";
    private static final String REPO_URL = "https://github.com/" + REPO;

    private CurveView cv;
    private TextView info, tvDirty, tvDetail, tvRoot, tvLegend, tvRunningTag;
    private TextView btnHelp;
    private Button btnMode, btnSave, btnReset;
    private View dotUpdate;
    private View btnUndo, btnRedo, btnOrigin, btnFlat;
    /** 当前激活的方案名（空 = 未使用方案，标题区回退显示模式名） */
    private volatile String activeProfile = "";
    /** 保护 slot0 文件的读改写，避免「保存方案」与「记住生效方案」互相覆盖 */
    private final Object slot0Lock = new Object();
    /** 方案槽数量 */
    private static final int PROFILE_SLOTS = 5;
    private TextView tvFormula;
    private RangeSlider slider;
    private boolean manualRange = false;   // 滑块拖过→手动优先，自动退让

    private SensorManager sm;
    private Sensor light;
    private float lux = -1f;
    private boolean dirty = false;
    private boolean samplingOn = false;
    /** 采样档位：0=关闭  1=跟随软件  2=始终在后台 */
    private int samplingMode = 1;
    private boolean floatTip = true;
    private int sampleCount = 0;
    private long sampleSpanMs = 0L;
    private float sampleMaxLux = 0f;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private static final float[] DEF_X = {0f, 10f, 50f, 100f, 220f, 420f, 1500f, 3000f, 5000f};
    private static final float[] DEF_Y = {10f, 60f, 96f, 118f, 127f, 145f, 159f, 199f, 255f};
    private static final float[] DEFF_X = {0f, 10f, 50f, 100f, 220f, 420f, 1500f, 3000f, 5000f};
    private static final float[] DEFF_Y = {0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f};

    private float[] absX = DEF_X.clone(), absY = DEF_Y.clone();
    private float[] dlX = DEFF_X.clone(), dlY = DEFF_Y.clone();

    // 本次打开软件时的基线（用于没保存过时的重置）
    private float[] baseAbsX = null, baseAbsY = null;
    /** 曲线模式是否真的保存过绝对曲线（未保存则不画「已保存」线） */
    private boolean absSaved = false;
    /** 配置里真正保存的模式（决定曲线模式「已保存」到底是绝对曲线还是原生+偏移） */
    private boolean savedIsDelta = false;
    private float[] baseDlX = null, baseDlY = null;
    private boolean baseDelta = false;

    // 「已保存」曲线的独立快照：只由 loadConf 与保存成功写入。
    // 专供曲线模式的「保存曲线」绘制，不再借用 dlX/dlY
    // （dlX/dlY 是编辑缓冲，在偏移模式拖一次就被写成临时曲线）
    private float[] savedAbsX = null, savedAbsY = null;
    private float[] savedDlX = null, savedDlY = null;

    // 「已保存内容」的原始字符串缓存：比对只在内存里做，绝不在主线程读文件。
    // 只由 loadConf（读配置）与 save（保存成功）写入。
    private boolean savedConfExists = false;
    private String savedModeStr = null, savedPtsStr = null, savedDeltaStr = null;

    private final ArrayList<String> undoStackA = new ArrayList<String>();
    private final ArrayList<String> redoStackA = new ArrayList<String>();
    private final ArrayList<String> undoStackD = new ArrayList<String>();
    private final ArrayList<String> redoStackD = new ArrayList<String>();
    private String lastStateA = "";
    private String lastStateD = "";

    private ArrayList<String> undoStack() { return cv.isDelta() ? undoStackD : undoStackA; }
    private ArrayList<String> redoStack() { return cv.isDelta() ? redoStackD : redoStackA; }
    private String lastState() { return cv.isDelta() ? lastStateD : lastStateA; }
    private void setLastState(String v) { if (cv.isDelta()) lastStateD = v; else lastStateA = v; }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(0xFF06080B);
        getWindow().setNavigationBarColor(0xFF06080B);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        buildTitleBar(root);
        buildRows(root);
        buildLearnBar(root);
        buildInfoBox(root);
        buildChart(root);
        setContentView(root);

        new Thread(new Runnable() {
            public void run() { runRoot("rm -f " + PREVIEW); }
        }).start();

        sm = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        light = sm != null ? sm.getDefaultSensor(Sensor.TYPE_LIGHT) : null;
        if (light != null) {
            float mr = light.getMaximumRange();
            cv.setLuxMax(mr > 0 ? mr : 4095f);
        }
        ensureSystemSnapshot();

        // C2: 首启采集机型档案（拒绝采集则退出）
        maybeCollectDeviceProfile();

        boolean showDensity = getPreferences(MODE_PRIVATE).getBoolean("show_density", true);
        cv.setShowMeasure(showDensity);
        floatTip = getPreferences(MODE_PRIVATE).getBoolean("float_tip", true);
        samplingMode = getPreferences(MODE_PRIVATE).getInt("sampling_mode",
                getPreferences(MODE_PRIVATE).getBoolean("sampling_on", false) ? 1 : 0);
        samplingMode = Math.max(0, Math.min(2, samplingMode));
        samplingOn = (samplingMode != 0);
        if (samplingOn) startSampling();
        // 首次运行先把旧方案/旧文件迁到新位置（异步），迁完再重读一次
        boolean needMigrate = !slotMigratedMark().exists();
        migrateOnce();
        loadConf();
        prefetchSlots();
        if (needMigrate) {
            ui.postDelayed(new Runnable() {
                public void run() {
                    loadConf();
                    prefetchSlots();
                }
            }, 2500L);
        }
        captureBaseline();
        lastStateA = ptsStr(absX, absY);
        lastStateD = ptsStr(dlX, dlY);
        refreshUndoBtns();
        applySmartRange();

        ui.postDelayed(new Runnable() {
            public void run() { checkUpdateSilent(); }
        }, 1500L);
    }

    /** 标题栏：标题 + 方案名 + 帮助/设置按钮 */
    private void buildTitleBar(LinearLayout root) {

        // 标题栏
        LinearLayout titleBar = new LinearLayout(this);
        titleBar.setOrientation(LinearLayout.HORIZONTAL);
        titleBar.setGravity(Gravity.CENTER_VERTICAL);
        titleBar.setPadding(dp(18), dp(14), dp(10), dp(8));

        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL | Gravity.BOTTOM);

        TextView tvTitle = new TextView(this);
        tvTitle.setText("亮度管理");
        tvTitle.setTextColor(C_TEXT);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        titleRow.addView(tvTitle);

        // 「亮度管理」后接「方案名 执行中」，比标题小两个字号
        tvRunningTag = new TextView(this);
        tvRunningTag.setTextColor(C_ACCENT);
        tvRunningTag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        tvRunningTag.setPadding(dp(8), 0, 0, dp(1));
        tvRunningTag.setText("");
        titleRow.addView(tvRunningTag);
        tvDirty = new TextView(this);
        tvDirty.setTextColor(C_DIM);
        tvDirty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvDirty.setText("已保存的设置");
        titleBox.addView(titleRow);
        titleBox.addView(tvDirty);
        titleBar.addView(titleBox, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        FrameLayout helpWrap = new FrameLayout(this);
        btnHelp = new TextView(this);
        btnHelp.setText("设置");
        btnHelp.setTextColor(C_ACCENT);
        btnHelp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnHelp.setPadding(dp(14), 0, dp(14), 0);
        btnHelp.setGravity(Gravity.CENTER);
        btnHelp.setBackground(roundBg(0x1F5B9DFF, 30));
        btnHelp.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showSettings(); }
        });
        helpWrap.addView(btnHelp, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)));

        dotUpdate = new View(this);
        GradientDrawable dg = new GradientDrawable();
        dg.setColor(C_RED);
        dg.setShape(GradientDrawable.OVAL);
        dotUpdate.setBackground(dg);
        dotUpdate.setVisibility(View.GONE);
        FrameLayout.LayoutParams dotLp = new FrameLayout.LayoutParams(dp(8), dp(8));
        dotLp.gravity = Gravity.TOP | Gravity.RIGHT;
        dotLp.topMargin = dp(5);
        dotLp.rightMargin = dp(6);
        helpWrap.addView(dotUpdate, dotLp);

        // 自动亮度状态已归入设置页，标题栏不再显示
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
        titleBar.addView(helpWrap, hlp);
        root.addView(titleBar);
    }

    /** 权限提示 + 第一排（模式/保存/重置）+ 第二排（编辑工具） */
    private void buildRows(LinearLayout root) {

        // 超级用户权限提示（未授权时红色警示，避免“看着正常实际不生效”）
        tvRoot = new TextView(this);
        tvRoot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvRoot.setTextColor(C_RED);
        tvRoot.setPadding(dp(4), dp(6), dp(4), dp(2));
        tvRoot.setVisibility(View.GONE);
        root.addView(tvRoot);

        // 第一排
        LinearLayout row1 = newRow();
        btnMode = pill("曲线模式", true, null);
        bindModeButton(btnMode);
        btnSave = pill("保存应用", false, new View.OnClickListener() {
            public void onClick(View v) { confirmSave(); }
        });
        btnReset = pill("重置", false, null);
        bindResetHold(btnReset);
        addPill(row1, btnMode, 1f);
        addPill(row1, btnSave, 1f);
        addPill(row1, btnReset, 1f);
        root.addView(row1);

        // 第二排
        LinearLayout row2 = newRow();
        row2Box = row2;
        addPill(row2, pill("加点", false, new View.OnClickListener() {
            public void onClick(View v) {
                float l = lux >= 0f ? lux : 50f;
                cv.addPoint(l, cv.evalCurve(l));
                markDirty();
            }
        }), 1f);
        addPill(row2, pill("删点", false, new View.OnClickListener() {
            public void onClick(View v) {
                if (cv.selected() < 0) { toastTop("先在曲线上点选一个点"); return; }
                cv.removeSelected();
                markDirty();
            }
        }), 1f);
        addPill(row2, pill("编辑点", false, new View.OnClickListener() {
            public void onClick(View v) { askEdit(); }
        }), 1f);
        addPill(row2, pill("方案", false, new View.OnClickListener() {
            public void onClick(View v) { showProfiles(); }
        }), 1f);
        root.addView(row2);
    }

    /** 学习模式操作条：初始化 / 暂停 / 生成曲线 */
    private void buildLearnBar(LinearLayout root) {

        // 学习模式操作条（仅学习模式显示）：初始化 / 暂停
        LinearLayout lb = new LinearLayout(this);
        lb.setOrientation(LinearLayout.HORIZONTAL);
        lb.setPadding(dp(8), dp(4), dp(8), 0);
        lb.setVisibility(View.GONE);
        Button bInit = pill("初始化", false, new View.OnClickListener() {
            public void onClick(View v) { confirmLearnInit(); }
        });
        btnLearnPause = pill("暂停学习", false, new View.OnClickListener() {
            public void onClick(View v) { toggleLearnPause(); }
        });
        Button bApply = pill("生成曲线", false, new View.OnClickListener() {
            public void onClick(View v) { applyLearnCurveToEditor(); }
        });
        addPill(lb, bInit, 1f);
        addPill(lb, btnLearnPause, 1f);
        addPill(lb, bApply, 1f);
        learnBar = lb;
        root.addView(lb);
    }

    /** 信息条：环境光 / 样本数 / 设定与实际亮度 */
    private void buildInfoBox(LinearLayout root) {

        // 信息条
        LinearLayout infoBox = new LinearLayout(this);
        infoBox.setOrientation(LinearLayout.VERTICAL);
        infoBox.setBackground(roundBg(C_CARD, 14));
        infoBox.setPadding(dp(16), dp(6), dp(16), dp(6));

        info = new TextView(this);
        info.setTextColor(C_DIM);
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        info.setTypeface(Typeface.MONOSPACE);
        info.setText("等待环境光...");
        infoBox.addView(info);

        // 行2：算式 / 拖动 / 提示，紧接行1 下方
        tvFormula = new TextView(this);
        tvFormula.setTextColor(0xFFFFC65C);
        tvFormula.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tvFormula.setTypeface(Typeface.MONOSPACE);
        tvFormula.setPadding(0, dp(2), 0, 0);
        tvFormula.setText("—");
        infoBox.addView(tvFormula);

        // tvDetail 保留供选点/模式提示，平时隐藏（行2 已由 tvFormula 负责）
        tvDetail = new TextView(this);
        tvDetail.setTextColor(C_DIM);
        tvDetail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tvDetail.setTypeface(Typeface.MONOSPACE);
        tvDetail.setPadding(0, dp(2), 0, 0);
        tvDetail.setVisibility(View.GONE);
        tvDetail.setText("");
        infoBox.addView(tvDetail);

        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.setMargins(dp(12), dp(8), dp(12), 0);
        root.addView(infoBox, ilp);
    }

    /** 图表卡片：CurveView / LearnView / 撤销重做 / 量程滑块 / 图例 */
    private void buildChart(LinearLayout root) {

        // 图表卡片（同时提升为字段：自动页要往这张卡片上叠面板）
        FrameLayout card = new FrameLayout(this);
        chartCard = card;
        card.setBackground(roundBg(C_CARD, 18));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        clp.setMargins(dp(12), dp(10), dp(12), 0);
        root.addView(card, clp);

        cv = new CurveView(this);
        cv.setListener(this);
        cv.setBackgroundColor(Color.TRANSPARENT);
        card.addView(cv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        learnView = new LearnView(this);
        learnView.setVisibility(View.GONE);
        card.addView(learnView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 撤销 / 重做 悬浮按钮
        LinearLayout tools = new LinearLayout(this);
        toolsBar = tools;
        tools.setOrientation(LinearLayout.HORIZONTAL);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.TOP | Gravity.RIGHT;
        tlp.topMargin = dp(8);
        tlp.rightMargin = dp(8);
        card.addView(tools, tlp);

        // 量程滑块：贴在图区底部（放在卡片外，与横轴左右对齐）
        slider = new RangeSlider(this);
        slider.setAbsRange(1f, cv.getLuxMax());
        slider.setRange(cv.getLuxLo(), cv.getViewMax() > 0 ? cv.getViewMax() : cv.getLuxMax());
        slider.setPadding((int) cv.getPadL(), 0, (int) cv.getPadR(), 0);
        slider.setListener(new RangeSlider.Listener() {
            public void onRangeChanged(float lo, float hi, boolean finish) {
                manualRange = true;
                cv.setLuxRange(lo, hi);
                if (finish) saveDraft();
            }
            public void onDoubleTap() { cycleSegStyle(); }
        });

        // 图表上双指捏合：缩放量程，两个手柄跟着动
        cv.setPinchListener(new CurveView.Listener2() {
            public void onPinch(float lo, float hi) {
                manualRange = true;
                if (slider != null) slider.setRange(lo, hi);
            }
            public void onPinchEnd(float lo, float hi) {
                manualRange = true;
                if (slider != null) slider.setRange(lo, hi);
                saveDraft();
            }
        });

        // 量程与刻度按钮已移入设置页，这里只留滑块
        LinearLayout zoomBar = new LinearLayout(this);
        zoomBarV = zoomBar;
        zoomBar.setOrientation(LinearLayout.HORIZONTAL);
        zoomBar.setGravity(Gravity.CENTER_VERTICAL);
        zoomBar.setPadding(dp(14), dp(2), dp(14), 0);

        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                0, dp(30), 1f);
        slp.leftMargin = dp(8);
        zoomBar.addView(slider, slp);

        FrameLayout.LayoutParams zlp2 = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
        zlp2.gravity = Gravity.BOTTOM;
        zlp2.bottomMargin = dp(2);
        card.addView(zoomBar, zlp2);

        // 图例：放在滑块（手柄）下方，图表卡片之外
        tvLegend = new TextView(this);
        tvLegend.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f);
        tvLegend.setTypeface(Typeface.MONOSPACE);
        tvLegend.setPadding(dp(6), dp(6), dp(6), 0);
        tvLegend.setGravity(Gravity.CENTER_HORIZONTAL);
        tvLegend.setSingleLine(true);
        tvLegend.setText("图例：   ");
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.setMargins(0, 0, 0, 0);
        root.addView(tvLegend, llp);

        btnUndo = miniBtn("↶", new View.OnClickListener() {
            public void onClick(View v) { doUndo(); }
        });
        btnRedo = miniBtn("↷", new View.OnClickListener() {
            public void onClick(View v) { doRedo(); }
        });
        btnFlat = miniBtn("—", new View.OnClickListener() {
            public void onClick(View v) { doFlatten(); }
        });
        btnOrigin = originBtn(new View.OnClickListener() {
            public void onClick(View v) { restoreBaseline(); }
        });
        tools.addView(btnUndo);
        tools.addView(btnFlat);
        tools.addView(btnOrigin);
        tools.addView(btnRedo);

        // 底部采光选项已移入设置页
    }
    // ---------- 样式 ----------
    private GradientDrawable roundBg(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private LinearLayout newRow() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(dp(10), dp(6), dp(10), 0);
        return r;
    }

    private Button pill(String text, boolean accent, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        b.setAllCaps(false);
        b.setTextColor(accent ? 0xFF0C0E12 : C_TEXT);
        b.setBackground(roundBg(accent ? C_ACCENT : 0xFF20242D, 20));
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setStateListAnimator(null);
        if (l != null) b.setOnClickListener(l);
        return b;
    }

    private void stylePill(Button b, boolean accent, String text) {
        b.setText(text);
        b.setTextColor(accent ? 0xFF0C0E12 : C_TEXT);
        b.setBackground(roundBg(accent ? C_ACCENT : 0xFF20242D, 20));
    }

    private void addPill(LinearLayout row, Button b, float weight) {
        b.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), weight);
        lp.setMargins(dp(4), 0, dp(4), 0);
        row.addView(b, lp);
    }

    private Button miniBtn(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setTextColor(C_TEXT);
        b.setBackground(roundBg(0xCC20242D, 18));
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setStateListAnimator(null);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(34), dp(34));
        lp.setMargins(dp(4), 0, 0, 0);
        b.setLayoutParams(lp);
        return b;
    }

    /** 「回到最初」按钮：与 miniBtn 同一套字体字形与尺寸，保证三个按钮视觉一致 */
    private View originBtn(final View.OnClickListener l) {
        View v = new View(this) {
            private final android.graphics.Paint pt =
                    new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            protected void onDraw(android.graphics.Canvas c) {
                float w = getWidth(), h = getHeight();
                float cx = w / 2f, cy = h / 2f;
                // 完全使用 miniBtn 的文字参数：15sp、同色、同字体
                pt.setStyle(android.graphics.Paint.Style.FILL);
                pt.setColor(C_TEXT);
                pt.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 15,
                        getResources().getDisplayMetrics()));
                pt.setTypeface(android.graphics.Typeface.DEFAULT);
                pt.setTextAlign(android.graphics.Paint.Align.CENTER);
                pt.setFakeBoldText(false);
                pt.setStrokeWidth(0f);
                String g = "↺";
                android.graphics.Paint.FontMetrics fm = pt.getFontMetrics();
                float by = cy - (fm.ascent + fm.descent) / 2f;
                c.drawText(g, cx, by, pt);
            }
        };
        v.setBackground(roundBg(0xCC20242D, 18));
        v.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(34), dp(34));
        lp.setMargins(dp(4), 0, 0, 0);
        v.setLayoutParams(lp);
        return v;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private String trim(float v) {
        if (Math.abs(v - Math.round(v)) < 0.05f) return String.valueOf(Math.round(v));
        if (Math.abs(v) >= 10f) return String.format(Locale.US, "%.1f", v);
        return String.format(Locale.US, "%.2f", v);
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private void toastTop(String s) {
        // 浮空提示（受设置开关控制）
        if (floatTip) {
            Toast t = Toast.makeText(this, s, Toast.LENGTH_SHORT);
            t.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, dp(120));
            t.show();
        }
        // 同时在参数区行2 显示 1.5 秒，然后收回算式
        showInlineTip(s);
    }

    /** 参数区行2 临时显示提示，1.5 秒后回算式 */
    private void showInlineTip(String s) {
        if (tvFormula == null) return;
        ui.removeCallbacks(tipClear);
        line2State = LINE2_TIP;
        tvFormula.setText(s);
        ui.postDelayed(tipClear, 1500L);
    }

    private void markDirty() {
        pushUndo();
        saveDraft();
        refreshSavedState();   // 统一由「与已保存内容比对」决定标签与按钮
        updateInfo();
    }

    /** 保存按钮：有未保存修改才蓝，否则灰 */
    private void refreshSaveBtn() {
        if (btnSave == null) return;
        stylePill(btnSave, dirty, "保存应用");
        btnSave.setEnabled(dirty);      // 无修改时真正禁用，点不动
        btnSave.setAlpha(dirty ? 1f : 0.45f);
    }

    // ---------- 撤销 / 重做（两种模式各自独立） ----------
    /** 只序列化当前模式的点集 */
    private String serialize() {
        if (cv.isDelta()) { dlX = cv.copyX(); dlY = cv.copyY(); return ptsStr(dlX, dlY); }
        absX = cv.copyX(); absY = cv.copyY();
        return ptsStr(absX, absY);
    }

    private void pushUndo() {
        String cur = serialize();
        if (cur.equals(lastState())) return;
        ArrayList<String> u = undoStack(), r = redoStack();
        u.add(lastState());
        if (u.size() > 30) u.remove(0);
        r.clear();
        setLastState(cur);
        refreshUndoBtns();
    }

    /** 应用一条历史：只改当前模式的点集，不切模式 */
    private void applyState(String st) {
        try {
            float[][] p = parsePts(st);
            if (p == null) return;
            if (cv.isDelta()) { dlX = p[0]; dlY = p[1]; cv.setPoints(dlX.clone(), dlY.clone()); }
            else { absX = p[0]; absY = p[1]; cv.setPoints(absX.clone(), absY.clone()); }
            setLastState(st);
            saveDraft();
            refreshSavedState();
            updateInfo();
            refreshUndoBtns();
            preview();   // 改点即写 preview，hook 才会实时跟随
        } catch (Throwable ignored) {}
    }

    private void doUndo() {
        ArrayList<String> u = undoStack(), r = redoStack();
        if (u.isEmpty()) { toastTop("没有可撤销的操作"); return; }
        r.add(serialize());
        if (r.size() > 30) r.remove(0);
        applyState(u.remove(u.size() - 1));
        toastTop("已撤销");
    }

    private void doRedo() {
        ArrayList<String> u = undoStack(), r = redoStack();
        if (r.isEmpty()) { toastTop("没有可重做的操作"); return; }
        u.add(serialize());
        if (u.size() > 30) u.remove(0);
        applyState(r.remove(r.size() - 1));
        toastTop("已重做");
    }

    private void clearHistory() {
        undoStack().clear();
        redoStack().clear();
        setLastState(serialize());
        refreshUndoBtns();
    }

    private void refreshUndoBtns() {
        if (btnUndo != null) btnUndo.setAlpha(undoStack().isEmpty() ? 0.35f : 1f);
        if (btnRedo != null) btnRedo.setAlpha(redoStack().isEmpty() ? 0.35f : 1f);
    }

    // ---------- 重置长按 ----------
    /** 手指按下后静默判定窗口：0.5s 内抬手 = 单击 */
    private static final float TAP_WINDOW_SEC = 0.5f;
    /** 总按住时长 5s，减去 0.5s 窗口 = 进度环倒数 4.5s */
    private static final float FULL_RESET_SEC = 5.0f;
    private static final long RESET_START_DELAY_MS = 500L;

    private float resetAccum = 0f;        // 自按下的总时长（秒）
    private boolean resetHolding = false; // 是否已进入长按阶段
    private boolean resetDown = false;    // 手指是否仍在按钮上
    private int lastBeepSlot = 0;

    private final Runnable resetStart = new Runnable() {
        public void run() {
            if (!resetDown) return;
            resetHolding = true;
            btnReset.setTextColor(0xFFFFC65C);
            btnReset.setText("按住...");
            vibrate(20);
            resetAccum = TAP_WINDOW_SEC;
            lastBeepSlot = 5;
            cv.setResetProgress(0f, resetText(FULL_RESET_SEC - TAP_WINDOW_SEC));
            ui.post(resetTick);
        }
    };

    private String resetText(float remain) {
        if (remain < 0f) remain = 0f;
        return String.format(Locale.US, "初始化 %.1fs", remain);
    }

    private final Runnable resetTick = new Runnable() {
        public void run() {
            if (!resetHolding || !resetDown) return;
            float remain = FULL_RESET_SEC - resetAccum;
            resetAccum += 0.05f;
            if (remain < 0f) remain = 0f;
            float p = 1f - remain / (FULL_RESET_SEC - TAP_WINDOW_SEC);
            if (p < 0f) p = 0f;
            if (p > 1f) p = 1f;
            cv.setResetProgress(p, resetText(remain));
            int slot = (int) Math.ceil(remain);   // 每整秒震一下
            if (slot < lastBeepSlot) {
                lastBeepSlot = slot;
                vibrate(25);
            }
            if (remain <= 0f) {
                endResetHold();
                vibrate(150);
                restoreSnapshot();   // 完全重置 → 手机备份快照
                return;
            }
            ui.postDelayed(this, 50L);
        }
    };

    private void endResetHold() {
        resetHolding = false;
        resetDown = false;
        ui.removeCallbacks(resetStart);
        ui.removeCallbacks(resetTick);
        cv.setResetProgress(0f, "");
        btnReset.setText("重置");
        btnReset.setTextColor(C_TEXT);
    }

    private void bindResetHold(final Button b) {
        b.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, android.view.MotionEvent e) {
                int a = e.getActionMasked();
                if (a == android.view.MotionEvent.ACTION_DOWN) {
                    resetDown = true;
                    resetHolding = false;
                    resetAccum = 0f;
                    lastBeepSlot = 0;
                    ui.postDelayed(resetStart, RESET_START_DELAY_MS);
                    return true;
                } else if (a == android.view.MotionEvent.ACTION_UP
                        || a == android.view.MotionEvent.ACTION_CANCEL) {
                    if (!resetDown) return true;
                    boolean wasHolding = resetHolding;
                    float acc = resetAccum;
                    endResetHold();
                    if (!wasHolding) {
                        // 0.5s 内抬手 = 单击 → 回上次保存 / 打开时基线
                        vibrate(15);
                        restoreSaved();
                    } else if (acc < FULL_RESET_SEC) {
                        // 长按中途松手：取消，不算重置
                        toastTop("已取消完全重置");
                    }
                    return true;
                }
                return false;
            }
        });
    }

    /** 记录本次打开软件时的曲线基线 */
    private void captureBaseline() {
        baseAbsX = absX.clone(); baseAbsY = absY.clone();
        baseDlX = dlX.clone(); baseDlY = dlY.clone();
        baseDelta = cv.isDelta();
    }

    /** 回到本次打开软件时的曲线 */
    private void restoreBaseline() {
        if (baseAbsX == null) { toastTop("基线缺失"); return; }
        absX = baseAbsX.clone(); absY = baseAbsY.clone();
        dlX = baseDlX.clone(); dlY = baseDlY.clone();
        // 「回到最初」只回退点集，不切模式：在哪个模式按就回哪个模式的最初值
        if (cv.isDelta()) cv.setPoints(dlX.clone(), dlY.clone());
        else cv.setPoints(absX.clone(), absY.clone());
        clearHistory();
        clearDraft();
        refreshSavedState();
        updateInfo();
        preview();
        toastTop("已恢复到本次打开时的曲线");
    }

    /**
     * 单击「重置」：把当前模式的编辑线拉回到「已保存线」。
     * 偏移模式 → 已偏移度数；曲线模式 → 保存曲线（原机+已保存偏移），不读过期 points=。
     */
    private void restoreSaved() {
        boolean curDelta = cv.isDelta();
        String name = curDelta ? "偏移" : "曲线";

        if (curDelta) {
            if (savedDlX == null || savedDlY == null || savedDlX.length < 2) {
                toastTop("尚未保存过已偏移度数");
                return;
            }
            setCurrentPoints(savedDlX.clone(), savedDlY.clone());
        } else {
            float[][] r = savedAbsPoints();
            if (r == null) { toastTop("尚未保存过曲线"); return; }
            setCurrentPoints(r[0], r[1]);
        }

        clearDraft();
        clearHistory();
        refreshSavedState();
        updateInfo(); applySmartRange();
        preview();   // 不写 preview，hook 就不知道配置变了
        toastTop(name + "模式已重置为已保存的曲线");
    }

    /** 只写当前模式的点集 */
    private void setCurrentPoints(float[] xs, float[] ys) {
        if (cv.isDelta()) { dlX = xs; dlY = ys; cv.setPoints(dlX.clone(), dlY.clone()); }
        else { absX = xs; absY = ys; cv.setPoints(absX.clone(), absY.clone()); }
    }

    /** 长按 5 秒：只把当前模式完全重置回系统快照 */
    private void restoreSnapshot() {
        try {
            if (cv.isDelta()) {
                dlX = DEFF_X.clone(); dlY = DEFF_Y.clone();
                cv.setPoints(dlX.clone(), dlY.clone());
                toastTop("增量模式已完全重置（增量归 0）");
            } else {
                float[][] r = readSnapshotPoints();
                if (r != null) { absX = r[0]; absY = r[1]; }
                else { absX = DEF_X.clone(); absY = DEF_Y.clone(); }
                cv.setPoints(absX.clone(), absY.clone());
                toastTop("绝对模式已完全重置为系统快照");
            }
            clearHistory();
            saveDraft();
            refreshSavedState();
            updateInfo();
            applySmartRange();
            preview();
        } catch (Throwable t) { toastTop("恢复失败"); }
    }

    private void vibrate(int ms) {
        try {
            android.os.Vibrator v = (android.os.Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null) v.vibrate(ms);
        } catch (Throwable ignored) {}
    }

    /**
     * 当前配置存的是偏移时，曲线模式的「保存曲线」= 原生曲线 + 偏移。
     * 蓝线（编辑线）初始就要等于它，否则会跟紫虚线错开一大截。
     */
    private float[][] absFromDelta(float[] dxs, float[] dys) {
        if (dxs == null || dys == null || dxs.length < 2 || dxs.length != dys.length) return null;
        float[] xs = dxs.clone();
        float[] ys = new float[dxs.length];
        for (int i = 0; i < xs.length; i++) {
            float v = CurveView.sysEval(xs[i]) + dys[i];
            if (v < 0f) v = 0f;
            if (v > 255f) v = 255f;
            ys[i] = v;
        }
        return new float[][]{xs, ys};
    }

    /** 「保存曲线」的绝对点集：配置是偏移时 = 原机 + 已保存偏移 */
    private float[][] savedAbsPoints() {
        if (savedDlX != null && savedDlY != null && savedDlX.length >= 2) {
            float[][] r = absFromDelta(savedDlX, savedDlY);
            if (r != null) return r;
        }
        if (savedAbsX != null && savedAbsY != null && savedAbsX.length >= 2) {
            return new float[][]{savedAbsX.clone(), savedAbsY.clone()};
        }
        return null;
    }

    /** 当前曲线模式点集是否已经偏离「保存曲线」（有草稿） */
    private boolean absHasDraft() {
        float[][] s = savedAbsPoints();
        if (s == null) return false;
        if (absX == null || absY == null) return true;
        if (absX.length != s[0].length) return true;
        for (int i = 0; i < absX.length; i++) {
            if (Math.abs(absX[i] - s[0][i]) > 1e-2f) return true;
            if (Math.abs(absY[i] - s[1][i]) > 0.5f) return true;
        }
        return false;
    }

    /** 把曲线模式的点集重置为「当前真正在跑的那条曲线」 */
    private void syncAbsToSaved() {
        if (savedIsDelta && savedDlX != null && savedDlY != null) {
            float[][] r = absFromDelta(savedDlX, savedDlY);
            if (r != null) { absX = r[0]; absY = r[1]; return; }
        }
        if (baseAbsX != null && baseAbsY != null) {
            absX = baseAbsX.clone(); absY = baseAbsY.clone();
        }
    }

    private float[][] readSnapshotPoints() {
        File snap = new File(getFilesDir(), "system_snapshot.conf");
        if (!snap.exists()) return null;
        try {
            BufferedReader br = new BufferedReader(new FileReader(snap));
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.startsWith("points=")) { br.close(); return parsePts(line.substring(7).trim()); }
            }
            br.close();
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * 维护「原机曲线快照」。三档来源，优先级从上到下：
     *   1) hook 从 DisplayDeviceConfig 读到的真机曲线（/data/system/brightness_system.conf）
     *   2) 已有快照（历史留存）
     *   3) 内置九点表（兜底，与 NX769J 真机一致，但机型不确定时不保证）
     * 只要拿到更高的来源，就覆写升级，并写明 source= 方便排查。
     */
    // ==================== C2 机型档案 ====================

    /** 当前会话的机型档案（首启采集后常驻） */
    private com.operit.lspfix.brightness.device.DeviceProfile deviceProfile;

    /** 首启采集：没有本地档案时弹窗征求同意，拒绝则退出 */
    private void maybeCollectDeviceProfile() {
        deviceProfile = com.operit.lspfix.brightness.device.DeviceProfileStore.load(getFilesDir());
        if (deviceProfile != null) {
            mergeCommunityAsync(deviceProfile);
            return;
        }
        // 只弹一次：问过就不再打扰。拒绝过的用户可随时在设置页「机型档案」里补采。
        if (getPreferences(MODE_PRIVATE).getBoolean("profile_asked", false)) return;
        getPreferences(MODE_PRIVATE).edit().putBoolean("profile_asked", true).commit();
        new android.app.AlertDialog.Builder(this)
                .setTitle("需要读取本机信息")
                .setMessage("亮度管理需要读取以下本机数据（全部只存本机，不上传）：\n\n"
                        + "· 光传感器量程\n"
                        + "· 系统原厂亮度曲线\n"
                        + "· 机型与系统版本\n\n"
                        + "拒绝也可以正常使用，之后可在设置页「机型档案」里重新采集。")
                .setPositiveButton("同意并采集", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        deviceProfile = com.operit.lspfix.brightness.device.DeviceProfileStore.collect(CurveActivity.this);
                        com.operit.lspfix.brightness.device.DeviceProfileStore.save(getFilesDir(), deviceProfile);
                        mergeCommunityAsync(deviceProfile);
                        applyProfileToEditor();
                        toastTop("机型档案已生成本地保存");
                    }
                })
                .setNegativeButton("暂不", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { }
                })
                .show();
    }

    /** 后台拉社区库同机型 JSON 合并 notes（失败静默，不影响本地档案） */
    private void mergeCommunityAsync(com.operit.lspfix.brightness.device.DeviceProfile p) {
        new Thread(new Runnable() {
            public void run() {
                org.json.JSONObject community = com.operit.lspfix.brightness.device.DeviceProfileStore
                        .fetchCommunity(DEVICES_URL + p.model + ".json");
                if (community != null) {
                    p.mergeCommunity(community);
                    com.operit.lspfix.brightness.device.DeviceProfileStore.save(getFilesDir(), p);
                }
            }
        }).start();
    }

    /** 把档案里的量程喂给编辑器（原厂曲线只作展示基准，不改用户曲线） */
    private void applyProfileToEditor() {
        if (deviceProfile == null) return;
        if (deviceProfile.sensorMaxRange > 0f && cv != null) {
            cv.setLuxMax(deviceProfile.sensorMaxRange);
        }
    }

    /** 设置页：机型档案卡片（查看/复制/上报/AI 指导）；无档案时给一个手动采集按钮 */
    private void addDeviceProfileCard(LinearLayout box) {
        if (deviceProfile == null) {
            box.addView(section("机型档案"));
            box.addView(kvSmall("尚未采集本机档案（不影响使用）。"));
            box.addView(pill("采集机型档案", false, new View.OnClickListener() {
                public void onClick(View v) {
                    deviceProfile = com.operit.lspfix.brightness.device.DeviceProfileStore.collect(CurveActivity.this);
                    com.operit.lspfix.brightness.device.DeviceProfileStore.save(getFilesDir(), deviceProfile);
                    mergeCommunityAsync(deviceProfile);
                    applyProfileToEditor();
                    toastTop("机型档案已生成本地保存");
                    showSettings();
                }
            }), new LinearLayout.LayoutParams(dp(120), dp(30)));
            return;
        }
        box.addView(section("机型档案"));
        box.addView(kvSmall(deviceProfile.model + " · Android " + deviceProfile.android
                + (deviceProfile.verified ? " · 社区已收录" : " · 未收录（本机自采可用）")));
        box.addView(kvSmall("传感器量程: " + deviceProfile.sensorMaxRange));
        box.addView(kvSmall("原厂曲线: " + (deviceProfile.systemCurve.length() > 0
                ? "已读取(" + deviceProfile.curveSource + ")" : "读取失败")));
        if (deviceProfile.notesZh.length() > 0) {
            box.addView(kvSmall("社区建议: " + deviceProfile.notesZh));
        }
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(4), 0, 0);
        Button bCopy = pill("复制档案", false, new View.OnClickListener() {
            public void onClick(View v) {
                android.content.ClipboardManager cm = (android.content.ClipboardManager)
                        getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(android.content.ClipData.newPlainText("profile", deviceProfile.toJson()));
                toastTop("已复制，可粘贴核对或上报");
            }
        });
        row.addView(bCopy, new LinearLayout.LayoutParams(dp(92), dp(30)));
        Button bReport = pill("上报", false, new View.OnClickListener() {
            public void onClick(View v) { showReportDialog(); }
        });
        row.addView(bReport, new LinearLayout.LayoutParams(dp(64), dp(30)));
        Button bAi = pill("AI 指导", false, new View.OnClickListener() {
            public void onClick(View v) {
                android.content.ClipboardManager cm = (android.content.ClipboardManager)
                        getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(android.content.ClipData.newPlainText("guide", deviceProfile.aiGuide()));
                toastTop("指导文档已复制，发给你的 AI 即可");
            }
        });
        row.addView(bAi, new LinearLayout.LayoutParams(dp(80), dp(30)));
        box.addView(row);
        box.addView(kvSmall("档案只存本机；上报完全自愿，不上报不影响任何功能。"));
    }

    /** 上报确认弹窗（独立方法避免 lambda；内容可核对，自愿提交） */
    private void showReportDialog() {
        new android.app.AlertDialog.Builder(this)
                .setTitle("上报机型档案")
                .setMessage("以下内容将提交到 GitHub Issue（公开、不含个人数据）：\n\n"
                        + deviceProfile.toJson())
                .setPositiveButton("打开 Issue 页", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                                getSystemService(Context.CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("profile", deviceProfile.toJson()));
                        try {
                            startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse("https://github.com/GLTCS/brightness-manager/issues/new?title="
                                            + java.net.URLEncoder.encode("[device] " + deviceProfile.model, "UTF-8"))));
                        } catch (Throwable ignored) {}
                    }
                })
                .setNeutralButton("仅复制", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { toastTop("已复制，可发给维护者"); }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void ensureSystemSnapshot() {
        File snap = new File(getFilesDir(), "system_snapshot.conf");
        String curSrc = snapshotSource();
        if ("hook".equals(curSrc)) return;   // 已是最高来源，不再动

        // 1) 真机曲线（hook 导出）
        File exported = new File("/data/system/brightness_system.conf");
        if (exported.exists() && exported.canRead()) {
            try {
                BufferedReader br = new BufferedReader(new FileReader(exported));
                String line;
                while ((line = br.readLine()) != null) {
                    line = line.trim();
                    if (line.startsWith("points=")) {
                        br.close();
                        writeSnapshot(snap, line, "hook");
                        return;
                    }
                }
                br.close();
            } catch (Throwable ignored) {}
        }

        // 2) 已有快照（不是 hook 来的，但比内置表可信），不动
        if (snap.exists()) return;

        // 3) 内置兜底
        writeSnapshot(snap, "points=" + ptsStr(DEF_X, DEF_Y), "builtin");
    }

    private void writeSnapshot(File snap, String ptsLine, String src) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("# system curve snapshot\n");
            sb.append("source=").append(src).append('\n');
            sb.append(ptsLine).append('\n');
            FileOutputStream out = new FileOutputStream(snap, false);
            out.write(sb.toString().getBytes("UTF-8"));
            out.close();
        } catch (Throwable ignored) {}
    }

    /** 快照来源，用于界面展示：hook / builtin / 空 */
    private String snapshotSource() {
        File snap = new File(getFilesDir(), "system_snapshot.conf");
        if (!snap.exists()) return "";
        try {
            BufferedReader br = new BufferedReader(new FileReader(snap));
            String l;
            while ((l = br.readLine()) != null) {
                l = l.trim();
                if (l.startsWith("source=")) { br.close(); return l.substring(7).trim(); }
            }
            br.close();
        } catch (Throwable ignored) {}
        return "";
    }


    // ---------- 方案管理（最多 5 个） ----------
    // ---------- 方案存储（单一数据源） ----------
    /**
     * 方案目录：/data/system/brightness_slots
     *
     * 为什么必须放这里：hook 跑在 system_server（uid=system），SELinux 不允许它
     * 读本 App 的私有目录（app_data_file 带 category，实测 runcon 也被拒）。
     * 放在 /data/system 下 hook 能直接读，App 又能用 root 通道写，
     * 于是两边共用同一份文件，不再有第二份副本要同步。
     */
    private static final String SLOT_DIR = "/data/system/brightness_slots";
    /** 旧方案文件（App 私有），仅用于一次性迁移 */
    private File legacyProfileFile() { return new File(getFilesDir(), "profiles.conf"); }
    /** 迁移完成标记，避免每次启动都跑一遍 su */
    private File slotMigratedMark() { return new File(getFilesDir(), ".slots_migrated_v1"); }

    /** 槽文件内存缓存：key=槽号，value=全文；null 表示空槽 */
    private final java.util.Map<Integer, String> slotCache = new java.util.HashMap<Integer, String>();
    /** 缓存是否已经从磁盘预取过 */
    private volatile boolean slotCacheReady = false;

    /**
     * 读槽内容（只走内存，绝不阻塞主线程）。
     * 首次调用时缓存还没填，返回 null，由 prefetchSlots() 在后台补上。
     */
    private String readSlotRaw(int slot) {
        if (!slotCacheReady) return null;
        return slotCache.get(slot);
    }

    /** 后台把全部槽读进内存，读完刷新界面 */
    private void prefetchSlots() {
        new Thread(new Runnable() {
            public void run() {
                final java.util.Map<Integer, String> got = new java.util.HashMap<Integer, String>();
                for (int i = 0; i < PROFILE_SLOTS; i++) {
                    String out = runRoot("cat " + SLOT_DIR + "/slot" + i + ".conf 2>/dev/null");
                    if (out != null && out.trim().length() > 0) got.put(i, out);
                }
                ui.post(new Runnable() {
                    public void run() {
                        slotCache.clear();
                        slotCache.putAll(got);
                        slotCacheReady = true;
                        // 缓存就绪后补齐「当前生效方案」名
                        String ap = "";
                        String raw0 = slotCache.get(0);
                        if (raw0 != null) {
                            for (String line : raw0.split("\n")) {
                                line = line.trim();
                                if (line.startsWith("active=")) { ap = line.substring(7).trim(); break; }
                            }
                        }
                        if (ap.length() > 0) activeProfile = ap;
                        refreshRunningTag();
                        refreshProfileDialog();
                    }
                });
            }
        }).start();
    }

    /** 写某个槽的文件；内容为空视为删除。写成功后同步更新缓存 */
    private boolean writeSlotRaw(int slot, String content) {
        boolean ok;
        if (content == null || content.trim().length() == 0) {
            ok = runRoot("rm -f " + SLOT_DIR + "/slot" + slot + ".conf") != null;
            if (ok) slotCache.remove(slot);
        } else {
            runRoot("mkdir -p " + SLOT_DIR);
            ok = writeRoot(SLOT_DIR + "/slot" + slot + ".conf", content);
            if (ok) slotCache.put(slot, content);
        }
        return ok;
    }

    /**
     * 一次性迁移：
     *   1) 旧 profiles.conf 里的 slotN_* 拆成 slotN.conf
     *   2) 旧 /data/system/brightcurve_* 改名成 brightness_*
     *   3) 成功后删旧文件，并写标记
     * 整个过程幂等：标记存在就直接跳过。
     */
    private void migrateOnce() {
        final File mark = slotMigratedMark();
        if (mark.exists()) return;
        new Thread(new Runnable() {
            public void run() {
                boolean allOk = true;
                String oldAll = null;
                // --- 1. 读旧 profiles.conf 全文 ---
                File old = legacyProfileFile();
                if (old.exists()) {
                    try {
                        BufferedReader br = new BufferedReader(new FileReader(old));
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = br.readLine()) != null) sb.append(line).append('\n');
                        br.close();
                        oldAll = sb.toString();
                    } catch (Throwable t) { allOk = false; }
                }
                // --- 2. 按槽拆分写新目录 ---
                if (oldAll != null && oldAll.length() > 0) {
                    runRoot("mkdir -p " + SLOT_DIR);
                    for (int slot = 0; slot < PROFILE_SLOTS; slot++) {
                        String pre = "slot" + slot + "_";
                        StringBuilder body = new StringBuilder();
                        boolean has = false;
                        for (String raw : oldAll.split("\n")) {
                            String t = raw.trim();
                            if (t.length() == 0) continue;
                            if (t.startsWith(pre)) {
                                // slotN_name=xx  ->  name=xx
                                body.append(t.substring(pre.length())).append('\n');
                                has = true;
                            } else if (slot == 0 && t.startsWith("active=")) {
                                body.append(t).append('\n');
                            }
                        }
                        if (!has) continue;
                        if (!writeRoot(SLOT_DIR + "/slot" + slot + ".conf", body.toString())) allOk = false;
                    }
                }
                // --- 3. 旧 /data/system/brightcurve_* 改名 ---
                String[][] renames = new String[][]{
                        {"/data/system/brightcurve.conf", "/data/system/brightness.conf"},
                        {"/data/system/brightcurve_preview.conf", "/data/system/brightness_preview.conf"},
                        {"/data/system/brightcurve_rules.conf", "/data/system/brightness_rules.conf"},
                        {"/data/system/brightcurve_system.conf", "/data/system/brightness_system.conf"},
                        {"/data/system/brightcurve_hook.txt", "/data/system/brightness_hook.txt"},
                        {"/data/system/brightcurve_dbg.txt", "/data/system/brightness_dbg.txt"},
                        {"/data/system/brightcurve_hit.txt", "/data/system/brightness_hit.txt"},
                        {"/data/system/brightcurve_api.log", "/data/system/brightness_api.log"},
                };
                for (String[] r : renames) {
                    runRoot("[ -f " + r[0] + " ] && mv -f " + r[0] + " " + r[1] + " ; true");
                }
                // --- 4. 迁移成功才删旧方案文件并写标记 ---
                if (allOk) {
                    try {
                        old.delete();
                        mark.createNewFile();
                        runRoot("chmod 644 " + SLOT_DIR + "/*.conf 2>/dev/null"
                                + " ; chown system:system " + SLOT_DIR + "/*.conf 2>/dev/null ; true");
                    } catch (Throwable ignored) {}
                }
            }
        }).start();
    }

    /**
     * 读方案文件。格式简单到不用 JSON，一行一个槽：
     *   slot0_name=夜间模式
     *   slot0_mode=delta
     *   slot0_points=1:13.3,10:121.4,...
     *   slot0_delta=1:-17.8,10:55.9,...
     * active=夜间模式
     */
    private String[] readProfileField(int slot, String field) {
        String raw = readSlotRaw(slot);
        if (raw == null) return null;
        String key = field + "=";
        for (String line : raw.split("\n")) {
            line = line.trim();
            if (line.startsWith(key)) {
                return new String[]{line.substring(key.length()).trim()};
            }
        }
        return null;
    }

    private String profileName(int slot) {
        String[] v = readProfileField(slot, "name");
        return v == null ? "" : v[0];
    }

    /**
     * 记住当前生效的方案名。
     * 单一数据源下 active 只存在于 slot0.conf 里（它本来就代表「当前生效那一套」），
     * 所以这里只在 slot0.conf 中维护 active= 行，不再有第二份索引文件。
     */
    private void writeActiveProfile(String name) {
        activeProfile = name == null ? "" : name;
        final String want = activeProfile;
        new Thread(new Runnable() {
            public void run() {
                synchronized (slot0Lock) {
                    try {
                        String raw = readSlotRaw(0);
                        StringBuilder sb = new StringBuilder();
                        if (raw != null) {
                            for (String line : raw.split("\n")) {
                                String t = line.trim();
                                if (t.length() == 0) continue;
                                if (t.startsWith("active=")) continue;
                                sb.append(t).append('\n');
                            }
                        }
                        if (want != null && want.length() > 0) sb.append("active=").append(want).append('\n');
                        writeSlotRaw(0, sb.toString());
                    } catch (Throwable ignored) {}
                }
            }
        }).start();
        refreshRunningTag();
        refreshFlatBtn();
    }

    private String readActiveProfile() {
        String raw = readSlotRaw(0);
        if (raw == null) return "";
        for (String line : raw.split("\n")) {
            line = line.trim();
            if (line.startsWith("active=")) return line.substring(7).trim();
        }
        return "";
    }

    /** 保存当前界面状态到指定槽（直接写 slotN.conf，只此一份） */
    private void saveProfileTo(final int slot, final String name) {
        final String mode = cv.isDelta() ? "delta" : "abs";
        final String absPts = ptsStr(absX, absY);
        final String dlPts = ptsStr(dlX, dlY);
        final String luxMaxStr = trim(cv.getLuxMax());
        final String viewMaxStr = trim(cv.getViewMax() > 0 ? cv.getViewMax() : cv.getLuxMax());

        new Thread(new Runnable() {
            public void run() {
              synchronized (slot == 0 ? slot0Lock : this) {
                try {
                    // 保留该槽原有的 active 行（只有 slot0 会有）
                    StringBuilder sb = new StringBuilder();
                    String raw = readSlotRaw(slot);
                    if (raw != null) {
                        for (String line : raw.split("\n")) {
                            String t = line.trim();
                            if (t.length() == 0) continue;
                            if (t.startsWith("active=")) { sb.append(t).append('\n'); }
                        }
                    }
                    sb.append("name=").append(name).append('\n');
                    sb.append("mode=").append(mode).append('\n');
                    sb.append("points=").append(absPts).append('\n');
                    sb.append("delta=").append(dlPts).append('\n');
                    sb.append("luxmax=").append(luxMaxStr).append('\n');
                    sb.append("viewmax=").append(viewMaxStr).append('\n');
                    final boolean ok = writeSlotRaw(slot, sb.toString());
                    ui.post(new Runnable() {
                        public void run() {
                            if (ok) {
                                writeActiveProfile(name);
                                toastTop("已存为方案「" + name + "」");
                            } else {
                                toastTop("保存方案失败");
                            }
                        }
                    });
                } catch (Throwable t) {
                    ui.post(new Runnable() {
                        public void run() { toastTop("保存方案失败"); }
                    });
                }
              }
            }
        }).start();
    }

    private void deleteProfile(final int slot) {
        final String del = profileName(slot);
        new Thread(new Runnable() {
            public void run() {
                try {
                    writeSlotRaw(slot, null);   // 内容为空 => 删文件
                    if (del.length() > 0 && del.equals(activeProfile)) {
                        activeProfile = "";
                        writeActiveProfile("");
                    }
                    ui.post(new Runnable() {
                        public void run() {
                            refreshRunningTag();
                            toastTop("已删除方案");
                        }
                    });
                } catch (Throwable t) {
                    ui.post(new Runnable() {
                        public void run() { toastTop("删除失败"); }
                    });
                }
            }
        }).start();
    }

    /** 载入方案：直接把该槽内容写成 /data/system/brightness.conf，hook 约 124ms 内自动重载 */
    private void loadProfile(int slot) {
        String name = profileName(slot);
        if (name.length() == 0) { toastTop("该槽是空的"); return; }
        String[] modeA = readProfileField(slot, "mode");
        String[] absA = readProfileField(slot, "points");
        String[] dlA = readProfileField(slot, "delta");
        String[] lm = readProfileField(slot, "luxmax");
        String[] vm = readProfileField(slot, "viewmax");
        String mode = modeA == null ? "delta" : modeA[0];
        String absPts = absA == null ? "" : absA[0];
        String dlPts = dlA == null ? "" : dlA[0];

        final StringBuilder sb = new StringBuilder();
        sb.append("enabled=1\n");
        sb.append("mode=").append(mode).append('\n');
        sb.append("lux_max=").append(lm == null ? trim(cv.getLuxMax()) : lm[0]).append('\n');
        sb.append("view_max=").append(vm == null ? trim(cv.getLuxMax()) : vm[0]).append('\n');
        sb.append("points=").append(absPts).append('\n');
        sb.append("delta_points=").append(dlPts).append('\n');
        final String conf = sb.toString();

        new Thread(new Runnable() {
            public void run() {
                boolean ok = writeRoot("/data/system/brightness.conf", conf);
                if (ok) rmRoot(PREVIEW);
                ui.post(new Runnable() {
                    public void run() {
                        if (ok) {
                            // 内存同步：模式与点集都要跟着换
                            boolean toDelta = "delta".equalsIgnoreCase(
                                    modeOf(conf));
                            cv.setDelta(toDelta);
                            if (mainMode == MODE_CURVE || mainMode == MODE_DELTA) {
                                mainMode = toDelta ? MODE_DELTA : MODE_CURVE;
                            }
refreshModeText();
                            float[][] ap = parsePts(absPts);
                            float[][] dp = parsePts(dlPts);
                            if (ap != null) { absX = ap[0]; absY = ap[1]; }
                            if (dp != null) { dlX = dp[0]; dlY = dp[1]; }
                            savedAbsX = absX.clone(); savedAbsY = absY.clone();
                            savedDlX = dlX.clone(); savedDlY = dlY.clone();
                            savedPtsStr = absPts;
                            savedDeltaStr = dlPts;
                            savedModeStr = mode;
                            savedIsDelta = toDelta;
                            savedConfExists = true;
                            if (toDelta) cv.setPoints(dlX.clone(), dlY.clone());
                            else cv.setPoints(absX.clone(), absY.clone());
                            captureBaseline();
                            clearDraft();
                            refreshUndoBtns();
                            refreshSavedState();
                            refreshFlatBtn();
                            updateInfo();
                            writeActiveProfile(name);
                            toastTop("已切换到「" + name + "」");
                        } else {
                            toastTop("写入系统失败");
                        }
                    }
                });
            }
        }).start();
    }

    private String modeOf(String conf) {
        if (conf == null) return "";
        for (String line : conf.split("\n")) {
            line = line.trim();
            if (line.startsWith("mode=")) return line.substring(5).trim();
        }
        return "";
    }

    // ---------- 自动模式 ----------
    /** 主模式：0=曲线 1=偏移 2=自动 3=学习 */
    private static final int MODE_CURVE = 0, MODE_DELTA = 1, MODE_AUTO = 2, MODE_LEARN = 3;    private static final String LEARN_CONF = "/data/system/brightness_learn.conf";
    private static final String LEARN_CSV = "/data/system/brightness_learn.csv";
    /** 学习模式：是否已把「开启」写进 hook 配置（进入学习模式时写 enabled=1，退出写 0） */
    private long learnReloadTs = 0L;
    private float[] luxLowCache = null, luxHighCache = null;
    private long luxLinesTs = 0L;
    private LearnView learnView = null;
    private LinearLayout learnBar = null;
    private LinearLayout row2Box = null;
    private boolean learnPaused = false;
    private Button btnLearnPause = null;

    private int mainMode = MODE_CURVE;
    /** 自动模式的卡片容器，叠在图表卡片上层 */
    private LinearLayout autoPanel = null;
    /** 自动模式的外层 ScrollView（必须整层隐藏，否则透明的它会把下面图表的触摸全吃掉） */
    private ScrollView autoScroll = null;
    /** 当前图表卡片，进自动模式时用来叠面板 */
    private FrameLayout chartCard = null;
    /** 图表卡上的撤销/重做工具条，自动页要隐藏 */
    private LinearLayout toolsBar = null;
    /** 图表卡底部的量程滑块条，自动页要隐藏 */
    private LinearLayout zoomBarV = null;

    /** 规则内存副本：进自动页时从磁盘读一次，编辑都改它 */
    private java.util.List<Rule> autoRules = null;
    /** 自动页卡片容器，重绘时只换它的子 View */

    private String modeName(int m) {
        if (m == MODE_DELTA) return "偏移模式";
        if (m == MODE_AUTO) return "自动模式";
        if (m == MODE_LEARN) return "学习模式";
        return "曲线模式";
    }

    private void refreshModeText() { if (btnMode != null) btnMode.setText(modeName(mainMode)); }

    /** 单击协议：循环四模式；长按 1 秒弹四选一菜单（带进度反馈：变色+震动+按钮文字倒数） */
    private final Runnable modeTick = new Runnable() {
        public void run() {
            if (!modeHolding) return;
            long el = System.currentTimeMillis() - modeHoldStart;
            float p = Math.min(1f, el / 1000f);
            if (btnMode != null) {
                btnMode.setText(p < 1f ? ("选择模式 " + Math.round((1f - p) * 10) + "/10") : "选择模式");
                btnMode.setTextColor(0xFFFFC65C);
            }
            if (p >= 1f) {
                endModeHold();
                modeMenuShown = true;
                showModeMenu();
                return;
            }
            ui.postDelayed(this, 60L);
        }
    };
    private boolean modeHolding = false;
    private long modeHoldStart = 0L;

    private void endModeHold() {
        modeHolding = false;
        ui.removeCallbacks(modeTick);
        if (btnMode != null) refreshModeText();
    }

    private void bindModeButton(final Button b) {
        b.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, android.view.MotionEvent e) {
                int a = e.getActionMasked();
                if (a == android.view.MotionEvent.ACTION_DOWN) {
                    modeMenuShown = false;
                    modeHolding = true;
                    modeHoldStart = System.currentTimeMillis();
                    vibrate(12);
                    ui.postDelayed(modeTick, 60L);
                    return true;
                } else if (a == android.view.MotionEvent.ACTION_UP
                        || a == android.view.MotionEvent.ACTION_CANCEL) {
                    boolean wasHolding = modeHolding;
                    endModeHold();
                    if (wasHolding && a == android.view.MotionEvent.ACTION_UP && !modeMenuShown) {
                        v.performClick();
                    }
                    return true;
                }
                return false;
            }
        });
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { setMainMode((mainMode + 1) % 4); }
        });
    }
    private boolean modeMenuShown = false;

    private void showModeMenu() {
        final String[] names = new String[]{"曲线模式", "偏移模式", "自动模式", "学习模式"};
        new AlertDialog.Builder(this)
                .setTitle("选择模式")
                .setItems(names, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { setMainMode(w); }
                })
                .show();
    }

    /** 学习模式开关写进 hook 配置（/data/system/brightness_learn.conf） */
    private void setLearnHook(final boolean on) { setLearnHook(on, learnPaused); }

    private void setLearnHook(final boolean on, final boolean paused) {
        new Thread(new Runnable() {
            public void run() {
                String body = (on ? "enabled=1\n" : "enabled=0\n")
                        + (paused ? "paused=1\n" : "paused=0\n");
                writeRoot(LEARN_CONF, body);
                runRoot("chmod 644 " + LEARN_CONF + " 2>/dev/null");
            }
        }).start();
    }

    private void refreshLearnPauseBtn() {
        if (btnLearnPause != null) btnLearnPause.setText(learnPaused ? "继续学习" : "暂停学习");
    }

    private void toggleLearnPause() {
        learnPaused = !learnPaused;
        refreshLearnPauseBtn();
        setLearnHook(true, learnPaused);
        refreshRunningTag();
        toastTop(learnPaused ? "已暂停学习（保持当前学习结果）" : "继续学习");
    }

    private void confirmLearnInit() {
        new AlertDialog.Builder(this)
                .setTitle("初始化学习")
                .setMessage("清空所有学习记录，重新开始学习？\n\n（当前已学到的偏移会被清空，学习曲线回到保存曲线）")
                .setPositiveButton("初始化", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        new Thread(new Runnable() {
                            public void run() {
                                runRoot("rm -f " + LEARN_CSV);
                                // 重启开关让 hook 重新加载（空）样本
                                writeRoot(LEARN_CONF, "enabled=0\npaused=0\n");
                                try { Thread.sleep(400L); } catch (Throwable ignored) {}
                                writeRoot(LEARN_CONF, "enabled=1\n" + (learnPaused ? "paused=1\n" : "paused=0\n"));
                                ui.post(new Runnable() {
                                    public void run() {
                                        toastTop("学习记录已清空");
                                        loadLearnData();
                                    }
                                });
                            }
                        }).start();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 读历史 samples.csv 计算每小时暗/亮两条 lux 平均值（二聚类） */
    private void loadLuxLines(final float[][] pts, final Runnable onDone) {
        if (luxLowCache != null && System.currentTimeMillis() - luxLinesTs < 60000L) {
            if (learnView != null) learnView.setData(pts, luxLowCache, luxHighCache);
            if (onDone != null) onDone.run();
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                final float[] low = new float[24], high = new float[24];
                for (int i = 0; i < 24; i++) { low[i] = Float.NaN; high[i] = Float.NaN; }
                try {
                    java.io.File f = SampleService.sampleFile(CurveActivity.this);
                    if (f.exists()) {
                        BufferedReader br = new BufferedReader(new FileReader(f));
                        String l;
                        java.util.ArrayList<java.util.ArrayList<Float>> bl =
                                new java.util.ArrayList<java.util.ArrayList<Float>>();
                        for (int i = 0; i < 24; i++) bl.add(new java.util.ArrayList<Float>());
                        while ((l = br.readLine()) != null) {
                            String[] q = l.split(",");
                            if (q.length < 4) continue;
                            try {
                                float lx = Float.parseFloat(q[0]);
                                int md = Integer.parseInt(q[2].trim());
                                long ts = Long.parseLong(q[3].trim());
                                if (md != 1 || lx <= 0f) continue;
                                java.util.Calendar cal = java.util.Calendar.getInstance();
                                cal.setTimeInMillis(ts);
                                int h = cal.get(java.util.Calendar.HOUR_OF_DAY);
                                bl.get(h).add((float) Math.log10(lx));
                            } catch (Throwable ignored) {}
                        }
                        br.close();
                        for (int h = 0; h < 24; h++) {
                            java.util.ArrayList<Float> a = bl.get(h);
                            if (a.size() < 200) continue;
                            java.util.Collections.sort(a);
                            float lo = a.get(a.size() / 4), hi = a.get(a.size() * 3 / 4);
                            for (int it = 0; it < 20; it++) {
                                double s0 = 0, s1 = 0; int c0 = 0, c1 = 0;
                                for (int k = 0; k < a.size(); k++) {
                                    float v = a.get(k);
                                    if (Math.abs(v - lo) <= Math.abs(v - hi)) { s0 += v; c0++; }
                                    else { s1 += v; c1++; }
                                }
                                if (c0 == 0 || c1 == 0) break;
                                float nlo = (float) (s0 / c0), nhi = (float) (s1 / c1);
                                if (Math.abs(nlo - lo) < 1e-5f && Math.abs(nhi - hi) < 1e-5f) { lo = nlo; hi = nhi; break; }
                                lo = nlo; hi = nhi;
                            }
                            low[h] = (float) Math.pow(10, lo);
                            high[h] = (float) Math.pow(10, hi);
                        }
                    }
                } catch (Throwable ignored) {}
                luxLowCache = low; luxHighCache = high;
                luxLinesTs = System.currentTimeMillis();
                ui.post(new Runnable() {
                    public void run() {
                        if (learnView != null) learnView.setData(pts, low, high);
                        if (onDone != null) onDone.run();
                    }
                });
            }
        }).start();
    }

    /** 读学习样本 + 计算学习曲线，喂给 CurveView */
    private void loadLearnData() {
        new Thread(new Runnable() {
            public void run() {
                String text = runRoot("cat " + LEARN_CSV + " 2>/dev/null");
                final float[][] pts = parseLearnCsv(text);
                ui.post(new Runnable() {
                    public void run() {
                        if (mode() != MODE_LEARN) return;
                        applyLearnToView(pts);
                    }
                });
            }
        }).start();
    }

    private int mode() { return mainMode; }

    /** 解析 learn.csv → [n][4]: ts, lux, base, tgt */
    private float[][] parseLearnCsv(String text) {
        if (text == null) return new float[0][];
        String[] lines = text.split("\n");
        java.util.ArrayList<float[]> out = new java.util.ArrayList<float[]>();
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i].trim();
            if (l.length() == 0) continue;
            String[] p = l.split(",");
            if (p.length < 4) continue;
            try {
                out.add(new float[]{Float.parseFloat(p[0]), Float.parseFloat(p[1]),
                        Float.parseFloat(p[2]), Float.parseFloat(p[3])});
            } catch (Throwable ignored) {}
        }
        int n = out.size();
        float[][] r = new float[n][];
        for (int i = 0; i < n; i++) r[i] = out.get(i);
        return r;
    }

    /** 学习图：时间×lux 散点（颜色=亮度）+ 两条平均 lux 线 */
    private void applyLearnToView(float[][] pts) {
        loadLuxLines(pts, null);
        if (cv == null) return;
        int n = pts.length;
        float[] pl = new float[n], pt = new float[n];
        for (int i = 0; i < n; i++) { pl[i] = pts[i][1]; pt[i] = pts[i][3]; }
        cv.setLearnPoints(pl, pt);
        // 学习曲线：24 点对数采样
        float lm = cv.getLuxMax() > 0 ? cv.getLuxMax() : 4095.9f;
        int N = 24;
        float[] cx2 = new float[N], cy2 = new float[N];
        long now = System.currentTimeMillis();
        for (int i = 0; i < N; i++) {
            float lx = (float) Math.pow(10, (Math.log10(lm)) * i / (N - 1));
            cx2[i] = lx;
            double sw = 0, sd = 0;
            float lg = (float) Math.log10(Math.max(0.1f, lx));
            for (int j = 0; j < n; j++) {
                float sLux = pts[j][1];
                if (sLux <= 0f) continue;
                float d = Math.abs((float) Math.log10(sLux) - lg);
                if (d > 0.7f) continue;
                double ageDays = (now - (long) pts[j][0]) / 86400000.0;
                double w = Math.exp(-d * 2.0) * Math.exp(-ageDays / 14.0);
                sw += w;
                sd += w * (pts[j][3] - pts[j][2]);
            }
            float base = savedBaseAt(lx);
            float v = sw > 1e-6 ? base + (float) (sd / sw) : base;
            cy2[i] = Math.max(0f, Math.min(255f, v));
        }
        cv.setLearnCurve(cx2, cy2);
    }

    /**
     * 学习模式闭环：把学习图右下角的橙色「学习曲线」写成当前模式的编辑曲线。
     * 曲线模式=直接写绝对值；偏移模式=写偏移量（学习曲线-基底）。
     * 写完留在编辑器里（未保存），用户可再手调后点「保存应用」。
     */
    private void applyLearnCurveToEditor() {
        try {
            float lm = cv.getLuxMax() > 0 ? cv.getLuxMax() : 4095.9f;
            int N = 12;
            float[] xs = new float[N], ys = new float[N];
            long now = System.currentTimeMillis();
            float[][] pts = new float[LEARN_CACHE_N][];
            int n = collectLearnPts(pts);
            if (n <= 0) { toast("还没有学习样本"); return; }
            for (int i = 0; i < N; i++) {
                float lx = (float) Math.pow(10, (Math.log10(lm)) * i / (N - 1));
                xs[i] = lx;
                double sw = 0, sd = 0;
                float lg = (float) Math.log10(Math.max(0.1f, lx));
                for (int j = 0; j < n; j++) {
                    float sLux = pts[j][1];
                    if (sLux <= 0f) continue;
                    float d = Math.abs((float) Math.log10(sLux) - lg);
                    if (d > 0.7f) continue;
                    double ageDays = (now - (long) pts[j][0]) / 86400000.0;
                    double w = Math.exp(-d * 2.0) * Math.exp(-ageDays / 14.0);
                    sw += w;
                    sd += w * (pts[j][3] - pts[j][2]);
                }
                float base = savedBaseAt(lx);
                float v = sw > 1e-6 ? base + (float) (sd / sw) : base;
                ys[i] = Math.max(0f, Math.min(255f, v));
            }
            // 写进编辑器（按当前模式）：setPoints 存的 ys 在 delta 模式下是偏移量
            boolean delta = cv.isDelta();
            float[] ex = new float[N], ey = new float[N];
            for (int i = 0; i < N; i++) {
                ex[i] = xs[i];
                ey[i] = delta ? (ys[i] - savedBaseAt(xs[i])) : ys[i];
            }
            cv.setPoints(ex, ey);
            toast("已按学习结果生成编辑曲线，确认后点「保存应用」");
            setMainMode(delta ? MODE_DELTA : MODE_CURVE);
        } catch (Throwable t) { toast("生成失败: " + t); }
    }

    /** 收集学习样本到 pts，返回条数（LEARN_CACHE 常驻内存避免重复读文件） */
    private int LEARN_CACHE_N = 512;
    private float[][] learnCache = null;
    private long learnCacheTs = 0L;
    private int collectLearnPts(float[][] out) {
        if (learnCache == null || System.currentTimeMillis() - learnCacheTs > 5000L) {
            String text = runRoot("cat " + LEARN_CSV + " 2>/dev/null");
            learnCache = parseLearnCsv(text);
            learnCacheTs = System.currentTimeMillis();
        }
        int n = Math.min(learnCache.length, out.length);
        for (int i = 0; i < n; i++) out[i] = learnCache[i];
        return n;
    }

    /** 保存曲线在某 lux 的亮度（基底） */
    private float savedBaseAt(float lx) {
        if (savedIsDelta) {
            float sv = cv.savedAt(lx);
            return sv;
        }
        if (savedAbsX != null && savedAbsY != null && savedAbsX.length >= 2) {
            return interpPoints(savedAbsX, savedAbsY, lx);
        }
        return 0f;
    }

    /** 切换主模式（曲线/偏移/自动/学习） */
    private void setMainMode(int m) {
        if (cv == null) return;
        int old = mainMode;
        mainMode = m;
        try { getPreferences(MODE_PRIVATE).edit().putInt("main_mode", m).commit(); } catch (Throwable ignored) {}
        if (old == MODE_AUTO && m != MODE_AUTO) {
            if (autoPanel != null) autoPanel.setVisibility(View.GONE);
            if (autoScroll != null) autoScroll.setVisibility(View.GONE);
        }
        if (old == MODE_LEARN && m != MODE_LEARN) {
            cv.setLearnMode(false);
            cv.setVisibility(View.VISIBLE);
            if (learnView != null) learnView.setVisibility(View.GONE);
            if (row2Box != null) row2Box.setVisibility(View.VISIBLE);
            if (btnSave != null) btnSave.setVisibility(View.VISIBLE);
            if (btnReset != null) btnReset.setVisibility(View.VISIBLE);
            if (learnBar != null) learnBar.setVisibility(View.GONE);
            setLearnHook(false, false);
            learnPaused = false;
        }

        if (m == MODE_AUTO) {
            cv.setBoardOnly(true);
            if (chartCard != null) chartCard.setVisibility(View.VISIBLE);
            if (toolsBar != null) toolsBar.setVisibility(View.GONE);
            if (zoomBarV != null) zoomBarV.setVisibility(View.GONE);
            if (tvLegend != null) tvLegend.setVisibility(View.GONE);
            if (tvFormula != null) tvFormula.setVisibility(View.GONE);
            ensureAutoPanel();
            rebuildAutoList();
            if (autoRules == null) loadAutoRules();
        } else if (m == MODE_LEARN) {
            if (chartCard != null) chartCard.setVisibility(View.VISIBLE);
            cv.setLearnMode(true);
            cv.setVisibility(View.GONE);
            if (learnView != null) learnView.setVisibility(View.VISIBLE);
            if (toolsBar != null) toolsBar.setVisibility(View.GONE);
            if (zoomBarV != null) zoomBarV.setVisibility(View.GONE);
            if (tvFormula != null) tvFormula.setVisibility(View.GONE);
            if (tvLegend != null) tvLegend.setVisibility(View.GONE);
            if (row2Box != null) row2Box.setVisibility(View.GONE);
            if (btnSave != null) btnSave.setVisibility(View.GONE);
            if (btnReset != null) btnReset.setVisibility(View.GONE);
            if (learnBar != null) learnBar.setVisibility(View.VISIBLE);
            refreshLearnPauseBtn();
            setLearnHook(true, learnPaused);
            loadLearnData();
        } else {
            cv.setVisibility(View.VISIBLE);
            if (learnView != null) learnView.setVisibility(View.GONE);
            if (row2Box != null) row2Box.setVisibility(View.VISIBLE);
            if (btnSave != null) btnSave.setVisibility(View.VISIBLE);
            if (btnReset != null) btnReset.setVisibility(View.VISIBLE);
            if (learnBar != null) learnBar.setVisibility(View.GONE);
            if (chartCard != null) chartCard.setVisibility(View.VISIBLE);
            cv.setBoardOnly(false);
            if (toolsBar != null) toolsBar.setVisibility(View.VISIBLE);
            if (zoomBarV != null) zoomBarV.setVisibility(View.VISIBLE);
            if (tvLegend != null) tvLegend.setVisibility(View.VISIBLE);
            if (tvFormula != null) tvFormula.setVisibility(View.VISIBLE);
            boolean wantDelta = (m == MODE_DELTA);
            if (cv.isDelta() != wantDelta) applyEditMode(wantDelta);
        }
        refreshModeText();
        refreshRunningTag();
    }

    /**
     * 读规则。
     * 注意：App 进程读不到 /data/system（目录权限 700 root），
     * 所以必须走 root cat，拿到文本再用 RuleStore.parse 解析。
     * root 调用会阻塞，因此放到后台线程，读完回主线程刷列表。
     */
    private void loadAutoRules() {
        // 先给个空表，避免界面卡在 null 上
        if (autoRules == null) autoRules = new java.util.ArrayList<Rule>();
        new Thread(new Runnable() {
            public void run() {
                final String text = runRoot("cat " + RuleStore.CONF_RULES + " 2>/dev/null");
                ui.post(new Runnable() {
                    public void run() {
                        autoRules = RuleStore.parse(text == null ? "" : text);
                        rebuildAutoList();
                    }
                });
            }
        }).start();
    }

    /** 把规则写回 /data/system。App 没有直接写权限，走 root */
    private boolean saveAutoRules() {
        if (autoRules == null) return false;
        final String text = RuleStore.dump(autoRules);
        new Thread(new Runnable() {
            public void run() { writeRoot(RuleStore.CONF_RULES, text); }
        }).start();
        return true;
    }

    /** 建自动面板容器，并叠到图表卡片上（透明底，底板透出来） */
    private void ensureAutoPanel() {
        if (chartCard == null) return;
        if (autoPanel == null) {
            ScrollView sv = new ScrollView(this);
            autoScroll = sv;
            sv.setFillViewport(true);
            sv.setVerticalScrollBarEnabled(false);
            autoPanel = new LinearLayout(this);
            autoPanel.setOrientation(LinearLayout.VERTICAL);
            autoPanel.setPadding(dp(10), dp(46), dp(10), dp(10));
            // 透明：让下面的网格底板显示出来
            autoPanel.setBackgroundColor(Color.TRANSPARENT);
            sv.addView(autoPanel, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            chartCard.addView(sv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        autoPanel.setVisibility(View.VISIBLE);
        if (autoScroll != null) autoScroll.setVisibility(View.VISIBLE);
    }

    /** 重绘自动页的卡片列表 */
    private void rebuildAutoList() {
        if (autoPanel == null) return;
        autoPanel.removeAllViews();

        // 顶部：标题 + 新建按钮
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView tv = new TextView(this);
        tv.setText("自动化规则");
        tv.setTextColor(C_TEXT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        head.addView(tv, tlp);

        Button btnNew = pill("＋ 新建", true, new View.OnClickListener() {
            public void onClick(View v) { editRule(null); }
        });
        head.addView(btnNew, new LinearLayout.LayoutParams(dp(88), dp(32)));
        Button btnExp = pill("导出", false, new View.OnClickListener() {
            public void onClick(View v) { exportRules(); }
        });
        head.addView(btnExp, new LinearLayout.LayoutParams(dp(64), dp(32)));
        Button btnImp = pill("导入", false, new View.OnClickListener() {
            public void onClick(View v) { importRules(); }
        });
        head.addView(btnImp, new LinearLayout.LayoutParams(dp(64), dp(32)));
        autoPanel.addView(head);

        if (autoRules == null) loadAutoRules();
        if (autoRules.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("还没有规则。\n点「＋ 新建」，设一条「什么情况下、怎么管亮度」。");
            empty.setTextColor(C_DIM);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            empty.setLineSpacing(dp(4), 1f);
            empty.setPadding(dp(4), dp(16), dp(4), 0);
            autoPanel.addView(empty);
            return;
        }

        for (int i = 0; i < autoRules.size(); i++) {
            final Rule r = autoRules.get(i);
            autoPanel.addView(ruleCard(r));
        }
    }

    /** 一条规则在列表里的卡片 */
    private View ruleCard(final Rule r) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        // 半透明深底：叠在网格底板上仍能看清文字，又不把底板完全遮死
        box.setBackground(roundBg(0xE6181C24, 12));
        box.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(8);
        box.setLayoutParams(blp);

        // 第一行：名字 + 开关
        LinearLayout line1 = new LinearLayout(this);
        line1.setOrientation(LinearLayout.HORIZONTAL);
        line1.setGravity(Gravity.CENTER_VERTICAL);

        TextView nm = new TextView(this);
        nm.setText(r.name == null || r.name.length() == 0 ? autoName(r) : r.name);
        nm.setTextColor(r.enabled ? C_TEXT : C_DIM);
        nm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        nm.setTypeface(Typeface.DEFAULT_BOLD);
        nm.setSingleLine(true);
        quad(nm);
        line1.addView(nm, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button sw = pill(r.enabled ? "已开" : "已关", r.enabled, new View.OnClickListener() {
            public void onClick(View v) {
                r.enabled = !r.enabled;
                saveAutoRules();
                rebuildAutoList();
            }
        });
        line1.addView(sw, new LinearLayout.LayoutParams(dp(56), dp(28)));
        box.addView(line1);

        // 第二行：条件描述
        TextView cd = new TextView(this);
        cd.setText("当 " + autoCondDesc(r));
        cd.setTextColor(C_DIM);
        cd.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        cd.setTypeface(Typeface.MONOSPACE);
        cd.setPadding(0, dp(3), 0, 0);
        box.addView(cd);

        // 第三行：动作描述
        TextView ad = new TextView(this);
        ad.setText("就 " + autoActDesc(r));
        ad.setTextColor(0xFF9AC7FF);
        ad.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        ad.setTypeface(Typeface.MONOSPACE);
        ad.setPadding(0, dp(1), 0, 0);
        box.addView(ad);

        // 第四行：编辑 / 删除
        LinearLayout line4 = new LinearLayout(this);
        line4.setOrientation(LinearLayout.HORIZONTAL);
        line4.setPadding(0, dp(6), 0, 0);

        Button ed = pill("编辑", false, new View.OnClickListener() {
            public void onClick(View v) { editRule(r); }
        });
        addPill(line4, ed, 1f);

        Button del = pill("删除", false, new View.OnClickListener() {
            public void onClick(View v) { confirmDeleteRule(r); }
        });
        del.setTextColor(C_RED);
        addPill(line4, del, 1f);
        box.addView(line4);

        return box;
    }

    /** 规则没写名字时自动生成一个，比如「夜间 · 切方案」 */
    private String autoName(Rule r) {
        String c = r.conds.isEmpty() ? "任意" : autoCondDesc(r);
        return c.length() > 12 ? c.substring(0, 12) : c;
    }

    /** 条件拼成一句人话 */
    private String autoCondDesc(Rule r) {
        if (r.conds.isEmpty()) return "（没设条件）";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < r.conds.size(); i++) {
            if (i > 0) sb.append(r.matchAll ? " 且 " : " 或 ");
            sb.append(AutoRegistry.condDesc(r.conds.get(i)));
        }
        return sb.toString();
    }

    /** 动作拼成一句人话 */
    private String autoActDesc(Rule r) {
        if (r.acts.isEmpty()) return "（没设动作，不会生效）";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < r.acts.size(); i++) {
            if (i > 0) sb.append("；");
            sb.append(AutoRegistry.actDesc(r.acts.get(i)));
        }
        return sb.toString();
    }

    private void confirmDeleteRule(final Rule r) {
        new AlertDialog.Builder(this)
                .setTitle("删除规则")
                .setMessage("确定删除「" + (r.name == null || r.name.length() == 0 ? autoName(r) : r.name) + "」？")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        autoRules.remove(r);
                        saveAutoRules();
                        rebuildAutoList();
                        toastTop("已删除");
                    }
                }).show();
    }

    /** 编辑/新建规则。传 null 为新建 */
    /** 导出规则到 Download，文件名带日期 */
    private void exportRules() {
        if (autoRules == null) loadAutoRules();
        if (autoRules.isEmpty()) { toastTop("没有规则可导出"); return; }
        String text = RuleStore.dump(autoRules);
        File dir = new File("/sdcard/Download");
        File out = new File(dir, "brightness_rules_" +
                new java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US)
                        .format(new java.util.Date()) + ".conf");
        try {
            FileOutputStream o = new FileOutputStream(out, false);
            o.write(text.getBytes("UTF-8"));
            o.close();
            toastTop("已导出 " + out.getName());
        } catch (Throwable t) {
            toastTop("导出失败: " + t);
        }
    }

    /** 从 Download 导入规则（追加，按 id 去重） */
    private void importRules() {
        if (autoRules == null) loadAutoRules();
        File dir = new File("/sdcard/Download");
        File[] cands = dir.listFiles(new java.io.FilenameFilter() {
            public boolean accept(java.io.File d, String n) {
                return n.startsWith("brightness_rules_") && n.endsWith(".conf");
            }
        });
        if (cands == null || cands.length == 0) { toastTop("Download 里没有导出文件"); return; }
        java.util.Arrays.sort(cands, new java.util.Comparator<File>() {
            public int compare(File a, File b) { return Long.compare(b.lastModified(), a.lastModified()); }
        });
        StringBuilder names = new StringBuilder();
        for (File f : cands) names.append(f.getName()).append('\n');
        new AlertDialog.Builder(this)
                .setTitle("选导入文件")
                .setItems(names.toString().split("\n"), new android.content.DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { doImportRules(cands[w]); }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void doImportRules(File f) {
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) bos.write(b, 0, n);
            in.close();
            java.util.List<Rule> inc = RuleStore.parse(bos.toString("UTF-8"));
            int added = 0, skipped = 0;
            for (Rule r : inc) {
                boolean dup = false;
                for (Rule ex : autoRules) if (ex.id.equals(r.id)) { dup = true; break; }
                if (dup) { skipped++; continue; }
                autoRules.add(r);
                added++;
            }
            saveAutoRules();
            rebuildAutoList();
            toastTop("导入 " + added + " 条" + (skipped > 0 ? "，跳过重复 " + skipped + " 条" : ""));
        } catch (Throwable t) {
            toastTop("导入失败: " + t);
        }
    }

    private void editRule(final Rule src) {
        if (autoRules == null) loadAutoRules();
        final boolean isNew = (src == null);
        final Rule r = isNew ? newRule() : src;
        final RuleEditDialog dlg = new RuleEditDialog(this, r, isNew);
        dlg.setAllowSlots(profileSlotNames());
        dlg.setListener(new RuleEditDialog.Listener() {
            public void onDone(Rule out) {
                if (isNew) autoRules.add(out);
                saveAutoRules();
                rebuildAutoList();
                toastTop(isNew ? "已新建" : "已保存");
            }
        });
        dlg.show();
    }

    /** 造一条空规则：默认命中所有、不带任何条件与动作 */
    private Rule newRule() {
        Rule r = new Rule();
        r.id = RuleStore.newId(autoRules);
        r.priority = 0;
        r.enabled = true;
        r.matchAll = true;
        return r;
    }

    /** 读方案槽名字，供「切方案」动作选择 */
    private java.util.List<String> profileSlotNames() {
        java.util.List<String> out = new java.util.ArrayList<String>();
        for (int i = 0; i < PROFILE_SLOTS; i++) {
            String nm = profileName(i);
            out.add(nm == null || nm.length() == 0 ? ("方案槽 " + (i + 1)) : nm);
        }
        return out;
    }

    /** 统一给中文标题禁用自动大写字形，避免界面出现全大写 */
    private void quad(TextView t) {
        if (Build.VERSION.SDK_INT >= 21) t.setAllCaps(false);
    }

    /** 当前打开的方案弹窗；非空时禁止再开新的，避免叠窗 */
    private android.app.AlertDialog profileDialog = null;
    /** 弹窗里的常驻容器，刷新时只换它的子 View */
    private LinearLayout profileHost = null;

    /** 内容变化后就地替换弹窗内容；弹窗没开时什么都不做（只刷新缓存，别把窗拉起来） */
    private void refreshProfileDialog() {
        if (profileDialog == null || !profileDialog.isShowing() || profileHost == null) {
            profileDialog = null;
            profileHost = null;
            return;
        }
        fillProfileContent(profileHost);
    }

    /** 方案管理弹窗入口：已经在显示就直接返回，不叠窗 */
    private void showProfiles() {
        if (profileDialog != null && profileDialog.isShowing()) return;
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this);
        b.setTitle("方案管理");
        profileHost = new LinearLayout(this);
        profileHost.setOrientation(LinearLayout.VERTICAL);
        fillProfileContent(profileHost);
        b.setView(profileHost);
        b.setNegativeButton("关闭", new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) { profileDialog = null; profileHost = null; }
        });
        profileDialog = b.show();
    }

    /** 构建方案列表内容（每次调用重新读文件，保证与磁盘一致） */
    private LinearLayout buildProfileContent() {
        LinearLayout box = new LinearLayout(this);
        fillProfileContent(box);
        return box;
    }

    /** 把方案列表填充进给定容器；先清空，用于弹窗就地刷新（setView 对已显示的弹窗无效） */
    private void fillProfileContent(LinearLayout box) {
        box.removeAllViews();
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(6));

        TextView hint = new TextView(this);
        hint.setText("最多保存 5 个方案。载入后立即写入系统并生效。");
        hint.setTextColor(C_DIM);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        hint.setPadding(0, 0, 0, dp(10));
        box.addView(hint);

        for (int i = 0; i < PROFILE_SLOTS; i++) {
            final int slot = i;
            final String nm = profileName(i);
            boolean empty = nm.length() == 0;

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(roundBg(0xFF20242D, 12));
            row.setPadding(dp(12), dp(10), dp(8), dp(10));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, 0, 0, dp(8));

            TextView t = new TextView(this);
            t.setText(empty ? ("槽 " + (i + 1) + " · 空") : ("槽 " + (i + 1) + " · " + nm));
            t.setTextColor(empty ? C_DIM : C_TEXT);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            t.setSingleLine(true);
            row.addView(t, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            Button bSave = smallBtn(empty ? "存入" : "覆盖", new View.OnClickListener() {
                public void onClick(View v) { askProfileName(slot, nm); }
            });
            row.addView(bSave);

            if (!empty) {
                Button bLoad = smallBtn("载入", new View.OnClickListener() {
                    public void onClick(View v) { loadProfile(slot); }
                });
                row.addView(bLoad);
                Button bDel = smallBtn("删", new View.OnClickListener() {
                    public void onClick(View v) { confirmDeleteProfile(slot, nm); }
                });
                row.addView(bDel);
            }
            box.addView(row, rlp);
        }
    }

    private Button smallBtn(String text, View.OnClickListener l) {
        Button b = pill(text, false, l);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(30));
        lp.setMargins(dp(6), 0, 0, 0);
        b.setLayoutParams(lp);
        b.setPadding(dp(12), 0, dp(12), 0);
        return b;
    }

    private void askProfileName(final int slot, final String oldName) {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setText(oldName);
        et.setHint("给这个方案起个名字");
        et.setSingleLine(true);
        et.setTextColor(C_TEXT);
        et.setHintTextColor(C_DIM);
        et.setPadding(dp(16), dp(10), dp(16), dp(10));
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this);
        b.setTitle("方案名");
        b.setView(et);
        b.setPositiveButton("保存", new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                String nm = et.getText().toString().trim();
                if (nm.length() == 0) { toastTop("名字不能为空"); return; }
                if (nm.length() > 16) nm = nm.substring(0, 16);
                saveProfileTo(slot, nm);
                refreshProfileDialog();
            }
        });
        b.setNegativeButton("取消", null);
        b.show();
    }

    private void confirmDeleteProfile(final int slot, final String nm) {
        new android.app.AlertDialog.Builder(this)
                .setTitle("删除方案")
                .setMessage("确定删除「" + nm + "」？")
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        deleteProfile(slot);
                        refreshProfileDialog();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------- 一键拉直 ----------
    /**
     * 把当前编辑线（蓝线）拉成水平直线。
     * 取值规则：找编辑线上最长的「连续等值」段，用它的均值作为统一值。
     * 例：9 个点里 8 个都是 55.9、只有第一个是 -17.8，拉直后全部变 55.9。
     */
    private void doFlatten() {
        if (!cv.isDelta()) { toastTop("曲线模式不支持拉直"); return; }
        float[] cx = cv.copyX();
        float[] cy = cv.copyY();
        int n = cx.length;
        if (n < 2) return;

        final float EPS = 0.5f;   // 与状态条比对阈值一致
        int bestStart = 0, bestLen = 1;
        int curStart = 0;
        for (int i = 1; i <= n; i++) {
            boolean same = (i < n) && (Math.abs(cy[i] - cy[i - 1]) <= EPS);
            if (!same) {
                int len = i - curStart;
                if (len > bestLen) { bestLen = len; bestStart = curStart; }
                curStart = i;
            }
        }
        if (bestLen < 2) { toastTop("找不到成段的水平线"); return; }

        float sum = 0f;
        for (int i = bestStart; i < bestStart + bestLen; i++) sum += cy[i];
        float flat = Math.round(sum / bestLen);

        for (int i = 0; i < n; i++) cy[i] = flat;
        if (cv.isDelta()) { dlX = cx; dlY = cy; cv.setPoints(dlX.clone(), dlY.clone()); }
        else { absX = cx; absY = cy; cv.setPoints(absX.clone(), absY.clone()); }
        markDirty();
        updateInfo();
        toastTop("已拉直为 " + trim(flat));
    }

    // ---------- 模式 ----------
    private void applyEditMode(boolean toDelta) {
        if (cv.isDelta()) { dlX = cv.copyX(); dlY = cv.copyY(); }
        else { absX = cv.copyX(); absY = cv.copyY(); }
        cv.setDelta(toDelta);
        if (toDelta) cv.setPoints(dlX.clone(), dlY.clone());
        else { if (!absHasDraft()) syncAbsToSaved(); cv.setPoints(absX.clone(), absY.clone()); }
        refreshUndoBtns();
        applySmartRange();

        // 模式切换（方案 B）：
        // 1) 删掉全局唯一的 preview，屏幕立刻回到 brightcurve.conf 已保存的亮度
        // 2) 界面保留该模式内存里那套点（包含未保存的编辑），由黄字提示“草稿”
        // 3) 草稿只更新 mode，保证下次打开仍是这个模式
        new Thread(new Runnable() {
            public void run() {
                runRoot("rm -f " + PREVIEW);
            }
        }).start();
        saveDraft();
        refreshSavedState();
        updateInfo();
        refreshFlatBtn();
    }

    /** 点集字符串按数值比对，避免 "45.3" 与 "45.30" 这类格式差被当成不同 */
    private boolean samePts(String a, String b) {
        if (a == null || b == null) return false;
        if (a.equals(b)) return true;
        String[] x = a.split(","), y = b.split(",");
        if (x.length != y.length) return false;
        for (int i = 0; i < x.length; i++) {
            if (!x[i].trim().equals(y[i].trim())) {
                float fx = parsePair(x[i]), fy = parsePair(y[i]);
                if (Float.isNaN(fx) || Float.isNaN(fy)) return false;
                if (Math.abs(fx - fy) > 0.05f) return false;
            }
        }
        return true;
    }

    /** "最近处:值" 里的值部分 */
    private float parsePair(String s) {
        int c = s.indexOf(':');
        if (c <= 0) return Float.NaN;
        try { return Float.parseFloat(s.substring(c + 1).trim()); } catch (Throwable t) { return Float.NaN; }
    }

    /** 黄字判断改为实际内容比对：界面点集+模式与已保存 conf 一致才算已保存 */
    /**
     * 状态条与保存按钮的唯一判定：蓝色编辑线 对 已保存线（保存曲线 / 已偏移度数）。
     * 只要两条线参数一致就是「已保存」，按钮立刻变灰；有差异才是「编辑中」。
     * 不看 conf 的 mode 字段，也不做模式换算。
     */
    private void refreshSavedState() {
        ensureSavedCurveOnView();
        boolean same = cv.matchesSaved(cv.copyX(), cv.copyY());
        dirty = !same;
        if (same) {
            tvDirty.setText("已保存的设置");
            tvDirty.setTextColor(C_DIM);
        } else {
            tvDirty.setText("编辑中（未写入系统，点「保存应用」生效）");
            tvDirty.setTextColor(0xFFFFC65C);
        }
        refreshSaveBtn();
    }

    /** 把「已保存线」的数据源装到 CurveView 上，供绘制与比对使用 */
    private void ensureSavedCurveOnView() {
        boolean hasDelta = savedDlX != null && savedDlY != null && savedDlX.length >= 2;
        if (cv.isDelta()) {
            cv.setSavedDelta(hasDelta ? savedDlX : DEFF_X,
                    hasDelta ? savedDlY : DEFF_Y);
            cv.setBaseCurve(null, null);
        } else {
            if (hasDelta) {
                cv.setSavedDelta(savedDlX, savedDlY);
                cv.setBaseCurve(null, null);
            } else if (savedAbsX != null && savedAbsX.length >= 2) {
                cv.setSavedDelta(null, null);
                cv.setBaseCurve(savedAbsX, savedAbsY);
            } else {
                cv.setSavedDelta(null, null);
                cv.setBaseCurve(null, null);
            }
        }
    }

    // ---------- 横轴自适应 ----------
    /**
     * 量程按钮两态状态机（用户口径）：
     *   自动在管 (◎) → 点 → 全量程锁定 (∞) → 点 → 自动在管 (◎)
     *   手动改过量程 (~) → 点 → 必定回自动量程
     * 显示的是「当前状态」，不是下一步动作。
     */
    private void toggleZoom() {
        if (manualRange) {
            // 手动态：不管之前是啥，一律回自动
            manualRange = false;
            cv.setViewMode(0);
            applySmartRange();
            showInlineTip("量程 自动：按实际光照分布");
            return;
        }
        if (cv.getViewMode() == 0) {
            // 自动 → 全量程，且必须锁定，否则自动会把它改回去
            cv.setViewMode(2);
            manualRange = true;
            cv.setLuxRange(1f, cv.getLuxMax());
            syncSlider();
            saveDraft();
            showInlineTip("量程 全量程：1 ~ " + trim(cv.getLuxMax()) + " lux");
        } else {
            // 全量程 → 自动
            cv.setViewMode(0);
            applySmartRange();
            showInlineTip("量程 自动：按实际光照分布");
        }
    }

    /** 刻度分段方式：0 对数压缩 / 1 对数等宽 / 2 线性均分 */
    private void cycleSegStyle() {
        int next = (cv.getSegStyle() + 1) % 3;
        cv.setSegStyle(next);
        showInlineTip(segStyleName(next));
    }

    /** 刻度方式的中文名（说明区与设置页共用） */
    private String segStyleName(int v) {
        if (v == 0) return "刻度 对数压缩：每量级等宽，首末收窄";
        if (v == 1) return "刻度 对数等宽：每个数量级完全等宽";
        return "刻度 线性均分：按 lux 等分 8 段";
    }

    /** 双击手柄后，把当前量程也回显到说明区 */
    private void updateRangeHint() {
        if (manualRange) {
            showInlineTip("量程 手动：" + trim(cv.getLuxLo()) + " ~ " + trim(cv.getLuxMax()) + " lux");
        } else {
            showInlineTip("量程 自动：按实际光照分布");
        }
    }

    private void applyViewMode() { applySmartRange(); }

    /**
     * 智能量程（通用）：
     * 1) 有足够样本 → 用样本 p1/p99，覆盖真实使用范围
     * 2) 样本太少 → 用曲线点范围保底
     * 3) 两者都没有 → 全量程
     * 上下界都取 1/2/5×10^n 整刻度，可移植到任意机型
     */
    /** 「一键拉直」只在偏移模式出现：曲线模式拉直会把整条曲线压平，没有意义 */
    private void refreshFlatBtn() {
        if (btnFlat == null) return;
        btnFlat.setVisibility(cv.isDelta() ? View.VISIBLE : View.GONE);
    }

    private void applySmartRange() {
        float cap = cv.getLuxMax();
        int mode = cv.getViewMode();

        // 手动优先：滑块拖过就不再自动改量程（点智能量程按钮才交还控制权）
        if (manualRange) { syncSlider(); return; }

        // 全量程：1 ~ 传感器上限
        if (mode == 2) { cv.setLuxRange(1f, cap); return; }

        float[] cxs = cv.copyX();
        float cmin = 0f, cmax = 0f;
        for (float x : cxs) {
            if (x <= 0f) continue;
            if (cmin <= 0f || x < cmin) cmin = x;
            if (x > cmax) cmax = x;
        }

        float lo, hi;
        {
            // 自动：优先样本分位，样本不足则曲线，再不足则全量程
            float p1 = cv.sampleP01(), p99 = cv.sampleP99();
            int n = cv.sampleCount();
            boolean useSample = (n >= 60 && p1 > 0f && p99 > p1);
            if (useSample) {
                lo = niceFloor(p1 * 0.7f);
                hi = niceCeil(p99 * 1.25f);
            } else if (cmin > 0f && cmax > 0f) {
                lo = niceFloor(cmin);
                hi = niceCeil(cmax);
            } else {
                cv.setLuxRange(1f, cap); return;
            }
        }

        // 通用保底：不超出传感器量程，视野至少 2 个数量级，避免卡死在一片窄区
        if (lo < 1f) lo = 1f;
        if (lo > cap) lo = cap;
        if (hi > cap) hi = cap;
        if (hi < lo * 3f) hi = Math.min(cap, lo * 3f);
        if (hi <= lo) { cv.setLuxRange(1f, cap); return; }

        // 滞回：变化小于 15% 不重排，避免采样持续写入时横轴抖动
        float curLo = cv.getLuxLo(), curHi = cv.getViewMax();
        if (curLo > 0f && curHi > 0f
                && Math.abs(Math.log10(lo / curLo)) < 0.06
                && Math.abs(Math.log10(hi / curHi)) < 0.06) return;
        cv.setLuxRange(lo, hi);
        syncSlider();
        saveDraft();
    }

    /** 把当前量程回填到滑块（自动量程算出后、打开时） */
    private void syncSlider() {
        if (slider == null) return;
        float lo = cv.getLuxLo();
        float hi = cv.getViewMax() > 0f ? cv.getViewMax() : cv.getLuxMax();
        slider.setRange(lo, hi);
    }

    /** 向下一格取整：1/2/5 × 10^n */
    private float niceFloor(float v) {
        if (v <= 1f) return 1f;
        double e = Math.floor(Math.log10(v));
        float base = (float) Math.pow(10, e);
        float m = v / base;
        float nm = m >= 5f ? 5f : (m >= 2f ? 2f : 1f);
        return nm * base;
    }

    /** 向上一格取整：1/2/5 × 10^n */
    private float niceCeil(float v) {
        if (v <= 1f) return 1f;
        double e = Math.floor(Math.log10(v));
        float base = (float) Math.pow(10, e);
        float m = v / base;
        float nm = m <= 1f ? 1f : (m <= 2f ? 2f : (m <= 5f ? 5f : 10f));
        return nm * base;
    }

    // ---------- 编辑点 ----------
    private void askEdit() {
        final int idx = cv.selected();
        if (idx < 0) { toastTop("先在曲线上点选一个点"); return; }
        final float[] xs = cv.copyX(), ys = cv.copyY();
        final boolean dlt = cv.isDelta();
        final float[] bd = cv.luxBounds(idx);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(4), dp(22), 0);

        TextView lb1 = new TextView(this);
        lb1.setText(bd != null
                ? ("环境光 (lux)   范围 " + trim(bd[0]) + " ~ " + trim(bd[1]))
                : "环境光 (lux)");
        lb1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        lb1.setTextColor(C_DIM);
        box.addView(lb1);

        final EditText etLux = new EditText(this);
        etLux.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        etLux.setText(trim(xs[idx]));
        etLux.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        box.addView(etLux);
        // 左右滑动微调 lux：灵敏度按对数算，1dp ≈ 0.35% 量级，不会一下飞很远
        bindSwipeTune(etLux, bd, false);

        TextView lb2 = new TextView(this);
        lb2.setText(dlt ? "增量 (-50 ~ +255)" : "亮度档位 (0-255)");
        lb2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        lb2.setTextColor(C_DIM);
        lb2.setPadding(0, dp(12), 0, 0);
        box.addView(lb2);

        final EditText etVal = new EditText(this);
        etVal.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
                | InputType.TYPE_NUMBER_FLAG_SIGNED);
        etVal.setText(trim(ys[idx]));
        etVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        box.addView(etVal);
        bindSwipeTune(etVal, dlt ? new float[]{-50f, 255f} : new float[]{0f, 255f}, true);

        TextView tip = new TextView(this);
        tip.setText("提示：在输入框内左右滑动可微调数值");
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        tip.setTextColor(C_DIM);
        tip.setPadding(0, dp(10), 0, 0);
        box.addView(tip);

        new AlertDialog.Builder(this)
                .setTitle("第 " + (idx + 1) + " 个点")
                .setView(box)
                .setPositiveButton("应用", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        try {
                            float l = Float.parseFloat(etLux.getText().toString().trim());
                            float v = Float.parseFloat(etVal.getText().toString().trim());
                            if (bd != null) {
                                if (l < bd[0]) l = bd[0];
                                if (l > bd[1]) l = bd[1];
                            }
                            cv.setPointValue(idx, l, v);
                            markDirty();
                        } catch (Throwable t) { toastTop("输入无效"); }
                    }
                })
                .setNeutralButton("删除此点", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { cv.removeSelected(); markDirty(); }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 给输入框挂上「左右滑动调数值」。
     * 灵敏度：横向每 dp 改 1 个步长单位（lux 按对数步长，避免小数区域一跳一大截）。
     */
    private void bindSwipeTune(final EditText et, final float[] bounds, final boolean linear) {
        et.setOnTouchListener(new View.OnTouchListener() {
            private float downX;
            private float startVal;
            private boolean tuned;
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getX();
                        tuned = false;
                        try { startVal = Float.parseFloat(et.getText().toString().trim()); }
                        catch (Throwable t) { startVal = 0f; }
                        return false;   // 继续交给 EditText，保留点选/键盘
                    case MotionEvent.ACTION_MOVE: {
                        float dx = e.getX() - downX;
                        if (!tuned && Math.abs(dx) < dp(6)) return false;   // 门限，避免误触
                        tuned = true;
                        float span = linear ? 255f
                                : (float) (Math.log10(5000f) - Math.log10(1f));
                        // 每 dp 改的总量：整条滑块宽度一半约 100dp，走完全程只用一个屏宽
                        float perDp = linear ? 0.12f : span / 900f;
                        float nv;
                        if (linear) {
                            nv = startVal + dx * perDp;
                        } else {
                            float lg0 = (float) Math.log10(Math.max(0.1f, startVal));
                            nv = (float) Math.pow(10, lg0 + dx * perDp);
                        }
                        if (bounds != null) {
                            nv = Math.max(bounds[0], Math.min(bounds[1], nv));
                        }
                        if (linear) {
                            nv = Math.max(-50f, Math.min(255f, nv));
                            et.setText(String.valueOf(Math.round(nv)));
                        } else {
                            et.setText(trim(nv));
                        }
                        et.setSelection(et.getText().length());
                        return true;   // 滑动时不弹键盘
                    }
                    case MotionEvent.ACTION_UP:
                        if (tuned) {
                            // 吃掉这次抬起，避免弹键盘干扰
                            return true;
                        }
                        return false;
                    default:
                        return false;
                }
            }
        });
    }

    // ---------- 设置 ----------
    /** 刷新设置页「接口状态」那一行文字（显示真实组件状态，不是记忆的开关） */
    private void freshApiStateTv(TextView t) {
        boolean pref = CurveProvider.isApiEnabled(this);
        boolean comp = CurveProvider.componentEnabled(this);
        String txt;
        int col;
        if (pref && comp) {
            txt = "接口状态：已开启（外部 App 可访问）";
            col = 0xFF66BB6A;
        } else if (!pref && !comp) {
            txt = "接口状态：已关闭（组件不存在，外部无法访问）";
            col = C_DIM;
        } else {
            txt = "接口状态：异常（开关 " + (pref ? "开" : "关")
                    + " / 组件 " + (comp ? "在" : "不在") + "），请再点一次开关";
            col = 0xFFFF8A65;
        }
        t.setText(txt);
        t.setTextColor(col);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        t.setTypeface(Typeface.MONOSPACE);
    }

    private void showSettings() {
        dotUpdate.setVisibility(View.GONE);
        getPreferences(MODE_PRIVATE).edit().putBoolean("update_read", true).commit();

        // 9.8：原来 12 个区块纵向堆成一长条，找「外部接口」要滚很久。
        // 改为 4 个 Tab：常用 / 接口 / 采样 / 说明。每个 Tab 内部仍是独立的纵向列表。
        final LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        // ---- Tab 按钮行 ----
        final LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setPadding(dp(14), dp(8), dp(14), dp(4));

        final ScrollView sv = new ScrollView(this);
        // 固定高度：内容多少都不改高度，Tab 按钮行才不会上下漂
        sv.setLayoutParams(new LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                (int) (getResources().getDisplayMetrics().heightPixels * 0.62f)));
        final LinearLayout boxCommon = settingsTabCommon();
        final LinearLayout boxApi = settingsTabApi();
        final LinearLayout boxSample = settingsTabSample();
        final LinearLayout boxAbout = settingsTabAbout();

        final Button[] tabBtns = new Button[4];
        final LinearLayout[] tabBoxes = new LinearLayout[]{boxCommon, boxApi, boxSample, boxAbout};
        final String[] tabNames = new String[]{"常用", "接口", "采样", "说明"};

        for (int i = 0; i < 4; i++) {
            final int idx = i;
            Button b = pill(tabNames[i], i == 0, null);
            stylePill(b, i == 0, tabNames[i]);
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    for (int k = 0; k < 4; k++) {
                        boolean on = (k == idx);
                        tabBoxes[k].setVisibility(on ? View.VISIBLE : View.GONE);
                        stylePill(tabBtns[k], on, tabNames[k]);
                    }
                }
            });
            tabBtns[i] = b;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(3), 0, dp(3), 0);
            tabRow.addView(b, lp);
        }
        page.addView(tabRow);
        page.addView(sv);
        LinearLayout svHost = new LinearLayout(this);
        svHost.setOrientation(LinearLayout.VERTICAL);
        svHost.addView(boxCommon);
        svHost.addView(boxApi);
        svHost.addView(boxSample);
        svHost.addView(boxAbout);
        sv.addView(svHost);
        boxSample.setVisibility(View.GONE);
        boxApi.setVisibility(View.GONE);
        boxAbout.setVisibility(View.GONE);

        new AlertDialog.Builder(this)
                .setTitle("设置")
                .setView(page)
                .setPositiveButton("关闭", null)
                .show();
    }

    /** 设置页 Tab：常用 */
    private LinearLayout settingsTabCommon() {
        LinearLayout box = newBox();

        box.addView(section("设备"));
        box.addView(kv("型号", marketModel() + "  (" + Build.MODEL + ")"));
        addDeviceProfileCard(box);
        box.addView(kv("厂商", Build.MANUFACTURER));
        box.addView(kv("Android", Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")"));
        box.addView(kv("传感器量程", trim(cv.getLuxMax()) + " lux"));
        String _ss = snapshotSource();
        String _ssTxt = "hook".equals(_ss) ? "真机曲线（hook 读 DisplayDeviceConfig）"
                : ("builtin".equals(_ss) ? "内置九点表（未拿到真机曲线）" : "未生成");
        box.addView(kv("原机曲线来源", _ssTxt));

        box.addView(section("运行状态"));
        int bm = -1;
        try { bm = Settings.System.getInt(getContentResolver(), "screen_brightness_mode"); }
        catch (Throwable ignored) {}
        boolean autoOn = (bm == 1);
        boolean rootOk = hasRoot();
        boolean hookOk = hookActive();

        box.addView(kv("自动亮度", autoOn ? "开" : "关",
                autoOn ? 0xFF66BB6A : 0xFFFF8A65));
        box.addView(kv("超级用户权限", rootOk ? "已授权" : "未授权",
                rootOk ? 0xFF66BB6A : C_RED));
        box.addView(kv("LSPosed 注入", hookOk ? "已激活" : "未激活",
                hookOk ? 0xFF66BB6A : C_RED));

        boolean effective = autoOn && rootOk && hookOk;
        StringBuilder why = new StringBuilder();
        if (!rootOk) why.append("无 root 权限（写不进 /data/system）");
        if (!hookOk) {
            if (why.length() > 0) why.append("； ");
            why.append("LSPosed 未注入系统框架");
        }
        if (!autoOn) {
            if (why.length() > 0) why.append("； ");
            why.append("系统自动亮度已关");
        }
        box.addView(kv("当前生效", effective ? "是" : "否",
                effective ? 0xFF66BB6A : C_RED));
        if (!effective) box.addView(kvSmall("原因：" + why.toString()));
        box.addView(kvSmall("root 管写入配置，LSPosed 管改写亮度，两者必须都开才生效"));
        return box;
    }

    /** 设置页 Tab：接口 */
    private LinearLayout settingsTabApi() {
        LinearLayout box = newBox();
        box.addView(section("外部接口"));
        box.addView(kvSmall("让其它 App 读写本软件的曲线（默认关闭，开启后才存在）"));
        final TextView tvApiState = new TextView(this);
        freshApiStateTv(tvApiState);
        box.addView(tvApiState);
        final Button bApi = pill(CurveProvider.isApiEnabled(this) ? "关闭接口" : "开启接口",
                CurveProvider.isApiEnabled(this), null);
        bApi.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean on = !CurveProvider.isApiEnabled(CurveActivity.this);
                CurveProvider.setApiEnabled(CurveActivity.this, on);
                if (on) {
                    toastTop("接口已开启。白名单为空＝全部拒绝，请先在下方添加允许的 App");
                } else {
                    toastTop("接口已关闭：组件已从系统组件表移除");
                }
                bApi.setText(on ? "关闭接口" : "开启接口");
                stylePill(bApi, on, on ? "关闭接口" : "开启接口");
                freshApiStateTv(tvApiState);
            }
        });
        box.addView(bApi);

        box.addView(kv("白名单（默认空＝全部拒绝）", "", C_DIM));
        final LinearLayout wlBox = new LinearLayout(this);
        wlBox.setOrientation(LinearLayout.VERTICAL);
        box.addView(wlBox);
        final Runnable freshWl = new Runnable() {
            public void run() {
                wlBox.removeAllViews();
                java.util.ArrayList<String> wl = CurveProvider.readWhitelist(CurveActivity.this);
                if (wl.isEmpty()) {
                    wlBox.addView(kvSmall("（空）任何 App 调本接口都会被拒绝"));
                } else {
                    for (final String p : wl) {
                        LinearLayout row = new LinearLayout(CurveActivity.this);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        TextView t = new TextView(CurveActivity.this);
                        t.setText(p);
                        t.setTextColor(C_TEXT);
                        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                        t.setTypeface(Typeface.MONOSPACE);
                        android.widget.LinearLayout.LayoutParams lp =
                                new android.widget.LinearLayout.LayoutParams(0,
                                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                        row.addView(t, lp);
                        Button del = pill("移除", false, null);
                        del.setOnClickListener(new View.OnClickListener() {
                            public void onClick(View v) {
                                java.util.ArrayList<String> cur = CurveProvider.readWhitelist(CurveActivity.this);
                                cur.remove(p);
                                CurveProvider.writeWhitelist(CurveActivity.this, cur);
                                run();
                            }
                        });
                        row.addView(del);
                        wlBox.addView(row);
                    }
                }
            }
        };
        freshWl.run();
        Button bAdd = pill("＋ 添加允许的 App", false, null);
        bAdd.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final java.util.ArrayList<String> names = new java.util.ArrayList<String>();
                final java.util.ArrayList<String> pkgs = new java.util.ArrayList<String>();
                java.util.List<android.content.pm.ApplicationInfo> all =
                        getPackageManager().getInstalledApplications(0);
                java.util.ArrayList<String> wl = CurveProvider.readWhitelist(CurveActivity.this);
                for (android.content.pm.ApplicationInfo ai : all) {
                    if (ai.packageName.equals(getPackageName())) continue;
                    if (wl.contains(ai.packageName)) continue;
                    names.add(String.valueOf(getPackageManager().getApplicationLabel(ai)) + "\n" + ai.packageName);
                    pkgs.add(ai.packageName);
                }
                final boolean[] checked = new boolean[pkgs.size()];
                new AlertDialog.Builder(CurveActivity.this)
                        .setTitle("选择允许调用接口的 App")
                        .setMultiChoiceItems(names.toArray(new CharSequence[0]), checked,
                                new DialogInterface.OnMultiChoiceClickListener() {
                                    public void onClick(DialogInterface d, int which, boolean isChecked) {
                                        checked[which] = isChecked;
                                    }
                                })
                        .setPositiveButton("添加", new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                java.util.ArrayList<String> cur = CurveProvider.readWhitelist(CurveActivity.this);
                                for (int i = 0; i < pkgs.size(); i++) {
                                    if (checked[i] && !cur.contains(pkgs.get(i))) cur.add(pkgs.get(i));
                                }
                                CurveProvider.writeWhitelist(CurveActivity.this, cur);
                                freshWl.run();
                                toastTop("白名单已更新，共 " + cur.size() + " 个");
                            }
                        })
                        .setNegativeButton("取消", null)
                        .show();
            }
        });
        box.addView(bAdd);

        box.addView(kvSmall("本接口只允许其它 App 写「临时预览」（关机或撤销即还原）"));
        box.addView(kvSmall("永久配置只能在本界面点「保存应用」写入，第三方改不了"));
        box.addView(kvSmall("亮度下限 " + (int) CurveProvider.BRIGHT_MIN
                + "，最多 " + CurveProvider.MAX_POINTS + " 点，每秒最多 5 次，5 分钟 50 次后熔断"));

        Button bLog = pill("查看调用记录", false, null);
        bLog.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String log = CurveProvider.readLogTail(CurveActivity.this, 20);
                if (log.trim().length() == 0) log = "（暂无调用记录）";
                new AlertDialog.Builder(CurveActivity.this)
                        .setTitle("接口调用记录（最近 20 条）")
                        .setMessage(log)
                        .setPositiveButton("关闭", null)
                        .show();
            }
        });
        box.addView(bLog);

        Button bTest = pill("接口自测", false, null);
        bTest.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                toastTop("自测中，约需 10 秒…");
                new Thread(new Runnable() {
                    public void run() {
                        final String r = CurveSelfTest.run(CurveActivity.this);
                        android.util.Log.i("CurveApiTest", r);
                        ui.post(new Runnable() {
                            public void run() {
                                new AlertDialog.Builder(CurveActivity.this)
                                        .setTitle("接口自测结果")
                                        .setMessage(r)
                                        .setPositiveButton("关闭", null)
                                        .show();
                            }
                        });
                    }
                }).start();
            }
        });
        box.addView(bTest);

        box.addView(section("数据文件"));
        box.addView(kvSmall(getFilesDir().getAbsolutePath()));
        box.addView(kvSmall("samples.csv · 采样记录"));
        box.addView(kvSmall("brightcurve.conf · 已保存曲线（App 私有目录）"));
        box.addView(kvSmall("brightcurve_draft.conf · 草稿（App 私有目录）"));
        box.addView(kvSmall("brightness.conf · 全局生效配置（/data/system，hook 读这份）"));
        box.addView(kvSmall("system_snapshot.conf · 系统曲线快照（首启自动写入，hook 拿到真机曲线后自动升级）"));
        return box;
    }

    /** 设置页 Tab：采样 */
    private LinearLayout settingsTabSample() {
        LinearLayout box = newBox();
        box.addView(section("量程"));
        // 量程模式：自动 / 全量程（手动态点一下回自动）
        final String[] zmName = new String[]{"自动", "全量程", "手动"};
        int zmIdx = manualRange ? (cv.getViewMode() == 2 ? 1 : 2) : 0;
        final Button bRange = pill("量程：" + zmName[zmIdx], zmIdx != 2, null);
        stylePill(bRange, zmIdx != 2, "量程：" + zmName[zmIdx]);
        bRange.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (manualRange) {
                    manualRange = false;
                    cv.setViewMode(0);
                    applySmartRange();
                    stylePill(bRange, true, "量程：自动");
                    toastTop("量程 ◎ ｜ 自动：按实际光照分布");
                    return;
                }
                if (cv.getViewMode() == 0) {
                    cv.setViewMode(2);
                    manualRange = true;
                    cv.setLuxRange(1f, cv.getLuxMax());
                    syncSlider();
                    saveDraft();
                    stylePill(bRange, true, "量程：全量程");
                    toastTop("量程 ∞ ｜ 全量程：" + trim(cv.getLuxMax()) + " lux");
                } else {
                    cv.setViewMode(0);
                    applySmartRange();
                    stylePill(bRange, true, "量程：自动");
                    toastTop("量程 ◎ ｜ 自动：按实际光照分布");
                }
            }
        });
        LinearLayout rangeRow = new LinearLayout(this);
        rangeRow.setOrientation(LinearLayout.HORIZONTAL);
        rangeRow.setPadding(0, dp(6), 0, 0);
        addPill(rangeRow, bRange, 1f);
        box.addView(rangeRow);
        box.addView(kvSmall("自动：按样本分布决定横轴范围，拖动滑块或捏合后转为手动"));
        box.addView(kvSmall("全量程：1 ~ 传感器上限全展开；手动态点一下恢复自动"));

        box.addView(section("刻度"));
        final String[] sgName = new String[]{"对数压缩", "对数等宽", "线性均分"};
        final String[] sgDesc = new String[]{
                "每个十进制量级等宽，首末段收窄，适合宽跨度",
                "每个十进制量级完全等宽，分布最均匀",
                "按 lux 线性等分 8 段，适合窄跨度"
        };
        final Button bSeg = pill("刻度：" + sgName[cv.getSegStyle()], true, null);
        stylePill(bSeg, true, "刻度：" + sgName[cv.getSegStyle()]);
        final TextView tvSegDesc = kvSmall(sgDesc[cv.getSegStyle()]);
        bSeg.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int next = (cv.getSegStyle() + 1) % 3;
                cv.setSegStyle(next);
                stylePill(bSeg, true, "刻度：" + sgName[next]);
                tvSegDesc.setText(sgDesc[next]);
                toastTop("刻度 " + (next + 1) + " ｜ " + sgDesc[next]);
            }
        });
        LinearLayout segRow = new LinearLayout(this);
        segRow.setOrientation(LinearLayout.HORIZONTAL);
        segRow.setPadding(0, dp(6), 0, 0);
        addPill(segRow, bSeg, 1f);
        box.addView(segRow);
        box.addView(tvSegDesc);

        box.addView(section("后台采样"));
        final String[] smName = new String[]{"关闭", "跟随软件", "始终在后台"};
        final String[] smDesc = new String[]{
                "不记录。光照分布图停在当前数据，不再更新。",
                "软件在运行就记录，被系统清理后停止。耗电实测 0.00135 mAh，几乎不计。",
                "软件关着也继续记录，一直不断。耗电与上一档同量级，但需要重启生效。"
        };
        final android.widget.TextView tvSmDesc = kvSmall(smDesc[samplingMode]);
        LinearLayout smRow = new LinearLayout(this);
        smRow.setOrientation(LinearLayout.HORIZONTAL);
        smRow.setPadding(0, dp(6), 0, 0);
        final Button[] smBtns = new Button[3];
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            smBtns[i] = pill(smName[i], samplingMode == i, null);
            stylePill(smBtns[i], samplingMode == i, smName[i]);
            smBtns[i].setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    samplingMode = idx;
                    getPreferences(MODE_PRIVATE).edit()
                            .putInt("sampling_mode", samplingMode).commit();
                    samplingOn = (samplingMode != 0);
                    getPreferences(MODE_PRIVATE).edit()
                            .putBoolean("sampling_on", samplingOn).commit();
                    for (int k = 0; k < 3; k++)
                        stylePill(smBtns[k], samplingMode == k, smName[k]);
                    tvSmDesc.setText(smDesc[samplingMode]);
                    if (samplingMode == 0) {
                        try { stopService(new Intent(CurveActivity.this, SampleService.class)); }
                        catch (Throwable ignored) {}
                    } else {
                        startSampling();
                    }
                    toastTop("已设为「" + smName[samplingMode] + "」");
                }
            });
            addPill(smRow, smBtns[i], 1f);
        }
        box.addView(smRow);
        box.addView(tvSmDesc);
        final boolean densOn = getPreferences(MODE_PRIVATE).getBoolean("show_density", true);
        final Button bDens = pill(densOn ? "分布 显示" : "分布 隐藏", densOn, null);
        stylePill(bDens, densOn, densOn ? "分布 显示" : "分布 隐藏");
        bDens.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean nb = !cv.isShowMeasure();
                cv.setShowMeasure(nb);
                getPreferences(MODE_PRIVATE).edit().putBoolean("show_density", nb).commit();
                stylePill(bDens, nb, nb ? "分布 显示" : "分布 隐藏");
            }
        });
        final Button bClear = pill("清空", false, null);
        bClear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { confirmClearSamples(); }
        });
        LinearLayout sampRow = new LinearLayout(this);
        sampRow.setOrientation(LinearLayout.HORIZONTAL);
        sampRow.setPadding(0, dp(6), 0, 0);
        addPill(sampRow, bDens, 1f);
        addPill(sampRow, bClear, 1f);
        box.addView(sampRow);
        box.addView(kvSmall("采样用于统计环境光分布，决定「自动量程」的默认范围"));
        box.addView(kvSmall("清空后无法恢复，将同时重置光照分布柱状图"));
        return box;
    }

    /** 设置页 Tab：说明 */
    private LinearLayout settingsTabAbout() {
        LinearLayout box = newBox();
        box.addView(section("界面"));
        final Button bTip = pill(floatTip ? "浮空提示：开" : "浮空提示：关", floatTip, null);
        stylePill(bTip, floatTip, floatTip ? "浮空提示：开" : "浮空提示：关");
        bTip.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                floatTip = !floatTip;
                getPreferences(MODE_PRIVATE).edit().putBoolean("float_tip", floatTip).commit();
                stylePill(bTip, floatTip, floatTip ? "浮空提示：开" : "浮空提示：关");
            }
        });
        LinearLayout tipRow = new LinearLayout(this);
        tipRow.setOrientation(LinearLayout.HORIZONTAL);
        tipRow.setPadding(0, dp(6), 0, 0);
        addPill(tipRow, bTip, 1f);
        box.addView(tipRow);
        box.addView(kvSmall("关闭后不再弹浮动提示，下方信息区仍会显示"));

        box.addView(section("更新"));
        final String ver = verName();
        box.addView(kv("当前版本", ver));
        box.addView(kvSmall("仓库 " + REPO));
        box.addView(kvSmall(getPreferences(MODE_PRIVATE).getString("update_note", "尚未检查")));
        box.addView(kvSmall("机型支持：" + getPreferences(MODE_PRIVATE).getString("device_support", "尚未检查")));

        LinearLayout brow = new LinearLayout(this);
        brow.setOrientation(LinearLayout.HORIZONTAL);
        brow.setPadding(0, dp(8), 0, 0);
        Button bCheck = pill("检查更新", false, new View.OnClickListener() {
            public void onClick(View v) { checkUpdate(true); }
        });
        Button bWeb = pill("打开网页", false, new View.OnClickListener() {
            public void onClick(View v) {
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(REPO_URL))); }
                catch (Throwable t) { toastTop("没有可用浏览器"); }
            }
        });
        addPill(brow, bCheck, 1f);
        addPill(brow, bWeb, 1f);
        box.addView(brow);

        box.addView(section("关于"));
        box.addView(kvSmall("亮度管理 / Brightness Manager  " + verName()));
        box.addView(kvSmall("由 DeepSeek 参与开发（AI 辅助编写）"));
        box.addView(kvSmall("适配基于本机实测。其他机型适配建议由 AI 辅助完成，同时也建议将适配文件脱密后提交到仓库的 devices 目录，供更多玩家使用。"));

        box.addView(section("操作说明"));
        box.addView(kvSmall("拖动点：整条曲线同步平移"));
        box.addView(kvSmall("长按点 1 秒：只动这一个点（震动提示）"));
        box.addView(kvSmall("双击空白：加点"));
        box.addView(kvSmall("长按「重置」5 秒：恢复系统原始曲线"));

        box.addView(section("曲线"));
        box.addView(kvSmall("曲线模式：直接指定该 lux 下给多少亮度档位"));
        box.addView(kvSmall("补偿模式：在系统值上加减，0 即保持系统原值"));
        box.addView(kvSmall("蓝粗线：当前编辑的曲线（初始=该模式已保存的值）"));
        box.addView(kvSmall("紫虚线：保存曲线 / 已偏移度数"));
        box.addView(kvSmall("灰实线：原机曲线（曲线模式） 深蓝虚线：原机亮度（偏移模式）"));
        box.addView(kvSmall("黄虚线十字：竖=当前环境光，横=当前目标亮度"));
        box.addView(kvSmall("黄柱：光照分布，越高越深＝采到越多"));
        box.addView(kvSmall("右下角 > / < ：切换聚焦范围"));

        return box;
    }

    /** 设置页每个 Tab 的内容容器 */
    private LinearLayout newBox() {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setPadding(dp(22), dp(6), dp(22), dp(6));
        return b;
    }

    private TextView section(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(C_ACCENT);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(14), 0, dp(4));
        return t;
    }

    private TextView kv(String k, String v) { return kv(k, v, C_TEXT); }

    private TextView kv(String k, String v, int color) {
        TextView t = new TextView(this);
        t.setText(k + "   " + v);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        t.setPadding(0, dp(2), 0, dp(2));
        return t;
    }

    private TextView kvSmall(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(C_DIM);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        t.setTypeface(Typeface.MONOSPACE);
        t.setPadding(0, dp(1), 0, dp(1));
        return t;
    }

    private String verName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Throwable t) { return "?"; }
    }

    private int verCode() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionCode; }
        catch (Throwable t) { return 0; }
    }

    /** 把内部型号映射成常见商品名 */
    private String marketModel() {
        String m = Build.MODEL == null ? "" : Build.MODEL.toUpperCase(Locale.US);
        if (m.equals("NX769J")) return "红魔 9 Pro (REDMAGIC 9 Pro)";
        if (m.equals("NX769S")) return "红魔 9 Pro+ (REDMAGIC 9 Pro+)";
        if (m.equals("NX729J")) return "红魔 8 Pro (REDMAGIC 8 Pro)";
        if (m.equals("NX679J")) return "红魔 7 (REDMAGIC 7)";
        String exif = sysProp("ro.vendor.feature.camera_zte_exif_model");
        if (exif != null && exif.length() > 2) return exif;
        return Build.MODEL;
    }

    private String sysProp(String k) {
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            Object v = c.getMethod("get", String.class, String.class).invoke(null, k, "");
            return v == null ? "" : v.toString();
        } catch (Throwable t) { return ""; }
    }

    private boolean hasRoot() {
        return runRoot("id") != null;
    }

    private boolean hookActive() {
        // 多重证据：心跳文件 + 接管记录文件。任一在 30 分钟内更新即认为 hook 活着。
        // （旧版 hook 只写一次心跳，单纯看心跳会误报成“未注入”）
        long now = System.currentTimeMillis();
        long ttl = 30L * 60L * 1000L;
        File hb = new File("/data/system/brightness_hook.txt");
        if (hb.exists() && hb.canRead() && now - hb.lastModified() < ttl) return true;
        File hit = new File("/data/system/brightness_hit.txt");
        if (hit.exists() && hit.canRead() && now - hit.lastModified() < ttl) return true;
        return false;
    }

    private void checkUpdateSilent() {
        if (!getPreferences(MODE_PRIVATE).getBoolean("auto_update", true)) return;
        checkUpdate(false);
    }

    private void checkUpdate(final boolean manual) {
        if (manual) toastTop("正在检查更新...");
        new Thread(new Runnable() {
            public void run() {
                String json = httpGet(LATEST_URL);
                final StringBuilder note = new StringBuilder();
                int latest = 0;
                String verName = "";
                if (json != null) {
                    latest = (int) numField(json, "versionCode");
                    verName = strField(json, "versionName");
                    note.append("最新 ").append(verName.isEmpty() ? String.valueOf(latest) : verName);
                    note.append(note.length() > 0 ? "\n" : "");
                    String zh = strField(json, "notes_zh");
                    String en = strField(json, "notes_en");
                    if (!zh.isEmpty()) note.append(zh).append('\n');
                    if (!en.isEmpty()) note.append(en);
                    if (latest <= 0) note.setLength(0);
                }

                String dev = httpGet(DEVICES_URL + Build.MODEL + ".json");
                final String support = (dev != null && dev.length() > 10)
                        ? (Build.MODEL + " 已收录")
                        : (Build.MODEL + " 未收录");

                final int fl = latest;
                final String fn = note.toString();
                ui.post(new Runnable() {
                    public void run() {
                        getPreferences(MODE_PRIVATE).edit()
                                .putString("update_note", fn.isEmpty() ? "检查失败或已是最新" : fn)
                                .putString("device_support", support).commit();
                        if (fl > verCode()) {
                            dotUpdate.setVisibility(View.VISIBLE);
                            if (manual) toastTop("发现新版本 " + fl);
                        } else if (manual) {
                            toastTop("已是最新版本");
                        }
                    }
                });
            }
        }).start();
    }

    private String httpGet(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(4000);
            c.setRequestProperty("User-Agent", "BrightnessManager");
            if (c.getResponseCode() != 200) return null;
            BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = br.readLine()) != null) sb.append(l).append('\n');
            br.close();
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private String strField(String json, String key) {
        try {
            int i = json.indexOf("\"" + key + "\"");
            if (i < 0) return "";
            i = json.indexOf(':', i) + 1;
            while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
            if (i >= json.length() || json.charAt(i) != '"') return "";
            int j = json.indexOf('"', i + 1);
            if (j < 0) return "";
            return json.substring(i + 1, j).replace("\\n", "\n");
        } catch (Throwable t) { return ""; }
    }

    private double numField(String json, String key) {
        try {
            int i = json.indexOf("\"" + key + "\"");
            if (i < 0) return 0;
            i = json.indexOf(':', i) + 1;
            int j = i;
            while (j < json.length() && "-0123456789. ".indexOf(json.charAt(j)) >= 0) j++;
            return Double.parseDouble(json.substring(i, j).trim());
        } catch (Throwable t) { return 0; }
    }

    // ---------- 采样 ----------
    private void startSampling() {
        try {
            Intent si = new Intent(this, SampleService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(si);
            else startService(si);
        } catch (Throwable t) {
            toastTop("采样服务启动失败");
            samplingOn = false;
        }
    }

    private void toggleSampling() {
        samplingOn = !samplingOn;
        getPreferences(MODE_PRIVATE).edit().putBoolean("sampling_on", samplingOn).commit();
        if (samplingOn) { startSampling(); toastTop("已开启后台采样"); }
        else {
            try { stopService(new Intent(this, SampleService.class)); } catch (Throwable ignored) {}
            toastTop("已关闭采样");
        }
    }

    private final Runnable refreshTick = new Runnable() {
        public void run() {
            reloadSamples();
            cv.pumpHeldLux();      // 按系统节拍采纳待定环境光
            updateInfo();          // 让黄横线/信息区跟随系统实时亮度
            if (mainMode == MODE_LEARN && System.currentTimeMillis() - learnReloadTs > 2500L) {
                learnReloadTs = System.currentTimeMillis();
                loadLearnData();
            }
            ui.postDelayed(this, 2000L);
        }
    };

    private void confirmClearSamples() {
        new AlertDialog.Builder(this)
                .setTitle("清空采样数据")
                .setMessage("将删除 samples.csv 中的 " + sampleCount + " 条记录。")
                .setPositiveButton("清空", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        try {
                            File f = SampleService.sampleFile(CurveActivity.this);
                            FileOutputStream out = new FileOutputStream(f, false);
                            out.close();
                            sampleCount = 0; sampleSpanMs = 0L; sampleMaxLux = 0f;
                            sampleReadLen = -1L;   // 文件已清空，下次必定重读
                            cv.setSamples(null, null);
                            toastTop("已清空");
                            updateInfo();
                        } catch (Throwable t) { toastTop("清空失败"); }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 上一次成功读到的文件长度：增长不足 4KB 就不重读，避免每秒全量解析 4MB */
    private long sampleReadLen = -1L;
    /** 重入保护：上一轮还没读完就跳过，绝不叠加多个线程同时读同一个文件 */
    private boolean sampleLoading = false;
    /** 进入绘图的样本上限（尾部最多这么多条），保证主线程处理量恒定 */
    private static final int SAMPLE_CAP = 40000;

    private void reloadSamples() { reloadSamples(false); }

    private void reloadSamples(boolean force) {
        final File f = SampleService.sampleFile(this);
        if (!f.exists()) { cv.setSamples(null, null); sampleCount = 0; return; }
        if (sampleLoading) return;                       // 上一轮未完成：跳过
        long len = f.length();
        if (!force && sampleReadLen >= 0 && len - sampleReadLen < 4096L) return;
        sampleLoading = true;
        new Thread(new Runnable() {
            public void run() {
                final ArrayList<Float> lx = new ArrayList<Float>();
                final ArrayList<Float> lb = new ArrayList<Float>();
                long tMin = Long.MAX_VALUE, tMax = 0L;
                float mx = 0f;
                try {
                    // 先全量读入（带时间戳），再从尾部按“累计活跃 24h”截取
                    ArrayList<float[]> raw = new ArrayList<float[]>();
                    ArrayList<Long> rts = new ArrayList<Long>();
                    BufferedReader br = new BufferedReader(new FileReader(f));
                    String l;
                    while ((l = br.readLine()) != null) {
                        int c1 = l.indexOf(',');
                        if (c1 <= 0) continue;
                        int c2 = l.indexOf(',', c1 + 1);
                        if (c2 < 0) continue;
                        try {
                            float a = Float.parseFloat(l.substring(0, c1));
                            float b = Float.parseFloat(l.substring(c1 + 1, c2));
                            int c3 = l.indexOf(',', c2 + 1);
                            long ts = -1L;
                            if (c3 > 0) ts = Long.parseLong(l.substring(c2 + 1, c3).trim());
                            raw.add(new float[]{a, b});
                            rts.add(ts);
                        } catch (Throwable ignored) {}
                    }
                    br.close();

                    // 从尾部往前累加活跃时长，确定起点
                    int from = 0;
                    long acc = 0L, prev = -1L;
                    for (int i = raw.size() - 1; i >= 0; i--) {
                        long ts = rts.get(i);
                        if (ts > 0L) {
                            if (prev > 0L && ts < prev) {
                                long gap = prev - ts;
                                if (gap <= SampleService.ACTIVE_GAP_MS) acc += gap;
                            }
                            prev = ts;
                        }
                        from = i;
                        if (acc >= SampleService.ACTIVE_WINDOW_MS) break;
                    }

                    for (int i = from; i < raw.size(); i++) {
                        float[] p = raw.get(i);
                        float a = p[0], b = p[1];
                        long ts = rts.get(i);
                        if (ts > 0L) {
                            if (ts < tMin) tMin = ts;
                            if (ts > tMax) tMax = ts;
                        }
                        if (a > 0f) { lx.add(a); lb.add(b); if (a > mx) mx = a; }
                    }
                } catch (Throwable ignored) {}
                sampleLoading = false;
                sampleReadLen = len;
                final long spanMs = (tMax > tMin) ? (tMax - tMin) : 0L;
                final float fmx = mx;
                ui.post(new Runnable() {
                    public void run() {
                        sampleCount = lx.size();
                        sampleSpanMs = spanMs;
                        sampleMaxLux = fmx;
                        if (lx.size() < 1) { cv.setSamples(null, null); return; }
                        // 只取尾部 SAMPLE_CAP 条：主线程工作量恒定，不再随样本无限膨胀
                        int n = lx.size(), from = n > SAMPLE_CAP ? n - SAMPLE_CAP : 0;
                        int m = n - from;
                        float[] a = new float[m];
                        float[] b = new float[m];
                        for (int i = 0; i < m; i++) { a[i] = lx.get(from + i); b[i] = lb.get(from + i); }
                        cv.setSamples(a, b);
                        // setSamples 内部已算好密度柱并 invalidate，不再重复遍历
                        cv.rebuildDensity();
                    }
                });
            }
        }).start();
    }

    // ---------- 配置 ----------
    private static final String PREVIEW = "/data/system/brightness_preview.conf";
    /** 内置默认值版本：变更默认曲线时 +1，旧草稿自动作废 */
    private static final int DEFAULTS_VER = 2;

    private File confFile() { return new File(getFilesDir(), "brightcurve.conf"); }
    private File draftFile() { return new File(getFilesDir(), "brightcurve_draft.conf"); }

    private void loadConf() {
        // 1) 点集只从已保存的 conf 读（草稿不存点集）
        float luxMax = -1f, viewMax = -1f;
        float[] xs = null, ys = null, dxs = null, dys = null;
        File cf = confFile();
        if (cf.exists()) {
            try {
                BufferedReader br = new BufferedReader(new FileReader(cf));
                String line;
                while ((line = br.readLine()) != null) {
                    line = line.trim();
                    if (line.isEmpty() || line.startsWith("#")) continue;
                    int eq = line.indexOf('=');
                    if (eq <= 0) continue;
                    String k = line.substring(0, eq).trim().toLowerCase();
                    String v = line.substring(eq + 1).trim();
                    if ("lux_max".equals(k)) { try { luxMax = Float.parseFloat(v); } catch (Throwable ignored) {} }
                    else if ("view_max".equals(k)) { try { viewMax = Float.parseFloat(v); } catch (Throwable ignored) {} }
                    else if ("points".equals(k)) { savedPtsStr = v; float[][] r = parsePts(v); if (r != null) { xs = r[0]; ys = r[1]; } }
                    else if ("delta_points".equals(k)) { savedDeltaStr = v; float[][] r = parsePts(v); if (r != null) { dxs = r[0]; dys = r[1]; } }
                    else if ("mode".equals(k)) { savedModeStr = v; savedIsDelta = "delta".equalsIgnoreCase(v); }
                }
                br.close();
            } catch (Throwable t) { toastTop("读配置失败"); }
        }
        savedConfExists = cf.exists();   // 缓存下来，比对时不再碰文件
        if (xs != null) { absX = xs; absY = ys; absSaved = true; }
        if (dxs != null) { dlX = dxs; dlY = dys; }
        // 已保存快照：绘制「保存曲线」只认这两组，不读编辑缓冲
        if (xs != null) { savedAbsX = xs.clone(); savedAbsY = ys.clone(); }
        if (dxs != null) { savedDlX = dxs.clone(); savedDlY = dys.clone(); }

        // 暗黄「当前曲线」= 磁盘配置的最终亮度轨迹（delta=原机+增量；abs=点曲线）
        {
            float lm = luxMax > 0 ? luxMax : 4095.9f;
            int N = 24;
            float[] cx2 = new float[N], cy2 = new float[N];
            for (int i = 0; i < N; i++) {
                float lx = (float) Math.pow(10, Math.log10(1f) + (Math.log10(lm) - Math.log10(1f)) * i / (N - 1));
                cx2[i] = lx;
                if (savedIsDelta) {
                    float dlt = (dxs != null && dys != null && dxs.length >= 2) ? interpPoints(dxs, dys, lx) : 0f;
                    float vv = cv.sysBase(lx) + dlt;
                    cy2[i] = Math.max(0f, Math.min(255f, vv));
                } else if (xs != null && ys != null && xs.length >= 2) {
                    cy2[i] = Math.max(0f, Math.min(255f, interpPoints(xs, ys, lx)));
                } else {
                    cy2[i] = 0f;
                }
            }
            cv.setCurrentCurve(cx2, cy2);
        }

        // 2) 草稿只贡献界面状态；没有草稿时沿用已保存配置里的模式
        boolean delta = savedIsDelta;
        int viewMode = 0;
        File df = draftFile();
        boolean fromDraft = false;
        if (df.exists() && readDefaultsVer(df) == DEFAULTS_VER) {
            fromDraft = true;
            try {
                BufferedReader br = new BufferedReader(new FileReader(df));
                String line;
                while ((line = br.readLine()) != null) {
                    line = line.trim();
                    if (line.isEmpty() || line.startsWith("#")) continue;
                    int eq = line.indexOf('=');
                    if (eq <= 0) continue;
                    String k = line.substring(0, eq).trim().toLowerCase();
                    String v = line.substring(eq + 1).trim();
                    if ("mode".equals(k)) delta = "delta".equalsIgnoreCase(v);
                    else if ("view_mode".equals(k)) { try { viewMode = Integer.parseInt(v); } catch (Throwable ignored) {} }
                    else if ("lux_max".equals(k)) { try { luxMax = Float.parseFloat(v); } catch (Throwable ignored) {} }
                    else if ("view_max".equals(k)) { try { viewMax = Float.parseFloat(v); } catch (Throwable ignored) {} }
                }
                br.close();
            } catch (Throwable ignored) {}
        } else if (df.exists()) {
            df.delete();
        }

        if (viewMode == 3 || viewMode == 1) viewMode = 0;   // 已废弃的固定均分/聚焦，归一为自动
        cv.setDelta(delta);
        cv.setViewMode(viewMode);
        // 打开时内存里不可能有用户草稿：曲线模式的点集一律归一到「当前真正在执行」的那条线。
        // 否则 conf 里历史遗留的 points=（旧绝对曲线）会被 absHasDraft 误当成用户草稿，
        // 导致刚切到曲线模式就显示「编辑中」。
        syncAbsToSaved();
        if (delta) cv.setPoints(dlX.clone(), dlY.clone());
        else cv.setPoints(absX.clone(), absY.clone());
        if (luxMax > 1f) cv.setLuxMax(luxMax);
        if (viewMax > 0f) cv.setViewMax(viewMax);
        if (mainMode == MODE_CURVE || mainMode == MODE_DELTA) {
            mainMode = delta ? MODE_DELTA : MODE_CURVE;
        }
        refreshModeText();
        refreshSavedState();
        updateInfo();
    }

    private int readDefaultsVer(File f) {
        try {
            BufferedReader br = new BufferedReader(new FileReader(f));
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.startsWith("defaults_ver=")) {
                    br.close();
                    return Integer.parseInt(line.substring(13).trim());
                }
            }
            br.close();
        } catch (Throwable ignored) {}
        return -1;
    }

    private float[][] parsePts(String v) {
        String[] arr = v.split(",");
        ArrayList<Float> ax = new ArrayList<Float>();
        ArrayList<Float> ay = new ArrayList<Float>();
        for (String s : arr) {
            int c = s.indexOf(':');
            if (c <= 0) continue;
            try {
                ax.add(Float.parseFloat(s.substring(0, c).trim()));
                ay.add(Float.parseFloat(s.substring(c + 1).trim()));
            } catch (Throwable ignored) {}
        }
        if (ax.size() < 2) return null;
        float[] xs = new float[ax.size()];
        float[] ys = new float[ay.size()];
        for (int i = 0; i < xs.length; i++) { xs[i] = ax.get(i); ys[i] = ay.get(i); }
        return new float[][]{xs, ys};
    }

    private String ptsStr(float[] xs, float[] ys) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < xs.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(trim(xs[i])).append(':').append(trim(ys[i]));
        }
        return sb.toString();
    }

    private String buildConf() {
        if (cv.isDelta()) { dlX = cv.copyX(); dlY = cv.copyY(); }
        else { absX = cv.copyX(); absY = cv.copyY(); }
        StringBuilder sb = new StringBuilder();
        sb.append("enabled=1\n");
        sb.append("mode=").append(cv.isDelta() ? "delta" : "abs").append('\n');
        sb.append("lux_max=").append(trim(cv.getLuxMax())).append('\n');
        sb.append("view_max=").append(trim(cv.getViewMax() > 0 ? cv.getViewMax() : cv.getLuxMax())).append('\n');
        sb.append("points=").append(ptsStr(absX, absY)).append('\n');
        sb.append("delta_points=").append(ptsStr(dlX, dlY)).append('\n');
        return sb.toString();
    }

    /** 草稿只存界面状态（模式、视野），不存点集：退出未保存即回归 */
    private void saveDraft() {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("defaults_ver=").append(DEFAULTS_VER).append('\n');
            sb.append("mode=").append(cv.isDelta() ? "delta" : "abs").append('\n');
            sb.append("lux_max=").append(trim(cv.getLuxMax())).append('\n');
            sb.append("view_mode=").append(cv.getViewMode()).append('\n');
            sb.append("view_max=").append(trim(cv.getViewMax() > 0 ? cv.getViewMax() : cv.getLuxMax())).append('\n');
            FileOutputStream out = new FileOutputStream(draftFile(), false);
            out.write(sb.toString().getBytes("UTF-8"));
            out.close();
        } catch (Throwable ignored) {}
    }

    private void clearDraft() {
        try { draftFile().delete(); } catch (Throwable ignored) {}
    }

    private void preview() {
        final String conf = buildConf();
        new Thread(new Runnable() {
            public void run() {
                writeRoot(PREVIEW, conf);
            }
        }).start();
    }

    private void confirmSave() {
        new AlertDialog.Builder(this)
                .setTitle("确认保存")
                .setMessage("把当前曲线写入系统？\n\n写入后立即生效，重启也不会还原。")
                .setPositiveButton("写入并应用", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { save(); }
                })
                .setNegativeButton("再想想", null)
                .show();
    }

    private void save() {
        final File f = confFile();
        final String conf = buildConf();
        try {
            FileOutputStream out = new FileOutputStream(f);
            out.write(conf.getBytes("UTF-8"));   // 本地副本，供 UI 下次打开比对
            out.close();
        } catch (Throwable t) { toastTop("写本地配置失败"); return; }

        new Thread(new Runnable() {
            public void run() {
                // 只写 hook 真正会读的 /data/system，且走 stdin（cp 在本机必失败）
                boolean ok = writeRoot("/data/system/brightness.conf", conf);
                if (ok) rmRoot(PREVIEW);
                ui.post(new Runnable() {
                    public void run() {
                        if (ok) {
                            savedIsDelta = cv.isDelta();
                            // 刚写下去的就是新的「已保存」：立刻固化为绘制源
                            if (cv.isDelta()) { savedDlX = dlX.clone(); savedDlY = dlY.clone(); }
                            else { savedAbsX = absX.clone(); savedAbsY = absY.clone(); }
                            // 同步「已保存内容」缓存，比对立刻变一致且不再读文件
                            savedConfExists = true;
                            savedModeStr = cv.isDelta() ? "delta" : "abs";
                            savedPtsStr = ptsStr(absX, absY);
                            savedDeltaStr = ptsStr(dlX, dlY);
                            captureBaseline();   // 基准线立即更新到刚保存的值
                            clearDraft();
                            refreshSavedState();
                            toastTop("已保存并应用");
                        } else {
                            toastTop("保存失败，需要 root 权限");
                        }
                        updateInfo();
                    }
                });
            }
        }).start();
    }

    private void clearPreview() {
        new Thread(new Runnable() {
            public void run() {
                rmRoot(PREVIEW);
            }
        }).start();
    }

    /**
     * 以 root 写文件。实测两条约束：
     * 1) 不能用 cp —— 本机 /data/data 是独立 tmpfs，su 进程看不见 App 私有目录，cp 必失败；
     * 2) su 不转发 stdin —— 管道喂内容会得到 0 字节文件。
     * 所以把内容 base64 编码后嵌进命令行，由 root 侧 base64 -d 解码落盘。
     */
    private boolean writeRoot(String path, String content) {
        try {
            byte[] raw = content.getBytes("UTF-8");
            String b64 = android.util.Base64.encodeToString(raw, android.util.Base64.NO_WRAP);
            String cmd = "echo " + b64 + " | base64 -d > " + path
                    + " && chmod 644 " + path
                    // C1: 归 system 所有，hook（uid 1000）可读写，切方案后磁盘可同步
                    + " && chown system:system " + path;
            return runRoot(cmd) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 以 root 删除文件（不存在也返回 true） */
    private boolean rmRoot(String path) {
        return runRoot("rm -f " + path) != null;
    }

    /**
     * 执行 root 命令并取标准输出。
     *
     * 必须按字节读、保留换行：早先用 readLine() 拼接会把多行粘成一行，
     * 读槽文件时 "active=xx" 就不再是行首，导致「当前生效方案」永远读不到。
     */
    private String runRoot(String cmd) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            java.io.InputStream in = p.getInputStream();
            final byte[] buf = new byte[4096];
            Thread rd = new Thread(new Runnable() {
                public void run() {
                    try {
                        int n;
                        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                    } catch (Throwable ignored) {}
                    try { in.close(); } catch (Throwable ignored) {}
                }
            });
            rd.start();
            // 8 秒超时：su 授权框不响应时不再挂死调用方
            long t0 = System.currentTimeMillis();
            Integer code = null;
            while (System.currentTimeMillis() - t0 < 8000L) {
                try { code = p.exitValue(); break; } catch (Throwable running) {}
                try { Thread.sleep(20L); } catch (Throwable ignored) {}
            }
            if (code == null) {
                try { p.destroy(); } catch (Throwable ignored) {}
                return null;
            }
            rd.join(300L);
            if (code != 0 && bos.size() == 0) return null;
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------- 显示 ----------
    private String spanText(long ms) {
        long min = ms / 60000L;
        if (min < 1) return "<1分";
        if (min < 60) return min + "分";
        long h = min / 60, m = min % 60;
        if (h < 24) return m > 0 ? (h + "时" + m + "分") : (h + "时");
        return (h / 24) + "天" + (h % 24) + "时";
    }

    private static final int C_Y = 0xFFFFC65C;
    private static final int C_G = 0xFF9AA3B8;

    /** 拼一段带颜色的文字 */
    private void seg(android.text.SpannableStringBuilder b, String txt, int color) {
        int st = b.length();
        b.append(txt);
        b.setSpan(new android.text.style.ForegroundColorSpan(color), st, b.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /**
     * 基准刻度值 = 当前正在执行（已保存）的偏移曲线在环境光处的增量。
     * 它就是“重置”单击时会回到的那条线，所以标签数字可能不是 0。
     * 未保存过偏移曲线时，退化为全 0。
     */
    private float baselineOffset() {
        float l = lux >= 0 ? lux : 0f;
        if (baseDlX == null || baseDlY == null || baseDlX.length < 2) return 0f;
        return interpPoints(baseDlX, baseDlY, l);
    }

    /** 线性插值取点表在某 lux 的值 */
    private float interpPoints(float[] xs, float[] ys, float x) {
        int n = xs.length;
        if (n == 0) return 0f;
        if (x <= xs[0]) return ys[0];
        if (x >= xs[n - 1]) return ys[n - 1];
        for (int i = 0; i < n - 1; i++) {
            if (x <= xs[i + 1]) {
                float h = xs[i + 1] - xs[i];
                if (h <= 1e-6f) return ys[i];
                float t = (x - xs[i]) / h;
                return ys[i] + (ys[i + 1] - ys[i]) * t;
            }
        }
        return ys[n - 1];
    }

    /** 图例：随模式变化，颜色与图上线条一致 */
    private void refreshLegend() {
        if (tvLegend == null) return;
        String[] names; int[] cols; String[] marks;
        float l = lux >= 0 ? lux : 0f;
        String[] vals;
        if (cv.isLearnMode()) {
            names = new String[]{"保存曲线", "学习曲线", "当前亮度"};
            cols = new int[]{0xFF7A8699, 0xFF5B9DFF, 0xFFFFC65C};
            marks = new String[]{"┈", "━", "┈"};
            float now = cv.readSysBright();
            vals = new String[]{num(savedBaseAt(l)), num(cv.learnCurveAt(l)), now >= 0f ? num(now) : "--"};
        } else if (cv.isDelta()) {
            names = new String[]{"已偏移度数", "原机亮度", "预期亮度", "当前亮度"};
            cols  = new int[]{0xFF8C6BFF, 0xFF7A8699, 0xFF4FD1C5, 0xFFFFC65C};
            marks = new String[]{"┈", "┈", "┈", "┈"};
            float off = cv.getBaseLevel();
            float hl = cv.getHeldLux();
            float _l2 = hl >= 0f ? hl : l;
            float nat = cv.sysBase(_l2);
            float now = cv.readSysBright();
            // 预期 = 原机 + 当前编辑增量（与图上青线、参数区同一算法）
            float _expv = nat + cv.evalCurve(_l2);
            if (_expv < 0f) _expv = 0f;
            if (_expv > 255f) _expv = 255f;
            vals = new String[]{num(off), num(nat), num(_expv), now >= 0f ? num(now) : "--"};
        } else {
            names = new String[]{"保存曲线", "原机曲线", "当前亮度"};
            cols  = new int[]{0xFF8C6BFF, 0xFF7A8699, 0xFFFFC65C};
            marks = new String[]{"┈", "━", "┈"};
            float sv = cv.savedAt(l);
            float now = cv.readSysBright();
            vals = new String[]{num(sv), num(cv.sysBase(l)), now >= 0f ? num(now) : "--"};
        }
        android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder();
        seg(b, "图例：   ", C_G);
        for (int i = 0; i < names.length; i++) {
            if (i > 0) seg(b, "  ", C_G);
            seg(b, marks[i], cols[i]);
            seg(b, " " + vals[i] + " ", cols[i]);
            seg(b, marks[i], cols[i]);
            seg(b, " " + names[i], cols[i]);
        }
        tvLegend.setText(b);
    }

    private String num(float v) {
        if (Math.abs(v - Math.round(v)) < 0.005f) return String.valueOf(Math.round(v));
        if (Math.abs(v) >= 10f) return String.format(Locale.US, "%.1f", v);
        return String.format(Locale.US, "%.2f", v);
    }

    /** 行1：环境光 + 样本（仅这两项，均为常驻参考） */
    private void buildInfoLine1() {
        if (info == null) return;
        android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder();
        if (lux >= 0) {
            seg(b, "环境光 ", C_G);
            seg(b, String.format(Locale.US, "%.2f", lux), C_DIM);
            seg(b, " lux", C_G);
        } else {
            seg(b, "环境光 -- lux", C_G);
        }
        if (sampleCount > 0) {
            seg(b, "   样本 ", C_G);
            seg(b, String.valueOf(sampleCount), C_DIM);
            if (sampleSpanMs > 0) {
                seg(b, " / ", C_G);
                seg(b, spanText(sampleSpanMs), C_DIM);
            }
        }
        info.setText(b);
    }

    /** 行2：算式 / 拖动 / 提示，三态共用 */
    private static final int LINE2_IDLE = 0, LINE2_DRAG = 1, LINE2_TIP = 2;
    private int line2State = LINE2_IDLE;
    private final Runnable tipClear = new Runnable() {
        public void run() { line2State = LINE2_IDLE; buildInfoLine2(); }
    };
    private final Runnable dragClear = new Runnable() {
        public void run() { line2State = LINE2_IDLE; buildInfoLine2(); }
    };

    private void buildInfoLine2() {
        if (tvFormula == null) return;
        if (line2State != LINE2_IDLE) return;   // 拖动/提示中，绝不覆盖
        android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder();
        int b2 = -1, mode = 0;
        try {
            b2 = Settings.System.getInt(getContentResolver(), "screen_brightness");
            mode = Settings.System.getInt(getContentResolver(), "screen_brightness_mode");
        } catch (Throwable ignored) {}
        float l = lux >= 0 ? lux : 0f;
        float v = cv.evalCurve(l);
        if (cv.isDelta()) {
            float baseF = cv.sysBase(l);
            float expect = baseF + v;
            if (expect < 0f) expect = 0f;
            if (expect > 255f) expect = 255f;
            seg(b, "原生 ", C_G);
            seg(b, String.format(Locale.US, "%.0f", baseF), C_DIM);
            seg(b, " ｜ 增量 ", C_G);
            seg(b, String.format(Locale.US, "%+.0f", v), C_Y);
            seg(b, " ｜ 预期 ", C_G);
            seg(b, String.format(Locale.US, "%.0f", expect), C_Y);
            seg(b, " ｜ 实际 ", C_G);
            String act = (b2 >= 0) ? String.valueOf(b2) : "--";
            int ac = (b2 >= 0 && Math.abs(b2 - expect) < 3f) ? C_Y : 0xFFFF8A65;
            seg(b, act, ac);
        } else {
            seg(b, "设定 ", C_G);
            seg(b, String.format(Locale.US, "%.0f", v), C_Y);
            seg(b, " ｜ 实际 ", C_G);
            String act = (b2 >= 0) ? String.valueOf(b2) : "--";
            int ac = (b2 >= 0 && Math.abs(b2 - v) < 3f) ? C_Y : 0xFFFF8A65;
            seg(b, act, ac);
        }
        seg(b, "   " + (mode == 1 ? "自动" : "手动"), C_G);
        tvFormula.setText(b);
    }

    /** 标题栏后缀：按「系统当前正在执行的已保存方案」显示，不是按界面当前模式 */
    private void refreshRunningTag() {
        if (tvRunningTag == null) return;
        // 学习模式不执行任何方案：hook 只观察记录、不写亮度（系统原生自动亮度在跑），
        // 所以这里不能显示「方案名 执行中」，改显示学习状态
        if (mainMode == MODE_LEARN) {
            tvRunningTag.setText(learnPaused ? "学习暂停 不控亮度" : "学习中 不控亮度");
            return;
        }
        // 优先显示方案名；没有方案名时回退显示模式名
        if (activeProfile == null || activeProfile.length() == 0) activeProfile = readActiveProfile();
        if (activeProfile != null && activeProfile.length() > 0) {
            tvRunningTag.setText(activeProfile + " 执行中");
            return;
        }
        File cf = confFile();
        String name = "";
        if (cf.exists()) {
            try {
                BufferedReader br = new BufferedReader(new FileReader(cf));
                String line, mode = "";
                while ((line = br.readLine()) != null) {
                    line = line.trim();
                    if (line.startsWith("mode=")) { mode = line.substring(5).trim(); break; }
                }
                br.close();
                if ("delta".equalsIgnoreCase(mode)) name = "偏移模式";
                else if (mode.length() > 0) name = "曲线模式";
            } catch (Throwable ignored) {}
        }
        tvRunningTag.setText(name.length() > 0 ? (name + " 执行中") : "未启用");
    }

    private void updateInfo() {
        float l = lux >= 0 ? lux : 0f;
        float v = cv.evalCurve(l);
        cv.setCurTarget(v);
        int b = -1;
        try {
            b = Settings.System.getInt(getContentResolver(), "screen_brightness");
        } catch (Throwable ignored) {}
        cv.setSysBright(b >= 0 ? b : -1f);
        if (cv.isDelta()) {
            // 「已偏移度数」线 = 已保存的偏移（不是打开时的临时基线，也不是编辑条）
            float off = (savedDlX != null && savedDlY != null && savedDlX.length >= 2)
                    ? interpPoints(savedDlX, savedDlY, l) : 0f;
            cv.setBaseLevel(off);
            // 预期亮度 = 原机曲线 + 当前编辑增量（与参数区「预期」同一算法）
            float _baseF = cv.sysBase(l);
            float _exp = _baseF + cv.evalCurve(l);
            if (_exp < 0f) _exp = 0f;
            if (_exp > 255f) _exp = 255f;
            cv.setExpectBright(_exp);
            // 大标签已按需求取消，不再绘制
            cv.setBigDelta(false, Float.NaN);
        } else {
            cv.setExpectBright(-1f);   // 曲线模式不画预期线
            cv.setBigDelta(false, Float.NaN);
            // 曲线模式：「已保存」= 当前正在执行的曲线。
            // 若配置里存的是偏移(delta)，则它 = 原生曲线 + 偏移，不能直接拿 points= 画
            if (savedIsDelta && savedDlX != null && savedDlY != null) {
                // 配置里存的是偏移：当前正在执行的是「原生+偏移」
                cv.setBaseCurve(null, null);
                cv.setSavedDelta(savedDlX, savedDlY);
            } else if (savedAbsX != null && savedAbsX.length >= 2) {
                cv.setBaseCurve(savedAbsX, savedAbsY);
                cv.setSavedDelta(null, null);
            } else {
                cv.setBaseCurve(null, null);
                cv.setSavedDelta(null, null);
            }
        }
        buildInfoLine1();
        buildInfoLine2();
        refreshLegend();
        refreshAutoState();
        refreshRunningTag();
    }

    public void onDraft(float l, float v) {
        if (tvFormula == null) return;
        ui.removeCallbacks(tipClear);
        ui.removeCallbacks(dragClear);
        line2State = LINE2_DRAG;
        android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder();
        seg(b, "拖动中 落点 ", C_G);
        seg(b, trim(l) + " lux", C_Y);
        if (cv.isDelta()) {
            seg(b, " ｜ 增量 ", C_G);
            seg(b, String.format(Locale.US, "%+.0f", v), C_Y);
            // 拖动中也要能看到预期亮度
            float bl = cv.sysBase(l);
            float exp = bl + v;
            if (exp < 0f) exp = 0f;
            if (exp > 255f) exp = 255f;
            seg(b, " ｜ 预期 ", C_G);
            seg(b, String.format(Locale.US, "%.0f", exp), C_Y);
        } else {
            seg(b, " ｜ 设定 ", C_G);
            seg(b, String.format(Locale.US, "%.0f", v), C_Y);
        }
        tvFormula.setText(b);
        ui.postDelayed(dragClear, 1200L);
    }

    public void onReleased() {
        ui.removeCallbacks(dragClear);
        line2State = LINE2_IDLE;
        markDirty();
        preview();
        buildInfoLine2();
    }

    /** 双击已有点：打开该点的编辑设置 */
    public void onDoubleTap(int index) {
        if (index < 0 || index >= cv.copyX().length) return;
        line2State = LINE2_IDLE;
        askEdit();
    }

    public void onSelect(int index) {
        if (index < 0) { line2State = LINE2_IDLE; buildInfoLine2(); return; }
        float[] xs = cv.copyX(), ys = cv.copyY();
        if (index >= xs.length) return;
        android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder();
        seg(b, "第" + (index + 1) + "点 落点 ", C_G);
        seg(b, trim(xs[index]) + " lux", C_Y);
        if (cv.isDelta()) {
            seg(b, " ｜ 增量 ", C_G);
            seg(b, String.format(Locale.US, "%+.0f", ys[index]), C_Y);
        } else {
            seg(b, " ｜ 设定 ", C_G);
            seg(b, String.format(Locale.US, "%.0f", ys[index]), C_Y);
            seg(b, " ｜ 原生 ", C_G);
            seg(b, String.format(Locale.US, "%.0f", CurveView.sysEval(xs[index])), C_DIM);
        }
        ui.removeCallbacks(tipClear);
        line2State = LINE2_TIP;
        if (tvFormula != null) tvFormula.setText(b);
        ui.postDelayed(tipClear, 1500L);
    }

    public void onSingleMode(boolean on) {
        if (on) showInlineTip("单点模式：只调整这一个点");
    }

    /** 读取系统自动亮度开关，只用于刷新设置按钮状态（标题栏不再显示自动亮度） */
    private void refreshAutoState() {
        int mode = -1;
        try { mode = Settings.System.getInt(getContentResolver(), "screen_brightness_mode"); }
        catch (Throwable ignored) {}
        updateSettingsBadge(mode == 1);
    }

    /** 设置按钮三级状态：正常蓝 / 自动亮度关橙 / root或注入异常红 */
    private void updateSettingsBadge(boolean autoOn) {
        if (btnHelp == null) return;
        boolean rootOk = rootStateCached();
        boolean hookOk = hookActive();
        boolean fatal = !rootOk || !hookOk;

        if (fatal) {
            btnHelp.setTextColor(0xFFFF5252);
            btnHelp.setBackground(roundBg(0x33FF5252, 30));
        } else if (!autoOn) {
            btnHelp.setTextColor(0xFFFF8A65);
            btnHelp.setBackground(roundBg(0x33FF8A65, 30));
        } else {
            btnHelp.setTextColor(C_ACCENT);
            btnHelp.setBackground(roundBg(0x1F5B9DFF, 30));
        }
    }

    /** root 状态缓存：避免每秒跑 su 造成卡顿 */
    private long rootCheckTs = 0L;
    private boolean rootCheckVal = false;

    private boolean rootStateCached() {
        long now = System.currentTimeMillis();
        if (now - rootCheckTs < 60000L) return rootCheckVal;
        rootCheckTs = now;
        rootCheckVal = hasRoot();
        return rootCheckVal;
    }

    public void onSensorChanged(SensorEvent e) {
        lux = e.values[0];
        cv.setCurLux(lux);
        updateInfo();
    }

    public void onAccuracyChanged(Sensor s, int a) {}

    private boolean modeRestored = false;

    @Override
    protected void onResume() {
        super.onResume();
        if (sm != null && light != null) {
            sm.registerListener(this, light, SensorManager.SENSOR_DELAY_NORMAL);
        }
        reloadSamples();
        ui.removeCallbacks(refreshTick);
        ui.postDelayed(refreshTick, 3000L);
        // 只在进入界面时恢复一次上次的主模式（onResume 每次回前台都会跑）
        if (!modeRestored) {
            modeRestored = true;
            try {
                int savedMode = getPreferences(MODE_PRIVATE).getInt("main_mode", MODE_CURVE);
                if (savedMode >= 0 && savedMode <= 3 && savedMode != mainMode) setMainMode(savedMode);
            } catch (Throwable ignored) {}
        }
        checkRootAsync();
    }

    /** 检查超级用户权限：没授权就在主界面红字提示（写不进 /data/system 时保存是静默失败的） */
    private void checkRootAsync() {
        if (tvRoot == null) return;
        new Thread(new Runnable() {
            public void run() {
                final String out = runRoot("id");
                final boolean ok = out != null && out.contains("uid=0");
                ui.post(new Runnable() {
                    public void run() {
                        if (tvRoot == null) return;
                        if (ok) {
                            tvRoot.setVisibility(View.GONE);
                        } else {
                            tvRoot.setVisibility(View.VISIBLE);
                            tvRoot.setText("⚠ 未授予超级用户权限：保存不会生效。请在 Magisk / KernelSU 中授权本应用后重启 App");
                        }
                    }
                });
            }
        }).start();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (sm != null) sm.unregisterListener(this);
        ui.removeCallbacks(refreshTick);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (isFinishing()) {
            clearPreview();
            if (mainMode == MODE_LEARN) setLearnHook(false);
        }
    }
}
