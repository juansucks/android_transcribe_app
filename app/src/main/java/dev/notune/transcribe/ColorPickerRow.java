package dev.notune.transcribe;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

import com.google.android.material.color.MaterialColors;

/** A row of preset color swatches plus a hex field for any other color. */
public class ColorPickerRow extends HorizontalScrollView {
    public interface Listener {
        void onColorChanged(int rgb);
    }

    private static final int[] PALETTE = {
            0xFFFFFF, 0xFFEB3B, 0x00E5FF, 0x69F0AE, 0xFF5252, 0xB388FF, 0x9E9E9E, 0x000000};

    private final LinearLayout row;
    private final View[] swatches = new View[PALETTE.length];
    private final EditText hex;
    private int color = 0xFFFFFF;
    private boolean updating;
    private Listener listener;

    public ColorPickerRow(Context context) {
        this(context, null);
    }

    public ColorPickerRow(Context context, AttributeSet attrs) {
        super(context, attrs);
        setHorizontalScrollBarEnabled(false);
        row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        addView(row, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        for (int i = 0; i < PALETTE.length; i++) {
            final int rgb = PALETTE[i];
            View swatch = new View(context);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(36), dp(36));
            lp.setMarginEnd(dp(8));
            swatch.setLayoutParams(lp);
            swatch.setContentDescription(SubtitleStyle.formatColor(rgb));
            swatch.setOnClickListener(v -> choose(rgb));
            row.addView(swatch);
            swatches[i] = swatch;
        }

        hex = new EditText(context);
        // Plain text, not a password-type field: the system treats password
        // fields as sensitive content and can black out the whole window in
        // screenshots and screen sharing (Android 15+).
        hex.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        hex.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            hex.setContentSensitivity(View.CONTENT_SENSITIVITY_NOT_SENSITIVE);
        }
        hex.setFilters(new InputFilter[]{new InputFilter.LengthFilter(7),
                new InputFilter.AllCaps()});
        hex.setSingleLine(true);
        hex.setImeOptions(EditorInfo.IME_ACTION_DONE);
        hex.setMinWidth(dp(96));
        hex.setContentDescription(context.getString(R.string.subtitle_style_hex_description));
        row.addView(hex, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)));
        hex.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }

            @Override
            public void afterTextChanged(Editable s) {
                if (updating) return;
                int parsed = SubtitleStyle.parseColor(s.toString());
                if (parsed >= 0) choose(parsed);
            }
        });
        hex.setOnFocusChangeListener((v, hasFocus) -> {
            // Leaving a half-typed value restores the color that is in effect.
            if (!hasFocus) showHex();
        });
        refresh();
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /** Shows {@code rgb} without notifying the listener. */
    public void setColor(int rgb) {
        color = rgb & 0xFFFFFF;
        refresh();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        for (View v : swatches) v.setEnabled(enabled);
        hex.setEnabled(enabled);
    }

    private void choose(int rgb) {
        boolean changed = rgb != color;
        color = rgb & 0xFFFFFF;
        refresh();
        if (changed && listener != null) listener.onColorChanged(color);
    }

    private void refresh() {
        int accent = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorPrimary, Color.GRAY);
        int hairline = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorOutline, Color.GRAY);
        for (int i = 0; i < PALETTE.length; i++) {
            boolean selected = PALETTE[i] == color;
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(0xFF000000 | PALETTE[i]);
            d.setStroke(dp(selected ? 3 : 1), selected ? accent : hairline);
            swatches[i].setBackground(d);
        }
        if (!hex.hasFocus()) showHex();
    }

    private void showHex() {
        updating = true;
        hex.setText(SubtitleStyle.formatColor(color));
        updating = false;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
