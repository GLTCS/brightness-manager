package com.operit.lspfix.brightness.auto;

import android.content.Context;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;

/**
 * 左右改数控件：[−] [居中可编辑数值] [+]
 *
 * 左右两个按钮步进，中间是输入框（居中），也可以直接点进去手打数字。
 */
public class NumStepper extends LinearLayout {

    public interface OnChange { void onChange(float value); }

    private float value;
    private final float min;
    private final float max;
    private final float step;

    private final EditText edit;
    private final Button minus;
    private final Button plus;
    private OnChange onChange;
    private boolean suppress = false;

    public NumStepper(Context c, float start, float min, float max, float step) {
        super(c);
        this.value = start;
        this.min = min;
        this.max = max;
        this.step = step <= 0f ? 1f : step;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);

        minus = btn("\u2212");
        plus = btn("+");
        edit = new EditText(c);

        edit.setText(fmtValue(value));
        edit.setTextColor(0xFFE8ECF2);
        edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        edit.setGravity(Gravity.CENTER);
        edit.setSingleLine(true);
        edit.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED
                | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        edit.setBackgroundColor(0xFF1E2330);
        edit.setPadding(0, 0, 0, 0);

        addView(minus, new LinearLayout.LayoutParams(dp(52), dp(44)));
        LayoutParams mid = new LayoutParams(0, dp(44), 1f);
        mid.leftMargin = dp(8);
        mid.rightMargin = dp(8);
        addView(edit, mid);
        addView(plus, new LinearLayout.LayoutParams(dp(52), dp(44)));

        minus.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { commitText(); bump(-1); }
        });
        plus.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { commitText(); bump(1); }
        });

        edit.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean has) {
                if (!has) commitText();
            }
        });
    }

    public void setOnChange(OnChange l) { onChange = l; }

    public float getValue() { return value; }

    public void setValue(float v) {
        value = clamp(v);
        suppress = true;
        edit.setText(fmtValue(value));
        suppress = false;
    }

    private void bump(int dir) {
        value = clamp(value + dir * step);
        suppress = true;
        edit.setText(fmtValue(value));
        suppress = false;
        if (onChange != null) onChange.onChange(value);
    }

    /**
     * 把输入框里的文字读回来。
     * 非法或空就还原成当前值；合法就夹到上下限内。
     */
    public void commitText() {
        if (suppress) return;
        String s = edit.getText().toString().trim();
        float v;
        try {
            v = Float.parseFloat(s);
        } catch (Throwable t) {
            setValue(value);
            return;
        }
        float nv = clamp(v);
        value = nv;
        setValue(value);
        if (onChange != null) onChange.onChange(value);
    }

    private float clamp(float v) {
        if (v < min) return min;
        if (v > max) return max;
        return v;
    }

    /** 整数就不显示小数点，否则保留一位 */
    public static String fmtValue(float v) {
        if (Math.abs(v - Math.round(v)) < 1e-4f) return String.valueOf(Math.round(v));
        return String.valueOf(Math.round(v * 10f) / 10f);
    }

    private Button btn(String text) {
        Button b = new Button(getContext());
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f);
        b.setAllCaps(false);
        b.setTextColor(0xFFE8ECF2);
        b.setBackgroundColor(0xFF20242D);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setStateListAnimator(null);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}