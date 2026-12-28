package com.solarbiscuit.atmosphera.lib.world;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import com.solarbiscuit.atmosphera.lib.compat.dh.DhSurfacePass;
import com.solarbiscuit.atmosphera.lib.compat.lod.LodDraw;
import com.solarbiscuit.atmosphera.lib.compat.lod.LodUnits;
import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.feature.Capability;
import com.solarbiscuit.atmosphera.lib.gpu.AtmosGl;
import com.solarbiscuit.atmosphera.lib.gpu.TerrainSamplers;
import com.solarbiscuit.atmosphera.lib.shader.ShaderHook;
import com.solarbiscuit.atmosphera.lib.shader.ShaderSnippets;
import org.lwjgl.opengl.GL11C;

import java.util.ArrayList;
import java.util.List;

/**
 * Cloud shadows in shaders (0.23.6): {@code float atmos_cloudShadow(vec3 rel)}, the share of the sun's or moon's light the clouds let through
 * to a camera-relative point (1 = none overhead, also without a cloud mod). One texture read, and none while there are no shadows.
 * <ul>
 *   <li>Terrain and LOD programs: a feature calls {@link #requireInTerrain} during mod construction; the lib feature
 *       {@code atmospheralib:cloud_shadow} then compiles the function in and binds the map. Guard calls with
 *       {@code #ifdef ATMOS_CLOUD_SHADOW}.</li>
 *   <li>Post programs: include {@link #GLSL} after the frame block, bind {@link CloudCover#shadowTexture()} to a unit of your own and set
 *       the sampler {@code atmos_CloudShadowMap}.</li>
 * </ul>
 */
public final class CloudShadowShader {
    /** Texture unit of the map in NeoVoxy's LOD programs. */
    public static final int LOD_UNIT = LodUnits.CLOUD_SHADOW;//10

    private static final List<AtmosFeature> CONSUMERS = new ArrayList<>();
    private static AtmosFeature feature;

    private CloudShadowShader() {
    }

    /** A terrain or LOD feature that calls {@code atmos_cloudShadow}. Call during mod construction. */
    public static synchronized void requireInTerrain(AtmosFeature consumer) {
        if (feature != null) {
            throw new IllegalStateException("Cloud shadow consumers must be declared during mod construction");
        }
        CONSUMERS.add(consumer);
    }

    /** Client setup, before the registries freeze: registers the lib feature if any consumer asked. */
    public static synchronized void registerLate() {
        if (CONSUMERS.isEmpty() || feature != null) {
            return;
        }
        List<AtmosFeature> consumers = List.copyOf(CONSUMERS);
        feature = AtmosFeature.builder(AtmospheraLib.MOD_ID, "cloud_shadow")
                .provides(Capability.WORLD_DATA)
                .uses(AtmosFeature.Uses.TERRAIN_SHADER)
                .enabledWhen(() -> {
                    for (AtmosFeature c : consumers) {
                        if (c.isEnabled()) {
                            return true;
                        }
                    }
                    return false;
                })
                .register();
        TerrainSamplers.request(feature, "atmos_CloudShadowMap", GL11C.GL_TEXTURE_2D, TerrainSamplers.Stage.FRAGMENT, 90,
                CloudCover::shadowTexture);
        ShaderSnippets.register(feature, ShaderHook.FRAG_DECL, ShaderSnippets.PASS_ALL, -90, GLSL);
        ShaderSnippets.register(feature, ShaderHook.LOD_DECL, ShaderSnippets.PASS_ALL, -90, LOD_GLSL);
        ShaderSnippets.register(feature, ShaderHook.LOD_SURFACE_DECL, ShaderSnippets.PASS_ALL, -90, GLSL);
        DhSurfacePass.addSampler("atmos_CloudShadowMap", CloudCover::shadowTexture);
        LodDraw.add(() -> {
            if (feature.isActive()) {
                AtmosGl.bindTextureUnit(LOD_UNIT, GL11C.GL_TEXTURE_2D, CloudCover.shadowTexture());
            }
        });
    }

    private static final String BODY = """
            #define ATMOS_CLOUD_SHADOW
            // The sun's or moon's light left by the clouds between it and a camera-relative point.
            float atmos_cloudShadow(vec3 atmosRel) {
                float atmosUp = atmos_CloudShadow2.x - atmosRel.y;
                // among the clouds the shadow of what lies above is weaker with height, and over them there is none
                float atmosHow = atmos_CloudShadow.w * clamp(1.0 + atmosUp * atmos_CloudShadow2.w, 0.0, 1.0);
                if (atmosHow <= 0.0) {
                    return 1.0;
                }
                vec2 atmosAt = atmosRel.xz + atmos_CloudShadow2.yz * atmosUp;
                float atmosLeft = textureLod(atmos_CloudShadowMap, atmos_CloudShadow.xy + atmosAt * atmos_CloudShadow.z, 0.0).r;
                return 1.0 - atmosHow * (1.0 - atmosLeft);
            }
            #endif
            """;

    /** Terrain and post programs: declares {@code atmos_CloudShadowMap} without a binding. Safe to include twice. */
    public static final String GLSL = """
            #ifndef ATMOS_CLOUD_SHADOW_DECL
            #define ATMOS_CLOUD_SHADOW_DECL
            uniform sampler2D atmos_CloudShadowMap;
            """ + BODY;

    /** NeoVoxy's LOD programs (GLSL 4.60): the sampler on {@link #LOD_UNIT}. */
    static final String LOD_GLSL = "#ifndef ATMOS_CLOUD_SHADOW_DECL\n"
            + "#define ATMOS_CLOUD_SHADOW_DECL\n"
            + "layout(binding = " + LOD_UNIT + ") uniform sampler2D atmos_CloudShadowMap;\n"
            + BODY;
}
