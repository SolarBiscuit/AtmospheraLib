package com.solarbiscuit.atmosphera.lib.util;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import net.minecraft.server.packs.resources.Resource;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;

/**
 * 0.19.0: JSON from a resource pack or a config folder, which anyone may have written. A file that is too large or nested too
 * deep is refused before it is parsed: Gson goes down one call per level, and running out of stack is an error that no
 * reader caught, so it ended the game. Comments and the like are still taken, as before.
 */
public final class AtmosJson {
    static final int MAX_CHARS = 1 << 20;
    static final int MAX_DEPTH = 32;

    private AtmosJson() {
    }

    /** The object in a resource. Anything wrong with it is an {@link IOException} or a {@link JsonParseException}. */
    public static JsonObject read(Resource resource) throws IOException {
        try (Reader reader = resource.openAsReader()) {
            return read(reader);
        }
    }

    public static JsonObject read(Reader reader) throws IOException {
        StringBuilder text = new StringBuilder();
        char[] part = new char[8192];
        for (int n; (n = reader.read(part)) >= 0; ) {
            text.append(part, 0, n);
            if (text.length() > MAX_CHARS) {
                throw new IOException("larger than " + MAX_CHARS + " characters");
            }
        }
        if (deeperThan(text.toString(), MAX_DEPTH)) {
            throw new IOException("nested more than " + MAX_DEPTH + " deep");
        }
        JsonElement root = JsonParser.parseString(text.toString());
        if (!root.isJsonObject()) {
            throw new JsonParseException("not a JSON object");
        }
        return root.getAsJsonObject();
    }

    /**
     * Whether more than {@code max} brackets are open at once. 0.24.0 (LB-19): asked of Gson's own reader, which goes down without
     * calls: counting characters took a "[[[" in a description for nesting, and leaving out strings by hand would let a quote in a
     * comment hide real brackets. A mistake in the text ends the count; the parser stops at the same place and reports it.
     */
    static boolean deeperThan(String text, int max) {
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setLenient(true);
            int depth = 0;
            do {
                switch (reader.peek()) {
                    case BEGIN_OBJECT -> {
                        reader.beginObject();
                        depth++;
                    }
                    case BEGIN_ARRAY -> {
                        reader.beginArray();
                        depth++;
                    }
                    case END_OBJECT -> {
                        reader.endObject();
                        depth--;
                    }
                    case END_ARRAY -> {
                        reader.endArray();
                        depth--;
                    }
                    case NAME -> reader.nextName();
                    default -> reader.skipValue();
                }
                if (depth > max) {
                    return true;
                }
            } while (depth > 0);
        } catch (IOException | RuntimeException e) {
            return false;
        }
        return false;
    }

    /**
     * {@code out.length} numbers of the array {@code key}, each clamped to {@code [min, max]}. False, with {@code out} as it was,
     * when the key is missing, has another length, or holds anything that is not a finite number.
     */
    public static boolean floats(JsonObject json, String key, float min, float max, float[] out) {
        if (!(json.get(key) instanceof JsonArray array) || array.size() != out.length) {
            return false;
        }
        float[] read = new float[out.length];
        for (int i = 0; i < read.length; i++) {
            JsonElement e = array.get(i);
            if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber() || !Float.isFinite(read[i] = e.getAsFloat())) {
                return false;
            }
            read[i] = Math.max(min, Math.min(max, read[i]));
        }
        System.arraycopy(read, 0, out, 0, read.length);
        return true;
    }
}
