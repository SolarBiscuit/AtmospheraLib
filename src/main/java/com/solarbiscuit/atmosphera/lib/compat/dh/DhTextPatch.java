package com.solarbiscuit.atmosphera.lib.compat.dh;

import java.util.regex.Pattern;

/**
 * 0.13.0: the text patch that puts the family's LOD snippets into Distant Horizons' terrain shaders
 * ({@code assets/distanthorizons/shaders/terrain/gl/vert.vert} / {@code frag.frag}, GLSL 3.30, checked against DH 3.4.0).
 * It gives the snippets the same struct contract as NeoVoxy (API 2: {@code VoxyExtVertex}, {@code VoxyExtFragment},
 * {@code voxyExt_lightmap}), filled from DH's inputs, so one set of {@code LOD_*} snippets serves both hosts:
 * <ul>
 *   <li>position: DH's camera-relative {@code vertexWorldPos} (before earth curvature); the vertex offset moves it;</li>
 *   <li>material: DH's block material id ({@code irisData.x}, EDhApiBlockMaterial) through a table of material words
 *       ({@code atmos_dhMaterial}); face: DH's normal index (same order as NeoVoxy);</li>
 *   <li>light: DH's packed levels ({@code vPosition.a}: block in the high nibble, sky in the low one, as NeoVoxy's light
 *       word; DH's shader calls the high nibble "skyLight", but its lightmap is Minecraft's, u = block, v = sky; 0.13.5
 *       read them the other way round) and DH's lightmap ({@code uLightMap}, sampled as DH does), so
 *       {@code f.light * f.albedo} equals DH's color;</li>
 *   <li>albedo: DH's vertex color (biome tint and face shade baked in) times the block-texture factor of textured
 *       LODs; {@code faceShade} is 1, and {@code tint} and {@code bathyTint} are 1 except on water (0.13.13: the
 *       water's hue recovered from the albedo at vanilla water's luminance, so a biome steer such as Torrente's reads
 *       a plain biome as neutral; 1 read as a strong tint and made LOD water bright and turquoise). DH has no
 *       bathymetry data, so {@code bathyTint} equals {@code tint}.</li>
 * </ul>
 * Not available on DH: the opaque depth behind water ({@code sceneDepth} -1), merged-quad information
 * ({@code quadFlags} only marks water and leaves; no {@code VOXY_EXT_QUAD_UNMERGED}, so vertex sway leaves DH's merged
 * quads alone), LOD level and voxel height. The opaque and translucent programs are separate builds
 * ({@code VOXY_EXT_TRANSLUCENT}), as on NeoVoxy. Pure string code (no Minecraft, no GL).
 */
public final class DhTextPatch {
    public static final String VERTEX_PATH = "assets/distanthorizons/shaders/terrain/gl/vert.vert";
    public static final String FRAGMENT_PATH = "assets/distanthorizons/shaders/terrain/gl/frag.frag";

    private static final String MAIN = "void main()";
    private static final Pattern VERSION = Pattern.compile("(?m)^#version[^\\n]*$");
    private static final Pattern FRAG_COORD = Pattern.compile("(?m)^\\s*in\\s+vec4\\s+gl_FragCoord\\s*;[^\\n]*$");
    private static final String CURVATURE = "if (uEarthRadius";
    private static final String CLAMPED = "vec3 clampedColor =";
    private static final String NOISE = "if (uNoiseEnabled";

    private DhTextPatch() {
    }

    /** The extension's code for one program: common text, the two hook bodies and the material table. */
    public record Extension(String common, String vertexBody, String fragmentBody, int[] materialWords, boolean translucent) {
    }

    /** Why the source cannot be patched (for the log), or null when it can. */
    public static String problem(String path, String source) {
        if (source == null) return "no source";
        if (!VERSION.matcher(source).find()) return "no #version line";
        int main = source.indexOf(MAIN);
        if (main < 0) return "no '" + MAIN + "'";
        if (VERTEX_PATH.equals(path)) {
            if (source.indexOf(CURVATURE, main) < 0) return "no earth-curvature block in main";
            if (!source.contains("vertexWorldPos") || !source.contains("irisData") || !source.contains("vPosition")
                    || !source.contains("uLightMap") || !source.contains("uIsWhiteWorld")) return "inputs renamed";
        } else if (FRAGMENT_PATH.equals(path)) {
            if (source.indexOf(NOISE, main) < 0) return "no noise block in main";
            int clamped = source.indexOf(CLAMPED, main);
            if (clamped >= 0 && (source.indexOf(';', clamped) < 0 || !source.contains("tile"))) return "texture block changed";
            if (!source.contains("fragColor") || !source.contains("vNormalIndex")) return "outputs renamed";
        } else {
            return "not a DH terrain shader";
        }
        return null;
    }

    /** Patched source, or null when an anchor is missing (the caller keeps DH's own program). */
    public static String patch(String path, String source, Extension ext) {
        if (problem(path, source) != null) return null;
        return VERTEX_PATH.equals(path) ? patchVertex(source, ext) : patchFragment(source, ext);
    }

    // NeoVoxy's lod/ext/api.glsl contract (API 2) for DH; names starting voxyExt_/VOXY_EXT_ are NeoVoxy's.
    private static final String CONTRACT = """
            #define VOXY_EXT_QUAD_WATER 1u
            #define VOXY_EXT_QUAD_LEAF 2u
            #define VOXY_EXT_QUAD_LEAF_CARD 4u
            #define VOXY_EXT_QUAD_FLUID_SHAPE 8u
            #define VOXY_EXT_QUAD_UNMERGED 16u
            uint voxyExt_anchor(uint quadFlags) { return (quadFlags >> 8u) & 3u; }
            vec2 voxyExt_lightLevel(uint light) { return vec2((light >> 4u) & 15u, light & 15u); }
            #define VOXY_EXT_LIGHTMAP 1
            // DH's own lookup (Minecraft's lightmap: u = block, v = sky), texel centers; level = (block, sky)
            vec4 voxyExt_lightmap(vec2 level) {
                return textureLod(uLightMap, (level + 0.5) / 16.0, 0.0);
            }
            struct VoxyExtVertex {
                vec3 relPos; vec3 offset; vec4 vary; uint face; uint material; uint quadFlags; uint light;
                uint lodLevel; float lodScale; float voxelFracY; float blocksPerPixel;
            };
            struct VoxyExtFragment {
                vec4 colour; vec3 keep; bool premultiplied; vec4 vary; vec3 relPos; vec3 geoNormal; vec4 albedo;
                vec3 tint; vec3 bathyTint; vec3 light; float sky; float block; float fragDepth; float sceneDepth;
                uint face; uint material; uint quadFlags; float lodScale; vec2 lightLevel; float faceShade;
            };
            // near, far (blocks), 1 when DH's depth is reversed; set by the lib each pass (DhDepth)
            uniform vec3 atmosDhClip;
            float voxyExt_linearDepth(float windowZ) {
                float n = max(atmosDhClip.x, 0.01);
                float f = max(atmosDhClip.y, n + 1.0);
                float ndc = windowZ * 2.0 - 1.0;
                return atmosDhClip.z > 0.5 ? n * f / max(n + ndc * (f - n), 1e-6)
                        : 2.0 * n * f / max(f + n - ndc * (f - n), 1e-6);
            }
            """;

    private static String header(Extension ext, boolean vertex) {
        String io = vertex ? "out" : "in";
        StringBuilder out = new StringBuilder("// ---- AtmospheraLib DH terrain patch ----\n#define VOXY_EXT_DH 1\n#define ATMOS_HOST_DH 1\n");
        out.append(vertex ? "#define VOXY_EXT_STAGE_VERTEX\n" : "#define VOXY_EXT_STAGE_FRAGMENT\n");
        if (ext.translucent()) {
            out.append("#define VOXY_EXT_TRANSLUCENT 1\n");
        }
        if (!vertex) {
            out.append("uniform sampler2D uLightMap;\n");
        }
        out.append(CONTRACT);
        out.append(io).append(" vec4 atmosDhVary;\n");
        out.append(io).append(" vec3 atmosDhRelPos;\n");
        out.append(io).append(" vec4 atmosDhAlbedo;\n");
        out.append(io).append(" vec2 atmosDhLevel;//(block, sky) light levels 0..15\n");
        out.append("flat ").append(io).append(" uvec2 atmosDhFlat;//material word, quadFlags | light << 16 | face << 24\n");
        if (vertex) {
            int[] words = ext.materialWords();
            out.append("const uint atmosDhMaterials[16] = uint[16](");
            for (int i = 0; i < 16; i++) {
                out.append(i > 0 ? ", " : "").append(words != null && i < words.length ? words[i] & 0x7FFFFFFF : 0).append('u');
            }
            out.append(");\n");
        }
        out.append(ext.common()).append('\n');
        if (vertex) {
            out.append("void voxyExt_vertex(inout VoxyExtVertex v) {\n").append(ext.vertexBody()).append("}\n");
        } else {
            out.append("void voxyExt_fragment(inout VoxyExtFragment f) {\n").append(ext.fragmentBody()).append("}\n");
        }
        return out.append("// ---- /AtmospheraLib DH terrain patch ----\n").toString();
    }

    private static String version(String source) {
        // layout(binding) and the AtmosFrame block need GLSL 4.20+; DH's code is core 3.30, valid in 4.30 core
        return VERSION.matcher(source).replaceFirst("#version 430 core");
    }

    private static String patchVertex(String source, Extension ext) {
        String out = version(source);
        int main = out.indexOf(MAIN);
        int at = out.indexOf(CURVATURE, main);
        at = out.lastIndexOf('\n', at) + 1; // start of that line
        String hook = """
                    {// AtmospheraLib DH terrain patch
                        uint atmosDhId = irisData.x < 16u ? irisData.x : 0u;// a material newer than this table: unknown
                        uint atmosDhLights = vPosition.a & 0xFFu;
                        VoxyExtVertex atmosV;
                        atmosV.relPos = vertexWorldPos;
                        atmosV.offset = vec3(0.0);
                        atmosV.vary = vec4(0.0);
                        atmosV.face = min(irisData.y, 5u);
                        atmosV.material = atmosDhMaterials[atmosDhId];
                        atmosV.quadFlags = (atmosDhId == 12u ? VOXY_EXT_QUAD_WATER : 0u) | (atmosDhId == 1u ? VOXY_EXT_QUAD_LEAF : 0u);
                        atmosV.light = atmosDhLights;// block << 4 | sky, NeoVoxy's layout
                        atmosV.lodLevel = 0u;
                        atmosV.lodScale = 1.0;
                        atmosV.voxelFracY = 0.0;
                        atmosV.blocksPerPixel = 0.0;
                        voxyExt_vertex(atmosV);
                        float atmosDhLength = length(atmosV.offset);
                        vertexWorldPos += atmosDhLength > 0.25 ? atmosV.offset * (0.25 / atmosDhLength)
                                : atmosDhLength >= 0.0 ? atmosV.offset : vec3(0.0);// not a number: stay
                        atmosDhVary = atmosV.vary;
                        atmosDhRelPos = vertexWorldPos;
                        atmosDhAlbedo = uIsWhiteWorld ? vec4(1.0) : color;
                        atmosDhLevel = vec2(float(atmosDhLights >> 4u), float(atmosDhLights & 15u));
                        atmosDhFlat = uvec2(atmosV.material, (atmosV.quadFlags & 0xFFFFu) | (atmosV.light & 0xFFu) << 16u | (atmosV.face & 7u) << 24u);
                    }
                """;
        out = out.substring(0, at) + hook + out.substring(at);
        return out.substring(0, main) + header(ext, true) + out.substring(main);
    }

    private static String patchFragment(String source, Extension ext) {
        String out = version(source);
        out = FRAG_COORD.matcher(out).replaceFirst("// (AtmospheraLib: gl_FragCoord is built in)");
        int main = out.indexOf(MAIN);
        // the block-texture factor of textured LODs, inside DH's texture block where its variables live
        int clamped = out.indexOf(CLAMPED, main);
        if (clamped >= 0) {
            int lineEnd = out.indexOf(';', clamped) + 1; // the statement's end, on whatever line (0.18.0, COMPAT-017)
            out = out.substring(0, lineEnd)
                    + "\n        atmosDhTex = mix(vec3(1.0), clamp(clampedColor / max(fragColor.rgb, vec3(1e-4)), 0.0, 4.0), tile.a);\n"
                    + out.substring(lineEnd);
        }
        int noise = out.indexOf(NOISE, main);
        noise = out.lastIndexOf('\n', noise) + 1;
        String hook = """
                    {// AtmospheraLib DH terrain patch
                        VoxyExtFragment atmosF;
                        atmosF.colour = fragColor;
                        atmosF.keep = vec3(1.0 - fragColor.a);
                        atmosF.premultiplied = false;
                        atmosF.vary = atmosDhVary;
                        atmosF.relPos = atmosDhRelPos;
                        atmosF.geoNormal = dot(atmosDhGeo, atmosDhRelPos) > 0.0 ? -atmosDhGeo : atmosDhGeo;
                        atmosF.albedo = vec4(atmosDhAlbedo.rgb * atmosDhTex, atmosDhAlbedo.a);
                        // 0.13.13: water's biome color is baked into DH's albedo: take its hue at the luminance of
                        // vanilla water (0.247, 0.463, 0.894; Rec. 709 0.448), so a plain biome reads as vanilla water.
                        atmosF.tint = (atmosDhFlat.y & VOXY_EXT_QUAD_WATER) != 0u
                                ? clamp(atmosDhAlbedo.rgb * (0.448 / max(dot(atmosDhAlbedo.rgb, vec3(0.2126, 0.7152, 0.0722)), 1e-3)), 0.0, 1.0)
                                : vec3(1.0);
                        atmosF.bathyTint = atmosF.tint;
                        atmosF.lightLevel = atmosDhLevel;
                        atmosF.faceShade = 1.0;
                        atmosF.light = voxyExt_lightmap(atmosDhLevel).rgb;
                        atmosF.sky = atmosDhLevel.y / 15.0;
                        atmosF.block = atmosDhLevel.x / 15.0;
                        atmosF.fragDepth = voxyExt_linearDepth(gl_FragCoord.z);
                        atmosF.sceneDepth = -1.0;
                        atmosF.face = (atmosDhFlat.y >> 24u) & 7u;
                        atmosF.material = atmosDhFlat.x;
                        atmosF.quadFlags = atmosDhFlat.y & 0xFFFFu;
                        atmosF.lodScale = 1.0;
                        voxyExt_fragment(atmosF);
                #ifdef VOXY_EXT_TRANSLUCENT
                        if (atmosF.premultiplied) {// DH blends with straight alpha
                            float atmosDhAlpha = clamp(1.0 - dot(atmosF.keep, vec3(1.0 / 3.0)), 0.0, 1.0);
                            atmosF.colour = vec4(atmosDhAlpha > 1e-4 ? atmosF.colour.rgb / atmosDhAlpha : atmosF.colour.rgb, atmosDhAlpha);
                        }
                #endif
                        fragColor = atmosF.colour;
                    }
                """;
        out = out.substring(0, noise) + hook + out.substring(noise);
        // geometric normal and texture factor at the top of main, before any discard
        int open = out.indexOf('{', out.indexOf(MAIN));
        String top = "\n    vec3 atmosDhGeo = cross(dFdx(atmosDhRelPos), dFdy(atmosDhRelPos));//AtmospheraLib\n"
                + "    float atmosDhGeo2 = dot(atmosDhGeo, atmosDhGeo);\n"
                // 0.18.0 (COMPAT-009): a triangle seen edge on has no area here; normalize() gave NaN
                + "    atmosDhGeo = atmosDhGeo2 > 1e-30 ? atmosDhGeo * inversesqrt(atmosDhGeo2) : vec3(0.0, 1.0, 0.0);\n"
                + "    vec3 atmosDhTex = vec3(1.0);\n";
        out = out.substring(0, open + 1) + top + out.substring(open + 1);
        int mainAgain = out.indexOf(MAIN);
        return out.substring(0, mainAgain) + header(ext, false) + out.substring(mainAgain);
    }
}
