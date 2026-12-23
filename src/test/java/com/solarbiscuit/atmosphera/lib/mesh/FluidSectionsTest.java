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

    private static long region(int chunkX, int chunkZ) {
        return net.minecraft.core.SectionPos.asLong(chunkX, 0, chunkZ);
    }

    /** 0.19.2 (CN-LIB-3): a long flight does not pile up regions; one whose chunks may still be loaded keeps its marks. */
    @Test
    void regionsFarBehindAreForgotten() {
        for (int x = 0; x <= 8000; x += 8) {
            build(region(x, -8), 3, true);
            build(region(x, -8), 64, true);
        }
        assertEquals(2002, FluidSections.marked());
        FluidSections.prune(8000, 0, 12);
        assertEquals(11, FluidSections.regions(), "80 chunks each way, a region every 8");
        assertEquals(22, FluidSections.marked());
        assertTrue(FluidSections.has(FluidSections.region(region(7920, -8)), 64));
        assertNull(FluidSections.region(region(7912, -8)));
        long[] held = FluidSections.region(region(8000, -8));
        FluidSections.prune(8000, 0, 12);
        assertSame(held, FluidSections.region(region(8000, -8)));
        FluidSections.prune(-8000, 0, 64);
        assertEquals(0, FluidSections.regions());
        assertEquals(0, FluidSections.marked());
    }

    /** 0.19.2 (CN-LIB-3): a build that ends after its level was left marks nothing in the next one. */
    @Test
    void aBuildOfTheLevelLeftBehindIsNotRecorded() {
        FluidSections.begin();
        FluidSections.mark();
        FluidSections.clear();
        FluidSections.end(5, 70);
        assertNull(FluidSections.region(5));
        assertEquals(0, FluidSections.marked());
        build(5, 70, true);
        assertEquals(1, FluidSections.marked(), "the next level's builds count");
    }

    @Test
    void theNextLevelHasNotSeenWater() {
        FluidSections.seen(10);
        assertTrue(FluidSections.seenRecently(11));
        FluidSections.clear();
        assertFalse(FluidSections.seenRecently(11));
    }
}
