package com.solarbiscuit.atmosphera.lib;

import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import com.solarbiscuit.atmosphera.lib.wind.WindVector;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Gale 0.14.4, the small findings of the deep-dive audit (GALE-004 to GALE-021): what a NaN from a server, a mod or another
 * wind provider can still reach. By reflection: Gale is on the test runtime path only.
 */
class GaleGuardsTest {
    private static final String GALE = "com.solarbiscuit.atmosphera.gale.";
    private static final double NAN = Double.NaN;
    private static sun.misc.Unsafe unsafe;

    @BeforeAll
    static void setUp() throws Exception {
        FamilyBoot.boot();
        Field u = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        u.setAccessible(true);
        unsafe = (sun.misc.Unsafe) u.get(null);
    }

    /** GALE-004: a NaN power or place makes no wave; a real explosion still does. */
    @Test
    void aBrokenExplosionMakesNoWave() throws Exception {
        Class<?> waves = Class.forName(GALE + "waving.Shockwaves");
        Method add = method(waves, "add", double.class, double.class, double.class, float.class);
        Method step = method(waves, "step", boolean.class, Vec3.class);
        Method clear = method(waves, "clear");
        Field count = field(waves, "count");
        clear.invoke(null);
        try {
            add.invoke(null, 0.0, 64.0, 0.0, Float.NaN);
            add.invoke(null, NAN, 64.0, 0.0, 4f);
            add.invoke(null, 0.0, Double.POSITIVE_INFINITY, 0.0, 4f);
            add.invoke(null, 0.0, 64.0, 0.0, 0.1f); // too weak, as before
            step.invoke(null, true, Vec3.ZERO);
            assertEquals(0, count.getInt(null));
            add.invoke(null, 0.0, 64.0, 0.0, 4f);
            step.invoke(null, true, Vec3.ZERO);
            assertEquals(1, count.getInt(null));
        } finally {
            clear.invoke(null);
        }
    }

    /** GALE-006: rain and snow stand upright in a broken wind instead of getting NaN corners. */
    @Test
    void rainStaysUprightInABrokenWind() throws Exception {
        Class<?> tilt = Class.forName(GALE + "weather.RainTilt");
        Method step = method(tilt, "step", float.class, float.class, double.class, double.class, double.class);
        Object[][] broken = {{1f, 0f, NAN, 0.0, 1.0}, {1f, 0f, 0.5, NAN, 1.0}, {1f, 0f, 0.5, 0.2, NAN},
                {Float.NaN, 0f, 0.5, 0.2, 1.0}, {1f, Float.NaN, 0.5, 0.2, 1.0}, {1f, 0f, Double.POSITIVE_INFINITY, 0.2, 1.0}};
        for (Object[] wind : broken) {
            step.invoke(null, wind);
            for (boolean rain : new boolean[] {true, false}) {
                assertEquals(0.0, offset(tilt, "dx", rain), java.util.Arrays.toString(wind));
                assertEquals(0.0, offset(tilt, "dz", rain), java.util.Arrays.toString(wind));
            }
        }
        step.invoke(null, 1f, 0f, 0.5, 0.2, 1.0);
        assertTrue(offset(tilt, "dx", true) < -0.1, "a real wind still tilts the rain upwind");
        step.invoke(null, 1f, 0f, 0.0, 0.0, 1.0);
    }

    /** The offset 10 blocks above the column's bottom. */
    private static double offset(Class<?> tilt, String axis, boolean rain) throws Exception {
        method(tilt, "begin", double.class).invoke(null, 70.0);
        method(tilt, "bottom", int.class).invoke(null, 64);
        method(tilt, "precipitation", boolean.class).invoke(null, rain);
        return (double) method(tilt, axis, double.class).invoke(null, 4.0);
    }

    /** GALE-007, LB-14: a changed table asks the lib for one rebuild, which the lib's own answers; the same table asks for none. */
    @Test
    void aBlacklistChangeRebuildsTheChunksOnce() throws Exception {
        Class<?> table = Class.forName(GALE + "waving.WavingTable");
        Constructor<?> make = table.getDeclaredConstructor(byte[].class, boolean.class, int.class);
        make.setAccessible(true);
        Method publish = method(table, "publish", table, String.class);
        Field current = field(table, "current");
        Field requests = field(com.solarbiscuit.atmosphera.lib.state.ChunkRebuilds.class, "REQUESTS");
        Field waiting = field(requests.getType(), "waiting");
        Object before = current.get(null);
        com.solarbiscuit.atmosphera.lib.state.ChunkRebuilds.rendererRestarts();
        try {
            publish.invoke(null, make.newInstance(new byte[] {1, 2}, false, 1), "test");
            assertTrue(waiting.getBoolean(requests.get(null)), "a changed table asks");
            com.solarbiscuit.atmosphera.lib.state.ChunkRebuilds.rendererRestarts();
            assertFalse(waiting.getBoolean(requests.get(null)), "answered by the lib's own rebuild");
            publish.invoke(null, make.newInstance(new byte[] {1, 2}, false, 2), "test");
            assertFalse(waiting.getBoolean(requests.get(null)), "the same table asks for nothing");
        } finally {
            current.set(null, before);
            com.solarbiscuit.atmosphera.lib.state.ChunkRebuilds.rendererRestarts();
        }
    }

    /** GALE-010: one broken number, wherever it is, adds no item; before, a NaN life kept its slot for good. */
    @Test
    void brokenItemsAreNotAdded() throws Exception {
        Class<?> items = Class.forName(GALE + "air.AirItems");
        Class<?>[] types = new Class<?>[12];
        java.util.Arrays.fill(types, double.class);
        types[0] = int.class;
        Method add = method(items, "add", types);
        Method count = method(items, "count");
        Method clear = method(items, "clear");
        clear.invoke(null);
        try {
            for (int i = 1; i < 12; i++) {
                for (double bad : new double[] {NAN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
                    Object[] args = {0, 1.0, 64.0, 1.0, 0.1, 0.0, 0.1, 3.0, 0.0, 0.0, 2.0, 0.5};
                    args[i] = bad;
                    add.invoke(null, args);
                    assertEquals(0, (int) count.invoke(null), "argument " + i + " = " + bad);
                }
            }
            add.invoke(null, 0, 1.0, 64.0, 1.0, 0.1, 0.0, 0.1, 3.0, 0.0, 0.0, 2.0, 0.5);
            assertEquals(1, (int) count.invoke(null));
        } finally {
            clear.invoke(null);
        }
    }

    /** GALE-014: a particle without a world gets no drift. */
    @Test
    void aParticleWithoutAWorldDoesNotDrift() throws Exception {
        Class<?> drift = Class.forName(GALE + "weather.ParticleDrift");
        Method read = method(drift, "read", ClientLevel.class, double.class, double.class, double.class, float.class);
        field(drift, "outX").setFloat(null, 5f);
        field(drift, "outZ").setFloat(null, 5f);
        assertTrue((boolean) read.invoke(null, null, 0.0, 64.0, 0.0, 1f));
        assertEquals(0f, field(drift, "outX").getFloat(null));
        assertEquals(0f, field(drift, "outZ").getFloat(null));
    }

    /** GALE-020: a NaN rain level, which vanilla's own clamp lets through, is dry air to the wind. */
    @Test
    void aNanRainLevelLeavesTheWindFinite() throws Exception {
        Level level = bareLevel();
        level.setRainLevel(Float.NaN);
        level.setThunderLevel(Float.NaN);
        assertTrue(Float.isNaN(level.getRainLevel(1f)), "vanilla filters it now: the guard can go");
        WindVector broken = windAt(level);
        level.setRainLevel(0f);
        level.setThunderLevel(0f);
        WindVector dry = windAt(level);
        assertEquals(dry.strength, broken.strength);
        assertEquals(dry.gust, broken.gust);
        assertEquals(dry.dirX, broken.dirX);
        assertEquals(dry.dirZ, broken.dirZ);
        level.setRainLevel(1f);
        assertTrue(windAt(level).strength > dry.strength, "real rain still counts");
    }

    /** GR-5: what the deep shelter took comes back whole, and never as more than full wind. */
    @Test
    void theDeepShelterComesOutOnce() throws Exception {
        Method out = method(Class.forName(GALE + "wind.GaleWind"), "withoutDeepShelter", float.class, float.class);
        for (float wind = 0f; wind <= 1f; wind += 0.05f) {
            assertEquals(wind, (float) out.invoke(null, 0.35f * wind, 1f), 1e-5f);
            assertEquals(wind, (float) out.invoke(null, wind, 0f), 1e-6f);
            float before = 0f;
            for (float share = 0f; share <= 1f; share += 0.1f) {
                float now = (float) out.invoke(null, wind, share);
                assertTrue(now >= before && now <= 1f, "wind " + wind + ", share " + share + ": " + now);
                before = now;
            }
        }
        assertEquals(1f, (float) out.invoke(null, 1f, 1f), "windy high ground: 2.86 before");
    }

    /** GALE-015, rejected: the shader subtracts 1 from the stored bend weight, and no weight is stored as 0. */
    @Test
    void aStoredBendWeightIsNeverZero() throws Exception {
        Class<?> bend = Class.forName(GALE + "waving.BendProfile");
        Method store = method(bend, "store", float.class);
        Method heavy = method(bend, "heavyWeight", float.class);
        for (float height = -1f; height <= 4f; height += 0.05f) {
            int code = (int) store.invoke(null, (float) heavy.invoke(null, height));
            assertTrue(code >= 1 && code <= 15, "height " + height + ": " + code);
        }
        assertTrue((int) store.invoke(null, Float.NaN) >= 1);
    }

    private static WindVector windAt(Level level) throws Exception {
        Class<?> type = Class.forName(GALE + "wind.GaleWind");
        WindVector out = new WindVector();
        method(type, "globalAt", Level.class, double.class, WindVector.class).invoke(field(type, "INSTANCE").get(null), level, 1234.5, out);
        return out;
    }

    /** A level with a dimension and a sky, and nothing else in it. */
    private static Level bareLevel() throws Exception {
        Level[] out = new Level[1];
        FamilyBoot.withRegistries(() -> {
            Level level = (Level) unsafe.allocateInstance(ServerLevel.class);
            DimensionType type = new DimensionType(java.util.OptionalLong.empty(), true, false, false, true, 1.0, true, false,
                    -64, 384, 384, null, new ResourceLocation("overworld"), 0f, null);
            put(level, "dimension", ResourceKey.create(ResourceKey.createRegistryKey(new ResourceLocation("dimension")),
                    new ResourceLocation("gale_test")));
            put(level, "dimensionTypeRegistration", Holder.direct(type));
            out[0] = level;
        });
        return out[0];
    }

    private static void put(Level level, String name, Object value) throws Exception {
        unsafe.putObject(level, unsafe.objectFieldOffset(Level.class.getDeclaredField(name)), value);
    }

    private static Method method(Class<?> type, String name, Class<?>... args) throws Exception {
        Method m = type.getDeclaredMethod(name, args);
        m.setAccessible(true);
        return m;
    }

    private static Field field(Class<?> type, String name) throws Exception {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
}
