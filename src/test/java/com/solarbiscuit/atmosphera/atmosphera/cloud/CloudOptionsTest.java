package com.solarbiscuit.atmosphera.atmosphera.cloud;

import com.solarbiscuit.atmosphera.lib.options.AtmosConfig;
import com.solarbiscuit.atmosphera.lib.options.AtmosOption;
import com.solarbiscuit.atmosphera.lib.options.OptionAccess;
import com.solarbiscuit.atmosphera.lib.options.Profiles.Preset;
import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Atmosphera 0.25.0: the cloud settings. At their defaults the clouds are the ones of 0.24.3, and every setting does something. */
class CloudOptionsTest {
    private static final long SEED = 0x1234_5678_9ABCL;
    private static final CloudClimate.Front DRY = CloudClimate.Front.NONE;
    private static final CloudClimate.Front STORM = new CloudClimate.Front(1f, 1f, 1f);

    private final CloudBuilder builder = new CloudBuilder();

    @BeforeEach
    @AfterEach
    void defaults() {
        FamilyBoot.boot();
        for (AtmosOption<?> o : options()) {
            OptionAccess.reset(o);
        }
        CloudOptions.update();
    }

    private static List<AtmosOption<?>> options() {
        AtmosConfig config = AtmosConfig.all().stream().filter(c -> c.modId().equals("atmosphera")).findFirst().orElseThrow();
        return config.options().stream().<AtmosOption<?>>map(o -> o).filter(o -> o.path().startsWith("clouds.")).toList();
    }

    private byte[] map(CloudClimate.Settings settings, CloudClimate.Front front) {
        double[] drift = new double[2];
        CloudClimate.drift(1.0, 86_400.0, 1.0, drift);
        ByteBuffer out = ByteBuffer.allocateDirect(CloudBuilder.BYTES);
        builder.build(new CloudBuilder.Input(SEED, 86_400.0, drift[0], drift[1], CloudBuilder.origin(500.0), CloudBuilder.origin(-900.0),
                front, null, settings, CloudBuilder.Biomes.NONE), out);
        byte[] bytes = new byte[CloudBuilder.BYTES];
        out.get(0, bytes);
        return bytes;
    }

    private static double mean(byte[] map, int channel) {
        double sum = 0.0;
        for (int i = channel; i < map.length; i += 4) {
            sum += map[i] & 255;
        }
        return sum / (map.length / 4.0);
    }

    private static CloudClimate.Settings kinds(float heaps, float small, float sheets, float deck, float towers) {
        return new CloudClimate.Settings(1f, 1f, 1f, 1f, 1f, 1f, 1f, new CloudClimate.Kinds(heaps, small, sheets, deck, towers), true, 0);
    }

    @Test
    void theDefaultsAreTheCloudsAsTheyWere() {
        assertEquals(CloudClimate.Settings.DEFAULT, CloudOptions.settings());
        assertEquals(CloudOptions.Shape.DEFAULT, CloudOptions.shape());
        assertEquals(CloudOptions.Look.DEFAULT, CloudOptions.look());
        assertEquals(CloudDome.Quality.MEDIUM, CloudOptions.tier());
        assertEquals(CloudOptions.Links.DEFAULT, CloudOptions.links());
        CloudLight light = new CloudLight();
        light.set(0.3f, 0.5f, 0.8f, 0.3, 1f, 0f, 1f);
        float[] sun = light.sun.clone();
        float[] sky = light.sky.clone();
        CloudOptions.Look.DEFAULT.apply(light, 0.5f);
        assertArrayEquals(sun, light.sun, 1e-6f);
        assertArrayEquals(sky, light.sky, 1e-6f);
    }

    /** Each number, color and quality, moved to another value alone, changes what the passes get, and back again. */
    @Test
    void everySettingReachesTheClouds() {
        List<String> read = List.of("clouds.enabled", "clouds.enabled_respect_overlap", "clouds.when_off", "clouds.follow_video_settings",
                "clouds.hide_distant_horizons_clouds", "clouds.dimensions_off"); // these are asked directly
        List<String> dead = new ArrayList<>();
        int tried = 0;
        for (AtmosOption<?> o : options()) {
            if (read.contains(o.path())) {
                continue;
            }
            Object before = o.get();
            Object other = before instanceof Boolean b ? (Object) !b : before instanceof Double d ? (Object) (d * 0.5)
                    : before instanceof Integer i ? (Object) (o.path().endsWith("distance") ? 3000 : o.path().endsWith("reach") ? 800 : i + 100000 / (o.path().endsWith("height") ? 1000 : 1))
                    : o.path().endsWith("tint") ? "#FF8040" : o.path().endsWith("water_map") ? "LARGE" : "HIGH";
            List<Object> was = now();
            assertTrue(OptionAccess.set(o, other), o.path() + " " + other);
            if (!CloudOptions.update() || was.equals(now())) {
                dead.add(o.path());
            }
            OptionAccess.reset(o);
            CloudOptions.update();
            assertEquals(was, now(), o.path() + " back");
            tried++;
        }
        assertEquals(List.of(), dead);
        assertTrue(tried > 25, "only " + tried);
        assertFalse(CloudOptions.update(), "nothing changed, nothing worked out");
    }

    private static List<Object> now() {
        return List.of(CloudOptions.settings(), CloudOptions.shape(), CloudOptions.look(), CloudOptions.tier(), CloudOptions.links());
    }

    @Test
    void theKindsOfClouds() {
        byte[] all = map(CloudClimate.Settings.DEFAULT, DRY);
        assertArrayEquals(all, map(kinds(1f, 1f, 1f, 1f, 1f), DRY));
        double cover = mean(all, 0);
        assertTrue(mean(map(kinds(0f, 1f, 1f, 1f, 1f), DRY), 0) < cover * 0.7, "no cumulus");
        assertTrue(mean(map(kinds(2f, 1f, 1f, 1f, 1f), DRY), 0) > cover, "more cumulus");
        assertTrue(mean(map(kinds(1f, 0f, 1f, 1f, 1f), DRY), 0) < cover, "no small clouds");
        assertTrue(mean(map(kinds(1f, 1f, 2f, 1f, 1f), DRY), 0) > cover, "more sheets");
        assertEquals(0.0, mean(map(kinds(0f, 0f, 0f, 1f, 1f), DRY), 0), "none of any kind");
        assertEquals(0.0, mean(map(new CloudClimate.Settings(0f, 1f, 1f, 1f, 1f, 1f, 1f), DRY), 0), "an amount of 0");

        double storm = mean(map(CloudClimate.Settings.DEFAULT, STORM), 0);
        assertTrue(storm > 200.0, "a storm closes the sky: " + storm);
        assertTrue(mean(map(kinds(1f, 1f, 1f, 0f, 1f), STORM), 0) < storm * 0.8, "no gray cover");
        assertTrue(mean(map(kinds(1f, 1f, 1f, 1f, 0f), STORM), 2) < mean(map(CloudClimate.Settings.DEFAULT, STORM), 2) * 0.8, "no towers");
        assertTrue(mean(map(kinds(0f, 0f, 0f, 0f, 1f), STORM), 2) > 10.0, "a storm's towers stand without cumulus");
    }

    /** A map is drawn every four seconds of play: the smallest clouds, four times as many, may not make it slow. */
    @Test
    void theSmallestCloudsAreStillQuick() {
        CloudClimate.Settings dense = new CloudClimate.Settings(2f, 1.6f, 0.5f, 1f, 1f, 1f, 1f, new CloudClimate.Kinds(2f, 2f, 2f, 1f, 1f), true, 0);
        for (int i = 0; i < 4; i++) {
            map(dense, STORM);
        }
        long t0 = System.nanoTime();
        map(dense, STORM);
        double millis = (System.nanoTime() - t0) / 1e6;
        assertTrue(millis < 1000.0, millis + " ms");
    }

    @Test
    void withoutTheForecastNothingGathers() {
        CloudClimate.Forecast soon = new CloudClimate.Forecast(false, false, 0f, 0.8f, true, 20f, 30f, 500f);
        assertTrue(CloudClimate.target(soon).front() > 0.2f);
        assertEquals(0f, CloudClimate.target(soon.blind()).front());
        CloudClimate.Forecast raining = new CloudClimate.Forecast(true, false, 0.7f, 0f, false, 100f, 30f, 60f);
        assertEquals(1f, CloudClimate.target(raining.blind()).front(), "the rain that is there stays");
    }

    @Test
    void qualityWithoutTheNearClouds() {
        assertEquals(CloudDome.Quality.HIGH, CloudDome.Quality.HIGH.with(true, 1f));
        assertFalse(CloudDome.Quality.HIGH.with(false, 1f).near());
        assertFalse(CloudDome.Quality.LOW.with(true, 1f).near());
        assertEquals(0.125, CloudDome.Quality.MEDIUM.with(true, 2f).seconds());
    }

    @Test
    void lookOfTheLight() {
        CloudLight light = new CloudLight();
        light.set(0.3f, 0.05f, 0.95f, 0.3, 1f, 0f, 1f);
        float[] plain = light.sun.clone();
        new CloudOptions.Look(2f, 0f, 1f, 1f, 1f, 1f, 0xFFFFFF, 5200f).apply(light, 0.05f);
        assertEquals(plain[3] * 2f, light.sun[3], 1e-5f);
        assertEquals(light.sun[0], light.sun[2], 1e-6f, "no color is gray");
        assertNotEquals(plain[0], plain[2], 1e-3f);
        light.set(0.3f, -0.6f, 0.7f, 0.3, 1f, 0f, 1f);
        float moon = light.sun[1];
        new CloudOptions.Look(1f, 1f, 1f, 1f, 3f, 1f, 0xFFFFFF, 5200f).apply(light, -0.6f);
        assertEquals(moon * 3f, light.sun[1], moon * 1e-3f, "night only");
    }

    /** The first start with cloud settings: a player on a preset stays on it. */
    @Test
    void theUpgradeFollowsThePreset() {
        assertEquals(Preset.POTATO, CloudUpgrade.preset(Set.of(Preset.POTATO, Preset.LOW), "LOW", "LOW", "LOW"));
        assertEquals(Preset.LOW, CloudUpgrade.preset(Set.of(Preset.LOW), "LOW", "LOW", "LOW"));
        assertEquals(Preset.LOW, CloudUpgrade.preset(Set.of(), "LOW", "LOW", "LOW"));
        assertEquals(Preset.HIGH, CloudUpgrade.preset(Set.of(Preset.HIGH), "ULTRA", "HIGH", "HIGH"));
        assertEquals(Preset.CUSTOM, CloudUpgrade.preset(Set.of(), "ULTRA", "HIGH", "HIGH"), "the defaults say nothing");
        assertEquals(Preset.CUSTOM, CloudUpgrade.preset(Set.of(Preset.CUSTOM, Preset.HIGH), "ULTRA", "HIGH", "HIGH"));
        assertEquals(Preset.CUSTOM, CloudUpgrade.preset(Set.of(Preset.MEDIUM), "MEDIUM", "MEDIUM", "MEDIUM"), "the defaults are Medium's");
    }
}
