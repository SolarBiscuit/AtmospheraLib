package com.solarbiscuit.atmosphera.lib.wind;

import net.minecraft.world.level.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 0.24.0 (LB-17): whatever a provider answers, no reader gets a number that is none. */
class WindTest {
    /** Answers what the test puts here, on all three ways to ask. */
    private static final class Given implements WindProvider {
        private float[] v = {0.6f, 0.8f, 0.5f, 0.2f};
        private int asked;

        @Override
        public String name() {
            return "test";
        }

        @Override
        public void global(Level level, float partialTick, WindVector out) {
            asked++;
            out.set(v[0], v[1], v[2], v[3]);
        }

        @Override
        public void globalAt(Level level, double seconds, WindVector out) {
            out.set(v[0], v[1], v[2], v[3]);
        }

        @Override
        public void sample(Level level, double x, double y, double z, float partialTick, WindVector out) {
            out.set(v[0], v[1], v[2], v[3]);
        }
    }

    private final Given given = new Given();
    private Object before;

    @BeforeEach
    void register() throws Exception {
        before = provider().get(null);
        provider().set(null, given);
        Wind.newFrame();
    }

    @AfterEach
    void restore() throws Exception {
        provider().set(null, before);
        Wind.leaveLevel();
    }

    private static Field provider() throws Exception {
        Field f = Wind.class.getDeclaredField("provider");
        f.setAccessible(true);
        return f;
    }

    private static String text(WindVector w) {
        return w.dirX + " " + w.dirZ + " " + w.strength + " " + w.gust;
    }

    private String[] all() {
        WindVector w = new WindVector();
        String[] out = new String[4];
        Wind.global(null, 0.5f, w);
        out[0] = text(w);
        w.set(9f, 9f, 9f, 9f);
        Wind.global(null, 0.5f, w); // the frame's stored one
        out[1] = text(w);
        Wind.globalAt(null, 12.0, w);
        out[2] = text(w);
        Wind.sample(null, 1, 64, 1, 0.5f, w);
        out[3] = text(w);
        return out;
    }

    @Test
    void aBrokenProviderIsCalm() {
        for (int i = 0; i < 4; i++) {
            for (float bad : new float[] {Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
                given.v = new float[] {0.6f, 0.8f, 0.5f, 0.2f};
                given.v[i] = bad;
                Wind.newFrame();
                for (String answer : all()) {
                    assertEquals("1.0 0.0 0.0 0.0", answer, "value " + i + " = " + bad);
                }
            }
        }
        given.v = new float[] {Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.5f, 0.2f};
        Wind.newFrame();
        assertEquals("1.0 0.0 0.0 0.0", all()[0], "two infinities that cancel");
    }

    @Test
    void aGoodProviderIsHandedOnAndAskedOnceAFrame() {
        for (String answer : all()) {
            assertEquals("0.6 0.8 0.5 0.2", answer);
        }
        assertEquals(1, given.asked);
    }
}
