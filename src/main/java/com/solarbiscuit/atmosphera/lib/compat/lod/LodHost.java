package com.solarbiscuit.atmosphera.lib.compat.lod;

import com.solarbiscuit.atmosphera.lib.compat.dh.DhBridge;
import com.solarbiscuit.atmosphera.lib.compat.voxy.VoxyBridge;

/**
 * 0.12.0: one view of whichever mod draws distant LOD terrain, so a feature asks "where does the terrain end" once
 * instead of per host:
 * <ul>
 *   <li>{@link Kind#VOXY} (NeoVoxy or Voxy): the LODs are in the scene depth buffer, so post passes that read the scene
 *       depth already stop at them. {@link #depthTexture} is 0.</li>
 *   <li>{@link Kind#DH} (Distant Horizons): the LODs have a depth texture and clip planes of their own;
 *       {@link #depthTexture} is it, and {@link #GLSL}'s {@code atmos_lodDistance(uv)} reads it.</li>
 *   <li>{@link Kind#NONE}: vanilla only.</li>
 * </ul>
 * Post programs include {@link #GLSL} (it pulls in {@link DhBridge#GLSL}), bind {@link #depthTexture} to a unit and
 * set the sampler {@code atmos_DhDepth}, exactly as with {@code DhBridge} before. Render thread.
 */
public final class LodHost {
    public enum Kind { NONE, VOXY, DH }

    private LodHost() {
    }

    /** The host drawing LODs this frame (DH wins when it drew this frame or the last one). */
    public static Kind kind(long frame) {
        if (DhBridge.rendering(frame)) {
            return Kind.DH;
        }
        return VoxyBridge.isActive() ? Kind.VOXY : Kind.NONE;
    }

    public static boolean active(long frame) {
        return kind(frame) != Kind.NONE;
    }

    /**
     * How far LOD terrain reaches from the camera (blocks), 0 when unknown: NeoVoxy's LOD distance (API 5, 1.45.0+) or
     * DH's far clip plane.
     */
    public static float farDistance(long frame) {
        return switch (kind(frame)) {
            case DH -> DhBridge.farPlane();
            case VOXY -> VoxyBridge.lodFarDistance();
            default -> 0f;
        };
    }

    /** The LOD depth texture a post pass must read besides the scene depth (DH only), or 0. */
    public static int depthTexture(long frame) {
        return DhBridge.depthTexture(frame);
    }

    /** One line for {@code /atmosphera status}. */
    public static String describe(long frame) {
        Kind kind = kind(frame);
        float far = farDistance(frame);
        return "LOD host: " + kind.name().toLowerCase(java.util.Locale.ROOT)
                + (far > 0f ? String.format(java.util.Locale.ROOT, " (reaches %.0f blocks)", far) : "");
    }

    /**
     * Post-program GLSL: {@code atmos_lodDistance(uv)}, the view-axis distance (blocks) to LOD terrain that is not in
     * the scene depth at this screen uv (DH's), or 1e9 where there is none. With NeoVoxy the LODs are in the scene depth,
     * so this stays 1e9 and the scene depth alone is right. Needs the AtmosFrame block. Safe to include twice.
     */
    public static final String GLSL = DhBridge.GLSL + """
            #ifndef ATMOS_LOD_HOST_DECL
            #define ATMOS_LOD_HOST_DECL
            float atmos_lodDistance(vec2 atmosUv) {
                return atmos_dhDistance(atmosUv);
            }
            #endif
            """;
}
