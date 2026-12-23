package com.solarbiscuit.atmosphera.lib.compat.lod;

import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.gpu.FrameUniforms;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 0.13.0: what runs right before LOD terrain is drawn with the family's LOD shading, on whichever host draws it
 * (NeoVoxy's LOD draws, Distant Horizons' terrain program). Mods bind the textures their {@code LOD_DECL} snippets sample
 * here (texture units from {@link LodUnits}). {@code VoxyBridge.addBeforeLodDraw} is the older name for {@link #add}.
 * Render thread.
 */
public final class LodDraw {
    private static final List<Runnable> ACTIONS = new CopyOnWriteArrayList<>();
    private static volatile Runnable[] actions = new Runnable[0];
    private static final java.util.Set<Runnable> FAILED = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    private LodDraw() {
    }

    /**
     * Runs before every LOD draw (bind textures the LOD snippets sample). Any thread; usually client setup.
     * 0.13.7: synchronized, so two concurrent adds can't publish a snapshot that drops one of them.
     */
    public static synchronized void add(Runnable action) {
        ACTIONS.add(java.util.Objects.requireNonNull(action, "action"));
        actions = ACTIONS.toArray(new Runnable[0]);
    }

    /** From the hosts: the AtmosFrame block current and bound, then every action. Render thread. */
    public static void before() {
        if (AtmosClient.stopped()) {
            return; // 0.15.0: the textures the actions bind are freed; 0.17.9 (COMPAT-001): and the UBO
        }
        FrameUniforms.update(AtmosClient.frame());
        Runnable[] list = actions;
        for (int i = 0; i < list.length; i++) {
            try {
                list[i].run();
            } catch (RuntimeException | LinkageError e) {
                // 0.18.0 (COMPAT-028): inside another mod's LOD draw; one action's fault is not the LODs' end
                if (FAILED.add(list[i])) {
                    com.solarbiscuit.atmosphera.lib.AtmospheraLib.LOGGER.error("An action before the LOD draw failed", e);
                }
            }
        }
    }
}
