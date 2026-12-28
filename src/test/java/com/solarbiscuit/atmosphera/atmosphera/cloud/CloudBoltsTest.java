package com.solarbiscuit.atmosphera.atmosphera.cloud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Atmosphera 0.25.11: the light of a bolt over time, and the skybox's color on the clouds. */
class CloudBoltsTest {
    @Test
    void aBoltFlashesAndIsGone() {
        for (int seed = 0; seed < 500; seed++) {
            assertEquals(1f, CloudBolts.flash(0.0, seed), 1e-6f);
            assertEquals(0f, CloudBolts.flash(-0.01, seed));
            assertEquals(0f, CloudBolts.flash(CloudBolts.LASTS, seed));
            assertTrue(CloudBolts.flash(CloudBolts.LASTS - 0.005, seed) < 0.01f, "no step at the end");
            int flashes = 1;
            float before = 1f;
            float low = 1f;
            for (double t = 0.002; t < CloudBolts.LASTS; t += 0.002) {
                float now = CloudBolts.flash(t, seed);
                assertTrue(now >= 0f && now <= 1f);
                if (now > before + 0.1f) {
                    flashes++;
                }
                low = Math.min(low, now);
                before = now;
            }
            assertTrue(flashes >= 2 && flashes <= 5, seed + ": " + flashes);
            assertTrue(low < 0.01f);
        }
    }

    @Test
    void aSkyboxLendsItsColorAndNothingElseDoes() {
        com.solarbiscuit.atmosphera.atmosphera.sky.SkyModel.build(); // without it the sky is black
        CloudLight light = new CloudLight();
        light.set(0.6f, 0.8f, 0f, 0.3, 1f, 0f, 1f);
        float[] plain = light.sky.clone();
        assertTrue(plain[0] > 0.01f && plain[2] > plain[0], "a blue sky");
        light.skybox(1f, 0.2f, 0.1f, 0f);
        org.junit.jupiter.api.Assertions.assertArrayEquals(plain, light.sky, 0f);
        light.skybox(0.9f, 0.3f, 0.2f, 0.5f);
        assertTrue(light.sky[0] / light.sky[2] > plain[0] / plain[2] * 1.5f, "a red skybox reddens");
        assertEquals(plain[3], light.sky[3], "the rim's strength stays");
        for (int c = 0; c < 3; c++) {
            assertTrue(light.sky[c] >= 0f && light.sky[c] < 1f);
        }
    }
}
