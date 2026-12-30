package com.solarbiscuit.atmosphera.lib.wind;

import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;

/**
 * The wind service. The provider with the highest priority wins; the library's {@link DefaultWind} (priority 0) is a
 * simple drifting wind so Torrente and Lumis work without Gale. Gale registers its richer field with a higher priority.
 * Safe to call from any thread.
 */
public final class Wind {
    private static volatile WindProvider provider = new DefaultWind();
    private static int providerPriority;

    private Wind() {
    }

    public static synchronized void register(WindProvider candidate, int priority) {
        java.util.Objects.requireNonNull(candidate, "wind provider");
        if (priority > providerPriority) {
            provider = candidate;
            providerPriority = priority;
        }
    }

    public static WindProvider provider() {
        return provider;
    }

    public static void global(Level level, float partialTick, WindVector out) {
        // 0.14.0 (PF-X-8): on the render thread the same frame's global wind is computed once (the frame block, the
        // sky, the water and the foliage each asked for it); other threads are not cached
        WindProvider current = provider;
        if (Thread.currentThread() != renderThread) {
            current.global(level, partialTick, out);
            calmIfBroken(out);
            return;
        }
        int bits = Float.floatToRawIntBits(partialTick);
        if (cachedStamp == frameStamp && cachedLevel == level && cachedPartial == bits && cachedProvider == current) {
            out.set(CACHED.dirX, CACHED.dirZ, CACHED.strength, CACHED.gust);
            return;
        }
        current.global(level, partialTick, out);
        calmIfBroken(out);
        CACHED.set(out.dirX, out.dirZ, out.strength, out.gust);
        cachedStamp = frameStamp;
        cachedLevel = level;
        cachedPartial = bits;
        cachedProvider = current;
    }

    private static volatile Thread renderThread;
    private static int frameStamp;
    private static int cachedStamp = -1;
    private static Level cachedLevel;
    private static int cachedPartial;
    private static WindProvider cachedProvider;
    private static final WindVector CACHED = new WindVector();

    /** The client's frame start (render thread): a new frame for {@link #global}'s cache (0.14.0). */
    public static void newFrame() {
        renderThread = Thread.currentThread();
        frameStamp++;
        cachedLevel = null;
    }

    /** 0.17.0: the client leaves its level: the cache lets go of it now, not at the next world's first frame. */
    public static void leaveLevel() {
        cachedLevel = null;
        cachedStamp = -1;
    }

    /** 0.11.9: the global wind at a world-clock time; see {@link WindProvider#globalAt}. */
    public static void globalAt(Level level, double seconds, WindVector out) {
        provider.globalAt(level, seconds, out);
        calmIfBroken(out);
    }

    public static void sample(Level level, double x, double y, double z, float partialTick, WindVector out) {
        provider.sample(level, x, y, z, partialTick, out);
        calmIfBroken(out);
    }

    /**
     * 0.24.0 (LB-17): a provider may come from any mod, and a number that is none would reach uniforms, particles and rain. All
     * four are set to calm then, so that direction and strength belong together. A sum is finite only when each part is.
     */
    private static void calmIfBroken(WindVector out) {
        if (!Float.isFinite(out.dirX + out.dirZ + out.strength + out.gust)) {
            out.set(1f, 0f, 0f, 0f);
        }
    }

    /** Slowly drifting direction, gusts, stronger in rain and thunder. Driven by the smoothed world clock and the dimension. */
    static final class DefaultWind implements WindProvider {
        @Override
        public String name() {
            return "AtmospheraLib default";
        }

        @Override
        public void global(Level level, float partialTick, WindVector out) {
            at(level, AtmosClock.worldSeconds(level, partialTick), partialTick, out);
        }

        @Override
        public void globalAt(Level level, double seconds, WindVector out) {
            at(level, seconds, 1f, out);
        }

        private static void at(Level level, double t, float partialTick, WindVector out) {
            double base = (level.dimension().location().hashCode() & 0xFFFF) / 65536.0 * Math.PI * 2.0;
            double angle = base + 0.6 * Math.sin(t / 600.0) + 0.3 * Math.sin(t / 233.0 + 1.7);
            float rain = level.getRainLevel(partialTick);
            float thunder = level.getThunderLevel(partialTick);
            float gust = (float) Math.max(0.0, Math.sin(t * 0.37) * Math.sin(t * 0.11 + 2.0));
            float strength = (0.25f + 0.35f * rain + 0.4f * thunder) * (0.8f + 0.4f * gust);
            out.set((float) Math.cos(angle), (float) Math.sin(angle), Mth.clamp(strength, 0f, 1f), gust);
        }

        @Override
        public void sample(Level level, double x, double y, double z, float partialTick, WindVector out) {
            // 0.18.0: one clock read for both (a frame between two reads mixed two times)
            double t = AtmosClock.worldSeconds(level, partialTick);
            at(level, t, partialTick, out);
            double local = 1.0 + 0.15 * Math.sin(x * 0.031 + t * 0.5) * Math.cos(z * 0.027 - t * 0.4);
            double altitude = Mth.clamp((y - level.getSeaLevel()) / 128.0, 0.0, 0.5);
            out.strength = Mth.clamp((float) (out.strength * local * (1.0 + altitude)), 0f, 1f);
        }
    }
}
