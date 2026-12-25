package com.solarbiscuit.atmosphera.lib.world;

import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The weather service (0.9.0): what kind of weather it is, how heavy, and what comes next, in one place, so the
 * Atmosphera mods agree (sky, wind, water, wetness, precipitation). Common code: it works on a server too.
 * <p>
 * Vanilla only knows "raining" and "thundering", and its rain level always reaches 1. A weather mod (Stratos) decides
 * more on the server: a type and an intensity for each spell, and when the next change comes. It hands the state to
 * {@link #publish}; the library keeps it for that level and sends it to every client there (and to players as they
 * arrive). On a client the state of its level comes from the server's packet; without one (a server without a
 * weather mod) a registered {@link Provider} answers, and last the default, which derives everything from vanilla's
 * levels and knows no forecast.
 * <p>
 * Reads are cheap and allocate nothing: {@link #current} fills a caller's {@link Sample}. Safe from any thread.
 */
public final class Weather {
    /** How heavy a spell is. Whether it falls as rain or snow is the biome's business, as in vanilla. */
    public enum Type {
        CLEAR(0), DRIZZLE(1), LIGHT_RAIN(2), RAIN(3), HEAVY_RAIN(4), STORM(5);

        private static final Type[] ALL = values();
        private static volatile boolean loggedUnknown;
        private final int id;

        Type(int id) {
            this.id = id;
        }

        /** 0.19.0: the number in the weather message. Never change one: clients and servers of other versions read it. */
        public int id() {
            return id;
        }

        /** The kind of a message; ordinary rain (logged once) for a number this version does not know, from a newer server. */
        public static Type byId(int id) {
            for (Type type : ALL) {
                if (type.id == id) {
                    return type;
                }
            }
            if (!loggedUnknown) {
                loggedUnknown = true;
                com.solarbiscuit.atmosphera.lib.AtmospheraLib.LOGGER.warn(
                        "The server states a weather kind this version does not know ({}); shown as rain", id);
            }
            return RAIN;
        }

        public static Type byOrdinal(int i) {
            return ALL[Mth.clamp(i, 0, ALL.length - 1)];
        }
    }

    /**
     * A level's weather as its source states it. {@code changeAt}: the game time of the next change, or -1 when
     * unknown; {@code next}: what follows then. {@code contrast} and {@code seed} shape the regional cells
     * ({@link #intensityAt}); contrast 0 is the same weather everywhere. {@code stormAt} (0.10.2): the game time
     * thunder starts within the current spell, or -1 when none is due or unknown. {@code since} (0.23.1): the game time
     * the current rain, or the dry spell, began, or -1 when unknown; {@link #publish} fills it in.
     */
    public record State(Type type, float intensity, float windFactor, Type next, float nextIntensity, long changeAt,
                        long seed, float contrast, long stormAt, long since) {
        /** 0.18.0 (WMS-010): no missing kind and no NaN or infinity, whoever states it (they would reach the uniforms). */
        public State {
            type = type == null ? Type.CLEAR : type;
            next = next == null ? Type.CLEAR : next;
            intensity = Float.isFinite(intensity) ? intensity : 0f;
            windFactor = Float.isFinite(windFactor) ? windFactor : 1f;
            nextIntensity = Float.isFinite(nextIntensity) ? nextIntensity : 0f;
            contrast = Float.isFinite(contrast) ? contrast : 0f;
        }

        /** Without the time it began (before 0.23.1): what a weather mod states. */
        public State(Type type, float intensity, float windFactor, Type next, float nextIntensity, long changeAt,
                     long seed, float contrast, long stormAt) {
            this(type, intensity, windFactor, next, nextIntensity, changeAt, seed, contrast, stormAt, -1L);
        }

        /** Without a storm time (before 0.10.2). */
        public State(Type type, float intensity, float windFactor, Type next, float nextIntensity, long changeAt,
                     long seed, float contrast) {
            this(type, intensity, windFactor, next, nextIntensity, changeAt, seed, contrast, -1L, -1L);
        }

        /**
         * 0.23.1: this state with the time its rain or dry spell began: the one it names itself, else {@code before}'s while
         * neither began nor ended, else {@code now}; unknown when there was no state before.
         */
        State began(State before, long now) {
            if (since >= 0L) {
                return this;
            }
            long at = before == null ? -1L : (before.type == Type.CLEAR) == (type == Type.CLEAR) ? before.since : now;
            return at < 0L ? this
                    : new State(type, intensity, windFactor, next, nextIntensity, changeAt, seed, contrast, stormAt, at);
        }
    }

    /** A mutable reading, filled by {@link #current}; keep one per caller. */
    public static final class Sample {
        public Type type = Type.CLEAR;
        /** 0 (dry) to 1 (downpour), eased with the game's own rain level while a spell begins or ends. */
        public float intensity;
        /** Multiplier on the wind's storm terms (1 = the wind mod's own). */
        public float windFactor = 1f;
        public Type next = Type.CLEAR;
        public float nextIntensity;
        /** Game ticks until the next change, or -1 when unknown (no forecast). */
        public long ticksToChange = -1;
        /** 0.10.2: game ticks until thunder starts within the current spell, or -1 when none is due or unknown. */
        public long ticksToStorm = -1;
        /** 0.23.1: game ticks since the current rain, or the dry spell, began, or -1 when unknown. */
        public long ticksSince = -1;
        /** True when a weather mod's state stands behind this (not the vanilla default). */
        public boolean modelled;

        /** 0.17.10: the kind for a renderer that knows it rains: the weather mod's, or ordinary rain when none has a say. */
        public Type rainType() {
            return modelled ? type : Type.RAIN;
        }
    }

    /** A client-side source for mods that decide weather without a server part. Higher priority wins. */
    public interface Provider {
        String name();

        /** Fills out and returns true, or returns false to let the next source answer. Any thread; no allocation. */
        boolean current(Level level, float partialTick, Sample out);
    }

    private static final Map<ResourceKey<Level>, State> SERVER = new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, State> SYNCED = new ConcurrentHashMap<>();
    /** 0.17.9: at most this many dimensions' weather kept from one server. */
    static final int MAX_SYNCED = 64;
    private static volatile Provider provider;
    private static int providerPriority = Integer.MIN_VALUE;
    /** Which mod states a server level's weather, for the status line. */
    private static final Map<ResourceKey<Level>, String> PUBLISHER = new ConcurrentHashMap<>();
    /** 0.17.10: client reads skip the server's states ({@link #pauseSynced}). */
    private static volatile boolean syncedPaused;

    private Weather() {
    }

    public static synchronized void register(Provider candidate, int priority) {
        java.util.Objects.requireNonNull(candidate, "weather provider");
        if (priority > providerPriority) {
            provider = candidate;
            providerPriority = priority;
        }
    }

    /**
     * Server: states a level's weather. The library keeps it and sends it to the clients in that level whenever it
     * differs from the last one, and to every player who arrives there. Server thread.
     */
    public static void publish(net.minecraft.server.level.ServerLevel level, String source, State state) {
        State before = SERVER.get(level.dimension());
        State now = state.began(before, level.getGameTime());
        SERVER.put(level.dimension(), now);
        PUBLISHER.put(level.dimension(), source == null ? "?" : source);
        if (!now.equals(before)) {
            com.solarbiscuit.atmosphera.lib.net.AtmosNet.sendWeather(level, now);
        }
    }

    /**
     * Server: withdraws a level's state (the weather mod stopped) and tells the clients in that level, which fall back
     * to their own sources (0.10.3; before, they kept the last state until they left the server). Server thread.
     */
    public static void withdraw(net.minecraft.server.level.ServerLevel level) {
        State before = SERVER.remove(level.dimension());
        PUBLISHER.remove(level.dimension());
        if (before != null) {
            com.solarbiscuit.atmosphera.lib.net.AtmosNet.sendWithdraw(level, before);
        }
    }

    /**
     * Server: withdraws a level's state without telling anyone, for a level that is unloading (nobody is left in it).
     * Use {@link #withdraw(net.minecraft.server.level.ServerLevel)} while players may be there.
     */
    public static void withdraw(ResourceKey<Level> dimension) {
        SERVER.remove(dimension);
        PUBLISHER.remove(dimension);
    }

    /** The state a weather mod published for a server level, or null. */
    public static State published(ResourceKey<Level> dimension) {
        return SERVER.get(dimension);
    }

    /** Client: a state arrived from the server. Main thread. */
    public static void acceptSynced(ResourceKey<Level> dimension, State state) {
        if (SYNCED.size() >= MAX_SYNCED && !SYNCED.containsKey(dimension)) {
            return; // 0.17.9 (CORE-002): a server cannot grow this map without end
        }
        SYNCED.put(dimension, state);
    }

    /** Client: the server withdrew a level's state (0.10.3). Main thread. */
    public static void dropSynced(ResourceKey<Level> dimension) {
        SYNCED.remove(dimension);
    }

    /** Client: forget every synced state (on leaving a server). */
    public static void clearSynced() {
        SYNCED.clear();
    }

    /**
     * Client: while paused, reads leave the server's states out and answer from this client's own sources, as without a
     * weather mod on the server (0.17.10, SR-4). For a weather mod that is switched off on this client: every reader then
     * falls back together. States that arrive meanwhile are kept, so switching back on needs no new packet. Any thread.
     */
    public static void pauseSynced(boolean paused) {
        syncedPaused = paused;
    }

    /** 0.23.1: the state a weather mod gives this level, on either side, or null when none does. Any thread. */
    public static State state(Level level) {
        return stateFor(level);
    }

    private static State stateFor(Level level) {
        if (level.isClientSide()) {
            return syncedPaused ? null : SYNCED.get(level.dimension());
        }
        return SERVER.get(level.dimension());
    }

    /** The weather of a level now. Any thread. */
    public static void current(Level level, float partialTick, Sample out) {
        State state = stateFor(level);
        if (state != null) {
            // The game's own rain level still times the start and end of a spell (it ramps over a few seconds, and
            // gameplay follows it); the state says how heavy the spell is once it is there.
            float rain = level.getRainLevel(partialTick);
            out.type = rain > 0.02f ? state.type : Type.CLEAR;
            out.intensity = Mth.clamp(state.intensity * rain, 0f, 1f);
            out.windFactor = state.windFactor;
            out.next = state.next;
            out.nextIntensity = state.nextIntensity;
            out.ticksToChange = state.changeAt < 0 ? -1 : Math.max(0L, state.changeAt - level.getGameTime());
            out.ticksToStorm = state.stormAt < 0 ? -1 : Math.max(0L, state.stormAt - level.getGameTime());
            out.ticksSince = state.since < 0 ? -1 : Math.max(0L, level.getGameTime() - state.since);
            out.modelled = true;
            return;
        }
        Provider p = provider;
        out.ticksToStorm = -1;
        out.ticksSince = -1;
        if (p != null && level.isClientSide() && p.current(level, partialTick, out)) {
            out.modelled = true;
            return;
        }
        vanilla(level, partialTick, out);
    }

    /**
     * The default: vanilla's levels. Ordinary rain is steady rain at 0.8; thunder raises it to a full storm. The same
     * weight Atmosphera gives rain when no weather mod speaks.
     */
    private static void vanilla(Level level, float partialTick, Sample out) {
        float rain = level.getRainLevel(partialTick);
        float thunder = level.getThunderLevel(partialTick);
        out.type = thunder > 0.5f ? Type.STORM : rain > 0.2f ? Type.RAIN : Type.CLEAR;
        out.intensity = Mth.clamp(rain * (0.8f + 0.2f * thunder), 0f, 1f);
        out.windFactor = 1f;
        out.next = Type.CLEAR;
        out.nextIntensity = 0f;
        out.ticksToChange = -1;
        out.ticksToStorm = -1;
        out.ticksSince = -1;
        out.modelled = false;
    }

    /**
     * The intensity at a place: the level's intensity, shaped into cells about a kilometer across that drift slowly
     * (heavier here, lighter there), when the state gives a contrast. A pure function of the state, the place and
     * the world clock, so the server and every client agree without sending anything. Any thread.
     */
    public static float intensityAt(Level level, double x, double z, float partialTick, float levelIntensity) {
        State state = stateFor(level);
        if (state == null || state.contrast <= 0f) {
            return levelIntensity;
        }
        return intensityAt(state, x, z, com.solarbiscuit.atmosphera.lib.wind.AtmosClock.worldSeconds(level, partialTick), levelIntensity);
    }

    /** 0.23.1: the same for a state and a world-clock time given, for a caller on another thread or at another moment. */
    public static float intensityAt(State state, double x, double z, double seconds, float levelIntensity) {
        if (state.contrast <= 0f) {
            return levelIntensity;
        }
        double t = seconds;
        // The cells drift along a direction of the spell's own, about 5 blocks a second.
        double angle = (state.seed & 0xFFFF) / 65536.0 * Math.PI * 2.0;
        double u = (x - Math.cos(angle) * 5.0 * t) / 900.0;
        double v = (z - Math.sin(angle) * 5.0 * t) / 900.0;
        float n = 0.65f * noise(u, v, state.seed) + 0.35f * noise(u * 2.3 + 17.0, v * 2.3 - 9.0, state.seed ^ 0x5DEECE66DL);
        return Mth.clamp(levelIntensity * (1f + state.contrast * (n * 2f - 1f)), 0f, 1f);
    }

    /** Value noise, 0..1, one lattice point per unit. */
    private static float noise(double x, double y, long seed) {
        long xi = (long) Math.floor(x);
        long yi = (long) Math.floor(y);
        float fx = (float) (x - xi);
        float fy = (float) (y - yi);
        fx = fx * fx * (3f - 2f * fx);
        fy = fy * fy * (3f - 2f * fy);
        float a = lattice(xi, yi, seed);
        float b = lattice(xi + 1, yi, seed);
        float c = lattice(xi, yi + 1, seed);
        float d = lattice(xi + 1, yi + 1, seed);
        return Mth.lerp(fy, Mth.lerp(fx, a, b), Mth.lerp(fx, c, d));
    }

    private static float lattice(long x, long y, long seed) {
        return com.solarbiscuit.atmosphera.lib.util.AtmosMath.unit(
                com.solarbiscuit.atmosphera.lib.util.AtmosMath.mix(x * 0x9E3779B97F4A7C15L ^ y * 0xC2B2AE3D27D4EB4FL ^ seed));
    }

    /**
     * 0.11.0: whether rain (not snow, not nothing) falls at a position by its biome, as vanilla decides it: the biome's
     * precipitation and its temperature at that height. Says nothing about whether it is raining now. Thread of the
     * level.
     */
    public static boolean rainsAt(Level level, net.minecraft.core.BlockPos pos) {
        return level.getBiome(pos).value().getPrecipitationAt(pos)
                == net.minecraft.world.level.biome.Biome.Precipitation.RAIN;
    }

    /** For /atmosphera status. */
    public static String describe(Level level, float partialTick) {
        Sample s = new Sample();
        current(level, partialTick, s);
        String source = stateFor(level) != null ? (level.isClientSide() ? "server" : PUBLISHER.getOrDefault(level.dimension(), "?"))
                : s.modelled && provider != null ? provider.name() : "vanilla levels";
        String forecast = s.ticksToChange < 0 ? "no forecast"
                : String.format(java.util.Locale.ROOT, "%s in %d s", s.next, s.ticksToChange / 20);
        if (s.ticksToStorm >= 0) {
            forecast += String.format(java.util.Locale.ROOT, ", thunder in %d s", s.ticksToStorm / 20);
        }
        return String.format(java.util.Locale.ROOT, "Weather: %s, intensity %.2f, wind x%.2f, %s (from %s)",
                s.type, s.intensity, s.windFactor, forecast, source);
    }
}
