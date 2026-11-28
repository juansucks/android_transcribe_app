package dev.notune.transcribe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;

import androidx.appcompat.widget.AppCompatTextView;

/**
 * Subtitle text with the edge effects Android's caption settings offer.
 * Shadow is the stock TextView shadow; outline, raised and depressed are
 * drawn here in extra passes.
 */
public class SubtitleTextView extends AppCompatTextView {
    private SubtitleStyle.Effect effect = SubtitleStyle.Effect.NONE;
    private int effectColor = 0xFF000000;
    private float density = 1f;
    // Changing the color or shadow inside onDraw would otherwise schedule
    // another draw forever.
    private boolean drawing;

    public SubtitleTextView(Context context) {
        super(context);
    }

    public SubtitleTextView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public SubtitleTextView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    /** {@code color} is 0xRRGGBB; the effect is always drawn opaque. */
    public void setEffect(SubtitleStyle.Effect effect, int color, float density) {
        this.effect = effect;
        this.effectColor = 0xFF000000 | (color & 0xFFFFFF);
        this.density = density;
        if (effect == SubtitleStyle.Effect.SHADOW) {
            setShadowLayer(2f * density, 1.5f * density, 1.5f * density, effectColor);
        } else {
            setShadowLayer(0f, 0f, 0f, 0);
        }
        invalidate();
    }

    @Override
    public void invalidate() {
        if (!drawing) super.invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        drawing = true;
        try {
            switch (effect) {
                case OUTLINE:
                    drawOutlined(canvas);
                    break;
                case RAISED:
                case DEPRESSED:
                    drawEmbossed(canvas, effect == SubtitleStyle.Effect.RAISED);
                    break;
                default:
                    super.onDraw(canvas);
                    break;
            }
        } finally {
            drawing = false;
        }
    }

    private void drawOutlined(Canvas canvas) {
        int fill = getCurrentTextColor();
        Paint paint = getPaint();
        // Strokes straddle the glyph edge, so twice the visible width.
        float width = 3f * density;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(width);
        paint.setStrokeJoin(Paint.Join.ROUND);
        setTextColor(withAlphaOf(effectColor, fill));
        super.onDraw(canvas);
        paint.setStyle(Paint.Style.FILL);
        paint.setStrokeWidth(0f);
        setTextColor(fill);
        super.onDraw(canvas);
    }

    private void drawEmbossed(Canvas canvas, boolean raised) {
        float radius = 1.5f * density;
        float offset = radius / 2f;
        int up = raised ? 0xFFFFFFFF : effectColor;
        int down = raised ? effectColor : 0xFFFFFFFF;
        setShadowLayer(radius, -offset, -offset, up);
        super.onDraw(canvas);
        setShadowLayer(radius, offset, offset, down);
        super.onDraw(canvas);
        setShadowLayer(0f, 0f, 0f, 0);
    }

    /** The edge follows the text's opacity so faded text does not keep a solid outline. */
    private static int withAlphaOf(int rgb, int argbSource) {
        return (argbSource & 0xFF000000) | (rgb & 0xFFFFFF);
    }
}
