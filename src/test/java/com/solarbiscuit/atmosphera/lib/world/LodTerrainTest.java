package com.solarbiscuit.atmosphera.lib.world;

import com.solarbiscuit.atmosphera.lib.compat.lod.LodSectionKey;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The LOD terrain field between levels, and its section keys (0.18.0, WMS-003, COMPAT-005/006). */
class LodTerrainTest {
    @Test
    void sectionsInsideTheWorldBorderHaveTheirOwnKeys() {
        int edge = 30_000_000 / 32;
        Set<Long> keys = new HashSet<>();
        int n = 0;
        for (int lod = 0; lod < 5; lod++) {
            for (int x : new int[] {-edge, -(1 << 19), -1, 0, 1, (1 << 19), edge}) {
                for (int z : new int[] {-edge, -(1 << 19), -1, 0, 1, (1 << 19), edge}) {
                    for (int y : new int[] {-64, -1, 0, 1, 63}) {
                        keys.add(LodSectionKey.of(lod, x, y, z));
                        n++;
                    }
                }
            }
        }
        assertEquals(n, keys.size(), "two sections share a key");
    }

    @Test
    void leavingALevelStartsANewEpoch() {
        int before = LodTerrain.epoch();
        LodTerrain.clear();
        assertTrue(LodTerrain.epoch() != before, "late columns of the level left would be taken");
    }
}
