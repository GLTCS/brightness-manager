package com.operit.lspfix.brightness.auto;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 一条规则的编辑窗。
 *
 * 界面完全由 AutoRegistry 驱动：条件类型和动作类型都是从登记表里拉出来的，
 * 所以以后新增一种条件/动作，这里一个字不用改它就会出现在选择列表里。
 *
 * 参数编辑分两类：
 *   1. 有专用界面（时间段、星期、槽位选择、数值）
 *   2. 其他类型统一用 key=value 行编辑，保底不丢功能
 */
public class RuleEditDialog extends Dialog {

    public interface Listener { void onDone(Rule r); }

    private static final int C_BG = 0xFF141821;
    private static final int C_TEXT = 0xFFE8ECF2;
    private static final int C_DIM = 0xFF8A93A3;
    private static final int C_ACCENT = 0xFF5B9DFF;

    private final Rule rule;
    private final boolean isNew;
    private Listener listener;
    private List<String> slotNames = new ArrayList<String>();

    private LinearLayout body;
    private EditText etName;

    public RuleEditDialog(Context c, Rule r, boolean isNew) {
        super(c);
        this.rule = r;
        this.isNew = isNew;
    }

    public void setListener(Listener l) { listener = l; }

    /** 传入方案槽名称，供「切换到方案」动作选择 */
    public void setAllowSlots(List<String> names) {
        if (names != null) slotNames = names;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle(null);

        LinearLayout root = new LinearLayout(getContext());
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(bg(C_BG, 16));
        root.setPadding(dp(14), dp(12), dp(14), dp(10));

        // 标题
        TextView title = new TextView(getContext());
        title.setText(isNew ? "新建规则" : "编辑规则");
        title.setTextColor(C_TEXT);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        // 内容区（可滚动）
        ScrollView sv = new ScrollView(getContext());
        sv.setVerticalScrollBarEnabled(false);
        body = new LinearLayout(getContext());
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.topMargin = dp(10);
        root.addView(sv, slp);

        // 底部按钮
        LinearLayout btns = new LinearLayout(getContext());
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(0, dp(10), 0, 0);

        Button cancel = btn("取消", false);
        cancel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { dismiss(); }
        });
        btns.addView(cancel, new LinearLayout.LayoutParams(0, dp(42), 1f));

        Button ok = btn("保存", true);
        ok.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { commit(); }
        });
        LinearLayout.LayoutParams okp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        okp.leftMargin = dp(8);
        btns.addView(ok, okp);

        root.addView(btns);
        setContentView(root);

        Window w = getWindow();
        if (w != null) {
            w.setBackgroundDrawable(bg(0x00000000, 0));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        rebuild();
    }

    // ---------- 内容重绘 ----------
    private void rebuild() {
        body.removeAllViews();

        // 名称
        body.addView(label("规则名（可空，空则自动生成）"));
        etName = new EditText(getContext());
        etName.setText(rule.name == null ? "" : rule.name);
        etName.setTextColor(C_TEXT);
        etName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        etName.setHintTextColor(C_DIM);
        etName.setHint("例如：夜间、看视频、充电时");
        etName.setSingleLine(true);
        etName.setBackground(bg(0xFF1E2330, 8));
        etName.setPadding(dp(10), dp(6), dp(10), dp(6));
        body.addView(etName);

        // 条件区
        body.addView(section("触发条件", rule.matchAll ? "全部满足" : "任一满足",
                new View.OnClickListener() {
                    public void onClick(View v) {
                        rule.matchAll = !rule.matchAll;
                        rebuild();
                    }
                }));

        if (rule.conds.isEmpty()) body.addView(hint("还没加条件，不加条件永远不会触发。"));
        for (int i = 0; i < rule.conds.size(); i++) {
            final Rule.Cond c = rule.conds.get(i);
            body.addView(condRow(c));
        }
        body.addView(addBtn("＋ 加条件", new View.OnClickListener() {
            public void onClick(View v) { pickCond(); }
        }));

        // 动作区
        body.addView(section("执行动作", null, null));
        if (rule.acts.isEmpty()) body.addView(hint("还没加动作，不加动作不会改变任何东西。"));
        for (int i = 0; i < rule.acts.size(); i++) {
            final Rule.Act a = rule.acts.get(i);
            body.addView(actRow(a));
        }
        body.addView(addBtn("＋ 加动作", new View.OnClickListener() {
            public void onClick(View v) { pickAct(); }
        }));

        // 优先级
        body.addView(section("优先级", "数字大的优先，默认 0", null, false));
        final EditText etPri = numEdit(String.valueOf(rule.priority));
        etPri.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean has) {
                if (!has) {
                    try { rule.priority = Integer.parseInt(etPri.getText().toString().trim()); }
                    catch (Throwable ignored) {}
                }
            }
        });
        body.addView(etPri);
    }

    // ---------- 条件 / 动作 行 ----------
    private View condRow(final Rule.Cond c) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackground(bg(0xFF1E2330, 8));
        box.setPadding(dp(10), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        box.setLayoutParams(lp);

        TextView t = new TextView(getContext());
        t.setText(AutoRegistry.condDesc(c));
        t.setTextColor(C_TEXT);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        t.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { editParams(c.type, c.params); }
        });
        box.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button del = btn("×", false);
        del.setTextColor(0xFFFF5252);
        del.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { rule.conds.remove(c); rebuild(); }
        });
        box.addView(del, new LinearLayout.LayoutParams(dp(40), dp(34)));
        return box;
    }

    private View actRow(final Rule.Act a) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackground(bg(0xFF1E2330, 8));
        box.setPadding(dp(10), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        box.setLayoutParams(lp);

        TextView t = new TextView(getContext());
        t.setText(AutoRegistry.actDesc(a));
        t.setTextColor(0xFF9AC7FF);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        t.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { editParams(a.type, a.params); }
        });
        box.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button del = btn("×", false);
        del.setTextColor(0xFFFF5252);
        del.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { rule.acts.remove(a); rebuild(); }
        });
        box.addView(del, new LinearLayout.LayoutParams(dp(40), dp(34)));
        return box;
    }

    // ---------- 类型选择 ----------
    private void pickCond() {
        final List<AutoRegistry.CondDef> defs = AutoRegistry.conds();
        String[] items = new String[defs.size()];
        for (int i = 0; i < defs.size(); i++) items[i] = defs.get(i).label();
        new AlertDialog.Builder(getContext())
                .setTitle("选条件")
                .setItems(items, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int i) {
                        Rule.Cond c = new Rule.Cond(defs.get(i).type());
                        rule.conds.add(c);
                        rebuild();
                        editParams(c.type, c.params);
                    }
                }).show();
    }

    private void pickAct() {
        final List<AutoRegistry.ActDef> defs = AutoRegistry.acts();
        String[] items = new String[defs.size()];
        for (int i = 0; i < defs.size(); i++) items[i] = defs.get(i).label();
        new AlertDialog.Builder(getContext())
                .setTitle("选动作")
                .setItems(items, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int i) {
                        Rule.Act a = new Rule.Act(defs.get(i).type());
                        rule.acts.add(a);
                        rebuild();
                        editParams(a.type, a.params);
                    }
                }).show();
    }

    // ---------- 参数编辑 ----------
    /**
     * 根据类型弹出对应的参数编辑界面。
     * params 直接改，所以取消也只会留下已建的默认项，不会污染已有值。
     *
     * 交互约定（用户要求）：
     *   - 时间：上下拖动滚轮选数，滚轮居中放大，也能点一下直接手打
     *   - 其他所有数值：左右改数（[−] 数值 [+]，数值居中，也能手打）
     *   - 星期：两行平分，七个都能看见
     */
    private void editParams(final String type, final List<String[]> params) {
        final LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(12), dp(16), dp(8));
        // 参数弹窗里的输入控件用深色底 + 居中
        final List<Object> pending = new ArrayList<Object>();

        if ("time".equals(type)) {
            // 两个滚轮：小时 + 分钟，各自上下拖动
            String st = get(params, "start", "22:00");
            String en = get(params, "end", "06:00");
            int[] sh = splitHm(st);
            int[] eh = splitHm(en);

            box.addView(label("开始时间（上下拖动选，点数字可直接改）"));
            final Wheel[] sW = hmWheel(box, sh[0], sh[1]);

            box.addView(label("结束时间（早于开始则跨夜）"));
            final Wheel[] eW = hmWheel(box, eh[0], eh[1]);

            confirm(box, "时间段", new Runnable() {
                public void run() {
                    set(params, "start", two(sW[0].getIndex()) + ":" + two(sW[1].getIndex()));
                    set(params, "end", two(eW[0].getIndex()) + ":" + two(eW[1].getIndex()));
                }
            });

        } else if ("weekday".equals(type)) {
            box.addView(label("在哪几天生效"));
            final String[] names = {"一", "二", "三", "四", "五", "六", "日"};
            final CheckBox[] cbs = new CheckBox[7];
            String cur = get(params, "days", "1,2,3,4,5,6,7");
            // 两行：周一到周四 / 周五到周日，每行平分，不会再被挤出屏幕
            LinearLayout row1 = new LinearLayout(getContext());
            row1.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout row2 = new LinearLayout(getContext());
            row2.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            for (int i = 0; i < 7; i++) {
                cbs[i] = new CheckBox(getContext());
                cbs[i].setText(names[i]);
                cbs[i].setTextColor(C_TEXT);
                cbs[i].setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
                cbs[i].setChecked(hasDay(cur, i + 1));
                cbs[i].setButtonTintList(android.content.res.ColorStateList.valueOf(C_ACCENT));
                LinearLayout target = i < 4 ? row1 : row2;
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                target.addView(cbs[i], lp);
            }
            rowLp.topMargin = dp(2);
            box.addView(row1, rowLp);
            box.addView(row2, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            confirm(box, "星期", new Runnable() {
                public void run() {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < 7; i++) {
                        if (!cbs[i].isChecked()) continue;
                        if (sb.length() > 0) sb.append(',');
                        sb.append(i + 1);
                    }
                    set(params, "days", sb.toString());
                }
            });

        } else if ("app".equals(type)) {
            box.addView(label("前台应用包名"));
            final EditText e = textEdit(get(params, "pkg", ""));
            e.setHint("com.tencent.mm");
            box.addView(e);
            // 选应用：列出非系统应用，点一下自动填包名
            Button pick = btn("从应用列表选择…", false);
            pick.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    try {
                        java.util.List<android.content.pm.PackageInfo> all =
                                getContext().getPackageManager()
                                        .getInstalledPackages(0);
                        java.util.List<String> names = new java.util.ArrayList<>();
                        final java.util.List<String> pkgs = new java.util.ArrayList<>();
                        for (android.content.pm.PackageInfo pi : all) {
                            if (pi.applicationInfo == null) continue;
                            if ((pi.applicationInfo.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0)
                                continue; // 跳过系统应用，列表短很多
                            String label = String.valueOf(pi.applicationInfo.loadLabel(
                                    getContext().getPackageManager()));
                            names.add(label);
                            pkgs.add(pi.packageName);
                        }
                        java.util.Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
                        android.app.AlertDialog.Builder ab = new android.app.AlertDialog.Builder(getContext());
                        ab.setTitle("选应用");
                        ab.setItems(names.toArray(new String[0]), new android.content.DialogInterface.OnClickListener() {
                            public void onClick(android.content.DialogInterface d, int w) {
                                String lbl = names.get(w);
                                for (int i = 0; i < names.size(); i++) {
                                    if (names.get(i).equals(lbl)) { e.setText(pkgs.get(i)); break; }
                                }
                            }
                        });
                        ab.setNegativeButton("取消", null);
                        ab.show();
                    } catch (Throwable t) {
                        android.widget.Toast.makeText(getContext(), "列表失败: " + t, android.widget.Toast.LENGTH_SHORT).show();
                    }
                }
            });
            box.addView(pick);
            box.addView(hint("不知道怎么填时，点上面按钮选，或先切到那个应用再回来。"));
            confirm(box, "前台应用", new Runnable() {
                public void run() { set(params, "pkg", e.getText().toString().trim()); }
            });

        } else if ("slot".equals(type)) {
            final int cur = parseInt(get(params, "slot", "0"), 0);
            box.addView(label("切到哪个方案"));
            LinearLayout col = new LinearLayout(getContext());
            col.setOrientation(LinearLayout.VERTICAL);
            for (int i = 0; i < slotNames.size(); i++) {
                final int slot = i;
                Button b = btn((i == cur ? "● " : "○ ") + slotNames.get(i), i == cur);
                b.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        set(params, "slot", String.valueOf(slot));
                        box.getRootView().post(new Runnable() { public void run() { rebuild(); } });
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
                lp.topMargin = dp(4);
                col.addView(b, lp);
            }
            box.addView(col);
            confirm(box, "切换到方案", null);

        } else if ("mode".equals(type)) {
            box.addView(label("切到哪个模式"));
            final boolean cur = "1".equals(get(params, "delta", "1"));
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            Button b1 = btn("偏移模式", cur);
            b1.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { set(params, "delta", "1"); rebuild(); }
            });
            row.addView(b1, new LinearLayout.LayoutParams(0, dp(40), 1f));
            Button b2 = btn("曲线模式", !cur);
            b2.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { set(params, "delta", "0"); rebuild(); }
            });
            LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, dp(40), 1f);
            lp2.leftMargin = dp(8);
            row.addView(b2, lp2);
            box.addView(row);
            confirm(box, "切换模式", null);

        } else if ("charging".equals(type) || "orientation".equals(type)) {
            String cur = "charging".equals(type)
                    ? get(params, "want", "1") : get(params, "land", "1");
            final boolean on = "1".equals(cur);
            final String key = "charging".equals(type) ? "want" : "land";
            box.addView(label("条件取值"));
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            String yes = "charging".equals(type) ? "正在充电" : "横屏";
            String no = "charging".equals(type) ? "没在充电" : "竖屏";
            Button b1 = btn(yes, on);
            b1.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { set(params, key, "1"); rebuild(); }
            });
            row.addView(b1, new LinearLayout.LayoutParams(0, dp(40), 1f));
            Button b2 = btn(no, !on);
            b2.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { set(params, key, "0"); rebuild(); }
            });
            LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(0, dp(40), 1f);
            lp3.leftMargin = dp(8);
            row.addView(b2, lp3);
            box.addView(row);
            confirm(box, "取值", null);

        } else if ("disable".equals(type)) {
            box.addView(label("这个动作没有参数。"));
            confirm(box, "暂停模块", null);

        } else if ("auto".equals(type)) {
            final boolean on = "1".equals(get(params, "on", "1"));
            box.addView(label("相当于把自动维持亮度打开还是关掉"));
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            Button b1 = btn("模块接管亮度", on);
            b1.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { set(params, "on", "1"); rebuild(); }
            });
            row.addView(b1, new LinearLayout.LayoutParams(0, dp(40), 1f));
            Button b2 = btn("交还原生亮度", !on);
            b2.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { set(params, "on", "0"); rebuild(); }
            });
            LinearLayout.LayoutParams lp4 = new LinearLayout.LayoutParams(0, dp(40), 1f);
            lp4.leftMargin = dp(8);
            row.addView(b2, lp4);
            box.addView(row);
            confirm(box, "模块亮度接管", null);

        } else if ("fixed".equals(type)) {
            // 固定亮度：目标档位 1~255，写 target 字段（以前漏了这个分支，导致值被写进 delta、引擎永远读 120）
            box.addView(label("固定到第几档（1~255，左右改或直接输入）"));
            final NumStepper st = new NumStepper(getContext(),
                    parseFloat(get(params, "target", "120"), 120f), 1f, 255f, 1f);
            box.addView(st, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            confirm(box, "固定亮度", new Runnable() {
                public void run() {
                    st.commitText();
                    set(params, "target", NumStepper.fmtValue(st.getValue()));
                }
            });

        } else if ("clamp".equals(type)) {
            box.addView(label("最低亮度（1~255，0 表示不限）"));
            final NumStepper lo = new NumStepper(getContext(),
                    parseFloat(get(params, "lo", "0"), 0f), 0f, 255f, 1f);
            box.addView(lo, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            box.addView(label("最高亮度（1~255，0 表示不限）"));
            final NumStepper hi = new NumStepper(getContext(),
                    parseFloat(get(params, "hi", "0"), 0f), 0f, 255f, 1f);
            box.addView(hi, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            confirm(box, "限制亮度范围", new Runnable() {
                public void run() {
                    lo.commitText();
                    hi.commitText();
                    set(params, "lo", NumStepper.fmtValue(lo.getValue()));
                    set(params, "hi", NumStepper.fmtValue(hi.getValue()));
                }
            });

        } else if ("offset".equals(type)) {
            box.addView(label("偏移量（-50~50，正值变亮，左右改或直接输入）"));
            final NumStepper st = new NumStepper(getContext(),
                    parseFloat(get(params, "delta", "0"), 0f), -50f, 50f, 1f);
            box.addView(st, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            confirm(box, "叠加偏移", new Runnable() {
                public void run() {
                    st.commitText();
                    set(params, "delta", NumStepper.fmtValue(st.getValue()));
                }
            });

        } else if ("lux".equals(type)) {
            // 环境光：上限跟系统传感器的实际量程走，不再写死 100
            final float luxCap = systemLuxMax();
            box.addView(label("环境光下限（lux，左右改或直接输入）"));
            final NumStepper lo = new NumStepper(getContext(),
                    parseFloat(get(params, "min", "0"), 0f), 0f, luxCap, 1f);
            box.addView(lo, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            box.addView(label("环境光上限（lux，本机传感器最大 " + NumStepper.fmtValue(luxCap) + "）"));
            final NumStepper hi = new NumStepper(getContext(),
                    parseFloat(get(params, "max", NumStepper.fmtValue(luxCap)), luxCap),
                    0f, luxCap, 1f);
            box.addView(hi, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            confirm(box, "环境光", new Runnable() {
                public void run() {
                    lo.commitText();
                    hi.commitText();
                    set(params, "min", NumStepper.fmtValue(lo.getValue()));
                    set(params, "max", NumStepper.fmtValue(hi.getValue()));
                }
            });

        } else if ("bright".equals(type)) {
            box.addView(label("屏幕亮度下限（0~255，左右改或直接输入）"));
            final NumStepper lo = new NumStepper(getContext(),
                    parseFloat(get(params, "min", "0"), 0f), 0f, 255f, 1f);
            box.addView(lo, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            box.addView(label("屏幕亮度上限（0~255）"));
            final NumStepper hi = new NumStepper(getContext(),
                    parseFloat(get(params, "max", "255"), 255f), 0f, 255f, 1f);
            box.addView(hi, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            confirm(box, "屏幕亮度", new Runnable() {
                public void run() {
                    lo.commitText();
                    hi.commitText();
                    set(params, "min", NumStepper.fmtValue(lo.getValue()));
                    set(params, "max", NumStepper.fmtValue(hi.getValue()));
                }
            });

        } else {
            // 兜底：未知类型按 key=value 行编辑，保证以后新增类型不丢功能
            box.addView(label(type));
            box.addView(hint("这一项还没做专用界面，下面按 key=value 填。"));
            final List<EditText[]> rows = new ArrayList<EditText[]>();
            for (String[] p : params) {
                LinearLayout r = new LinearLayout(getContext());
                r.setOrientation(LinearLayout.HORIZONTAL);
                final EditText k = textEdit(p.length > 0 ? p[0] : "");
                final EditText v = textEdit(p.length > 1 ? p[1] : "");
                k.setEnabled(false);
                r.addView(k, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                vp.leftMargin = dp(6);
                r.addView(v, vp);
                rows.add(new EditText[]{k, v});
                box.addView(r);
            }
            confirm(box, type, new Runnable() {
                public void run() {
                    for (EditText[] r : rows) {
                        String key = r[0].getText().toString().trim();
                        if (key.length() == 0) continue;
                        set(params, key, r[1].getText().toString().trim());
                    }
                }
            });
        }
    }

    /** 点滚轮数字时弹出的小输入框，用来直接手打数值 */
    private void askNumber(String title, final int lo, final int hi, final Wheel target) {
        final EditText e = numEdit(String.valueOf(target.getIndex()));
        e.setGravity(Gravity.CENTER);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));
        box.addView(e, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        new AlertDialog.Builder(getContext())
                .setTitle(title + "（" + lo + "~" + hi + "）")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        int v = parseInt(e.getText().toString().trim(), target.getIndex());
                        if (v < lo) v = lo;
                        if (v > hi) v = hi;
                        target.setIndex(v);
                    }
                }).show();
    }

    /** 造一对「小时 + 分钟」滚轮，返回 [小时, 分钟] */
    private Wheel[] hmWheel(LinearLayout box, final int h0, final int m0) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(0, dp(4), 0, dp(4));

        final String[] hs = new String[24];
        for (int i = 0; i < 24; i++) hs[i] = two(i);
        final String[] ms = new String[60];
        for (int i = 0; i < 60; i++) ms[i] = two(i);

        final Wheel wh = new Wheel(getContext());
        wh.setItems(hs, h0);
        wh.setOnTap(new Wheel.OnTap() {
            public void onTap() { askNumber("小时", 0, 23, wh); }
        });
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(96), dp(210));
        row.addView(wh, hlp);

        final TextView colon = new TextView(getContext());
        colon.setText(":");
        colon.setTextColor(C_TEXT);
        colon.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
        colon.setTypeface(Typeface.DEFAULT_BOLD);
        colon.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(24),
                ViewGroup.LayoutParams.MATCH_PARENT);
        row.addView(colon, clp);

        final Wheel wm = new Wheel(getContext());
        wm.setItems(ms, m0);
        wm.setOnTap(new Wheel.OnTap() {
            public void onTap() { askNumber("分钟", 0, 59, wm); }
        });
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(dp(96), dp(210));
        row.addView(wm, mlp);

        box.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(hint("上下拖动选数；点一下数字可以手打。"));
        return new Wheel[]{wh, wm};
    }

    /** "22:00" 安全拆成 [22, 0] */
    private int[] splitHm(String s) {
        int[] out = new int[]{22, 0};
        if (s == null) return out;
        String[] p = s.trim().split(":");
        if (p.length >= 1) {
            int h = parseInt(p[0], 22);
            if (h < 0) h = 0;
            if (h > 23) h = 23;
            out[0] = h;
        }
        if (p.length >= 2) {
            int m = parseInt(p[1], 0);
            if (m < 0) m = 0;
            if (m > 59) m = 59;
            out[1] = m;
        }
        return out;
    }

    private static String two(int v) {
        if (v < 10) return "0" + v;
        return String.valueOf(v);
    }

    private float parseFloat(String s, float def) {
        try { return Float.parseFloat(s.trim()); } catch (Throwable t) { return def; }
    }

    /** 读系统光线传感器量程；读不到就退回 4095.9 */
    private float systemLuxMax() {
        try {
            android.hardware.SensorManager sm = (android.hardware.SensorManager)
                    getContext().getSystemService(Context.SENSOR_SERVICE);
            if (sm != null) {
                android.hardware.Sensor s = sm.getDefaultSensor(android.hardware.Sensor.TYPE_LIGHT);
                if (s != null && s.getMaximumRange() > 1f) return s.getMaximumRange();
            }
        } catch (Throwable ignored) {}
        return 4095.9f;
    }

    /** 收尾：把参数弹窗挂上确定按钮，确认后刷新主内容 */
    private void confirm(LinearLayout box, String title, final Runnable apply) {
        new AlertDialog.Builder(getContext())
                .setTitle(title + " · 参数")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        if (apply != null) apply.run();
                        rebuild();
                    }
                }).show();
    }

    // ---------- 保存 ----------
    private void commit() {
        if (etName != null) {
            String n = etName.getText().toString().trim();
            rule.name = n;
        }
        if (rule.acts.isEmpty()) {
            new AlertDialog.Builder(getContext())
                    .setTitle("没加动作")
                    .setMessage("这条规则不会改变任何东西，仍要保存吗？")
                    .setNegativeButton("回去加", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) { }
                    })
                    .setPositiveButton("仍然保存", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) { finish(); }
                    }).show();
            return;
        }
        finish();
    }

    private void finish() {
        if (listener != null) listener.onDone(rule);
        dismiss();
    }

    // ---------- 小工具 ----------
    private String get(List<String[]> ps, String k, String def) {
        for (String[] p : ps) if (p.length >= 2 && k.equals(p[0])) return p[1];
        return def;
    }

    private void set(List<String[]> ps, String k, String v) {
        for (String[] p : ps) {
            if (p.length >= 2 && k.equals(p[0])) { p[1] = v; return; }
        }
        ps.add(new String[]{k, v});
    }

    private boolean hasDay(String days, int d) {
        for (String s : days.split(",")) {
            try { if (Integer.parseInt(s.trim()) == d) return true; } catch (Throwable ignored) {}
        }
        return false;
    }

    private int parseInt(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Throwable t) { return def; }
    }

    private TextView label(String s) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextColor(C_DIM);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        t.setPadding(0, dp(8), 0, dp(2));
        return t;
    }

    private TextView hint(String s) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextColor(0xFF6E7686);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        t.setPadding(0, dp(4), 0, dp(2));
        return t;
    }

    /** 标题行 + 右侧可点的小按钮 */
    private View section(String title, String right, View.OnClickListener cl) {
        return section(title, right, cl, true);
    }

    /** asButton=false 时 right 是说明文字（TextView），不再画成按钮被截断 */
    private View section(String title, String right, View.OnClickListener cl, boolean asButton) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(14), 0, dp(2));

        TextView t = new TextView(getContext());
        t.setText(title);
        t.setTextColor(C_ACCENT);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (right != null) {
            if (asButton) {
                Button b = btn(right, false);
                b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                if (cl != null) b.setOnClickListener(cl);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(30));
                rlp.leftMargin = dp(6);
                row.addView(b, rlp);
            } else {
                TextView r = new TextView(getContext());
                r.setText(right);
                r.setTextColor(0xFF8892A6);
                r.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f);
                rlp.leftMargin = dp(6);
                row.addView(r, rlp);
            }
        }
        return row;
    }

    private Button addBtn(String text, View.OnClickListener l) {
        Button b = btn(text, false);
        b.setTextColor(C_ACCENT);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
        lp.topMargin = dp(6);
        b.setLayoutParams(lp);
        return b;
    }

    private EditText textEdit(String v) {
        EditText e = new EditText(getContext());
        e.setText(v);
        e.setTextColor(C_TEXT);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        e.setSingleLine(true);
        e.setBackground(bg(0xFF1E2330, 8));
        e.setPadding(dp(10), dp(6), dp(10), dp(6));
        return e;
    }

    private EditText numEdit(String v) {
        EditText e = textEdit(v);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
        return e;
    }

    private Button btn(String text, boolean accent) {
        Button b = new Button(getContext());
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        b.setAllCaps(false);
        b.setTextColor(accent ? 0xFF0C0E12 : C_TEXT);
        b.setBackground(bg(accent ? C_ACCENT : 0xFF20242D, 18));
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setStateListAnimator(null);
        return b;
    }

    private GradientDrawable bg(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private int dp(int v) {
        return Math.round(v * getContext().getResources().getDisplayMetrics().density);
    }
}
