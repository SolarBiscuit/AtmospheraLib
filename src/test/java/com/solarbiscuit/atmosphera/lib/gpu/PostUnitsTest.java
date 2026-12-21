package com.solarbiscuit.atmosphera.lib.gpu;

import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 0.17.9: post-pass units stay above everything else the family binds and inside what GL 3.3 guarantees. */
class PostUnitsTest {
    @BeforeAll
    static void boot() {
        FamilyBoot.boot();
    }

    @Test
    void rangeFitsGl33AndClearsTheOtherUsers() {
        assertTrue(PostUnits.LAST < PostUnits.GL33_COMBINED_UNITS, "last unit past GL 3.3's 48");
        assertTrue(PostUnits.FIRST >= 12, "inside vanilla's tracked units 0..11");
        assertTrue(PostUnits.FIRST > TerrainSamplers.FIRST_UNIT + TerrainSamplers.MAX - 1, "over the legacy terrain units");
        assertTrue(PostUnits.FIRST > TerrainSamplers.FIRST_REQUESTED, "over the requested terrain units");
        assertEquals(47, PostUnits.LAST);
    }

    @Test
    void indexMapsToUnits() {
        assertEquals(32, PostUnits.unit(0));
        assertEquals(47, PostUnits.unit(15));
        assertEquals(0x84C0 + 32, PostUnits.texture(0));
        assertThrows(IllegalArgumentException.class, () -> PostUnits.unit(16));
        assertThrows(IllegalArgumentException.class, () -> PostUnits.unit(-1));
    }

    @Test
    void sunBrightnessIsClampedBrightness() {
        assertEquals(1f, FrameUniforms.sunBrightness(1f));
        assertEquals(0.2f, FrameUniforms.sunBrightness(0.2f), 1e-6f);
        assertEquals(0f, FrameUniforms.sunBrightness(-3f));
        assertEquals(1f, FrameUniforms.sunBrightness(7f));
        assertEquals(1f, FrameUniforms.sunBrightness(Float.NaN));
        assertTrue(FrameUniforms.sunBrightness(0.2f) < FrameUniforms.sunBrightness(1f), "night darker than noon");
    }
}
