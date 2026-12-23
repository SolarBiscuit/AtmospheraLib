package com.solarbiscuit.atmosphera.lib.compat.lod;

/**
 * 0.18.0 (WMS-003): one LOD section as a map key: 4 bits of level, 24 of x and z, 12 of y. A level-0 section is 32 blocks,
 * so x and z wrap at 2^24 sections, far outside the world border (20 bits, as before, wrapped inside it).
 */
public final class LodSectionKey {
    private LodSectionKey() {
    }

    public static long of(int lod, int x, int y, int z) {
        return ((long) lod & 0xF) << 60 | ((long) x & 0xFFFFFF) << 36 | ((long) y & 0xFFF) << 24 | ((long) z & 0xFFFFFF);
    }
}
