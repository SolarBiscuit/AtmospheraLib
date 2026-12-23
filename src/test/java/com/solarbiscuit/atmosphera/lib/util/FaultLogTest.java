package com.solarbiscuit.atmosphera.lib.util;

import com.solarbiscuit.atmosphera.lib.compat.lod.LodFogChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 0.19.2 (CN-LIB-2): a fault is logged once per source, and a broken LOD fog provider only loses its own fog. */
class FaultLogTest {
    @AfterEach
    void clear() {
        FaultLog.clear();
    }

    @Test
    void oncePerSource() {
        assertTrue(FaultLog.once("a", "x", new RuntimeException("test")));
        assertFalse(FaultLog.once("a", "x", new RuntimeException("test")));
        assertTrue(FaultLog.once("b", "x", new RuntimeException("test")));
    }

    @Test
    void changingNamesDoNotFillIt() {
        int logged = 0;
        for (int i = 0; i < 2 * FaultLog.MAX_SOURCES; i++) {
            logged += FaultLog.once("source " + i, "x", null) ? 1 : 0;
        }
        assertEquals(FaultLog.MAX_SOURCES, logged);
    }

    /** A mod built against another library version throws LinkageError, which used to end the frame. */
    @Test
    void aBrokenFogProviderOnlyLosesItsOwnFog() {
        boolean[] broken = {true};
        LodFogChain.register(new LodFogChain.Provider() {
            @Override
            public String id() {
                return "test:broken";
            }

            @Override
            public int vec4s() {
                return 0;
            }

            @Override
            public String glsl(int base) {
                return "";
            }

            @Override
            public void data(float[] out, int base) {
            }

            @Override
            public boolean ownsFog() {
                if (broken[0]) {
                    throw new NoSuchMethodError("test");
                }
                return false;
            }
        });
        try {
            float[] out = new float[32];
            LodFogChain.data(out);
            assertEquals(1f, out[29], "this frame's data is marked as written");
            assertFalse(LodFogChain.ownedNow());
            assertFalse(FaultLog.once("test:broken", "x", null), "it was logged already");
        } finally {
            broken[0] = false; // it stays registered: the other tests see a provider with no fog
        }
    }
}
