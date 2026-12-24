package com.solarbiscuit.atmosphera.lib.world;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Lib 0.19.3: the whiteout's level shared between the mods. */
class SnowSignalTest {
    @AfterEach
    void clear() {
        SnowSignal.clear();
        SandSignal.clear();
    }

    @Test
    void aValueLastsTwoFrames() {
        assertFalse(SnowSignal.live(100));
        SnowSignal.set(100, 0.6f);
        for (long frame = 100; frame <= 102; frame++) {
            assertTrue(SnowSignal.live(frame), "frame " + frame);
            assertEquals(0.6f, SnowSignal.level(frame));
        }
        assertFalse(SnowSignal.live(103));
        assertEquals(0f, SnowSignal.level(103));
        assertFalse(SnowSignal.live(99), "a value from a later frame is not one from now");
    }

    @Test
    void valuesStayInRange() {
        SnowSignal.set(1, Float.NaN);
        assertEquals(0f, SnowSignal.level(1));
        SnowSignal.set(1, 7f);
        assertEquals(1f, SnowSignal.level(1));
        SnowSignal.setFogShare(1, -2f);
        assertEquals(0f, SnowSignal.fogShare(1));
        SnowSignal.setFogShare(1, 0.5f);
        assertEquals(0.5f, SnowSignal.fogShare(3));
        assertEquals(0f, SnowSignal.fogShare(4));
    }

    @Test
    void snowAndSandDoNotMix() {
        SandSignal.set(5, 1f, SandRule.Kind.SAND);
        assertFalse(SnowSignal.live(5));
        SnowSignal.set(5, 0.4f);
        SandSignal.clear();
        assertEquals(0.4f, SnowSignal.level(5));
        SnowSignal.clear();
        assertFalse(SnowSignal.live(5));
        assertEquals(0f, SnowSignal.fogShare(5));
    }
}
