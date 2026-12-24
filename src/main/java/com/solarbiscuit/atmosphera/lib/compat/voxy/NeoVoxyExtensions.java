package com.solarbiscuit.atmosphera.lib.compat.voxy;

import com.solarbiscuit.atmosphera.lib.state.AtmosState;
import me.cortex.voxy.client.api.ext.LodShaderExtension;
import net.minecraft.world.level.block.state.BlockState;

/**
 * What NeoVoxy asks AtmospheraLib, as plain classes (0.20.0; a reflection proxy before, which boxed the arguments of
 * every call: one per LOD section on the mesh threads, one per block state, several per frame). Compiled against the
 * interface copy in {@code src/stubs}, which is never packaged: {@link NativeVoxyBackend} touches this class only after it
 * found NeoVoxy's own. NeoVoxy added methods to the interface over the years and changed none, so an older one simply
 * never calls the newer methods here.
 */
final class NeoVoxyExtensions {
    private static final int REQUIRE_OPAQUE_DEPTH = 1;
    private static final int REQUIRE_UNMERGED_FOLIAGE = 2;
    private static final int REQUIRE_SECTION_EMITTERS = 4;
    /** API 4: column tops per built LOD section. */
    private static final int REQUIRE_SECTION_COLUMNS = 16;
    /** API 5: this extension shades LOD water (NeoVoxy keeps vanilla water in the hand-over band only then). */
    private static final int REQUIRE_SHADES_WATER = 32;

    private NeoVoxyExtensions() {
    }

    /** The native backend's extension: everything. */
    static Object full() {
        return new Full();
    }

    /** The text-patch backend's: only material words in {@code BlockModel._pad[0]}, no GLSL. */
    static Object materials() {
        return new Materials();
    }

    private static class Materials implements LodShaderExtension {
        @Override
        public String id() {
            return "atmosphera-materials";
        }

        @Override
        public int targetApi() {
            return 7;
        }

        @Override
        public int materialBitsFor(BlockState state) {
            return VoxyBridge.materialBitsFor(state);
        }

        @Override
        public void beforeLodDraw(boolean translucent) {
            VoxyBridge.beforeLodDraw(translucent);
        }

        @Override
        public boolean animating() {
            return VoxyBridge.animating();
        }

        @Override
        public int animationRefreshHz() {
            // 0.13.7: here too. animating() is the lib's on both paths, and 0 means "every frame" to NeoVoxy, so
            // material-only used to turn the still-camera LOD image reuse off while anything animated
            return VoxyBridge.animationRefreshHz();
        }

        @Override
        public String toString() {
            return "AtmospheraLib LOD shader extension";
        }
    }

    private static final class Full extends Materials {
        @Override
        public String id() {
            return "atmosphera";
        }

        @Override
        public String glslCommon() {
            return VoxyHostGlsl.common(AtmosState.current());
        }

        @Override
        public String glslVertex() {
            return VoxyHostGlsl.vertex();
        }

        @Override
        public String glslFragment() {
            return VoxyHostGlsl.fragment();
        }

        @Override
        public int requires() {
            return (VoxyBridge.needsOpaqueDepth() ? REQUIRE_OPAQUE_DEPTH : 0)
                    | (VoxyBridge.needsUnmergedFoliage() ? REQUIRE_UNMERGED_FOLIAGE : 0)
                    | (VoxyBridge.needsSectionEmitters() ? REQUIRE_SECTION_EMITTERS : 0)
                    | (VoxyBridge.needsSectionColumns() ? REQUIRE_SECTION_COLUMNS : 0)
                    | (VoxyBridge.shadesWater() ? REQUIRE_SHADES_WATER : 0);
        }

        // API 3

        @Override
        public int emitterWordFor(BlockState state) {
            return VoxyBridge.emitterWordFor(state);
        }

        @Override
        public void sectionEmitters(int lodLevel, int sectionX, int sectionY, int sectionZ, long[] emitters, int count) {
            VoxyBridge.sectionEmitters(lodLevel, sectionX, sectionY, sectionZ, emitters, count);
        }

        // API 4

        @Override
        public void sectionColumns(int lodLevel, int sectionX, int sectionY, int sectionZ, short[] top, short[] water) {
            VoxyBridge.sectionColumns(lodLevel, sectionX, sectionY, sectionZ, top, water);
        }

        @Override
        public String glslFog() {
            return VoxyBridge.fogGlsl();
        }

        @Override
        public void fogData(float[] out) {
            VoxyBridge.fogData(out);
        }

        // API 5

        @Override
        public void afterLodDraw(boolean translucent) {
            VoxyBridge.afterLodDraw(translucent);
        }

        @Override
        public void beforeComposite() {
            VoxyBridge.beforeComposite();
        }

        @Override
        public void afterComposite() {
            VoxyBridge.afterComposite();
        }

        // API 7

        @Override
        public void onWorldClosed() {
            VoxyBridge.worldClosed();
        }
    }
}
