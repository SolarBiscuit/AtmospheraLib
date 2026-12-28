package com.solarbiscuit.atmosphera.atmosphera.cloud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.solarbiscuit.atmosphera.lib.world.CloudShadowShader;
import org.junit.jupiter.api.Test;

/** Atmosphera 0.25.7: where the clouds' shadows fall, and when. */
class CloudShadeTest {
    private static final double SIZE = CloudBuilder.SIZE * (double) CloudBuilder.CELL;

    /** What atmos_cloudShadow works out: the place in the map for a camera-relative point. */
    private static double[] lookup(float[] place, float[] ray, double x, double y, double z) {
        double up = ray[0] - y;
        return new double[] {frac(place[0] + (x + ray[1] * up) * place[2]), frac(place[1] + (z + ray[2] * up) * place[2])};
    }

    private static double frac(double v) {
        return v - Math.floor(v);
    }

    /** Blocks between two places in a map that repeats. */
    private static double apart(double a, double b) {
        double d = Math.abs(a - b);
        return Math.min(d, 1.0 - d) * SIZE;
    }

    @Test
    void aShadowLiesAtTheFootOfItsCloudsRay() {
        float[] place = new float[4];
        float[] ray = new float[4];
        double base = 288.0;
        for (double[] sun : new double[][] {{0.3, 0.9, 0.316}, {-0.8, 0.45, 0.4}, {0.0, 1.0, 0.0}, {0.93, 0.2, -0.3}}) {
            double n = Math.sqrt(sun[0] * sun[0] + sun[1] * sun[1] + sun[2] * sun[2]);
            float[] toward = {(float) (sun[0] / n), (float) (sun[1] / n), (float) (sun[2] / n)};
            // far out, over the map's edge, with a drift of days
            for (double[] camera : new double[][] {{10, 70, -20}, {29_999_000, 120, -29_999_500}, {6140, 64, 6150}}) {
                double driftX = 123_456.7;
                double driftZ = -98_765.4;
                // a piece of cloud on the base, and the ground its ray ends on
                double cloudX = camera[0] + 700;
                double cloudZ = camera[2] - 350;
                double ground = 63;
                double groundX = cloudX - toward[0] / toward[1] * (base - ground);
                double groundZ = cloudZ - toward[2] / toward[1] * (base - ground);
                CloudShade.fill(camera[0] - driftX, camera[2] - driftZ, (float) (base - camera[1]), toward, 1f, place, ray);
                double[] uv = lookup(place, ray, groundX - camera[0], ground - camera[1], groundZ - camera[2]);
                assertTrue(apart(uv[0], frac((cloudX - driftX) / SIZE)) < 2.0);
                assertTrue(apart(uv[1], frac((cloudZ - driftZ) / SIZE)) < 2.0);
            }
        }
    }

    @Test
    void shadowsComeAndGoWithTheHeightOfTheLight() {
        assertEquals(0f, CloudShade.strength(1f, true, 0.05f, true));
        assertEquals(1f, CloudShade.strength(1f, true, 0.5f, true));
        assertEquals(0.5f, CloudShade.strength(0.5f, true, 0.5f, false));
        assertEquals(0f, CloudShade.strength(0.5f, false, 0.5f, false), "the moon's can be off");
        assertEquals(0.5f, CloudShade.strength(0.5f, false, 0.5f, true), "and the sun's stay");
        // gone before the light the shade is drawn for stops following the sun
        CloudLight light = new CloudLight();
        for (double up = CloudShade.LOW; up < 1; up += 0.01) {
            light.set((float) Math.sqrt(1 - up * up), (float) up, 0f, 0.3, 1f, 0f, 1f);
            if (light.shade[1] != light.glow[1]) {
                assertTrue(CloudShade.strength(1f, true, light.glow[1], true) < 0.65f, "at " + up);
            }
        }
    }

    @Test
    void theShaderReadsNothingWithoutShadows() {
        String code = CloudShadowShader.GLSL;
        assertTrue(code.indexOf("return 1.0") < code.indexOf("textureLod"));
    }
}
