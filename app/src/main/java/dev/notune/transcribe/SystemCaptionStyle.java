package dev.notune.transcribe;

import android.content.Context;
import android.graphics.Typeface;
import android.view.accessibility.CaptioningManager;

/** Reads the user's Android caption settings (Settings > Accessibility > Caption preferences). */
final class SystemCaptionStyle {
    private SystemCaptionStyle() {}

    static CaptioningManager manager(Context ctx) {
        return (CaptioningManager) ctx.getSystemService(Context.CAPTIONING_SERVICE);
    }

    static SubtitleStyle.SystemCaption read(Context ctx) {
        SubtitleStyle.SystemCaption out = new SubtitleStyle.SystemCaption();
        CaptioningManager m = manager(ctx);
        if (m == null) return out;
        CaptioningManager.CaptionStyle st = m.getUserStyle();
        out.hasForeground = st.hasForegroundColor();
        out.foreground = st.foregroundColor;
        out.hasBackground = st.hasBackgroundColor();
        out.background = st.backgroundColor;
        out.hasWindow = st.hasWindowColor();
        out.window = st.windowColor;
        out.hasEdgeType = st.hasEdgeType();
        out.edgeType = st.edgeType;
        out.hasEdgeColor = st.hasEdgeColor();
        out.edgeColor = st.edgeColor;
        out.fontScale = m.getFontScale();
        return out;
    }

    /** The caption typeface the user picked, or null for the default. */
    static Typeface typeface(Context ctx) {
        CaptioningManager m = manager(ctx);
        return m == null ? null : m.getUserStyle().getTypeface();
    }

    /** Whether captions are switched on in the system settings. */
    static boolean isEnabled(Context ctx) {
        CaptioningManager m = manager(ctx);
        return m != null && m.isEnabled();
    }
}
