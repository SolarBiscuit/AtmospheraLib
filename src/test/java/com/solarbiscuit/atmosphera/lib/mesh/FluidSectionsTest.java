package com.solarbiscuit.atmosphera.lib.mesh;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which sections hold marked water (0.18.0, MIXOPT-012: what the render thread holds is never written again). */
class FluidSectionsTest {
    private static void build(long region, int section, boolean water) {
        FluidSections.begin();
        if (water) {
            FluidSections.mark();
        }
        FluidSections.end(region, section);
    }

    @AfterEach
    void clear() {
        FluidSections.clear();
    }

    @Test
    void aHandedOutArrayStaysAsItWas() {
        build(5, 70, true);
        long[] held = FluidSections.region(5);
        assertTrue(FluidSections.has(held, 70));
        build(5, 200, true);
        assertFalse(FluidSections.has(held, 200), "written while the render thread may read it");
        assertTrue(FluidSections.has(FluidSections.region(5), 70) && FluidSections.has(FluidSections.region(5), 200));
        assertEquals(2, FluidSections.marked());
        long[] same = FluidSections.region(5);
        build(5, 200, true);
        assertSame(same, FluidSections.region(5), "nothing changed, nothing allocated");
        build(5, 70, false);
        build(5, 200, false);
        assertNull(FluidSections.region(5));
        assertEquals(0, FluidSections.marked());
    }

    @Test
    void theNextLevelHasNotSeenWater() {
        FluidSections.seen(10);
        assertTrue(FluidSections.seenRecently(11));
        FluidSections.clear();
        assertFalse(FluidSections.seenRecently(11));
    }
}
