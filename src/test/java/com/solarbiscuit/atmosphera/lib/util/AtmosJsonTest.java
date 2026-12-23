package com.solarbiscuit.atmosphera.lib.util;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 0.19.0: what a resource pack may put in a JSON file, and what is refused. */
class AtmosJsonTest {
    private static JsonObject read(String text) throws IOException {
        return AtmosJson.read(new StringReader(text));
    }

    @Test
    void takesWhatWasTakenBefore() throws IOException {
        assertEquals(1, read("{ // a comment\n \"a\": 1 }").get("a").getAsInt());
    }

    @Test
    void refusesTooDeepTooLargeAndNoObject() {
        assertThrows(IOException.class, () -> read("{\"a\":" + "[".repeat(100_000) + "]".repeat(100_000) + "}"));
        assertThrows(IOException.class, () -> read("{\"a\":\"" + "x".repeat(AtmosJson.MAX_CHARS) + "\"}"));
        assertThrows(RuntimeException.class, () -> read("[1]"));
        assertThrows(RuntimeException.class, () -> read(""));
    }

    @Test
    void numbersAreFiniteAndInRangeOrNotTaken() throws IOException {
        JsonObject json = read("{\"ok\":[0.5, 9],\"nan\":[NaN, 1],\"big\":[1e999, 1],\"text\":[\"1\", 1],\"short\":[1]}");
        float[] out = {7f, 7f};
        for (String key : new String[] {"nan", "big", "text", "short", "missing"}) {
            assertFalse(AtmosJson.floats(json, key, 0f, 1f, out), key);
            assertArrayEquals(new float[] {7f, 7f}, out, key);
        }
        assertTrue(AtmosJson.floats(json, "ok", 0f, 1f, out));
        assertArrayEquals(new float[] {0.5f, 1f}, out);
    }
}
