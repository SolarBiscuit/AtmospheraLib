package com.solarbiscuit.atmosphera.lib;

import com.google.common.collect.ImmutableMap;
import com.solarbiscuit.atmosphera.lib.options.AtmosOption;
import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BannerBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateHolder;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.RotationSegment;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Gale 0.11.5: the public {@code BannerWind.flagAngle(Level, BlockPos, float, float, float)} gives a vanilla banner the
 * same angle, bit for bit, as the {@code BannerBlockEntity} entry point and as the 0.11.4 formula (kept below).
 * <p>
 * No block registry: the banner, its state and the level are bare objects holding only the fields the two methods read,
 * and the wind comes from a sample put into Gale's cache, so the level is never asked for anything.
 */
class GaleBannerWindTest {
    private static final String WEATHER = "com.solarbiscuit.atmosphera.gale.weather.";
    /** The angle passed in as vanilla's: nothing the formula gives, so a fall-through shows. */
    private static final float VANILLA = 123.5f;
    private static final float PARTIAL = 0.25f;
    private static final BlockPos[] POSITIONS = {new BlockPos(0, 64, 0), new BlockPos(-1201, -60, 877),
            new BlockPos(29_999_983, 319, -29_999_983)};
    /** dirX, dirZ, strength, shelter: calm, breeze, sheltered storm, past the drive cap. */
    private static final float[][] WINDS = {{1f, 0f, 0f, 1f}, {0.6f, 0.8f, 0.35f, 1f}, {-0.8f, 0.6f, 1.2f, 0.35f},
            {0f, -1f, 9f, 1f}};

    private static sun.misc.Unsafe unsafe;
    private static MethodHandle ofBanner;
    private static MethodHandle ofPosition;
    private static Object samples;
    private static Map<Long, Object> cache;
    private static Field swayTime;
    private static Level level;

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void setUp() throws Exception {
        FamilyBoot.boot();
        Field u = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        u.setAccessible(true);
        unsafe = (sun.misc.Unsafe) u.get(null);
        Class<?> wind = Class.forName(WEATHER + "BannerWind");
        // getMethod: both are public. The parameter order is the contract other mods compile against.
        ofBanner = MethodHandles.lookup().unreflect(
                wind.getMethod("flagAngle", BannerBlockEntity.class, float.class, float.class));
        ofPosition = MethodHandles.lookup().unreflect(
                wind.getMethod("flagAngle", Level.class, BlockPos.class, float.class, float.class, float.class));
        samples = field(wind, "SAMPLES").get(null);
        cache = (Map<Long, Object>) field(samples.getClass(), "samples").get(samples);
        swayTime = field(Class.forName("com.solarbiscuit.atmosphera.gale.waving.WavingFeatures"), "swayTime");
        FamilyBoot.withRegistries(() -> {
            // Any Level will do, nothing calls it; ClientLevel would load every item and block.
            level = (Level) unsafe.allocateInstance(ServerLevel.class);
            unsafe.allocateInstance(BannerBlock.class);
            unsafe.allocateInstance(WallBannerBlock.class);
            unsafe.allocateInstance(BlockState.class);
            unsafe.allocateInstance(BannerBlockEntity.class);
        });
    }

    @Test
    void standingBannersKeepTheirAngle() throws Throwable {
        for (int rotation = 0; rotation < 16; rotation++) {
            check(BannerBlock.class, BannerBlock.ROTATION, rotation,
                    -RotationSegment.convertToDegrees(rotation));
        }
    }

    @Test
    void wallBannersKeepTheirAngle() throws Throwable {
        for (Direction facing : Direction.Plane.HORIZONTAL) {
            check(WallBannerBlock.class, WallBannerBlock.FACING, facing, -facing.toYRot());
        }
    }

    private static void check(Class<?> block, Property<?> property, Comparable<?> value, float yawDeg) throws Throwable {
        for (BlockPos pos : POSITIONS) {
            BannerBlockEntity banner = banner(block, property, value, pos);
            for (float[] w : WINDS) {
                blow(pos, w);
                for (double time : new double[] {0.0, 1.37, 99.99, 199.9}) {
                    swayTime.setDouble(null, time);
                    String at = property.getName() + "=" + value + " " + pos + " wind " + w[2] + " time " + time;
                    float old = (float) ofBanner.invokeExact(banner, PARTIAL, VANILLA);
                    float now = (float) ofPosition.invokeExact(level, pos, yawDeg, PARTIAL, VANILLA);
                    assertEquals(bits(formula0114(pos, yawDeg, w, time)), bits(old), at);
                    assertEquals(bits(old), bits(now), at);
                }
            }
        }
    }

    /** What the yaw contract promises a renderer that turns its wall banners by 180 degrees (Let's Do's do). */
    @Test
    void theLiftFollowsThePoseYaw() throws Throwable {
        BlockPos pos = POSITIONS[0];
        blow(pos, new float[] {0f, -1f, 1f, 1f}); // towards -z: into the back of a banner at yaw 0
        swayTime.setDouble(null, 0.0);
        float front = (float) ofPosition.invokeExact(level, pos, 0f, PARTIAL, VANILLA);
        float turned = (float) ofPosition.invokeExact(level, pos, 180f, PARTIAL, VANILLA);
        assertEquals(0.80f, front - turned, 1e-5f); // +0.40 and -0.40 of lift, the same flutter
    }

    @Test
    void offOrWithoutALevelKeepsVanilla() throws Throwable {
        BlockPos pos = POSITIONS[0];
        BannerBlockEntity banner = banner(BannerBlock.class, BannerBlock.ROTATION, 3, pos);
        blow(pos, WINDS[1]);
        assertEquals(VANILLA, (float) ofPosition.invokeExact((Level) null, pos, 0f, PARTIAL, VANILLA));
        AtmosOption<Boolean> option = banners();
        option.set(false);
        try {
            assertEquals(VANILLA, (float) ofBanner.invokeExact(banner, PARTIAL, VANILLA));
            assertEquals(VANILLA, (float) ofPosition.invokeExact(level, pos, 0f, PARTIAL, VANILLA));
        } finally {
            option.set(true);
        }
        assertTrue((float) ofPosition.invokeExact(level, pos, 0f, PARTIAL, VANILLA) != VANILLA);
        put(BlockEntity.class, banner, "level", null);
        assertEquals(VANILLA, (float) ofBanner.invokeExact(banner, PARTIAL, VANILLA));
    }

    @Test
    void neitherEntryPointAllocatesPerCall() throws Throwable {
        BlockPos pos = POSITIONS[0];
        BannerBlockEntity banner = banner(BannerBlock.class, BannerBlock.ROTATION, 3, pos);
        blow(pos, WINDS[1]);
        var threads = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long id = Thread.currentThread().getId();
        int calls = 20_000;
        float sum = 0f;
        long[] bytes = new long[2];
        for (int round = 0; round < 2; round++) { // the first round warms up (method handles, option caches)
            long a = threads.getThreadAllocatedBytes(id);
            for (int i = 0; i < calls; i++) {
                sum += (float) ofBanner.invokeExact(banner, PARTIAL, VANILLA);
            }
            long b = threads.getThreadAllocatedBytes(id);
            for (int i = 0; i < calls; i++) {
                sum += (float) ofPosition.invokeExact(level, pos, -67.5f, PARTIAL, VANILLA);
            }
            bytes[0] = b - a;
            bytes[1] = threads.getThreadAllocatedBytes(id) - b;
        }
        assertTrue(Float.isFinite(sum));
        // An object per call would be at least 16 bytes each.
        assertTrue(bytes[0] < calls && bytes[1] < calls, "bytes in " + calls + " calls: banner " + bytes[0]
                + ", position " + bytes[1]);
    }

    /** {@code BannerWind.flagAngle} of Gale 0.11.4 after its config checks, at the default sway amount. */
    private static float formula0114(BlockPos pos, float yawDeg, float[] w, double swayTime) {
        float amount = (float) Math.min(2.0, 1.0);
        float drive = Math.min(w[2] * w[3], 1.6f) * amount;
        float yaw = yawDeg * Mth.DEG_TO_RAD;
        float through = w[0] * -Mth.sin(yaw) + w[1] * -Mth.cos(yaw);
        float lift = Mth.clamp(0.40f * drive * through, -0.6f, 0.6f);
        double phase = swayTime * (260.0 / 200.0) + ((pos.getX() * 7 + pos.getY() * 9 + pos.getZ() * 13) & 1023) * 0.0619;
        float flutter = (0.01f * Mth.PI + 0.045f * drive) * (float) Math.cos(Mth.TWO_PI * phase);
        return -0.0125f * Mth.PI + lift + flutter;
    }

    private static int bits(float angle) {
        return Float.floatToRawIntBits(angle);
    }

    /** Puts this wind in the cache for {@code pos}, dated an hour ahead so that it is never sampled again. */
    private static void blow(BlockPos pos, float[] w) throws Exception {
        put(samples.getClass(), samples, "level", level);
        Constructor<?> make = Class.forName(WEATHER + "WindSamples$Sample").getDeclaredConstructor();
        make.setAccessible(true);
        Object s = make.newInstance();
        String[] names = {"dirX", "dirZ", "strength", "shelter"};
        for (int i = 0; i < names.length; i++) {
            field(s.getClass(), names[i]).setFloat(s, w[i]);
        }
        field(s.getClass(), "at").setLong(s, System.nanoTime() + 3_600_000_000_000L);
        cache.put(pos.asLong(), s);
    }

    private static BannerBlockEntity banner(Class<?> block, Property<?> property, Comparable<?> value, BlockPos pos)
            throws Exception {
        BlockState state = (BlockState) unsafe.allocateInstance(BlockState.class);
        put(StateHolder.class, state, "owner", unsafe.allocateInstance(block));
        put(StateHolder.class, state, "values", ImmutableMap.of(property, value));
        BannerBlockEntity banner = (BannerBlockEntity) unsafe.allocateInstance(BannerBlockEntity.class);
        put(BlockEntity.class, banner, "level", level);
        put(BlockEntity.class, banner, "worldPosition", pos);
        put(BlockEntity.class, banner, "blockState", state);
        return banner;
    }

    @SuppressWarnings("unchecked")
    private static AtmosOption<Boolean> banners() throws Exception {
        return (AtmosOption<Boolean>) field(Class.forName("com.solarbiscuit.atmosphera.gale.GaleConfig"), "banners").get(null);
    }

    private static Field field(Class<?> owner, String name) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    /** Through Unsafe: some of these fields are final. */
    private static void put(Class<?> owner, Object target, String name, Object value) throws Exception {
        unsafe.putObject(target, unsafe.objectFieldOffset(owner.getDeclaredField(name)), value);
    }
}
