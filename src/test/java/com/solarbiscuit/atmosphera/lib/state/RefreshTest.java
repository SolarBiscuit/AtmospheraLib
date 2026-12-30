package com.solarbiscuit.atmosphera.lib.state;

import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** 0.18.0 (CORE-009, MIXOPT-014): a listener that asks for a refresh does not start one inside the other. */
class RefreshTest {
    private static int depth;
    private static int deepest;
    private static int calls;
    private static boolean lockHeld;

    @Test
    void aListenerMayAskForARefresh() throws Exception {
        FamilyBoot.boot();
        FamilyBoot.withRegistries(RefreshTest::refresh); // Lumis's ore glow listens too, and loads the registries for every later test
    }

    private static void refresh() {
        AtmosState.refreshNow(); // whatever the first snapshot changes
        AtmosState.addListener((state, tier) -> {
            calls++;
            deepest = Math.max(deepest, ++depth);
            lockHeld |= Thread.holdsLock(AtmosState.class);
            if (calls < 5) {
                AtmosState.refreshNow();
                AtmosState.beforeRendererReload();
            }
            depth--;
        });
        AtmosState.refreshNow();
        assertEquals(1, deepest, "a refresh inside a refresh");
        assertEquals(1, calls);
        assertFalse(lockHeld, "listeners ran under the lock");
        AtmosState.tick(1); // the one asked for meanwhile
        assertEquals(2, calls);
        calls = 5;
    }
}
