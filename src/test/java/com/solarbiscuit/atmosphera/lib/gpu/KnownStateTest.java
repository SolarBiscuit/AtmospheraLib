package com.solarbiscuit.atmosphera.lib.gpu;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 0.24.5: when a state save may go without asking the driver. */
class KnownStateTest {
    @BeforeEach
    void reset() {
        KnownState.reset();
    }

    /** One run of a stage with one save: what the driver has bound, and whether it was asked. */
    private static boolean asked(PostPasses.Stage stage, int bound, boolean stencil) {
        KnownState.stage(stage);
        boolean known = KnownState.known();
        if (known) {
            assertEquals(bound, KnownState.vertexArray());
            assertEquals(stencil, KnownState.stencil());
        } else {
            KnownState.answered(bound, stencil);
        }
        KnownState.stage(null);
        return !known;
    }

    private static void learn(PostPasses.Stage stage) {
        for (int i = 0; i < KnownState.CHECK; i++) {
            KnownState.bound(i % 7);
            assertTrue(asked(stage, i % 7, false));
        }
    }

    @Test
    void knownOnlyWhereItWasRight() {
        learn(PostPasses.Stage.SKY);
        KnownState.bound(5);
        assertFalse(asked(PostPasses.Stage.SKY, 5, false));
        assertTrue(asked(PostPasses.Stage.CLOUDS, 5, false), "another stage has to learn by itself");
    }

    @Test
    void asksNowAndThen() {
        learn(PostPasses.Stage.SKY);
        KnownState.bound(5);
        int asked = 0;
        for (int i = 0; i < 10 * KnownState.SPOT_EVERY; i++) {
            asked += asked(PostPasses.Stage.SKY, 5, false) ? 1 : 0;
        }
        assertEquals(10, asked);
    }

    @Test
    void oneMistakeEndsItForThatPlace() {
        KnownState.bound(5);
        assertTrue(asked(PostPasses.Stage.SKY, 9, false)); // bound by someone who goes past GlStateManager
        for (int i = 0; i < 2 * KnownState.CHECK; i++) {
            assertTrue(asked(PostPasses.Stage.SKY, 5, false));
        }
        learn(PostPasses.Stage.CLOUDS);
        KnownState.stage(PostPasses.Stage.CLOUDS);
        KnownState.answered(KnownState.vertexArray(), true); // somebody draws with the stencil test
        KnownState.stage(null);
        assertTrue(asked(PostPasses.Stage.CLOUDS, KnownState.vertexArray(), true));
    }

    @Test
    void theNextPassOfAStageKnowsWhatTheFirstRead() {
        KnownState.bound(5);
        KnownState.stage(PostPasses.Stage.SKY);
        assertFalse(KnownState.known());
        KnownState.answered(9, true);
        assertTrue(KnownState.known());
        assertEquals(9, KnownState.vertexArray());
        assertTrue(KnownState.stencil());
        KnownState.bound(3); // the pass drew with a vertex buffer of the game
        assertFalse(KnownState.known());
        KnownState.answered(3, true);
        KnownState.stage(null);
        KnownState.stage(PostPasses.Stage.SKY);
        assertFalse(KnownState.known(), "nothing is kept from one run to the next");
        KnownState.stage(null);
    }

    @Test
    void aDeletedArrayIsNoLongerBound() {
        KnownState.bound(5);
        KnownState.deleted(4);
        assertEquals(5, KnownState.vertexArray());
        KnownState.deleted(5);
        assertEquals(0, KnownState.vertexArray());
    }

    @Test
    void theSwitchAsksAlways() {
        learn(PostPasses.Stage.SKY);
        KnownState.askDriver = true;
        for (int i = 0; i < 100; i++) {
            assertTrue(asked(PostPasses.Stage.SKY, 1234, false)); // and does not spoil what was learned
        }
        KnownState.askDriver = false;
        KnownState.bound(5);
        assertFalse(asked(PostPasses.Stage.SKY, 5, false));
    }
}
