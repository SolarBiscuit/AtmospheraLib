package com.solarbiscuit.atmosphera.lib.world;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 0.18.0 (WMS-010): whatever a weather mod or a server states, no NaN and no missing kind reaches the uniforms. */
class WeatherStateTest {
    /** 0.19.0: the numbers in the message. 0.10 to 0.18 sent the ordinals: these must never change. */
    @Test
    void theNumbersOnTheWireStay() {
        Weather.Type[] wire = {Weather.Type.CLEAR, Weather.Type.DRIZZLE, Weather.Type.LIGHT_RAIN, Weather.Type.RAIN,
                Weather.Type.HEAVY_RAIN, Weather.Type.STORM};
        assertEquals(wire.length, Weather.Type.values().length, "a new kind needs a number here");
        for (int i = 0; i < wire.length; i++) {
            assertEquals(i, wire[i].id());
            assertEquals(wire[i], Weather.Type.byId(i));
        }
        assertEquals(Weather.Type.RAIN, Weather.Type.byId(99));
        assertEquals(Weather.Type.RAIN, Weather.Type.byId(-1));
    }

    @Test
    void aStateIsAlwaysUsable() {
        Weather.State s = new Weather.State(null, Float.NaN, Float.POSITIVE_INFINITY, null, Float.NaN, -1, 7, Float.NaN);
        assertEquals(new Weather.State(Weather.Type.CLEAR, 0f, 1f, Weather.Type.CLEAR, 0f, -1, 7, 0f), s);
    }
}
