package com.dbd.cinehome;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;

import dynamiccolor.DynamicScheme;
import dynamiccolor.MaterialDynamicColors;
import hct.Hct;
import scheme.SchemeFidelity;

/**
 * Material 3 dynamic colour for the home screen. The seed comes from the artwork itself: the
 * average colour of the picture (ignoring pure black and white). A picture without a colour of
 * its own - a black poster, a grey icon, a white card - gets a neutral grey seed, so the screen
 * stays grey instead of being tinted by a few skin-coloured pixels or by Material's purple
 * fallback.
 */
final class MaterialPalette {
    static final int DEFAULT_SEED = 0xFF6750A4; // Material baseline purple
    /** Used when the artwork has no colour of its own. */
    static final int NEUTRAL_SEED = 0xFF7C7C7C;
    /** The average colour has to be at least this colourful to tint the screen. */
    private static final double TINT_CHROMA = 24.0;

    private static final MaterialDynamicColors ROLES = new MaterialDynamicColors();

    final int seed;
    final int surface;          // page background
    final int surfaceBright;    // top of the background gradient
    final int container;        // the dock
    final int containerHigh;    // cards, selected button
    final int primary;          // accents
    final int onPrimary;
    final int primaryContainer;
    final int onSurface;
    final int onSurfaceVariant;
    final int inverseSurface;   // focused fill
    final int inverseOnSurface; // focused ink
    // Three tones for the aurora background: the artwork's own hue, plus two companions.
    final int washA;
    final int washB;
    final int washC;

    private MaterialPalette(int seed) {
        this.seed = seed;
        DynamicScheme s = new SchemeFidelity(Hct.fromInt(seed), true, 0.0);
        surface = ROLES.surfaceDim().getArgb(s);
        surfaceBright = ROLES.surfaceContainerHigh().getArgb(s);
        container = ROLES.surfaceContainer().getArgb(s);
        containerHigh = ROLES.surfaceContainerHighest().getArgb(s);
        primary = ROLES.primary().getArgb(s);
        onPrimary = ROLES.onPrimary().getArgb(s);
        primaryContainer = ROLES.primaryContainer().getArgb(s);
        onSurface = ROLES.onSurface().getArgb(s);
        onSurfaceVariant = ROLES.onSurfaceVariant().getArgb(s);
        inverseSurface = ROLES.inverseSurface().getArgb(s);
        inverseOnSurface = ROLES.inverseOnSurface().getArgb(s);

        // The washes follow the artwork's hue with a little more chroma and a mid tone; the
        // scheme's own containers are far too dark in a dark theme, which turns red into brown.
        Hct seedHct = Hct.fromInt(seed);
        double hue = seedHct.getHue();
        double tone = seedHct.getTone();
        double chroma = Math.min(88.0, seedHct.getChroma() * 1.15);
        // Keep the artwork's own lightness: a dark violet banner stays dark violet instead of
        // being pushed up to a bright blue. Only lift it enough to be visible on the dark base.
        double mainTone = Math.max(30.0, Math.min(50.0, tone + 8.0));
        washA = Hct.from(hue, chroma, mainTone).toInt();
        washB = Hct.from((hue + 20.0) % 360.0, chroma * 0.80, Math.max(32.0, mainTone - 10.0)).toInt();
        washC = Hct.from((hue + 340.0) % 360.0, chroma * 0.70, Math.max(28.0, mainTone - 16.0)).toInt();
    }

    static MaterialPalette of(int seed) {
        return new MaterialPalette(seed);
    }

    /** Copy constructor for the calm variant; seed differs so retint() treats it as new. */
    private MaterialPalette(MaterialPalette src, int seed) {
        this.seed = seed;
        surface = src.surface;
        surfaceBright = src.surface;
        container = src.container;
        containerHigh = src.containerHigh;
        primary = src.primary;
        onPrimary = src.onPrimary;
        primaryContainer = src.primaryContainer;
        onSurface = src.onSurface;
        onSurfaceVariant = src.onSurfaceVariant;
        inverseSurface = src.inverseSurface;
        inverseOnSurface = src.inverseOnSurface;
        // No coloured washes: the aurora stays a flat dark surface while backdrop art loads.
        washA = src.surface;
        washB = src.surface;
        washC = src.surface;
    }

    /**
     * A dark, wash-free variant of this palette (same surfaces and ink). Used while a Jellyfin
     * backdrop loads so no bright colour flash appears before the film still.
     */
    static MaterialPalette calmOf(MaterialPalette src, int seed) {
        return new MaterialPalette(src, seed);
    }

    /** The colour of an app's banner or icon. */
    static int seedFrom(Drawable art) {
        if (art == null) return NEUTRAL_SEED;
        Drawable.ConstantState state = art.getConstantState();
        Drawable copy = state != null ? state.newDrawable().mutate() : null;
        if (copy == null) return NEUTRAL_SEED;
        Bitmap small = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888);
        copy.setBounds(0, 0, 64, 36);
        copy.draw(new Canvas(small));
        int seed = seedFromBitmap(small);
        small.recycle();
        return seed;
    }

    /**
     * The average colour of the picture, ignoring pure black and white. Grey, black and white
     * artwork stays neutral; anything with a real colour tints the screen in that colour.
     */
    static int seedFromBitmap(Bitmap bmp) {
        int[] pixels = samplePixels(bmp);
        if (pixels == null) return NEUTRAL_SEED;

        // Rank the pixels by saturation and average the most colourful eighth of the picture:
        // the logo or poster colour decides, not the white text and the black background around
        // it. A picture with no colourful pixels stays neutral.
        float[] sat = new float[pixels.length];
        int usable = 0;
        for (int i = 0; i < pixels.length; i++) {
            int c = pixels[i];
            int pr = (c >> 16) & 0xFF, pg = (c >> 8) & 0xFF, pb = c & 0xFF;
            float luma = (0.2126f * pr + 0.7152f * pg + 0.0722f * pb) / 255f;
            if (luma < 0.08f || luma > 0.94f) {
                sat[i] = -1f;
                continue;
            }
            int max = Math.max(pr, Math.max(pg, pb));
            int min = Math.min(pr, Math.min(pg, pb));
            sat[i] = max == 0 ? 0f : (max - min) / (float) max;
            usable++;
        }
        if (usable < pixels.length / 10) return NEUTRAL_SEED;  // essentially black or white

        float[] sorted = sat.clone();
        java.util.Arrays.sort(sorted);
        int take = Math.max(32, pixels.length / 8);
        float threshold = Math.max(0.18f, sorted[Math.max(0, sorted.length - take)]);
        double r = 0, g = 0, b = 0;
        int n = 0;
        for (int i = 0; i < pixels.length; i++) {
            if (sat[i] < threshold) continue;
            int c = pixels[i];
            r += (c >> 16) & 0xFF;
            g += (c >> 8) & 0xFF;
            b += c & 0xFF;
            n++;
        }
        if (n == 0) return NEUTRAL_SEED;
        int mean = 0xFF000000 | (((int) (r / n)) << 16) | (((int) (g / n)) << 8) | ((int) (b / n));
        return Hct.fromInt(mean).getChroma() >= TINT_CHROMA ? mean : NEUTRAL_SEED;
    }

    /** Kept for the player: same rules as any other artwork. */
    static int dominantFromBitmap(Bitmap bmp) {
        return seedFromBitmap(bmp);
    }

    private static int[] samplePixels(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled() || bmp.getWidth() <= 0 || bmp.getHeight() <= 0) {
            return null;
        }
        int w = 64, h = 36;
        Bitmap scaled = (bmp.getWidth() == w && bmp.getHeight() == h)
                ? bmp
                : Bitmap.createScaledBitmap(bmp, w, h, true);
        int[] pixels = new int[w * h];
        scaled.getPixels(pixels, 0, w, 0, 0, w, h);
        if (scaled != bmp) scaled.recycle();
        return pixels;
    }
}
