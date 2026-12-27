package com.solarbiscuit.atmosphera.lib.compat.dh;

/**
 * How Distant Horizons' depth texture turns into blocks (0.23.4). Since DH 3.4 the depth is reversed while no shader pack runs: 1 at the near
 * plane, 0.5 at the far plane, 0 where there is no LOD. Read the old way, every empty pixel was land right before the camera: haze, light shafts and
 * clouds stopped there. The planes come from the projection DH draws with, which may differ from the ones it tells.
 */
final class DhDepth {
    private float near = 1f;
    private float far = 2f;
    private boolean reversed;

    /** The depth terms of the projection DH draws with. Only a reversed one has a positive m22. */
    void projection(float m22, float m23) {
        reversed = m22 > 0f;
        near = reversed ? m23 / (m22 + 1f) : m23 / (m22 - 1f);
        far = reversed ? m23 / m22 : m23 / (m22 + 1f);
    }

    /** For a DH that does not tell its projection. */
    void planes(float near, float far) {
        this.near = near;
        this.far = far;
        reversed = false;
    }

    boolean reversed() {
        return reversed;
    }

    /** atmos_Dh: x near, y far, z 1, w 1 = reversed. x to z mean what they always did: mods built before 0.23.4 carry the old GLSL. */
    void write(float[] out) {
        out[0] = near;
        out[1] = far;
        out[2] = 1f;
        out[3] = reversed ? 1f : 0f;
    }

    /** What {@link #GLSL} computes, for tests. */
    float distance(float depth) {
        if (reversed ? depth <= 0f : depth >= 1f) {
            return 1e9f;
        }
        float ndc = depth * 2f - 1f;
        return reversed ? near * far / Math.max(near + ndc * (far - near), 1e-6f)
                : 2f * near * far / Math.max(far + near - ndc * (far - near), 1e-6f);
    }

    /** Not a compile-time constant: the compiler copies those into every mod that uses them, and a fix here would not reach them. */
    static final String GLSL = String.valueOf("""
            #ifndef ATMOS_DH_DECL
            #define ATMOS_DH_DECL
            uniform sampler2D atmos_DhDepth;
            float atmos_dhDistance(vec2 atmosUv) {
                if (atmos_Dh.z < 0.5) {
                    return 1e9;
                }
                float atmosD = texture(atmos_DhDepth, atmosUv).r;
                float atmosN = atmos_Dh.x;
                float atmosF = atmos_Dh.y;
                float atmosNdc = atmosD * 2.0 - 1.0;
                if (atmos_Dh.w > 0.5) {
                    return atmosD <= 0.0 ? 1e9 : atmosN * atmosF / max(atmosN + atmosNdc * (atmosF - atmosN), 1e-6);
                }
                if (atmosD >= 1.0) {
                    return 1e9;
                }
                return 2.0 * atmosN * atmosF / max(atmosF + atmosN - atmosNdc * (atmosF - atmosN), 1e-6);
            }
            #endif
            """);
}
