package com.solarbiscuit.atmosphera.lib.gpu;

import org.lwjgl.opengl.GL13C;

/**
 * 0.17.9 (deep-dive A1): the texture units post passes bind their inputs on, 32 to 47.
 * <p>
 * Vanilla's {@code GlStateManager} tracks units 0 to 11: a raw bind there leaves its cache believing the old texture
 * is still bound, so it skips its next bind of that texture (Atmosphera 0.17.18 drew the wrong texture this way). Units 8
 * to 15 also carry the LOD textures ({@code LodUnits}), 12 and 13 the scene copies ({@link SceneTextures}), 14 and up
 * the terrain samplers ({@link TerrainSamplers}, below 32). Post passes take these sixteen instead. GL 3.3 guarantees
 * 48 combined units, so 47 is the last unit every driver has.
 * <p>
 * Bind with raw GL ({@code GL13C.glActiveTexture(PostUnits.texture(i))}), never through {@code RenderSystem} or
 * {@code GlStateManager}, which index an array of 12. Bind 0 on each unit when the pass ends, and leave the active unit
 * to {@link GlStateSnapshot#restore}. The units are shared by every pass and hold nothing between passes. Sampler
 * uniforms take {@link #unit}.
 */
public final class PostUnits {
    /** The first post-pass unit. */
    public static final int FIRST = 32;
    /** How many there are. */
    public static final int COUNT = 16;
    /** The last post-pass unit, 47. */
    public static final int LAST = FIRST + COUNT - 1;
    /** The units GL 3.3 guarantees ({@code GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS} at least 48). */
    public static final int GL33_COMBINED_UNITS = 48;

    private PostUnits() {
    }

    /** The unit number of post-pass slot {@code index} (0..15), for a sampler uniform. */
    public static int unit(int index) {
        if (index < 0 || index >= COUNT) {
            throw new IllegalArgumentException("post-pass unit " + index + " outside 0.." + (COUNT - 1));
        }
        return FIRST + index;
    }

    /** {@code GL_TEXTURE0 + unit(index)}, for {@code glActiveTexture}. */
    public static int texture(int index) {
        return GL13C.GL_TEXTURE0 + unit(index);
    }
}
