package com.solarbiscuit.atmosphera.lib.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The lib's small helpers at their edges (0.18.0, CORE-010 and others). */
class UtilTest {
    @Test
    void aFileThatFailsIsTriedAgainAndThenLeftUntilItsNextEdit() {
        ReadRetry retry = new ReadRetry();
        for (int i = 1; i <= ReadRetry.TRIES; i++) {
            assertFalse(retry.givenUp(), "given up after " + (i - 1));
            retry.failed(100);
            assertEquals(i == 1, retry.first(), "only the first failure is logged");
        }
        assertTrue(retry.givenUp());
        retry.failed(200);
        assertFalse(retry.givenUp(), "an edit starts over");
        assertTrue(retry.first());
    }

    @Test
    void easingNeverLeavesItsRange() {
        for (float dt : new float[] {0f, 0.016f, 1f, 1000f}) {
            for (float tau : new float[] {0f, 1e-6f, 1f}) {
                float v = AtmosMath.approach(0f, 1f, dt, tau);
                assertTrue(v >= 0f && v <= 1f, "dt " + dt + " tau " + tau + " gives " + v);
            }
        }
        for (float x : new float[] {-1f, 0f, 0.5f, 1f, 2f}) {
            float v = AtmosMath.smoothstep(1f, 1f, x);
            assertTrue(v >= 0f && v <= 1f, "an empty range at " + x + " gives " + v);
        }
    }
}
