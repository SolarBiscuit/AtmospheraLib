package com.solarbiscuit.atmosphera.atmosphera.cloud;

import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Atmosphera 0.25.14 (AR-27, AR-28): when the clouds' memory goes, and which noise build counts. */
class CloudMemoryTest {
    @BeforeAll
    static void boot() {
        FamilyBoot.boot();
    }

    private static CloudNoise.Made made() {
        return new CloudNoise.Made(new byte[1], new byte[1]);
    }

    @AfterEach
    void none() {
        CloudNoise.giveUp();
    }

    @Test
    void aNoiseBuildThatWasGivenUpStoresNothing() {
        int first = CloudNoise.order();
        assertNotEquals(0, first);
        assertEquals(0, CloudNoise.order(), "one is on its way");
        CloudNoise.giveUp();
        assertFalse(CloudNoise.store(first, made()), "nobody waits for it");
        int second = CloudNoise.order();
        assertNotEquals(first, second);
        assertFalse(CloudNoise.store(first, made()), "the late one, while the next is on its way");
        assertNull(CloudNoise.take());
        CloudNoise.Made result = made();
        assertTrue(CloudNoise.store(second, result));
        assertSame(result, CloudNoise.take());
        assertNull(CloudNoise.take(), "taken once");
    }

    @Test
    void cloudsStayAMinuteInADimensionWithoutThem() {
        long minute = 60_000_000_000L;
        for (long left : new long[] {0L, -5L * minute, Long.MAX_VALUE - 3L}) { // nanoTime may be anything, and may wrap
            assertFalse(CloudPass.longGone(left, left));
            assertFalse(CloudPass.longGone(left + minute, left));
            assertTrue(CloudPass.longGone(left + minute + 1L, left));
        }
    }
}
