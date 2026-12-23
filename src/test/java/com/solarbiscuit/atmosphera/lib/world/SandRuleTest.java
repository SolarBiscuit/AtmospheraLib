package com.solarbiscuit.atmosphera.lib.world;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static com.solarbiscuit.atmosphera.lib.world.SandRule.Kind.DUST;
import static com.solarbiscuit.atmosphera.lib.world.SandRule.Kind.NONE;
import static com.solarbiscuit.atmosphera.lib.world.SandRule.Kind.RED_SAND;
import static com.solarbiscuit.atmosphera.lib.world.SandRule.Kind.SAND;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Lib 0.17.10: where sand and dust blow, and the storm's level shared between the mods. */
class SandRuleTest {
    @AfterEach
    void clear() {
        SandSignal.clear();
    }

    private static SandRule.Kind of(boolean rains, boolean never, boolean dust, boolean badlands, boolean sandy, float temperature) {
        return SandRule.Decision.of(rains, never, dust, badlands, sandy, temperature);
    }

    @Test
    void everyKindOfLand() {
        assertEquals(SAND, of(false, false, false, false, true, 2.0f), "desert");
        assertEquals(RED_SAND, of(false, false, false, true, true, 2.0f), "badlands (Forge tags them sandy too)");
        assertEquals(DUST, of(false, false, true, false, false, 2.0f), "savanna: hot and dry, but dust");
        assertEquals(NONE, of(false, true, false, false, false, 2.0f), "Scrubland: hot and dry, tagged no_sandstorm");
        assertEquals(SAND, of(false, false, false, false, false, 1.5f), "a modded hot dry biome");
        assertEquals(NONE, of(false, false, false, false, false, 1.0f), "dry but not hot");
        assertEquals(SAND, of(false, false, false, false, true, 0.85f), "BOP Dryland: tagged sandy, not hot");
    }

    @Test
    void nothingBlowsWhereRainOrSnowFalls() {
        assertEquals(NONE, of(true, false, false, false, true, 0.8f), "beach: tagged sandy, but it rains there");
        assertEquals(NONE, of(true, false, true, true, true, 2.0f), "whatever its tags say");
    }

    @Test
    void theTagThatForbidsStormsComesFirst() {
        assertEquals(NONE, of(false, true, true, true, true, 2.0f));
    }

    @Test
    void signalIsForgottenWhenItsWriterStops() {
        assertFalse(SandSignal.live(100));
        SandSignal.set(100, 0.6f, DUST);
        for (long frame = 100; frame <= 102; frame++) {
            assertTrue(SandSignal.live(frame), "frame " + frame);
            assertEquals(0.6f, SandSignal.level(frame));
            assertEquals(DUST, SandSignal.kind(frame));
        }
        assertFalse(SandSignal.live(103));
        assertEquals(0f, SandSignal.level(103));
        assertEquals(NONE, SandSignal.kind(103));
        assertFalse(SandSignal.live(99), "a value from a later frame is not one from now");
    }

    @Test
    void signalTakesNoBrokenLevels() {
        SandSignal.set(1, Float.NaN, SAND);
        assertEquals(0f, SandSignal.level(1));
        SandSignal.set(1, 7f, SAND);
        assertEquals(1f, SandSignal.level(1));
        SandSignal.setFogShare(1, -2f);
        assertEquals(0f, SandSignal.fogShare(1));
        SandSignal.setFogShare(1, 0.5f);
        assertEquals(0.5f, SandSignal.fogShare(3));
        assertEquals(0f, SandSignal.fogShare(4));
    }

    @Test
    void clearForgetsBothSides() {
        SandSignal.set(5, 1f, SAND);
        SandSignal.setFogShare(5, 1f);
        SandSignal.clear();
        assertFalse(SandSignal.live(5));
        assertEquals(0f, SandSignal.fogShare(5));
    }
}
