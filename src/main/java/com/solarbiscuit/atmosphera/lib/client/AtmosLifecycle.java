package com.solarbiscuit.atmosphera.lib.client;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 0.19.0: the moments a mod must let something go, in one place: leaving a world, a shader reload, the end of the game.
 * Register once, at setup, with the mod's id (it names the hook in the log). Every hook runs on the render thread, in the
 * order registered, and one that fails does not stop the others. For changed settings see
 * {@link com.solarbiscuit.atmosphera.lib.state.AtmosState#addListener}.
 */
public final class AtmosLifecycle {
    /** The client leaves a level. */
    @FunctionalInterface
    public interface Leave {
        /**
         * @param dimension  the dimension left; null when the session ends before a level was there
         * @param disconnect true when the session ends (logout, world closed), false for a change of dimension
         */
        void left(@Nullable ResourceKey<Level> dimension, boolean disconnect);
    }

    private record Hook<T>(String owner, T action) {
    }

    private static final List<Hook<Leave>> LEAVE = new CopyOnWriteArrayList<>();
    private static final List<Hook<Runnable>> SHADERS = new CopyOnWriteArrayList<>();
    private static final List<Hook<Runnable>> SHUTDOWN = new CopyOnWriteArrayList<>();

    private AtmosLifecycle() {
    }

    /**
     * Drop what is held of the level left (the level itself, its entities and chunks, and what was worked out from them), so a
     * world that was left does not stay in memory. A logout runs it up to three times (the logout, the level's unload and,
     * since 0.24.4, the first frame without a level): it must be safe to repeat. The GL context is there.
     */
    public static void onLeave(String owner, Leave action) {
        LEAVE.add(new Hook<>(owner, java.util.Objects.requireNonNull(action, "action")));
    }

    /** A shader reload: free the mod's own post-pass programs and look-up tables; the next frame builds them again. */
    public static void onShaderReload(String owner, Runnable action) {
        SHADERS.add(new Hook<>(owner, java.util.Objects.requireNonNull(action, "action")));
    }

    /**
     * The game closes: end worker threads and free native memory. The GL context is still there, drawing has stopped, and the
     * library frees every GL object made through {@code GpuResources} afterwards.
     */
    public static void onShutdown(String owner, Runnable action) {
        SHUTDOWN.add(new Hook<>(owner, java.util.Objects.requireNonNull(action, "action")));
    }

    static void left(@Nullable ResourceKey<Level> dimension, boolean disconnect) {
        run("leave", LEAVE, leave -> leave.left(dimension, disconnect));
    }

    /** The library runs these ({@code AtmosReload}); the number of hooks that ran without failing. */
    public static int shadersReloaded() {
        return run("shader reload", SHADERS, Runnable::run);
    }

    static void shutdown() {
        run("shutdown", SHUTDOWN, Runnable::run);
    }

    private static <T> int run(String when, List<Hook<T>> hooks, java.util.function.Consumer<T> call) {
        int ran = 0;
        for (Hook<T> hook : hooks) {
            if (attempt(when + " hook of " + hook.owner(), () -> call.accept(hook.action()))) {
                ran++;
            }
        }
        return ran;
    }

    /** One step that must not keep the next from running; false when it failed (logged). */
    static boolean attempt(String what, Runnable step) {
        try {
            step.run();
            return true;
        } catch (RuntimeException | LinkageError | AssertionError e) {
            AtmospheraLib.LOGGER.warn("[Atmosphera] {} failed", what, e);
            return false;
        }
    }
}
