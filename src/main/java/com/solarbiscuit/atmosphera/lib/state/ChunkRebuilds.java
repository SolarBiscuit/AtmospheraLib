package com.solarbiscuit.atmosphera.lib.state;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 0.23.7 "One chunk rebuild per join" (LB-14): the one way for a mod of the family to have every chunk built again, for
 * example because a table that its mesh hook reads has changed. Publish the new table first, then call {@link #request}.
 * <p>
 * Each mod used to call {@code LevelRenderer.allChanged()} itself. The first join of a session changed four tables (ores,
 * waving blocks twice, puddles): four restarts of the chunk renderer, and NeoVoxy's LOD renderer was built twice. Now all
 * requests up to the next frame become one restart, and none at all while no chunk can have been built with the old table.
 */
public final class ChunkRebuilds {
    private static final Requests REQUESTS = new Requests();

    private ChunkRebuilds() {
    }

    /** Asks for every chunk to be built again at the start of the next frame. Any thread. */
    public static void request(String reason) {
        REQUESTS.add(reason);
    }

    /** Render tick start: sends the waiting requests as one restart. */
    public static void frameStarts() {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        String reasons = REQUESTS.frameStarts(level != null && mc.levelRenderer != null && !AtmosClient.leaving(level));
        if (reasons != null) {
            AtmospheraLib.LOGGER.info("[Atmosphera] Rebuilding chunks: {}.", reasons);
            mc.levelRenderer.allChanged();
        }
    }

    /**
     * After every mod has seen the login. The client starts the renderer for the new level and tells of the login in one go,
     * with no frame between: no chunk was built with an old table, and NeoVoxy makes its renderer only after this.
     */
    public static void loggedIn() {
        String reasons = REQUESTS.loggedIn();
        if (reasons != null) {
            AtmospheraLib.LOGGER.info("[Atmosphera] Tables changed at login, before the first chunk: {}.", reasons);
        }
    }

    /** Head of {@code LevelRenderer.allChanged()}, whoever called it: every chunk is built again, so all requests are answered. */
    public static void rendererRestarts() {
        REQUESTS.rendererRestarts();
    }

    /** What waits, and whether a chunk may have been built since the renderer last started. No game classes, for the tests. */
    static final class Requests {
        private final Set<String> reasons = new LinkedHashSet<>();
        /** Read without the lock at every frame. */
        private volatile boolean waiting;
        private volatile boolean frameSinceRestart;

        void add(String reason) {
            synchronized (reasons) {
                reasons.add(reason);
                waiting = true;
            }
        }

        /** The reasons to restart the renderer for; null when nobody asked or there is no level to rebuild (then they are dropped). */
        @Nullable
        String frameStarts(boolean level) {
            if (level && !frameSinceRestart) {
                frameSinceRestart = true;
            }
            String taken = waiting ? take() : null;
            return level ? taken : null;
        }

        /** The reasons dropped because no chunk can have been built yet; null when there were none or a frame came between. */
        @Nullable
        String loggedIn() {
            return waiting && !frameSinceRestart ? take() : null;
        }

        void rendererRestarts() {
            frameSinceRestart = false;
            if (waiting) {
                take();
            }
        }

        private String take() {
            synchronized (reasons) {
                waiting = false;
                String joined = reasons.isEmpty() ? null : String.join("; ", reasons);
                reasons.clear();
                return joined;
            }
        }
    }
}
