package com.solarbiscuit.atmosphera.lib.util;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import net.minecraft.server.packs.resources.Resource;

import java.io.IOException;
import java.io.Reader;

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
        // Brackets inside strings count too: no file that is meant to be read has 32 open ones there
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{' || c == '[') {
                if (++depth > MAX_DEPTH) {
                    throw new IOException("nested more than " + MAX_DEPTH + " deep");
                }
            } else if (c == '}' || c == ']') {
                depth--;
            }
        }
        JsonElement root = JsonParser.parseString(text.toString());
        if (!root.isJsonObject()) {
            throw new JsonParseException("not a JSON object");
        }
        return root.getAsJsonObject();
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
