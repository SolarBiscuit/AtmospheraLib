package com.solarbiscuit.atmosphera.atmosphera.cloud;

import com.solarbiscuit.atmosphera.atmosphera.sky.SkyModel;
import org.junit.jupiter.api.Test;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Atmosphera 0.24.0: the clouds' noise and light, as far as they can be told without a picture. */
class CloudLookTest {
    /** The largest and the usual step between neighbors, inside the noise and over its edge, along one axis. */
    private static double[] steps(byte[] v, int n, int axis) {
        int stride = axis == 0 ? 1 : axis == 1 ? n : n * n;
        long inside = 0, seam = 0, insideCount = 0, seamCount = 0;
        for (int i = 0; i < v.length; i++) {
            int at = i / stride % n;
            if (at < n - 1) {
                inside += Math.abs((v[i] & 255) - (v[i + stride] & 255));
                insideCount++;
            } else {
                seam += Math.abs((v[i] & 255) - (v[i - stride * (n - 1)] & 255));
                seamCount++;
            }
        }
        return new double[] {(double) inside / insideCount, (double) seam / seamCount};
    }

    @Test
    void theNoiseRepeatsWithoutASeamAndIsAlwaysTheSame() {
        byte[] shape = CloudNoise.shape();
        byte[] detail = CloudNoise.detail();
        assertArrayEquals(detail, CloudNoise.detail());
        for (int axis = 0; axis < 3; axis++) {
            double[] s = steps(shape, CloudNoise.SHAPE, axis);
            double[] d = steps(detail, CloudNoise.DETAIL, axis);
            assertTrue(s[1] < s[0] * 1.3, "shape, axis " + axis + ": step over the edge " + s[1] + ", inside " + s[0]);
            assertTrue(d[1] < d[0] * 1.3, "detail, axis " + axis + ": step over the edge " + d[1] + ", inside " + d[0]);
        }
    }

    @Test
    void theNoiseUsesItsWholeRange() {
        int[] count = new int[256];
        for (byte b : CloudNoise.shape()) {
            count[b & 255]++;
        }
        int total = CloudNoise.SHAPE * CloudNoise.SHAPE * CloudNoise.SHAPE;
        int low = 0, high = 0;
        for (int i = 0; i < 64; i++) {
            low += count[i];
            high += count[255 - i];
        }
        assertTrue(low > total * 0.15 && high > total * 0.15, "quarters: " + (double) low / total + " and " + (double) high / total);
    }

    @Test
    void theShaderRepeatsTheNoiseWhereTheCodeDoes() {
        Matcher m = Pattern.compile("CLOUD_SHAPE = 1\\.0 / ([0-9.]+);").matcher(CloudGlsl.DENSITY);
        assertTrue(m.find());
        assertEquals(CloudPass.BILLOWS, Double.parseDouble(m.group(1)));
    }

    @Test
    void theLightNeverJumpsAndNeverRunsFlat() {
        SkyModel.build();
        CloudLight light = new CloudLight();
        float[] before = null;
        for (double up = Math.toRadians(80); up > Math.toRadians(-80); up -= Math.toRadians(0.05)) {
            float y = (float) Math.sin(up);
            float side = (float) Math.cos(up);
            light.set(side * 0.6f, y, side * 0.8f, 0.3, 1f, 0f, 1f);
            assertEquals(1.0, Math.sqrt(light.shade[0] * light.shade[0] + light.shade[1] * light.shade[1] + light.shade[2] * light.shade[2]), 1e-3);
            assertTrue(light.shade[1] >= 0.169f, "the clouds' shade at " + Math.toDegrees(up) + ": " + light.shade[1]);
            float[] now = new float[6];
            for (int c = 0; c < 3; c++) {
                // what a cloud in full light and one in full shade look like, 0..1
                now[c] = shown(light.sun[c] * 0.8f + light.sky[c], light.sun[3]);
                now[3 + c] = shown(light.sky[c] * 0.6f, light.sun[3]);
                assertTrue(Float.isFinite(now[c]) && now[c] >= 0f);
            }
            for (int c = 0; before != null && c < 6; c++) {
                // 0.05 degrees are a sixth of a second; the quickest part of a sunset changes by 0.03 in it, a light cut off by 0.4
                assertTrue(Math.abs(now[c] - before[c]) < 0.06f,
                        "color " + c + " jumps from " + before[c] + " to " + now[c] + " with the sun at " + Math.toDegrees(up));
            }
            before = now;
        }
    }

    @Test
    void cloudsKeepARedGlowAfterTheSunIsDown() {
        SkyModel.build();
        CloudLight light = new CloudLight();
        light.set(0f, (float) Math.sin(Math.toRadians(-1)), 1f, 0.3, 1f, 0f, 1f);
        assertTrue(light.sun[0] > 4f * light.sun[1] && light.sun[0] > 0.03f, light.sun[0] + " red, " + light.sun[1] + " green");
        assertTrue(light.glow[1] < 0f && light.glow[2] > 0.9f, "it still comes from where the sun went down");
    }

    @Test
    void aCloudsLitSideIsBrighterByDayThanAtNight() {
        SkyModel.build();
        CloudLight day = new CloudLight(), night = new CloudLight(), rain = new CloudLight();
        day.set(0f, 0.8f, 0.6f, 0.3, 1f, 0f, 1f);
        rain.set(0f, 0.8f, 0.6f, 0.3, 1f, 1f, 1f);
        night.set(0f, -0.8f, 0.6f, 0.3, 1f, 0f, 1f);
        float a = shown(day.sun[1] + day.sky[1], day.sun[3]);
        float b = shown(night.sun[1] + night.sky[1], night.sun[3]);
        float c = shown(rain.sun[1] + rain.sky[1], rain.sun[3]);
        assertTrue(a > 0.75f && b < 0.35f && c < a, "day " + a + ", night " + b + ", rain " + c);
    }

    /** Strips drawn in a second, and the work in them, at a frame rate; every third frame a little late. */
    private static double[] second(double fps) {
        CloudDome.Pace pace = new CloudDome.Pace();
        double strips = 0, work = 0;
        for (int i = 0; i < 10 * fps; i++) {
            double w = pace.take((i % 3 == 0 ? 1.1 : 0.95) / fps, false);
            strips += w > 0 ? 0.1 : 0;
            work += w * 0.1;
        }
        return new double[] {strips, work};
    }

    @Test
    void theDomesWorkGoesByTimeAndNotByFrames() {
        for (double fps : new double[] {30, 60, 75, 100, 144, 165, 240, 500, 900}) {
            double[] s = second(fps);
            assertTrue(s[0] <= 76 && s[0] >= Math.min(fps, 60) * 0.8, s[0] + " strips a second at " + fps + " fps");
            assertEquals(1.0, s[1], 0.04, "a second's work in a second at " + fps + " fps");
        }
        assertTrue(second(10)[1] < 0.4, "a slow frame is not made slower");
        assertTrue(new CloudDome.Pace().take(0.0, true) > 0, "the first dome does not wait");
    }

    private static float shown(float light, float exposure) {
        return (float) Math.pow(1.0 - Math.exp(-light * exposure), 1.0 / 2.2);
    }
}
