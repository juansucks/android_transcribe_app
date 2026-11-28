package dev.notune.transcribe;

import java.util.Locale;

/**
 * Appearance of the live-subtitle overlay. Immutable; every field is clamped
 * and snapped to the step the settings sliders use, so a stored value can
 * always be shown by its slider.
 *
 * <p>Colors are 0xRRGGBB; opacity is a separate percentage.
 */
public final class SubtitleStyle {
    public enum Effect { NONE, SHADOW, OUTLINE, RAISED, DEPRESSED }

    public enum Align { LEFT, CENTER, RIGHT }

    public static final int TEXT_SP_MIN = 10, TEXT_SP_MAX = 48, TEXT_SP_STEP = 1;
    public static final int TEXT_OPACITY_MIN = 10, TEXT_OPACITY_MAX = 100, OPACITY_STEP = 5;
    public static final int BG_OPACITY_MIN = 0, BG_OPACITY_MAX = 100;
    public static final int PADDING_DP_MIN = 0, PADDING_DP_MAX = 32, DP_STEP = 2;
    public static final int CORNER_DP_MIN = 0, CORNER_DP_MAX = 32;

    /** Same look the overlay had before it became configurable. */
    public static final int DEFAULT_TEXT_SP = 18;

    public final boolean useSystem;
    public final int textColor;
    public final int textOpacity;
    public final int bgColor;
    public final int bgOpacity;
    public final Effect effect;
    public final int effectColor;
    public final int textSizeSp;
    public final int paddingDp;
    public final int cornerDp;
    public final boolean bold;
    public final Align align;

    private SubtitleStyle(Builder b) {
        useSystem = b.useSystem;
        textColor = b.textColor & 0xFFFFFF;
        textOpacity = snap(b.textOpacity, TEXT_OPACITY_MIN, TEXT_OPACITY_MAX, OPACITY_STEP);
        bgColor = b.bgColor & 0xFFFFFF;
        bgOpacity = snap(b.bgOpacity, BG_OPACITY_MIN, BG_OPACITY_MAX, OPACITY_STEP);
        effect = b.effect;
        effectColor = b.effectColor & 0xFFFFFF;
        textSizeSp = snap(b.textSizeSp, TEXT_SP_MIN, TEXT_SP_MAX, TEXT_SP_STEP);
        paddingDp = snap(b.paddingDp, PADDING_DP_MIN, PADDING_DP_MAX, DP_STEP);
        cornerDp = snap(b.cornerDp, CORNER_DP_MIN, CORNER_DP_MAX, DP_STEP);
        bold = b.bold;
        align = b.align;
    }

    public static SubtitleStyle defaults() {
        return new Builder().build();
    }

    public Builder toBuilder() {
        Builder b = new Builder();
        b.useSystem = useSystem;
        b.textColor = textColor;
        b.textOpacity = textOpacity;
        b.bgColor = bgColor;
        b.bgOpacity = bgOpacity;
        b.effect = effect;
        b.effectColor = effectColor;
        b.textSizeSp = textSizeSp;
        b.paddingDp = paddingDp;
        b.cornerDp = cornerDp;
        b.bold = bold;
        b.align = align;
        return b;
    }

    public static final class Builder {
        public boolean useSystem = false;
        public int textColor = 0xFFFFFF;
        public int textOpacity = 100;
        public int bgColor = 0x000000;
        public int bgOpacity = 80;
        public Effect effect = Effect.SHADOW;
        public int effectColor = 0x000000;
        public int textSizeSp = DEFAULT_TEXT_SP;
        public int paddingDp = 12;
        public int cornerDp = 12;
        public boolean bold = false;
        public Align align = Align.LEFT;

        public SubtitleStyle build() {
            return new SubtitleStyle(this);
        }
    }

    /** ARGB text color with the opacity folded into the alpha channel. */
    public int textArgb() {
        return argb(textColor, textOpacity);
    }

    public int bgArgb() {
        return argb(bgColor, bgOpacity);
    }

    private static int argb(int rgb, int opacityPercent) {
        int alpha = Math.round(opacityPercent * 255f / 100f);
        return (alpha << 24) | (rgb & 0xFFFFFF);
    }

    /** Clamps to [min, max] and rounds to the nearest step above min. */
    static int snap(int value, int min, int max, int step) {
        int clamped = Math.max(min, Math.min(max, value));
        int snapped = min + Math.round((clamped - min) / (float) step) * step;
        return Math.min(snapped, min + ((max - min) / step) * step);
    }

    // --- Serialization: one "key=value" per line ------------------------------

    public String serialize() {
        StringBuilder sb = new StringBuilder();
        line(sb, "system", useSystem ? "1" : "0");
        line(sb, "text_color", formatColor(textColor));
        line(sb, "text_opacity", String.valueOf(textOpacity));
        line(sb, "bg_color", formatColor(bgColor));
        line(sb, "bg_opacity", String.valueOf(bgOpacity));
        line(sb, "effect", effect.name());
        line(sb, "effect_color", formatColor(effectColor));
        line(sb, "text_size", String.valueOf(textSizeSp));
        line(sb, "padding", String.valueOf(paddingDp));
        line(sb, "corner", String.valueOf(cornerDp));
        line(sb, "bold", bold ? "1" : "0");
        line(sb, "align", align.name());
        return sb.toString();
    }

    private static void line(StringBuilder sb, String key, String value) {
        sb.append(key).append('=').append(value).append('\n');
    }

    /** Unknown keys and unreadable values are ignored; the rest keep their defaults. */
    public static SubtitleStyle parse(String text) {
        Builder b = new Builder();
        if (text == null) return b.build();
        for (String raw : text.split("\n")) {
            int eq = raw.indexOf('=');
            if (eq <= 0) continue;
            String key = raw.substring(0, eq).trim();
            String value = raw.substring(eq + 1).trim();
            try {
                switch (key) {
                    case "system": b.useSystem = parseBool(value); break;
                    case "text_color": b.textColor = requireColor(value); break;
                    case "text_opacity": b.textOpacity = Integer.parseInt(value); break;
                    case "bg_color": b.bgColor = requireColor(value); break;
                    case "bg_opacity": b.bgOpacity = Integer.parseInt(value); break;
                    case "effect": b.effect = Effect.valueOf(value.toUpperCase(Locale.ROOT)); break;
                    case "effect_color": b.effectColor = requireColor(value); break;
                    case "text_size": b.textSizeSp = Integer.parseInt(value); break;
                    case "padding": b.paddingDp = Integer.parseInt(value); break;
                    case "corner": b.cornerDp = Integer.parseInt(value); break;
                    case "bold": b.bold = parseBool(value); break;
                    case "align": b.align = Align.valueOf(value.toUpperCase(Locale.ROOT)); break;
                    default: break;
                }
            } catch (IllegalArgumentException ignored) {
                // Keep the default for this key.
            }
        }
        return b.build();
    }

    private static boolean parseBool(String v) {
        return v.equals("1") || v.equalsIgnoreCase("true");
    }

    private static int requireColor(String v) {
        int c = parseColor(v);
        if (c < 0) throw new IllegalArgumentException(v);
        return c;
    }

    /** Parses "#RRGGBB", "RRGGBB", "#RGB" or "RGB"; returns -1 if invalid. */
    public static int parseColor(String s) {
        if (s == null) return -1;
        String h = s.trim();
        if (h.startsWith("#")) h = h.substring(1);
        if (h.length() == 3) {
            h = "" + h.charAt(0) + h.charAt(0) + h.charAt(1) + h.charAt(1)
                    + h.charAt(2) + h.charAt(2);
        }
        if (h.length() != 6) return -1;
        for (int i = 0; i < 6; i++) {
            if (Character.digit(h.charAt(i), 16) < 0) return -1;
        }
        return Integer.parseInt(h, 16);
    }

    public static String formatColor(int rgb) {
        return String.format(Locale.ROOT, "#%06X", rgb & 0xFFFFFF);
    }

    // --- Android caption settings ---------------------------------------------

    /** Edge types as numbered by {@code CaptioningManager.CaptionStyle}. */
    public static final int EDGE_NONE = 0, EDGE_OUTLINE = 1, EDGE_DROP_SHADOW = 2,
            EDGE_RAISED = 3, EDGE_DEPRESSED = 4;

    /** The user's system caption preferences, copied out of the platform classes. */
    public static final class SystemCaption {
        public boolean hasForeground;
        public int foreground;
        public boolean hasBackground;
        public int background;
        public boolean hasWindow;
        public int window;
        public boolean hasEdgeType;
        public int edgeType;
        public boolean hasEdgeColor;
        public int edgeColor;
        public float fontScale = 1f;
    }

    /**
     * The style to draw when {@link #useSystem} is set. Color, opacity, effect
     * and size come from the system settings; a value the system leaves unset
     * keeps this style's own. Padding, corners, weight and alignment are not
     * caption settings and always stay as configured.
     */
    public SubtitleStyle withSystem(SystemCaption sys) {
        Builder b = toBuilder();
        if (sys.hasForeground) {
            b.textColor = sys.foreground & 0xFFFFFF;
            b.textOpacity = percent(sys.foreground);
        }
        // One box here: Android's "background" (behind the text) wins over its
        // "window" (behind the whole caption) when both are visible.
        boolean bgVisible = sys.hasBackground && percent(sys.background) > 0;
        boolean windowVisible = sys.hasWindow && percent(sys.window) > 0;
        if (bgVisible) {
            b.bgColor = sys.background & 0xFFFFFF;
            b.bgOpacity = percent(sys.background);
        } else if (windowVisible) {
            b.bgColor = sys.window & 0xFFFFFF;
            b.bgOpacity = percent(sys.window);
        } else if (sys.hasBackground || sys.hasWindow) {
            b.bgOpacity = 0;
        }
        if (sys.hasEdgeType) {
            b.effect = effectOf(sys.edgeType);
            b.effectColor = sys.hasEdgeColor ? sys.edgeColor & 0xFFFFFF : 0x000000;
        } else if (sys.hasEdgeColor) {
            b.effectColor = sys.edgeColor & 0xFFFFFF;
        }
        float scale = sys.fontScale > 0f ? sys.fontScale : 1f;
        b.textSizeSp = Math.round(DEFAULT_TEXT_SP * scale);
        return b.build();
    }

    private static int percent(int argb) {
        return Math.round(((argb >>> 24) & 0xFF) * 100f / 255f);
    }

    private static Effect effectOf(int edgeType) {
        switch (edgeType) {
            case EDGE_OUTLINE: return Effect.OUTLINE;
            case EDGE_DROP_SHADOW: return Effect.SHADOW;
            case EDGE_RAISED: return Effect.RAISED;
            case EDGE_DEPRESSED: return Effect.DEPRESSED;
            default: return Effect.NONE;
        }
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof SubtitleStyle && ((SubtitleStyle) o).serialize().equals(serialize());
    }

    @Override
    public int hashCode() {
        return serialize().hashCode();
    }
}
