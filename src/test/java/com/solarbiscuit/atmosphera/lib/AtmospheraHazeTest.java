package com.solarbiscuit.atmosphera.lib;

import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Atmosphera 0.22.0: the haze grows with the LODs' reach and leaves far land an outline (by reflection, as {@link LumisLogicTest}). */
class AtmospheraHazeTest {
    private static Method half;
    private static Method limit;
    private static Object view;
    private static Object fixed;

    @BeforeAll
    static void find() throws Exception {
        FamilyBoot.boot();
        Class<?> haze = Class.forName("com.solarbiscuit.atmosphera.atmosphera.air.HazePass");
        Class<?> reach = Class.forName("com.solarbiscuit.atmosphera.atmosphera.air.HazePass$Reach");
        view = reach.getField("VIEW").get(null);
        fixed = reach.getField("FIXED").get(null);
        half = haze.getDeclaredMethod("halfDistance", reach, float.class);
        half.setAccessible(true);
        limit = haze.getDeclaredMethod("limit", float.class, float.class);
        limit.setAccessible(true);
    }

    private static float half(Object reach, float lodFar) throws Exception {
        return (float) half.invoke(null, reach, lodFar);
    }

    private static float limit(float option, float weather) throws Exception {
        return (float) limit.invoke(null, option, weather);
    }

    @Test
    void theHazeStretchesWithTheLods() throws Exception {
        assertEquals(2600f, half(fixed, 20000f));
        assertEquals(2600f, half(view, 0f), "no LODs");
        assertEquals(2600f, half(view, Float.NaN));
        assertEquals(2600f, half(view, 4096f), 0.5f);
        assertEquals(5200f, half(view, 8192f), 1f);
        assertEquals(2600f, half(view, 2496f), "a shorter view is no hazier than before");
        assertTrue(half(view, 1e9f) < 50000f);
    }

    @Test
    void farLandKeepsAnOutlineInClearAirOnly() throws Exception {
        assertEquals(0.85f, limit(0.85f, 0f), 1e-6f);
        assertEquals(1f, limit(0.85f, 1f), 1e-6f, "a blizzard hides everything");
        assertEquals(1f, limit(1f, 0f), 1e-6f);
        assertTrue(limit(0f, 0f) >= 0.05f, "never a division by zero");
        float before = 0f;
        for (float w = 0f; w <= 1f; w += 0.1f) {
            float now = limit(0.6f, w);
            assertTrue(now >= before);
            before = now;
        }
    }
}
