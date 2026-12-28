package com.solarbiscuit.atmosphera.lib.state;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 0.23.7 (LB-14): when requests for a chunk rebuild become a restart of the renderer, and when they need none. */
class ChunkRebuildsTest {
    private final ChunkRebuilds.Requests requests = new ChunkRebuilds.Requests();

    /** A world being played: the renderer has started and a frame was drawn. */
    private void playing() {
        requests.rendererRestarts();
        assertNull(requests.frameStarts(true));
    }

    @Test
    void manyRequestsAreOneRestart() {
        playing();
        requests.add("ores");
        requests.add("puddles");
        requests.add("ores");
        assertEquals("ores; puddles", requests.frameStarts(true));
        assertNull(requests.frameStarts(true), "asked for once");
    }

    @Test
    void aRequestDuringTheRestartWaitsForTheNextFrame() {
        playing();
        requests.add("ores");
        assertEquals("ores", requests.frameStarts(true));
        requests.rendererRestarts(); // the restart just asked for
        requests.add("puddles"); // a table that changed while it ran
        assertEquals("puddles", requests.frameStarts(true));
    }

    @Test
    void theLoginNeedsNoRestart() {
        playing(); // the world before
        requests.rendererRestarts(); // the new level
        requests.add("ores");
        requests.add("leaves");
        assertEquals("ores; leaves", requests.loggedIn());
        assertNull(requests.frameStarts(true));
    }

    @Test
    void aLoginAfterAFrameKeepsItsRequests() {
        playing(); // something drew a frame between the new level and the login
        requests.add("ores");
        assertNull(requests.loggedIn());
        assertEquals("ores", requests.frameStarts(true));
    }

    @Test
    void tagsAfterTheLoginAreOneRestart() {
        requests.rendererRestarts();
        requests.add("login");
        requests.loggedIn();
        requests.add("leaves, tags");
        requests.add("puddles, tags");
        assertEquals("leaves, tags; puddles, tags", requests.frameStarts(true));
    }

    @Test
    void aRestartFromElsewhereAnswersAll() {
        playing();
        requests.add("ores");
        requests.rendererRestarts(); // F3+A, a video setting, a shader pack
        assertNull(requests.frameStarts(true));
    }

    @Test
    void withoutALevelTheyAreDropped() {
        playing();
        requests.add("ores");
        assertNull(requests.frameStarts(false));
        assertNull(requests.frameStarts(true), "the next world has nothing to do with it");
    }

    @Test
    void framesWithoutALevelDoNotCount() {
        requests.rendererRestarts();
        assertNull(requests.frameStarts(false));
        requests.add("ores");
        assertEquals("ores", requests.loggedIn());
    }

    /** Threads ask while frames go by: after the last request there is always a restart that came later. */
    @Test
    void noRequestIsLostBetweenThreads() throws InterruptedException {
        playing();
        int threads = 4;
        int each = 20_000;
        AtomicInteger published = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(threads);
        for (int t = 0; t < threads; t++) {
            Thread thread = new Thread(() -> {
                for (int i = 0; i < each; i++) {
                    published.incrementAndGet(); // the table first, then the request
                    requests.add("table");
                }
                done.countDown();
            });
            thread.setDaemon(true);
            thread.start();
        }
        int built = 0;
        int restarts = 0;
        boolean last;
        do {
            last = done.getCount() == 0;
            if (requests.frameStarts(true) != null) {
                requests.rendererRestarts();
                built = published.get(); // chunks are built with what is published now
                restarts++;
            }
        } while (!last);
        assertEquals(threads * each, built, "chunks left with an old table");
        assertTrue(restarts > 0);
    }
}
