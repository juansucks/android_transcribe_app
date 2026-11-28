package dev.notune.transcribe;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SubtitleStyleTest {
    private static SubtitleStyle.Builder styled(java.util.function.Consumer<SubtitleStyle.Builder> edit) {
        SubtitleStyle.Builder b = SubtitleStyle.defaults().toBuilder();
        edit.accept(b);
        return b;
    }

    @Test
    public void defaultsKeepTheOriginalOverlayLook() {
        SubtitleStyle s = SubtitleStyle.defaults();
        assertFalse(s.useSystem);
        assertEquals(0xFFFFFFFF, s.textArgb());
        assertEquals(0xCC000000, s.bgArgb());
        assertEquals(SubtitleStyle.Effect.SHADOW, s.effect);
        assertEquals(18, s.textSizeSp);
        assertEquals(12, s.paddingDp);
        assertEquals(12, s.cornerDp);
    }

    @Test
    public void roundTripsThroughText() {
        SubtitleStyle s = styled(b -> {
            b.useSystem = true;
            b.textColor = 0xFFEB3B;
            b.textOpacity = 70;
            b.bgColor = 0x112233;
            b.bgOpacity = 35;
            b.effect = SubtitleStyle.Effect.OUTLINE;
            b.effectColor = 0x00FF00;
            b.textSizeSp = 31;
            b.paddingDp = 20;
            b.cornerDp = 6;
            b.bold = true;
            b.align = SubtitleStyle.Align.CENTER;
        }).build();
        assertEquals(s, SubtitleStyle.parse(s.serialize()));
    }

    @Test
    public void missingOrBrokenInputGivesDefaults() {
        assertEquals(SubtitleStyle.defaults(), SubtitleStyle.parse(null));
        assertEquals(SubtitleStyle.defaults(), SubtitleStyle.parse(""));
        assertEquals(SubtitleStyle.defaults(), SubtitleStyle.parse("garbage\n=\nfoo=bar"));
    }

    @Test
    public void oneBadValueDoesNotSpoilTheOthers() {
        SubtitleStyle s = SubtitleStyle.parse(
                "text_size=abc\neffect=SPARKLES\nbg_color=zzz\ntext_color=#FF0000\npadding=8");
        assertEquals(SubtitleStyle.DEFAULT_TEXT_SP, s.textSizeSp);
        assertEquals(SubtitleStyle.Effect.SHADOW, s.effect);
        assertEquals(0x000000, s.bgColor);
        assertEquals(0xFF0000, s.textColor);
        assertEquals(8, s.paddingDp);
    }

    @Test
    public void valuesAreClampedAndSnappedToTheSliderSteps() {
        SubtitleStyle s = SubtitleStyle.parse(
                "text_size=500\ntext_opacity=0\nbg_opacity=47\npadding=-4\ncorner=15");
        assertEquals(SubtitleStyle.TEXT_SP_MAX, s.textSizeSp);
        assertEquals(SubtitleStyle.TEXT_OPACITY_MIN, s.textOpacity);
        assertEquals(45, s.bgOpacity);
        assertEquals(0, s.paddingDp);
        assertEquals(16, s.cornerDp);
        assertEquals(0, (s.bgOpacity - SubtitleStyle.BG_OPACITY_MIN) % SubtitleStyle.OPACITY_STEP);
    }

    @Test
    public void snapNeverExceedsTheMaximum() {
        assertEquals(32, SubtitleStyle.snap(33, 0, 32, 2));
        assertEquals(10, SubtitleStyle.snap(1, 10, 100, 5));
        assertEquals(100, SubtitleStyle.snap(99, 10, 100, 5));
    }

    @Test
    public void parsesColorsInCommonForms() {
        assertEquals(0xFFEB3B, SubtitleStyle.parseColor("#FFEB3B"));
        assertEquals(0xFFEB3B, SubtitleStyle.parseColor("ffeb3b"));
        assertEquals(0xAABBCC, SubtitleStyle.parseColor("#abc"));
        assertEquals(-1, SubtitleStyle.parseColor("#12345"));
        assertEquals(-1, SubtitleStyle.parseColor("#GGGGGG"));
        assertEquals(-1, SubtitleStyle.parseColor(""));
        assertEquals(-1, SubtitleStyle.parseColor(null));
        assertEquals("#00FF7F", SubtitleStyle.formatColor(0x00FF7F));
        assertEquals("#000000", SubtitleStyle.formatColor(0xFF000000));
    }

    @Test
    public void opacityGoesIntoTheAlphaChannel() {
        SubtitleStyle s = styled(b -> {
            b.textColor = 0x102030;
            b.textOpacity = 50;
            b.bgOpacity = 0;
        }).build();
        assertEquals(0x80102030, s.textArgb());
        assertEquals(0x00000000, s.bgArgb());
    }

    @Test
    public void systemStyleReplacesTheLookButKeepsTheLayout() {
        SubtitleStyle own = styled(b -> {
            b.useSystem = true;
            b.paddingDp = 20;
            b.cornerDp = 4;
            b.bold = true;
            b.align = SubtitleStyle.Align.CENTER;
            b.textColor = 0x123456;
        }).build();
        SubtitleStyle.SystemCaption sys = new SubtitleStyle.SystemCaption();
        sys.hasForeground = true;
        sys.foreground = 0xFFFFFF00;
        sys.hasBackground = true;
        sys.background = 0x99000080;
        sys.hasEdgeType = true;
        sys.edgeType = SubtitleStyle.EDGE_OUTLINE;
        sys.hasEdgeColor = true;
        sys.edgeColor = 0xFF010203;
        sys.fontScale = 1.5f;

        SubtitleStyle r = own.withSystem(sys);
        assertEquals(0xFFFF00, r.textColor);
        assertEquals(100, r.textOpacity);
        assertEquals(0x000080, r.bgColor);
        assertEquals(60, r.bgOpacity);
        assertEquals(SubtitleStyle.Effect.OUTLINE, r.effect);
        assertEquals(0x010203, r.effectColor);
        assertEquals(27, r.textSizeSp);
        assertEquals(20, r.paddingDp);
        assertEquals(4, r.cornerDp);
        assertTrue(r.bold);
        assertEquals(SubtitleStyle.Align.CENTER, r.align);
    }

    @Test
    public void unsetSystemValuesKeepTheOwnOnes() {
        SubtitleStyle own = styled(b -> {
            b.textColor = 0x123456;
            b.effect = SubtitleStyle.Effect.RAISED;
        }).build();
        SubtitleStyle r = own.withSystem(new SubtitleStyle.SystemCaption());
        assertEquals(own.textColor, r.textColor);
        assertEquals(own.bgOpacity, r.bgOpacity);
        assertEquals(SubtitleStyle.Effect.RAISED, r.effect);
        assertEquals(SubtitleStyle.DEFAULT_TEXT_SP, r.textSizeSp);
    }

    @Test
    public void systemWindowColorFillsTheBoxWhenThereIsNoTextBackground() {
        SubtitleStyle.SystemCaption sys = new SubtitleStyle.SystemCaption();
        sys.hasBackground = true;
        sys.background = 0x00000000;
        sys.hasWindow = true;
        sys.window = 0xFF336699;
        SubtitleStyle r = SubtitleStyle.defaults().withSystem(sys);
        assertEquals(0x336699, r.bgColor);
        assertEquals(100, r.bgOpacity);
    }

    @Test
    public void fullyTransparentSystemBackgroundMakesTheBoxInvisible() {
        SubtitleStyle.SystemCaption sys = new SubtitleStyle.SystemCaption();
        sys.hasBackground = true;
        sys.background = 0x00000000;
        sys.hasWindow = true;
        sys.window = 0x00000000;
        assertEquals(0, SubtitleStyle.defaults().withSystem(sys).bgOpacity);
    }

    @Test
    public void everySystemEdgeTypeMapsToAnEffect() {
        SubtitleStyle.Effect[] expected = {
                SubtitleStyle.Effect.NONE, SubtitleStyle.Effect.OUTLINE,
                SubtitleStyle.Effect.SHADOW, SubtitleStyle.Effect.RAISED,
                SubtitleStyle.Effect.DEPRESSED};
        for (int type = 0; type < expected.length; type++) {
            SubtitleStyle.SystemCaption sys = new SubtitleStyle.SystemCaption();
            sys.hasEdgeType = true;
            sys.edgeType = type;
            assertEquals(expected[type], SubtitleStyle.defaults().withSystem(sys).effect);
        }
    }

    @Test
    public void differentStylesAreNotEqual() {
        SubtitleStyle a = SubtitleStyle.defaults();
        SubtitleStyle b = styled(x -> x.bold = true).build();
        assertNotEquals(a, b);
    }
}
