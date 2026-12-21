package com.solarbiscuit.atmosphera.lib;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure functions of the feature mods (deep-dive 2026-12-20), reached by reflection: the other mods are on the test
 * runtime path, not the compile path. Gale 0.11.4 {@code FlightWind}, Atmosphera 0.18.6 {@code NightSky}.
 */
class FamilyPureFunctionsTest {
    private static Method method(String type, String name, Class<?>... args) throws Exception {
        return Class.forName(type).getMethod(name, args);
    }

    @Test
    void galeFlightNudgeIsBoundedForAnyServerStrength() throws Exception {
        String wind = "com.solarbiscuit.atmosphera.gale.flight.FlightWind";
        Method clamp = method(wind, "clampStrength", double.class);
        assertEquals(0.0, (double) clamp.invoke(null, Double.NaN));
        assertEquals(0.0, (double) clamp.invoke(null, Double.POSITIVE_INFINITY));
        assertEquals(0.0, (double) clamp.invoke(null, -1.0));
        assertEquals(2.0, (double) clamp.invoke(null, 1e30));
        assertEquals(1.5, (double) clamp.invoke(null, 1.5));
        Method nudge = method(wind, "nudge", double.class, double.class, double.class, double.class, double.class, double[].class);
        double[] out = new double[2];
        for (double strength : new double[] {Double.NaN, Double.POSITIVE_INFINITY, -5.0, 0.0}) {
            nudge.invoke(null, 1.0, 0.0, 0.5, 0.5, strength, out);
            assertArrayEquals(new double[] {0.0, 0.0}, out, "strength " + strength);
        }
        nudge.invoke(null, 1.0, 0.0, 1e9, 0.0, 1e30, out); // as strong as 2.0, no more
        double big = Math.hypot(out[0], out[1]);
        assertTrue(big <= 0.0015 * 2.0 * 1.0 + 1e-12, "nudge " + big);
        nudge.invoke(null, 1.0, 0.0, Double.NaN, 0.0, 1.0, out);
        assertArrayEquals(new double[] {0.0, 0.0}, out);
    }

    @Test
    void atmospheraNightPeriodNeverWalksForever() throws Exception {
        String sky = "com.solarbiscuit.atmosphera.atmosphera.sky.NightSky";
        Method index = method(sky, "nightIndex", long.class);
        Method find = method(sky, "findPeriod", long.class, long.class, long[].class);
        assertEquals(0L, (long) index.invoke(null, Long.MIN_VALUE));
        assertEquals(0L, (long) index.invoke(null, 0L));
        assertEquals(0L, (long) index.invoke(null, 29999L));
        assertEquals(1L, (long) index.invoke(null, 30000L));
        long folded = (long) index.invoke(null, Long.MAX_VALUE);
        assertTrue(folded >= 0 && folded < 1_000_000L, "folded " + folded);
        long[] out = new long[3];
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            for (long night : new long[] {0L, 5_000L, 999_999L, folded, (long) index.invoke(null, Long.MAX_VALUE - 1)}) {
                find.invoke(null, 0x1234_5678_9ABCL, night, out);
                assertTrue(out[0] <= night && night < out[0] + out[1], "night " + night + " in " + out[0] + "+" + out[1]);
                assertTrue(out[1] >= 14 && out[1] <= 29, "length " + out[1]);
            }
        });
        // Below the cap the periods are the ones before 0.18.6: they tile the nights from 0.
        long next = 0L;
        for (int k = 0; k < 50; k++) {
            find.invoke(null, 42L, next, out);
            assertEquals(next, out[0]);
            assertEquals(k, out[2]);
            next = out[0] + out[1];
        }
    }
}
