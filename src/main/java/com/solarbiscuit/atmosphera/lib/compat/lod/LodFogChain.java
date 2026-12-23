package com.solarbiscuit.atmosphera.lib.compat.lod;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;

import java.util.ArrayList;
import java.util.List;

/**
 * 0.12.0 (NV-2): several fogs on LOD terrain, composed in registration order into NeoVoxy's one
 * {@code void voxyExt_fog(inout vec3 colour, vec3 position, float dist, inout float builtIn)} (extension API 4).
 * <p>
 * Until 0.11.x {@code VoxyBridge.setLodFog} took one handler (Lumis's light-shaft mist), so a second mod could not take
 * part, and NeoVoxy's own LOD fog ran under Atmosphera's haze: the far LODs were fogged twice. Now:
 * <ul>
 *   <li>The 0.11 handler ({@link com.solarbiscuit.atmosphera.lib.compat.voxy.VoxyBridge#setLodFog}) is kept as the
 *       "legacy" provider. It keeps vec4 0 and up of {@code voxyExt_fogData}, as before.</li>
 *   <li>A {@link Provider} asks for a number of vec4s and gets them from the top of the 8 (7, 6, ...). Its GLSL reads
 *       them at the base it is given.</li>
 *   <li>A provider that {@link Provider#ownsFog() owns} the LOD fog (Atmosphera's haze, which fogs every pixel
 *       later) turns NeoVoxy's own fog off for the frame: {@code builtIn} is multiplied by a value written per frame,
 *       so the shader never needs rebuilding when ownership changes.</li>
 * </ul>
 * Register during mod construction: NeoVoxy builds its composite shaders with the text. Render thread for
 * {@link #data}.
 */
public final class LodFogChain {
    /** vec4s of {@code voxyExt_fogData} (NeoVoxy API 4). */
    public static final int VEC4S = 8;

    /** One fog on LOD terrain. */
    public interface Provider {
        /** Short id for logs and the GLSL comment. */
        String id();

        /** vec4s of parameters this provider needs (0-4). */
        default int vec4s() {
            return 0;
        }

        /**
         * GLSL statements inside {@code voxyExt_fog}, reading {@code voxyExt_fogData[base .. base + vec4s() - 1]}.
         * Called when NeoVoxy builds its composite shaders. "" for none.
         */
        String glsl(int base);

        /** This frame's parameters into {@code out[base * 4 ...]} (zeroed before). Render thread. */
        default void data(float[] out, int base) {
        }

        /**
         * True while this provider fogs the LODs itself (in the composite or in a later pass of its own), so NeoVoxy's
         * own LOD fog must stay off. Render thread, once a frame.
         */
        default boolean ownsFog() {
            return false;
        }
    }

    /** The 0.11 single handler, kept at vec4 0 and up. */
    public interface Legacy {
        String glsl();

        void data(float[] out);
    }

    private record Entry(Provider provider, int base, int count) {
    }

    private static final List<Entry> PROVIDERS = new ArrayList<>();
    /** 0.14.0 (PF-LIB-12): {@link #PROVIDERS} as an array replaced on register, read per frame without the lock. */
    private static volatile Entry[] providerArray = new Entry[0];
    private static volatile Legacy legacy;
    /** Next free vec4 from the top; the last one (7) is the chain's own "built-in fog allowed" factor. */
    private static int nextTop = VEC4S - 2;
    private static volatile boolean anyOwner;
    private static final float[] SCRATCH = new float[VEC4S * 4];

    private LodFogChain() {
    }

    /** 0.11 handler (deprecated path through {@code VoxyBridge.setLodFog}). */
    public static synchronized void setLegacy(Legacy handler) {
        legacy = handler;
    }

    /** A provider's text; 0.18.0 (COMPAT-027): "" for null and for one that throws, so the others still fog. */
    private static String text(java.util.function.Supplier<String> glsl, String id) {
        try {
            String text = glsl.get();
            return text == null || text.isBlank() ? "" : text;
        } catch (RuntimeException | LinkageError e) {
            AtmospheraLib.LOGGER.warn("LOD fog {} gave no shader text: {}", id, e.toString());
            return "";
        }
    }

    /** Adds a provider; false when the 8 vec4s are used up (the provider then gets no fog). */
    public static synchronized boolean register(Provider provider) {
        int count = Math.max(0, Math.min(4, provider.vec4s()));
        int base = nextTop - count + 1;
        if (count > 0 && base < 2) {
            // vec4 0 and 1 stay the legacy handler's (Lumis uses two)
            AtmospheraLib.LOGGER.warn("LOD fog {} needs {} vec4s; none left. It does not fog the LODs.",
                    provider.id(), count);
            return false;
        }
        PROVIDERS.add(new Entry(provider, count > 0 ? base : -1, count));
        providerArray = PROVIDERS.toArray(new Entry[0]);
        if (count > 0) {
            nextTop = base - 1;
        }
        return true;
    }

    /** A provider (not the legacy handler) is registered: the extension is worth registering for fog alone. */
    public static synchronized boolean hasProviders() {
        return !PROVIDERS.isEmpty();
    }

    /** Some fog statements exist (NeoVoxy compiles the fog hook only then). */
    public static synchronized boolean hasGlsl() {
        Legacy l = legacy;
        if (l != null && !text(l::glsl, "legacy").isEmpty()) {
            return true;
        }
        for (Entry e : PROVIDERS) {
            if (!text(() -> e.provider.glsl(Math.max(0, e.base)), e.provider.id()).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /** The body of {@code voxyExt_fog}: legacy first, then providers in order, then the owner switch. */
    public static synchronized String glsl() {
        StringBuilder out = new StringBuilder();
        Legacy l = legacy;
        String legacyText = l == null ? "" : text(l::glsl, "legacy");
        if (!legacyText.isEmpty()) {
            out.append("    { // legacy\n").append(legacyText).append("\n    }\n");
        }
        for (Entry e : PROVIDERS) {
            String text = text(() -> e.provider.glsl(Math.max(0, e.base)), e.provider.id());
            if (!text.isEmpty()) {
                out.append("    { // ").append(e.provider.id().replaceAll("\\R", " ")).append('\n').append(text).append("\n    }\n");
            }
        }
        if (!PROVIDERS.isEmpty()) {
            // vec4 7.x: 0 while a provider owns the LOD fog, else 1 (written every frame in data). 0.13.7: only when
            // 7.y (sentinel, always 1 from data) says this frame's data is ours; if NeoVoxy never called data (the
            // extension disabled after failures, or uploads skipped) the block is all zeros and the built-in fog stays
            out.append("    builtIn *= voxyExt_fogData[").append(VEC4S - 1).append("].y > 0.5 ? voxyExt_fogData[")
                    .append(VEC4S - 1).append("].x : 1.0;\n");
        }
        return out.toString();
    }

    /** This frame's parameters (32 floats, zeroed by NeoVoxy before the call). Render thread. */
    public static void data(float[] out) {
        if (out.length < VEC4S * 4) {
            return; // not the block this was written for: its own fog stays
        }
        Legacy l = legacy;
        if (l != null) {
            try {
                l.data(out);
            } catch (RuntimeException | LinkageError ex) {
                java.util.Arrays.fill(out, 0f);
                com.solarbiscuit.atmosphera.lib.util.FaultLog.once("LOD fog (legacy)", "its fog is missing on the LODs", ex);
            }
        }
        boolean owner = false;
        // 0.14.0 (PF-LIB-12): no class lock, and only the provider's own vec4s are cleared before it writes (was the
        // whole 32-float block per provider); only that slice is copied out, as before
        for (Entry e : providerArray) {
            try {
                if (e.base >= 0) {
                    int from = e.base * 4, to = from + e.count * 4;
                    java.util.Arrays.fill(SCRATCH, from, to, 0f);
                    e.provider.data(SCRATCH, e.base);
                    System.arraycopy(SCRATCH, from, out, from, to - from);
                }
                owner |= e.provider.ownsFog();
            } catch (RuntimeException | LinkageError ex) {
                // a broken provider only loses its own fog
                com.solarbiscuit.atmosphera.lib.util.FaultLog.once(e.provider.id(), "its fog is missing on the LODs", ex);
            }
        }
        anyOwner = owner;
        out[(VEC4S - 1) * 4] = owner ? 0f : 1f;
        out[(VEC4S - 1) * 4 + 1] = 1f;//Sentinel: this frame's data was written (see glsl())
    }

    /** Last frame: some provider owned the LOD fog (for the status line). */
    public static boolean ownedLastFrame() {
        return anyOwner;
    }

    /**
     * A provider owns the LOD fog right now (asked of the providers, not cached): DH's fog event uses it, because on
     * DH {@link #data} is never called. Render thread.
     */
    public static synchronized boolean ownedNow() {
        for (int i = 0; i < PROVIDERS.size(); i++) {
            try {
                if (PROVIDERS.get(i).provider.ownsFog()) {
                    return true;
                }
            } catch (RuntimeException | LinkageError ex) {
                // a broken provider does not own anything
                com.solarbiscuit.atmosphera.lib.util.FaultLog.once(PROVIDERS.get(i).provider.id(), "its fog is missing on the LODs", ex);
            }
        }
        return false;
    }

    /** One line for {@code /atmosphera status}. */
    public static synchronized String describe() {
        StringBuilder out = new StringBuilder("LOD fog: ");
        if (legacy == null && PROVIDERS.isEmpty()) {
            return out.append("none").toString();
        }
        if (legacy != null) {
            out.append("legacy");
        }
        for (Entry e : PROVIDERS) {
            if (out.charAt(out.length() - 1) != ' ') {
                out.append(", ");
            }
            out.append(e.provider.id());
            if (e.base >= 0) {
                out.append(" [").append(e.base).append(']');
            }
        }
        return out.append(anyOwner ? " (owned: built-in fog off)" : "").toString();
    }
}
