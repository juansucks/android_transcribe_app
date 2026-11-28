package dev.notune.transcribe;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CompoundButton;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.slider.Slider;

/**
 * Appearance settings for the live-subtitle overlay. Every change is saved
 * straight away and shown in the preview, which is drawn by the same code as
 * the overlay itself.
 */
public class SubtitleStyleActivity extends AppCompatActivity {
    private SubtitleStyle style;
    private boolean binding;

    private View card;
    private SubtitleTextView previewText;
    private View closeButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_subtitle_style);
        ((MaterialToolbar) findViewById(R.id.subtitle_style_toolbar))
                .setNavigationOnClickListener(v -> finish());

        card = findViewById(R.id.subs_card);
        previewText = findViewById(R.id.subs_text);
        closeButton = findViewById(R.id.btn_close_subs);
        previewText.setText(R.string.subtitle_style_preview_text);
        closeButton.setEnabled(false);

        style = SubtitlePrefs.getStyle(this);
        bindControls();
        showStyle();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // The system caption settings may have been changed while away.
        render();
    }

    private void bindControls() {
        CompoundButton system = findViewById(R.id.switch_system_style);
        system.setOnCheckedChangeListener((b, checked) -> {
            if (!binding) edit(x -> x.useSystem = checked);
        });
        findViewById(R.id.btn_open_system_captions).setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_CAPTIONING_SETTINGS));
            } catch (ActivityNotFoundException e) {
                Toast.makeText(this, R.string.subtitle_style_no_system_settings,
                        Toast.LENGTH_SHORT).show();
            }
        });

        ColorPickerRow textColor = findViewById(R.id.pick_text_color);
        textColor.setListener(rgb -> edit(x -> x.textColor = rgb));
        ColorPickerRow bgColor = findViewById(R.id.pick_bg_color);
        bgColor.setListener(rgb -> edit(x -> x.bgColor = rgb));
        ColorPickerRow effectColor = findViewById(R.id.pick_effect_color);
        effectColor.setListener(rgb -> edit(x -> x.effectColor = rgb));

        bindSlider(R.id.slider_text_opacity, v -> edit(x -> x.textOpacity = v));
        bindSlider(R.id.slider_bg_opacity, v -> edit(x -> x.bgOpacity = v));
        bindSlider(R.id.slider_text_size, v -> edit(x -> x.textSizeSp = v));
        bindSlider(R.id.slider_padding, v -> edit(x -> x.paddingDp = v));
        bindSlider(R.id.slider_corner, v -> edit(x -> x.cornerDp = v));

        CompoundButton bold = findViewById(R.id.switch_bold);
        bold.setOnCheckedChangeListener((b, checked) -> {
            if (!binding) edit(x -> x.bold = checked);
        });

        bindSpinner(R.id.spinner_effect, R.array.subtitle_style_effects,
                position -> edit(x -> x.effect = SubtitleStyle.Effect.values()[position]));
        bindSpinner(R.id.spinner_align, R.array.subtitle_style_aligns,
                position -> edit(x -> x.align = SubtitleStyle.Align.values()[position]));

        findViewById(R.id.btn_reset_style).setOnClickListener(v -> {
            style = SubtitleStyle.defaults();
            save();
            showStyle();
        });
    }

    private interface IntConsumer {
        void accept(int value);
    }

    private void bindSlider(int id, IntConsumer onChange) {
        Slider slider = findViewById(id);
        slider.addOnChangeListener((s, value, fromUser) -> {
            if (fromUser && !binding) onChange.accept(Math.round(value));
        });
    }

    private void bindSpinner(int id, int arrayRes, IntConsumer onSelected) {
        Spinner spinner = findViewById(id);
        ArrayAdapter<CharSequence> adapter = ArrayAdapter.createFromResource(
                this, arrayRes, android.R.layout.simple_spinner_item);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                // The initial selection is reported once the view is laid out.
                if (!binding) onSelected.accept(position);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) { }
        });
    }

    private void edit(java.util.function.Consumer<SubtitleStyle.Builder> change) {
        SubtitleStyle.Builder b = style.toBuilder();
        change.accept(b);
        SubtitleStyle next = b.build();
        if (next.equals(style)) return;
        style = next;
        save();
        updateDependentViews();
        render();
    }

    private void save() {
        SubtitlePrefs.setStyle(this, style);
    }

    /** Pushes the whole style into the controls without writing anything back. */
    private void showStyle() {
        binding = true;
        try {
            ((CompoundButton) findViewById(R.id.switch_system_style)).setChecked(style.useSystem);
            ((ColorPickerRow) findViewById(R.id.pick_text_color)).setColor(style.textColor);
            ((ColorPickerRow) findViewById(R.id.pick_bg_color)).setColor(style.bgColor);
            ((ColorPickerRow) findViewById(R.id.pick_effect_color)).setColor(style.effectColor);
            ((Slider) findViewById(R.id.slider_text_opacity)).setValue(style.textOpacity);
            ((Slider) findViewById(R.id.slider_bg_opacity)).setValue(style.bgOpacity);
            ((Slider) findViewById(R.id.slider_text_size)).setValue(style.textSizeSp);
            ((Slider) findViewById(R.id.slider_padding)).setValue(style.paddingDp);
            ((Slider) findViewById(R.id.slider_corner)).setValue(style.cornerDp);
            ((CompoundButton) findViewById(R.id.switch_bold)).setChecked(style.bold);
            ((Spinner) findViewById(R.id.spinner_effect)).setSelection(style.effect.ordinal(), false);
            ((Spinner) findViewById(R.id.spinner_align)).setSelection(style.align.ordinal(), false);
        } finally {
            binding = false;
        }
        updateDependentViews();
        render();
    }

    /** Labels with their values, and which groups are usable right now. */
    private void updateDependentViews() {
        setLabel(R.id.lbl_text_opacity, R.string.subtitle_style_text_opacity, style.textOpacity);
        setLabel(R.id.lbl_bg_opacity, R.string.subtitle_style_bg_opacity, style.bgOpacity);
        setLabel(R.id.lbl_text_size, R.string.subtitle_style_text_size, style.textSizeSp);
        setLabel(R.id.lbl_padding, R.string.subtitle_style_padding, style.paddingDp);
        setLabel(R.id.lbl_corner, R.string.subtitle_style_corner, style.cornerDp);

        // With the system style on, these come from Android instead.
        setGroupEnabled(findViewById(R.id.group_look), !style.useSystem);
        // An effect color means nothing without an effect.
        boolean effectColorUsable = !style.useSystem && style.effect != SubtitleStyle.Effect.NONE;
        // The group already dims itself while following the system.
        float effectAlpha = style.useSystem || effectColorUsable ? 1f : 0.4f;
        setSubtreeEnabled(findViewById(R.id.pick_effect_color), effectColorUsable);
        findViewById(R.id.pick_effect_color).setAlpha(effectAlpha);
        findViewById(R.id.lbl_effect_color).setAlpha(effectAlpha);
    }

    private void setLabel(int id, int formatRes, int value) {
        ((TextView) findViewById(id)).setText(getString(formatRes, value));
    }

    private static void setGroupEnabled(View group, boolean enabled) {
        setSubtreeEnabled(group, enabled);
        group.setAlpha(enabled ? 1f : 0.4f);
    }

    private static void setSubtreeEnabled(View view, boolean enabled) {
        view.setEnabled(enabled);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                setSubtreeEnabled(group.getChildAt(i), enabled);
            }
        }
    }

    private void render() {
        SubtitleStyleApplier.apply(this, style, card, previewText, closeButton);
    }
}
