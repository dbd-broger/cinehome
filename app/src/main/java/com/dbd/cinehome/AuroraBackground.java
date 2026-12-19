package com.dbd.cinehome;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

import java.util.Random;

/**
 * The home screen's background: a diagonal base gradient plus three soft radial colour washes
 * that take their colour from the focused app or cover.
 *
 * Cheap and instant: the washes are rendered into a quarter-resolution bitmap (gradients are
 * smooth, so the upscale is invisible) and the screen only blits that texture. A palette change
 * renders the new bitmap once and cross-fades from the old one with a plain alpha, so the
 * animation costs two blits per frame and no gradient work.
 *
 * A focused Jellyfin item adds a full-resolution backdrop art layer, prepared once off the main
 * thread (scrim already baked in). It is drawn above the washes, centre-cropped and filtered,
 * and cross-faded with the same alpha mechanism. A subtle vignette is baked into the washes
 * and a static film grain tile (one textured full-screen draw, no animation) adds depth.
 */
final class AuroraBackground extends Drawable {
    private static final int SCALE = 4;
    /** Backdrop cross-fade: slower than the 110 ms retint so the art arrives gently. */
    private static final long BACKDROP_FADE_MS = 350;
    private static final int GRAIN_SIZE = 128;

    private final Paint base = new Paint();
    private final Paint washA = new Paint();
    private final Paint washB = new Paint();
    private final Paint washC = new Paint();
    private final Paint vignette = new Paint();
    private final Paint grain = new Paint();
    private final Paint blit = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint artOpaque = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint artFade = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect artSrc = new Rect();
    private final RectF artDst = new RectF();
    private Bitmap cache;
    private Bitmap previous;
    private float fade = 1f;
    // Caller-owned bitmaps (they live in the prepared-backdrop LRU): never recycled here.
    private Bitmap backdrop;
    private Bitmap backdropPrevious;
    private float backdropFade = 0f;
    private float backdropPreviousAlpha = 1f;
    private ValueAnimator backdropAnimator;

    AuroraBackground() {
        grain.setShader(new BitmapShader(grainTile(), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
    }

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

    /**
     * Shows a prepared full-screen backdrop bitmap (scrim already baked in), or fades the
     * current one out when null.
     */
    void setBackdrop(Bitmap src) {
        if (src == null) {
            fadeBackdropOut();
            return;
        }
        cancelBackdropAnimation();
        backdropPrevious = null;
        if (backdrop != null && backdropFade > 0.01f) {
            backdropPrevious = backdrop;
            backdropPreviousAlpha = backdropFade;
        }
        backdrop = src;
        backdropFade = 0f;
        animateBackdrop(1f);
    }

    private void fadeBackdropOut() {
        if (backdrop == null) return;
        cancelBackdropAnimation();
        backdropPrevious = null;
        backdropPreviousAlpha = 1f;
        animateBackdrop(0f);
    }

    private void cancelBackdropAnimation() {
        ValueAnimator a = backdropAnimator;
        backdropAnimator = null;
        if (a != null) a.cancel();
    }

    private void animateBackdrop(final float target) {
        if (backdropFade == target) {
            if (target <= 0f) finishBackdropFade(target);
            invalidateSelf();
            return;
        }
        ValueAnimator anim = ValueAnimator.ofFloat(backdropFade, target);
        anim.setDuration(BACKDROP_FADE_MS);
        anim.setInterpolator(Motion.DEFAULT_EFFECTS);
        anim.addUpdateListener(a -> {
            backdropFade = (Float) a.getAnimatedValue();
            if (backdropFade >= 1f) backdropPrevious = null;
            invalidateSelf();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (backdropAnimator != animation) return;
                backdropAnimator = null;
                finishBackdropFade(target);
                invalidateSelf();
            }
        });
        backdropAnimator = anim;
        anim.start();
    }

    private void finishBackdropFade(float target) {
        if (target <= 0f) {
            backdropFade = 0f;
            backdrop = null;
        } else {
            backdropFade = 1f;
        }
        backdropPrevious = null;
        backdropPreviousAlpha = 1f;
    }

    @Override protected void onBoundsChange(Rect b) {
        cancelBackdropAnimation();
        if (cache != null && !b.isEmpty()) {
            cache.recycle();
            cache = null;
        }
        if (previous != null) {
            previous.recycle();
            previous = null;
        }
        backdrop = null;
        backdropPrevious = null;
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
        drawVignette(canvas, fw, fh);
        return out;
    }

    /** Soft radial darkening of the edges, baked once per render; kept subtle. */
    private void drawVignette(Canvas canvas, float fw, float fh) {
        float r = (float) Math.hypot(fw, fh) * 0.62f;
        vignette.setShader(new RadialGradient(fw * 0.5f, fh * 0.48f, r,
                new int[]{0x00000000, 0x00000000, 0x80000000},
                new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, fw, fh, vignette);
    }

    /** Monochrome noise tile (alpha up to ~4%), generated once with a fixed seed. */
    private static Bitmap grainTile() {
        int size = GRAIN_SIZE;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        int[] px = new int[size * size];
        Random r = new Random(0x5EEDL);
        for (int i = 0; i < px.length; i++) {
            int a = r.nextInt(11);
            int v = r.nextBoolean() ? 0xFF : 0x00;
            px[i] = (a << 24) | (v << 16) | (v << 8) | v;
        }
        bmp.setPixels(px, 0, size, 0, 0, size, size);
        return bmp;
    }

    private static int withAlpha(int color, float alpha) {
        return (color & 0x00FFFFFF) | (((int) (alpha * 255f)) << 24);
    }

    /** Draws the backdrop centre-cropped to the bounds, optionally alpha-blended. */
    private void drawBackdrop(Canvas canvas, Bitmap bmp, int alpha) {
        Rect dst = getBounds();
        float bw = bmp.getWidth(), bh = bmp.getHeight();
        if (bw <= 0 || bh <= 0) return;
        float fw = dst.width(), fh = dst.height();
        float k = Math.max(fw / bw, fh / bh);
        float dw = bw * k, dh = bh * k;
        float left = dst.left + (fw - dw) * 0.5f;
        float top = dst.top + (fh - dh) * 0.5f;
        artSrc.set(0, 0, (int) bw, (int) bh);
        artDst.set(left, top, left + dw, top + dh);
        Paint p = alpha >= 255 ? artOpaque : artFade;
        if (p == artFade) p.setAlpha(alpha);
        canvas.drawBitmap(bmp, artSrc, artDst, p);
    }

    @Override public void draw(Canvas canvas) {
        if (cache == null) return;
        // An opaque backdrop covers the washes completely: skip the hidden full-screen blit.
        boolean coveredByBackdrop = backdrop != null && backdropFade >= 1f && backdropPrevious == null;
        if (!coveredByBackdrop) {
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
        if (backdropPrevious != null) {
            drawBackdrop(canvas, backdropPrevious, (int) (backdropPreviousAlpha * 255f));
        }
        if (backdrop != null && backdropFade > 0f) {
            drawBackdrop(canvas, backdrop, (int) (backdropFade * 255f));
        }
        // Static, anchored film grain: one textured full-screen draw, never animated. The
        // extra full-screen pass costs ~5 ms of fill rate on a weak TV GPU, so it is only
        // painted while the background is settled; during a cross-fade the grain disappears
        // for a few frames, which is invisible at 4% alpha.
        boolean settled = (previous == null || fade >= 1f) && backdropAnimator == null;
        if (settled) canvas.drawRect(getBounds(), grain);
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
