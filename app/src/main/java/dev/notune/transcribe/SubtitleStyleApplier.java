package dev.notune.transcribe;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;

import androidx.core.graphics.ColorUtils;

/** Applies a {@link SubtitleStyle} to the subtitle card layout. The overlay and the settings preview share it. */
final class SubtitleStyleApplier {
    private SubtitleStyleApplier() {}

    static void apply(Context ctx, SubtitleStyle style, View card, SubtitleTextView text,
                      View closeButton) {
        SubtitleStyle s = style.useSystem
                ? style.withSystem(SystemCaptionStyle.read(ctx)) : style;
        float density = ctx.getResources().getDisplayMetrics().density;

        GradientDrawable background = new GradientDrawable();
        background.setColor(s.bgArgb());
        background.setCornerRadius(s.cornerDp * density);
        card.setBackground(background);
        int padding = Math.round(s.paddingDp * density);
        card.setPadding(padding, padding, padding, padding);

        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, s.textSizeSp);
        text.setTextColor(s.textArgb());
        Typeface base = style.useSystem ? SystemCaptionStyle.typeface(ctx) : null;
        text.setTypeface(Typeface.create(base != null ? base : Typeface.DEFAULT,
                s.bold ? Typeface.BOLD : Typeface.NORMAL));
        text.setGravity(gravityOf(s.align));
        text.setEffect(s.effect, s.effectColor, density);

        if (closeButton instanceof ImageView) {
            // The button sits on the card, so it follows the card's color,
            // not the text's: black on a light card, white on a dark one.
            ((ImageView) closeButton).setImageTintList(
                    ColorStateList.valueOf(contrastingColor(s.bgColor)));
        }
    }

    /** Black or white, whichever stands out more against {@code rgb} (0xRRGGBB). */
    static int contrastingColor(int rgb) {
        int opaque = 0xFF000000 | (rgb & 0xFFFFFF);
        // 0.179 is where black and white give the same contrast ratio.
        return ColorUtils.calculateLuminance(opaque) > 0.179 ? Color.BLACK : Color.WHITE;
    }

    private static int gravityOf(SubtitleStyle.Align align) {
        switch (align) {
            case CENTER: return Gravity.CENTER_HORIZONTAL;
            case RIGHT: return Gravity.END;
            default: return Gravity.START;
        }
    }
}
