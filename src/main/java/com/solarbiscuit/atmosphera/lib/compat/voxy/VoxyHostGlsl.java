package com.solarbiscuit.atmosphera.lib.compat.voxy;

import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.gpu.FrameUniforms;
import com.solarbiscuit.atmosphera.lib.mesh.VertexBits;
import com.solarbiscuit.atmosphera.lib.shader.ShaderHook;
import com.solarbiscuit.atmosphera.lib.shader.ShaderSnippets;
import com.solarbiscuit.atmosphera.lib.state.AtmosState;

/**
 * The Voxy side of the Atmosphera shader contract: the same AtmosFrame block, vertex-bit macros, feature macros and
 * snippets Xenon gets, assembled for Voxy's LOD program (the {@code LOD_*} {@link ShaderHook}s). The text runs inside
 * NeoVoxy's {@code voxyExt_vertex} / {@code voxyExt_fragment} hooks (struct contract in NeoVoxy's
 * {@code lod/ext/api.glsl}); the text-patch backend injects the same structs and calls into upstream Voxy's shaders,
 * so one set of snippets serves both. Forge-free apart from the library types, for a later Fabric port.
 */
public final class VoxyHostGlsl {
    private VoxyHostGlsl() {
    }

    /** Global code for both stages and both passes. Render thread (reads the UBO binding). */
    public static String common(AtmosState state) {
        StringBuilder out = new StringBuilder("// ---- AtmospheraLib (Voxy host) ----\n");
        out.append("""
                #ifndef ATMOS_HOST_DH
                #define ATMOS_HOST_VOXY 1
                #endif
                #ifdef VOXY_EXT_TRANSLUCENT
                #define ATMOS_PASS_TRANSLUCENT
                #else
                #define ATMOS_PASS_SOLID
                #define ATMOS_PASS_CUTOUT
                #endif
                """);
        state.forEachFeatureDefine(macro -> out.append("#define ").append(macro).append('\n'));
        out.append(FrameUniforms.glslBlockWithBinding());
        out.append(VertexBits.glslDefines());
        // 0.17.3 (LB-10): spilled material fields read 0 on LOD terrain (LODs carry only the 5 material bits).
        out.append("#ifndef ATMOS_SPILL_BITS\n#define ATMOS_SPILL_BITS 0u\n#endif\n");
        out.append("""
                // World position from a camera-relative one (x/z wrapped every 4096 blocks), as on Xenon.
                vec3 atmos_worldPos(vec3 relativePos) {
                    return relativePos + atmos_CameraPos.xyz;
                }
                """);
        // 0.11.0: the shared surface functions (rain rings), as in the Xenon terrain programs.
        out.append(com.solarbiscuit.atmosphera.lib.shader.ShaderLibrary.SURFACE);
        out.append(ShaderSnippets.render(ShaderHook.LOD_DECL));
        return out.append("// ---- /AtmospheraLib ----\n").toString();
    }

    /*
     * Appended to both hooks in every pass. With the extension registered, NeoVoxy 1.43.2/1.43.3 LOD draws crashed the
     * AMD driver (access violation in atio6axx.dll 32.0.32015.7029 at the same offset, ~10 s after joining) whenever
     * a pass had no Atmosphera statements, or only ones the compiler can fold away (every LOD feature off, Gale
     * without Torrente, Lumis alone); only setups with real code in both passes ran. These statements read the
     * extension inputs and a uniform (atmos_Lod.w is 1 while LOD shading runs), so they are identities at run time
     * but stay in the compiled program. One multiply-add per vertex and fragment.
     */
    private static final String KEEP_VERTEX = "        v.vary.w += (1.0 - atmos_Lod.w) * 1e-6 * float(v.material & 1u);\n";
    private static final String KEEP_FRAGMENT =
            "        f.colour.rgb *= 1.0 + (1.0 - atmos_Lod.w) * 1e-6 * (f.vary.w + float(f.material & 1u));\n";

    /*
     * 0.11.3: the full statements, built once after the snippet list is frozen. NeoVoxy asks for the fragment text every
     * frame (LodShaderExtensions.hasFragment from its pipeline's finish), and assembling it each time was about 10 MB a
     * second of garbage, most of the family's steady-state allocation with NeoVoxy installed.
     */
    /**
     * 0.12.0: some feature registered LOD terrain snippets at all (whether active or not). Without any, the extension is
     * registered only for the LOD fog chain, and its vertex and fragment text is blank, so NeoVoxy compiles no extension
     * code into the terrain shaders (and needs no AMD keep-alive line).
     */
    public static boolean hasLodShading() {
        return ShaderSnippets.any(f -> true, ShaderHook.LOD_VERTEX, ShaderHook.LOD_FRAGMENT);
    }

    private static volatile String fullVertex;
    private static volatile String fullFragment;

    /** Statements for {@code voxyExt_vertex}; only the keep-alive line while no active feature has an LOD vertex snippet. */
    public static String vertex() {
        if (!hasLodShading()) {
            return ""; // 0.12.0: fog-only use (LodFogChain): nothing compiled into the LOD terrain shaders
        }
        if (!ShaderSnippets.any(AtmosFeature::isActive, ShaderHook.LOD_VERTEX)) {
            return KEEP_VERTEX;
        }
        String text = fullVertex;
        if (text == null) {
            text = "        uint atmos_MaterialBits = v.material & 31u;\n"
                    + "        vec3 position = v.relPos;\n"
                    + ShaderSnippets.render(ShaderHook.LOD_VERTEX)
                    + "        v.offset += position - v.relPos;\n" + KEEP_VERTEX;
            if (ShaderSnippets.frozen()) {
                fullVertex = text;
            }
        }
        return text;
    }

    /** Statements for {@code voxyExt_fragment}; only the keep-alive line while no active feature has an LOD fragment snippet. */
    public static String fragment() {
        if (!hasLodShading()) {
            return "";
        }
        if (!ShaderSnippets.any(AtmosFeature::isActive, ShaderHook.LOD_FRAGMENT)) {
            return KEEP_FRAGMENT;
        }
        String text = fullFragment;
        if (text == null) {
            text = "        uint atmos_MaterialBits = f.material & 31u;\n" + ShaderSnippets.render(ShaderHook.LOD_FRAGMENT)
                    + KEEP_FRAGMENT;
            if (ShaderSnippets.frozen()) {
                fullFragment = text;
            }
        }
        return text;
    }
}
