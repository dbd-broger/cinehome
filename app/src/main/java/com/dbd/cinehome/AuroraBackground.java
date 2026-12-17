package com.dbd.cinehome;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * The home screen's background: a diagonal base gradient plus three soft radial colour washes
 * that take their colour from the focused app or cover.
 *
 * Cheap and instant: the washes are rendered into a quarter-resolution bitmap (gradients are
 * smooth, so the upscale is invisible) and the screen only blits that texture. A palette change
 * renders the new bitmap once and cross-fades from the old one with a plain alpha, so the
 * animation costs two blits per frame and no gradient work.
 */
final class AuroraBackground extends Drawable {
    private static final int SCALE = 4;

    private final Paint base = new Paint();
    private final Paint washA = new Paint();
    private final Paint washB = new Paint();
    private final Paint washC = new Paint();
    private final Paint blit = new Paint(Paint.FILTER_BITMAP_FLAG);
    private Bitmap cache;
    private Bitmap previous;
    private float fade = 1f;

    /** Renders the new palette and starts an alpha cross-fade from the current one. */
    void setColors(int top, int bottom, int a, int b, int c) {
        Rect bounds = getBounds();
        if (bounds.isEmpty()) return;
        int w = Math.max(1, bounds.width() / SCALE);
        int h = Math.max(1, bounds.height() / SCALE);
        if (cache != null && (cache.getWidth() != w || cache.getHeight() != h)) {
            cache.recycle();
            cache = null;
        }
        if (cache != null) {
            if (previous != null) previous.recycle();
            previous = cache;
            fade = 0f;
        }
        cache = render(w, h, top, bottom, a, b, c);
        invalidateSelf();
    }

    /** 0 = show the old palette, 1 = the new one; at 1 the old bitmap is dropped. */
    void setCrossfade(float t) {
        fade = t;
        if (t >= 1f && previous != null) {
            previous.recycle();
            previous = null;
        }
        invalidateSelf();
    }

    @Override protected void onBoundsChange(Rect b) {
        if (cache != null && !b.isEmpty()) {
            cache.recycle();
            cache = null;
        }
    }

    private Bitmap render(int w, int h, int top, int bottom, int a, int b, int c) {
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        float fw = w, fh = h;
        base.setShader(new LinearGradient(0, 0, fw, fh, top, bottom, Shader.TileMode.CLAMP));
        // Top right, behind the Material shape: the strongest wash.
        washA.setShader(new RadialGradient(fw * 0.86f, fh * 0.08f, fw * 0.62f,
                withAlpha(a, 0.66f), withAlpha(a, 0f), Shader.TileMode.CLAMP));
        // Bottom left: a quieter accent under the dock.
        washB.setShader(new RadialGradient(fw * 0.05f, fh * 0.97f, fw * 0.52f,
                withAlpha(b, 0.34f), withAlpha(b, 0f), Shader.TileMode.CLAMP));
        // Centre right: the hue-shifted tone that makes it read as an aurora.
        washC.setShader(new RadialGradient(fw * 0.64f, fh * 0.66f, fw * 0.44f,
                withAlpha(c, 0.26f), withAlpha(c, 0f), Shader.TileMode.CLAMP));

        Canvas canvas = new Canvas(out);
        canvas.drawRect(0, 0, fw, fh, base);
        canvas.drawRect(0, 0, fw, fh, washA);
        canvas.drawRect(0, 0, fw, fh, washB);
        canvas.drawRect(0, 0, fw, fh, washC);
        return out;
    }

    private static int withAlpha(int color, float alpha) {
        return (color & 0x00FFFFFF) | (((int) (alpha * 255f)) << 24);
    }

    @Override public void draw(Canvas canvas) {
        if (cache == null) return;
        if (previous != null && fade < 1f) {
            blit.setAlpha(255);
            canvas.drawBitmap(previous, null, getBounds(), blit);
            blit.setAlpha((int) (fade * 255f));
            canvas.drawBitmap(cache, null, getBounds(), blit);
            blit.setAlpha(255);
        } else {
            canvas.drawBitmap(cache, null, getBounds(), blit);
        }
    }

    @Override public void setAlpha(int alpha) {
        blit.setAlpha(alpha);
    }

    @Override public void setColorFilter(ColorFilter filter) {
        blit.setColorFilter(filter);
    }

    @Override public int getOpacity() {
        return PixelFormat.OPAQUE;
    }
}
