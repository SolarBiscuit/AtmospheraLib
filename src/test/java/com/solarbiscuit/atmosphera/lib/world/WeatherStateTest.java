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

    private static Weather.State spell(Weather.Type type, float intensity) {
        return new Weather.State(type, intensity, 1f, Weather.Type.CLEAR, 0f, -1L, 7L, 0f, -1L);
    }

    /** 0.23.1: the time a spell began survives every new state in it, and only the start or end of the rain sets it. */
    @Test
    void aSpellKeepsTheTimeItBegan() {
        Weather.State dry = spell(Weather.Type.CLEAR, 0f).began(null, 500L);
        assertEquals(-1L, dry.since(), "nobody saw it begin");
        Weather.State rain = spell(Weather.Type.RAIN, 0.8f).began(dry, 900L);
        assertEquals(900L, rain.since());
        Weather.State storm = spell(Weather.Type.STORM, 1f).began(rain, 1500L);
        assertEquals(900L, storm.since(), "thunder within the rain is no new spell");
        assertEquals(storm, spell(Weather.Type.STORM, 1f).began(storm, 1600L), "the same state again is no news");
        assertEquals(2100L, spell(Weather.Type.CLEAR, 0f).began(storm, 2100L).since());
        assertEquals(42L, new Weather.State(Weather.Type.RAIN, 1f, 1f, Weather.Type.CLEAR, 0f, -1L, 7L, 0f, -1L, 42L)
                .began(storm, 2100L).since(), "a weather mod that names the time is believed");
    }
}
