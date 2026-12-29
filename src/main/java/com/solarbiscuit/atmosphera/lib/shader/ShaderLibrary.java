package com.solarbiscuit.atmosphera.lib.shader;

/**
 * GLSL functions the lib provides to every program of a kind (0.11.0 "Shared"; the mods each had a copy). Function
 * definitions only, no uniforms of their own: an unused function costs nothing.
 */
public final class ShaderLibrary {
    private ShaderLibrary() {
    }

    /**
     * In every patched terrain program (Xenon) and every LOD program (Voxy host), after the AtmosFrame block (the rain
     * rings read {@code atmos_Time}).
     */
    public static final String SURFACE = """
            // Rec. 709 luminance (0.11.0: in LOD programs too).
            float atmos_lum(vec3 c) {
                return dot(c, vec3(0.2126, 0.7152, 0.0722));
            }
            // Two uniform numbers in [0, 1) from an integer cell. 0.23.8: own hash: one product, then n * (n + c), whose
            // upper and lower half are the two numbers. Changing it: tools/common/hash (how random, how fast).
            vec2 atmos_hash22(vec2 atmosCell) {
                uvec2 atmosQ = uvec2(ivec2(atmosCell));
                uint atmosN = (atmosQ.x ^ (atmosQ.y << 16u)) * 0xb5d22443u;
                atmosN ^= atmosN >> 16u;
                atmosN *= atmosN + 0xefa75a07u;
                return vec2(atmosN >> 16u, (atmosN ^ (atmosN >> 16u)) & 0xffffu) / 65536.0;
            }
            // Rain rings: stateless, one ring per half-block cell in two offset layers. A hash picks each cell's
            // center, start and rate (2400-3599 rings per hour, whole cycles, so the hourly wrap never jumps); the
            // radius grows and the ring fades. Returns the slope (d/dx, d/dz) at a world position.
            // 0.13.13: atmosKeep is the share of cells that ring (1 = all, as before); a hash of the cell decides, so
            // the rings that stay are the same ones every frame.
            vec2 atmos_rainRings(vec2 atmosXZ, float atmosKeep) {
                vec2 atmosSum = vec2(0.0);
                for (int atmosL = 0; atmosL < 2; atmosL++) {
                    vec2 atmosQ = atmosXZ * 2.0 + vec2(0.5 * float(atmosL));
                    vec2 atmosCell = floor(atmosQ);
                    if (atmos_hash22(atmosCell + vec2(37.0 + 5.0 * float(atmosL), 53.0)).x >= atmosKeep) {
                        continue;
                    }
                    vec2 atmosF = fract(atmosQ);
                    vec2 atmosH = atmos_hash22(atmosCell + vec2(float(atmosL) * 71.0, 0.0));
                    vec2 atmosCtr = 0.3 + 0.4 * atmos_hash22(atmosCell + vec2(13.0, 29.0 + float(atmosL)));
                    float atmosN = 2400.0 + floor(atmosH.x * 1200.0);
                    float atmosPh = fract(atmos_Time.y * (atmosN * (1.0 / 3600.0)) + atmosH.y);
                    vec2 atmosR = atmosF - atmosCtr;
                    float atmosD = length(atmosR);
                    float atmosX = (atmosD - atmosPh * 0.3) * 14.0;
                    float atmosBump = -2.0 * atmosX * exp(-atmosX * atmosX);
                    float atmosFade = (1.0 - atmosPh) * (1.0 - atmosPh);
                    atmosSum += atmosR / max(atmosD, 1e-3) * (atmosBump * atmosFade * 0.35);
                }
                return atmosSum;
            }
            vec2 atmos_rainRings(vec2 atmosXZ) {
                return atmos_rainRings(atmosXZ, 2.0);
            }
            // 0.15.0: the sun's mirror image: how much of the drawn sun (atmos_SunDir, atmos_SunDisc) a unit direction
            // reflected off a surface meets, 0-1. A limb-darkened disc with a small corona, as a sky mod draws it.
            // atmosRough (radians) is the spread of the surface's normals inside a pixel: the image widens by it and
            // dims, so the light stays the same and fine waves far away do not sparkle.
            float atmos_sunMirror(vec3 atmosDir, float atmosRough) {
                float atmosAng = length(atmosDir - atmos_SunDir.xyz);
                float atmosR2 = atmos_SunDisc.x * atmos_SunDisc.x;
                float atmosW2 = atmosR2 + atmosRough * atmosRough;
                float atmosW = sqrt(atmosW2);
                if (atmosAng > atmosW * 6.0) {
                    return 0.0;
                }
                float atmosX = atmosAng / atmosW;
                float atmosMu = sqrt(max(1.0 - atmosX * atmosX, 0.0));
                float atmosEdge = 1.0 - smoothstep(0.85, 1.1, atmosX);
                float atmosLimb = (1.0 - 0.45 * (1.0 - atmosMu)) * atmosEdge;
                float atmosCorona = exp(-max(atmosX - 1.0, 0.0) * 1.43) * mix(0.35, 0.10, atmos_SunDisc.z) * (1.0 - smoothstep(4.5, 6.0, atmosX));
                float atmosImage = max(atmosLimb, atmosCorona) * (atmosR2 / atmosW2);
                // 0.22.0: the sun of SunLook is far brighter than white, so its image stays white until the waves spread it over
                // many times its size. The light counts, not the size of the disc: about as much as that of a sun of the usual size.
                float atmosLight = atmos_SunTint.w * clamp(1.713e-4 / max(atmosR2, 1e-8), 0.1, 16.0);
                return mix(atmosImage, 1.0 - exp(-atmosLight * atmosImage), atmos_SunDisc.z);
            }
            // 0.22.0: the color of that image, from what atmos_sunMirror returned: white where the light is far above white, the
            // sun's color (world.SunLook) where it is weaker.
            vec3 atmos_sunMirrorColor(float atmosImage) {
                vec3 atmosC = 1.0 - exp(-atmos_SunTint.rgb * max(-log(max(1.0 - atmosImage, 1e-4)), 0.02));
                return atmosC / max(max(atmosC.r, max(atmosC.g, atmosC.b)), 1e-4);
            }
            """;

    /** 0.22.0: the sun's light, for the post passes that draw it (see {@code world.SunLook}, which fills the uniforms). */
    public static final String SUN = """
            // atmosAng: the angle from the sun's center (radians), atmosPix: a pixel's angle.
            // atmosShape: x the disc's radius, y its light (1 = white), z the light round it, w its reach (1 = as designed).
            // atmosTint: rgb the light's color, w 1 = on the horizon, 0 = high.
            // Returns rgb the light, 0..1, and a how much of the picture it takes the place of: picture * (1 - a) + light. The
            // curve 1 - exp(-light) works per channel, so light far above white is white and fades to its color where it gets
            // weaker. a lies between the light's mean and its largest channel: added only (a screen blend), a low sun's gold on a
            // blue-gray sky came out white.
            vec4 atmos_sunLight(float atmosAng, float atmosPix, vec4 atmosShape, vec4 atmosTint) {
                float atmosOut = max(atmosAng - atmosShape.x, 0.0) / atmosShape.w;
                float atmosWindow = clamp(1.0 - atmosOut / 0.24, 0.0, 1.0);
                if (atmosWindow <= 0.0) {
                    return vec4(0.0);
                }
                // Innermost: white-hot for half a degree. Inner light: gone after five. Outer: about ten, brought to 0 at fourteen, so it leaves no
                // halo; stronger round a sun on the horizon, whose light is spread by more air.
                float atmosGlare = atmosShape.z * (14.0 * exp(-atmosOut * 190.0) + 3.0 * exp(-atmosOut * 40.0) + (0.8 + 0.45 * atmosTint.w) * exp(-atmosOut * 13.0)
                        * atmosWindow * atmosWindow * (3.0 - 2.0 * atmosWindow));
                // The disc: even light when high; a low sun is darker and redder towards its edge, as through thick air.
                float atmosX = min(atmosAng / atmosShape.x, 1.0);
                float atmosMu = sqrt(1.0 - atmosX * atmosX);
                float atmosDisc = atmosShape.y * mix(1.0, 0.30 + 0.70 * atmosMu, atmosTint.w)
                        * (1.0 - smoothstep(atmosShape.x - atmosPix, atmosShape.x + atmosPix, atmosAng));
                vec3 atmosLight = 1.0 - exp(-atmosTint.rgb * (atmosDisc + atmosGlare));
                float atmosMax = max(atmosLight.r, max(atmosLight.g, atmosLight.b));
                return vec4(atmosLight, 0.5 * atmosMax + dot(atmosLight, vec3(1.0 / 6.0)));
            }
            """;

    /** Prepended to post-pass programs by {@code GlslPrograms.header()} and {@code header460()}. */
    public static final String POST = """
            // Interleaved gradient noise (Jimenez 2014): a cheap per-pixel offset that a blur or upsample smooths out.
            float atmos_ign(vec2 atmosP) {
                return fract(52.9829189 * fract(dot(atmosP, vec2(0.06711056, 0.00583715))));
            }
            // Henyey-Greenstein phase function for the cosine c between light and view, anisotropy g.
            float atmos_henyeyGreenstein(float c, float g) {
                float atmosG2 = g * g;
                return (1.0 - atmosG2) / (12.5663706 * pow(max(1.0 + atmosG2 - 2.0 * g * c, 1e-4), 1.5));
            }
            """;
}
