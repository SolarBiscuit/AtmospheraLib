package com.solarbiscuit.atmosphera.atmosphera.cloud;

import com.solarbiscuit.atmosphera.lib.world.Weather;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Atmosphera 0.23.0: the cloud map's promises. The same inputs give the same sky, travel and drift change no cloud, and
 * nothing changes faster than the rules allow.
 */
class CloudMapTest {
    private static final int SIZE = CloudBuilder.SIZE;
    private static final long SEED = 0x1234_5678_9ABCL;
    private static final CloudClimate.Front RAIN = new CloudClimate.Front(1f, 0.8f, 0f);
    private static final CloudClimate.Settings PLAIN = CloudClimate.Settings.DEFAULT;

    private final CloudBuilder builder = new CloudBuilder();

    private static CloudBuilder.Input input(long seed, double seconds, double airX, double airZ, CloudClimate.Front front) {
        double[] drift = new double[2];
        CloudClimate.drift(1.0, seconds, 1.0, drift);
        return new CloudBuilder.Input(seed, seconds, drift[0], drift[1], CloudBuilder.origin(airX), CloudBuilder.origin(airZ),
                front, null, PLAIN, CloudBuilder.Biomes.NONE);
    }

    private byte[] map(CloudBuilder.Input in) {
        ByteBuffer out = ByteBuffer.allocateDirect(CloudBuilder.BYTES);
        builder.build(in, out);
        byte[] bytes = new byte[CloudBuilder.BYTES];
        out.get(0, bytes);
        return bytes;
    }

    private byte[] map(long seed, double seconds, double airX, double airZ, CloudClimate.Front front) {
        return map(input(seed, seconds, airX, airZ, front));
    }

    private static int cover(byte[] map, int cell) {
        return map[cell * 4] & 255;
    }

    @Test
    void theSameInputsGiveTheSameSky() {
        byte[] a = map(SEED, 86_400.0, 500.0, -900.0, RAIN);
        byte[] b = new CloudBuilderCopy().map(input(SEED, 86_400.0, 500.0, -900.0, RAIN));
        assertArrayEquals(a, b);
        assertFalse(java.util.Arrays.equals(a, map(SEED + 1, 86_400.0, 500.0, -900.0, RAIN)), "each world has its own sky");
    }

    /** A second builder that has drawn something else before: nothing of an older map may stay behind. */
    private static final class CloudBuilderCopy {
        private final CloudBuilder used = new CloudBuilder();

        byte[] map(CloudBuilder.Input in) {
            ByteBuffer out = ByteBuffer.allocateDirect(CloudBuilder.BYTES);
            used.build(input(99L, 5.0, -70_000.0, 3.0, CloudClimate.Front.NONE), out);
            used.build(in, out);
            byte[] bytes = new byte[CloudBuilder.BYTES];
            out.get(0, bytes);
            return bytes;
        }
    }

    /** 0.24.1: rays stop at the highest cloud's top. Too low would cut clouds off flat, far too high would waste their steps. */
    @Test
    void theHighestTopIsNeitherTooLowNorFarTooHigh() {
        for (CloudClimate.Front front : new CloudClimate.Front[] {CloudClimate.Front.NONE, RAIN, new CloudClimate.Front(1f, 1f, 1f)}) {
            for (int hour = 0; hour < 4; hour++) {
                byte[] map = map(SEED, 3_600.0 * hour, 0.0, 0.0, front);
                int most = 0;
                for (int cell = 0; cell < SIZE * SIZE; cell++) {
                    if (cover(map, cell) >= 13) { // 0.05, under which the noise makes no cloud
                        most = Math.max(most, map[cell * 4 + 2] & 255);
                    }
                }
                assertTrue(builder.highest() * 255f >= most, "a top of " + most + " over " + builder.highest() * 255f);
                assertTrue(builder.highest() * 255f <= most + 30, "a top of " + most + " far under " + builder.highest() * 255f);
            }
        }
    }

    /** 10,000 blocks of travel: the cells two windows share are the same to the last bit, so a cloud never jumps. */
    @Test
    void travelChangesNoCloud() {
        for (CloudClimate.Front front : new CloudClimate.Front[] {CloudClimate.Front.NONE, new CloudClimate.Front(0.7f, 0.9f, 1f)}) {
            byte[] before = null;
            long beforeX = 0;
            long beforeZ = 0;
            for (int step = 0; step <= 10; step++) {
                double x = -4000.0 + step * 1000.0;
                double z = 2000.0 - step * 370.0;
                byte[] now = map(SEED, 40_000.0, x, z, front);
                long cellX = CloudBuilder.origin(x);
                long cellZ = CloudBuilder.origin(z);
                if (before != null) {
                    int shared = 0;
                    for (long cz = Math.max(cellZ, beforeZ); cz < Math.min(cellZ, beforeZ) + SIZE; cz++) {
                        for (long cx = Math.max(cellX, beforeX); cx < Math.min(cellX, beforeX) + SIZE; cx++) {
                            int at = ((int) (cz & SIZE - 1) * SIZE + (int) (cx & SIZE - 1)) * 4;
                            for (int c = 0; c < 4; c++) {
                                if (now[at + c] != before[at + c]) {
                                    throw new AssertionError("cell " + cx + ", " + cz + " channel " + c + " changed from "
                                            + (before[at + c] & 255) + " to " + (now[at + c] & 255) + " on the way to x " + x);
                                }
                            }
                            shared++;
                        }
                    }
                    assertTrue(shared > SIZE * SIZE / 2, "the windows overlap");
                }
                before = now;
                beforeX = cellX;
                beforeZ = cellZ;
            }
        }
    }

    @Test
    void theCameraIsNearTheMiddleOfItsWindow() {
        for (double air : new double[] {0.0, -1.0, 383.9, 384.0, -7_654_321.5, 1.25e8}) {
            double middle = (CloudBuilder.origin(air) + SIZE / 2) * (double) CloudBuilder.CELL;
            assertTrue(Math.abs(air - middle) <= CloudBuilder.SNAP * CloudBuilder.CELL, "at " + air);
            assertEquals(0, Math.floorMod(CloudBuilder.origin(air), CloudBuilder.SNAP));
        }
    }

    /** Rule 4 of the retrospective: in fair weather no column changes fast, in arriving rain within its half minute. */
    @Test
    void changeHasASpeedLimit() {
        int fair = 0;
        byte[] before = map(SEED, 7000.0, 0.0, 0.0, CloudClimate.Front.NONE);
        for (int k = 1; k <= 60; k++) {
            byte[] now = map(SEED, 7000.0 + k * CloudMap.STEP, 0.0, 0.0, CloudClimate.Front.NONE);
            for (int i = 0; i < SIZE * SIZE; i++) {
                fair = Math.max(fair, Math.abs(cover(now, i) - cover(before, i)));
            }
            before = now;
        }
        assertTrue(fair <= 14, "a column of fair-weather sky changed by " + fair + "/255 in " + CloudMap.STEP + " s");
        assertTrue(fair > 0, "but the sky does change");

        CloudClimate.Forecast rain = new CloudClimate.Forecast(true, false, 0.8f, 0f, false, -1f, -1f, 0f);
        CloudClimate.Front front = CloudClimate.Front.NONE;
        int most = 0;
        before = map(SEED, 7000.0, 0.0, 0.0, front);
        for (int k = 1; k <= 10; k++) {
            front = CloudClimate.step(front, rain, (float) CloudMap.STEP);
            byte[] now = map(SEED, 7000.0 + k * CloudMap.STEP, 0.0, 0.0, front);
            for (int i = 0; i < SIZE * SIZE; i++) {
                most = Math.max(most, Math.abs(cover(now, i) - cover(before, i)));
            }
            before = now;
        }
        assertTrue(most <= 60, "arriving rain changed a column by " + most + "/255 in one step");
    }

    @Test
    void theWeatherArrivesAndLeavesInItsTime() {
        CloudClimate.Forecast rain = new CloudClimate.Forecast(true, true, 0.9f, 0f, false, -1f, -1f, -1f);
        CloudClimate.Front f = CloudClimate.Front.NONE;
        int steps = 0;
        while (f.front() < 1f) {
            f = CloudClimate.step(f, rain, 1f);
            steps++;
        }
        assertTrue(steps >= 20 && steps <= 40, "rain clouds took " + steps + " s");
        assertEquals(0.9f, f.rain(), 1e-5f);
        steps = 0;
        while (f.front() > 0f) {
            f = CloudClimate.step(f, CloudClimate.Forecast.DRY, 1f);
            steps++;
            assertTrue(f.front() == 0f || f.rain() > 0.8f, "clouds that leave stay heavy until they are gone");
        }
        assertTrue(steps >= 40 && steps <= 80, "they left in " + steps + " s");
        assertEquals(0f, f.rain());

        // a forecast rain gathers its clouds beforehand, and there is no step when it starts
        CloudClimate.Front g = CloudClimate.Front.NONE;
        for (int left = 100; left > 0; left--) {
            g = CloudClimate.step(g, new CloudClimate.Forecast(false, false, 0f, 0.8f, false, left, -1f, 5000f), 1f);
        }
        assertTrue(g.front() > 0.5f && g.front() <= CloudClimate.GATHERED, "gathered " + g.front());
        CloudClimate.Front started = CloudClimate.step(g, rain, 1f);
        assertTrue(started.front() - g.front() < 0.05f);
    }

    /** Someone who joins during a change sees the sky the others see. */
    @Test
    void joiningLateGivesTheSameSky() {
        CloudClimate.Front there = CloudClimate.Front.NONE;
        for (int s = 1; s <= 45; s++) {
            CloudClimate.Forecast now = new CloudClimate.Forecast(true, false, 0.8f, 0f, false, -1f, -1f, s);
            there = CloudClimate.step(there, now, 1f);
            CloudClimate.Front joining = CloudClimate.enter(now);
            if (s >= CloudClimate.GATHERED * CloudClimate.ARRIVE) {
                assertEquals(there.front(), joining.front(), 0.02f, "after " + s + " s of rain");
            }
            assertEquals(there.rain(), joining.rain(), 0.02f);
        }
        for (int s = 1; s <= 70; s++) {
            CloudClimate.Forecast now = new CloudClimate.Forecast(false, false, 0f, 0f, false, -1f, -1f, s);
            there = CloudClimate.step(there, now, 1f);
            assertEquals(there.front(), CloudClimate.enter(now).front(), 0.02f, s + " s after the rain");
        }
        assertEquals(CloudClimate.Front.NONE, CloudClimate.enter(CloudClimate.Forecast.DRY), "no weather mod: settled");
    }

    @Test
    void theDriftIsSmoothAndNeedsNoHistory() {
        double[] a = new double[2];
        double[] b = new double[2];
        double fastest = 0.0;
        for (double t = 0.0; t < 7200.0; t += 0.25) {
            CloudClimate.drift(2.1, t, 1.0, a);
            CloudClimate.drift(2.1, t + 0.25, 1.0, b);
            fastest = Math.max(fastest, Math.hypot(b[0] - a[0], b[1] - a[1]) / 0.25);
        }
        assertTrue(fastest > CloudClimate.DRIFT && fastest < CloudClimate.DRIFT * 1.6, "blocks a second: " + fastest);
        CloudClimate.drift(2.1, 5e7, 1.0, a);
        CloudClimate.drift(2.1, 5e7 + 0.01, 1.0, b);
        double step = Math.hypot(b[0] - a[0], b[1] - a[1]);
        assertTrue(step > 0.02 && step < 0.05, "still smooth after years of play: " + step);
    }

    /** Fair weather leaves blue sky, rain closes it, a dry land has fewer clouds, and storms grow tall. */
    @Test
    void theRulesGiveTheRightSkies() {
        double fair = 0.0;
        for (int day = 0; day < 12; day++) {
            map(SEED * (day + 3), 5000.0 + day * 1200.0, day * 9000.0, 0.0, CloudClimate.Front.NONE);
            fair += builder.meanCover() / 12.0;
        }
        System.out.printf(java.util.Locale.ROOT, "mean fair-weather cover %.3f%n", fair);
        assertTrue(fair > 0.18 && fair < 0.45, "mean fair-weather cover " + fair);
        map(SEED, 5000.0, 0.0, 0.0, RAIN);
        assertTrue(builder.meanCover() > 0.9f, "rain leaves holes: " + builder.meanCover());

        CloudBuilder.Input here = input(SEED, 5000.0, 0.0, 0.0, CloudClimate.Front.NONE);
        map(here);
        float plains = builder.meanCover();
        map(new CloudBuilder.Input(here.seed(), here.seconds(), here.driftX(), here.driftZ(), here.cellX(), here.cellZ(),
                here.front(), null, PLAIN, (x, z, s) -> 0.05f));
        assertTrue(builder.meanCover() < plains * 0.6f, "a desert's sky is as cloudy as any other");

        byte[] storm = map(SEED, 5000.0, 0.0, 0.0, new CloudClimate.Front(1f, 1f, 1f));
        int tall = 0;
        for (int i = 0; i < SIZE * SIZE; i++) {
            tall = Math.max(tall, storm[i * 4 + 2] & 255);
        }
        assertTrue(tall > 230, "storm towers reach " + tall + "/255");
    }

    /** A weather mod's showers stay regional in the clouds. */
    @Test
    void regionalShowersShow() {
        CloudBuilder.Input in = input(SEED, 5000.0, 0.0, 0.0, new CloudClimate.Front(1f, 0.6f, 0f));
        Weather.State cells = new Weather.State(Weather.Type.RAIN, 0.6f, 1f, Weather.Type.CLEAR, 0f, -1L, 42L, 1f);
        byte[] map = map(new CloudBuilder.Input(in.seed(), in.seconds(), in.driftX(), in.driftZ(), in.cellX(), in.cellZ(),
                in.front(), cells, PLAIN, CloudBuilder.Biomes.NONE));
        int low = 255;
        int high = 0;
        for (int i = 0; i < SIZE * SIZE; i++) {
            low = Math.min(low, map[i * 4 + 3] & 255);
            high = Math.max(high, map[i * 4 + 3] & 255);
        }
        assertTrue(high - low > 80, "rain from " + low + " to " + high);
    }

    /** The plan's budget: half a percent of one core, 20 ms for every 4 s of world time. */
    @Test
    void aMapIsCheap() {
        for (int warm = 0; warm < 20; warm++) {
            map(SEED, warm * 4.0, 0.0, 0.0, RAIN);
        }
        ByteBuffer out = ByteBuffer.allocateDirect(CloudBuilder.BYTES);
        long best = Long.MAX_VALUE;
        for (int k = 0; k < 20; k++) {
            CloudBuilder.Input in = input(SEED, 9000.0 + k * 4.0, 0.0, 0.0, RAIN);
            long t0 = System.nanoTime();
            builder.build(in, out);
            best = Math.min(best, System.nanoTime() - t0);
        }
        System.out.printf(java.util.Locale.ROOT, "one cloud map: %.1f ms%n", best / 1e6);
        assertTrue(best < 20_000_000L, "one map took " + best / 1e6 + " ms");
    }
}
