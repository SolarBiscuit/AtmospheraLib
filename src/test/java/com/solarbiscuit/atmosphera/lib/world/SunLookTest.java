package com.solarbiscuit.atmosphera.lib.world;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 0.22.0: the numbers behind the drawn sun. */
class SunLookTest {
    @AfterEach
    void defaults() {
        SunLook.options(SunLook.Style.RADIANT, 1, 1, false);
    }

    @Test
    void aHighSunIsNearlyWhiteAndALowOneIsWarm() {
        float[] noon = new float[3];
        float[] low = new float[3];
        float through = SunLook.byHeight(1f, noon);
        float little = SunLook.byHeight(0.05f, low);
        assertEquals(1f, through, 1e-4f);
        assertTrue(little < 0.5f && little > 0.1f, "light on the horizon: " + little);
        assertTrue(noon[2] > 0.85f && low[2] < 0.4f, noon[2] + " " + low[2]);
        assertEquals(0f, SunLook.byHeight(-0.2f, low), 1e-6f);
    }

    @Test
    void theColorChangesWithoutAJump() {
        float[] a = new float[3];
        float[] b = new float[3];
        for (float y = -0.2f; y < 1f; y += 0.002f) {
            float la = SunLook.byHeight(y, a);
            float lb = SunLook.byHeight(y + 0.002f, b);
            assertTrue(lb >= la - 1e-5f && lb - la < 0.03f, "light at " + y);
            assertTrue(Math.abs(a[1] - b[1]) < 0.01f && Math.abs(a[2] - b[2]) < 0.01f, "color at " + y);
        }
    }

    @Test
    void theAirsColorIsSoftenedAndItsLargestChannelIsOne() {
        float[] tint = new float[3];
        SunLook.fromAir(new float[]{0.4f, 0.1f, 0.01f}, tint);
        assertEquals(1f, tint[0], 1e-5f);
        assertTrue(tint[1] > 0.25f && tint[2] > 0.025f && tint[2] < tint[1]);
        SunLook.fromAir(new float[3], tint);
        assertTrue(Float.isFinite(tint[0] + tint[1] + tint[2]));
    }

    @Test
    void optionsOutsideTheirRangeDoNotReachTheShader() {
        SunLook.options(SunLook.Style.RADIANT, Double.NaN, -4, false);
        assertTrue(Float.isFinite(SunLook.core()));
        assertEquals(0f, SunLook.glare(), 1e-6f);
        assertTrue(SunLook.reach(0.01f, 1f) < 0.03f, "no glare: only the disc");
    }
}
