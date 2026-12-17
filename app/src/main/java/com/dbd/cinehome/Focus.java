package com.dbd.cinehome;

import android.content.Context;
import android.util.TypedValue;

/**
 * Material 3 Expressive shape scale, in dp: cards 32, media 20, focused media get a 3 dp ring
 * 6 dp outside the item while the item grows and its corners tighten.
 */
final class Focus {
    static final int CARD = 32, MEDIA = 20, RING = 6, STROKE = 3;

    private Focus() {
    }

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }
}
