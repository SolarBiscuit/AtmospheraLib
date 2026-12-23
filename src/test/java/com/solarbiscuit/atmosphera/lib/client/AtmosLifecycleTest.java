package com.solarbiscuit.atmosphera.lib.client;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** 0.19.0: every hook runs, in order, whatever the one before did. */
class AtmosLifecycleTest {
    @Test
    void aFailingHookDoesNotStopTheNext() {
        List<String> ran = new ArrayList<>();
        AtmosLifecycle.onShutdown("test", () -> ran.add("a"));
        AtmosLifecycle.onShutdown("test", () -> {
            throw new NoClassDefFoundError("gone");
        });
        AtmosLifecycle.onShutdown("test", () -> ran.add("b"));
        AtmosLifecycle.shutdown();
        assertEquals(List.of("a", "b"), ran);
        assertFalse(AtmosLifecycle.attempt("test", () -> {
            throw new IllegalStateException("expected in this test");
        }));
    }

    @Test
    void leavingSaysHow() {
        List<String> seen = new ArrayList<>();
        AtmosLifecycle.onLeave("test", (dimension, disconnect) -> seen.add(dimension + " " + disconnect));
        AtmosClient.onLeaveLevel(() -> seen.add("old"));
        AtmosLifecycle.left(null, true);
        AtmosLifecycle.left(null, false);
        assertEquals(List.of("null true", "old", "null false", "old"), seen);
    }
}
