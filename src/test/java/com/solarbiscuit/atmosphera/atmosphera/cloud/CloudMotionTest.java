package com.solarbiscuit.atmosphera.atmosphera.cloud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CloudMotionTest {
    private static CloudMotion fly(double speed, double seconds, double frame) {
        CloudMotion m = new CloudMotion();
        for (double t = 0; t < seconds; t += frame) {
            assertFalse(m.see(1000 + speed * t, 50, -300, frame));
        }
        return m;
    }

    @Test
    void aSteadyFlightIsForeseenAtAnyFrameRate() {
        for (double fps : new double[] {30, 60, 240}) {
            CloudMotion m = fly(30, 1.5, 1 / fps);
            assertEquals(15.0, m.ahead(0, 0.5), 0.1, fps + " fps");
            assertEquals(0.0, m.ahead(1, 0.5), 1e-9);
            assertEquals(0.0, m.ahead(2, 0.5), 1e-9);
        }
    }

    @Test
    void aStillCameraMovesNothing() {
        assertEquals(0.0, fly(0, 1, 1 / 60.0).ahead(0, 0.5));
        assertEquals(0.0, fly(0.05, 1, 1 / 60.0).ahead(0, 0.5), "a drifting sky alone is no flight");
    }

    @Test
    void aStopIsForgottenWithinAThirdOfASecond() {
        CloudMotion m = fly(30, 1, 1 / 60.0);
        for (int i = 0; i < 20; i++) {
            m.see(1000 + 30, 50, -300, 1 / 60.0);
        }
        assertTrue(m.ahead(0, 0.5) < 1.0);
    }

    @Test
    void aTeleportIsNoFlight() {
        CloudMotion m = fly(10, 1, 1 / 60.0);
        assertTrue(m.see(5000, 80, 5000, 1 / 60.0));
        assertEquals(0.0, m.ahead(0, 0.5));
        assertFalse(m.see(5000, 80, 5000, 1 / 60.0));
        m.forget();
        assertFalse(m.see(0, 0, 0, 1 / 60.0), "the first place is no jump");
    }

    @Test
    void veryFastFlightIsHeldBack() {
        CloudMotion m = fly(200, 1, 1 / 240.0);
        assertEquals(CloudMotion.FARTHEST, m.ahead(0, 0.5), 1e-6);
        assertEquals(m.ahead(0, CloudMotion.LONGEST), m.ahead(0, 5.0), 1e-9);
    }
}
