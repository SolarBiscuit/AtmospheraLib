package com.solarbiscuit.atmosphera.lib.mixin.sodium;

import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.gpu.FrameUniforms;
import com.solarbiscuit.atmosphera.lib.gpu.SceneTextures;
import com.solarbiscuit.atmosphera.lib.shader.ShaderPatcher;
import com.solarbiscuit.atmosphera.lib.state.AtmosState;
import me.jellysquid.mods.sodium.client.gl.device.CommandList;
import me.jellysquid.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import me.jellysquid.mods.sodium.client.render.chunk.DefaultChunkRenderer;
import me.jellysquid.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import me.jellysquid.mods.sodium.client.render.viewport.CameraTransform;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Per-pass frame work: the AtmosFrame block is written once per frame (first terrain pass) and rebound for the
 * others; the translucent pass is drawn after opaque/cutout terrain and entities, so its start is where the scene is
 * copied.
 */
@Mixin(value = DefaultChunkRenderer.class, remap = false)
public abstract class DefaultChunkRendererMixin {
    /** 0.18.0 (MIXOPT-007): this pass's timer was begun: the shaders are first patched inside the first pass. */
    @org.spongepowered.asm.mixin.Unique
    private boolean atmos$timed;

    @Inject(method = "render", at = @At("HEAD"))
    private void atmos$beforePass(ChunkRenderMatrices matrices, CommandList commandList, ChunkRenderListIterable renderLists,
                                  TerrainRenderPass pass, CameraTransform camera, CallbackInfo ci) {
        this.atmos$timed = false;
        if (!ShaderPatcher.isPatching()) {
            return;
        }
        FrameUniforms.setProjection(matrices.projection());
        if (pass.isReverseOrder() && !AtmosClient.stopped()) {
            AtmosState state = AtmosState.current();
            // 0.17.5 (T-16): marked water in this frame's culled draw list (looked up once a frame; also read by passes
            // with a per-pixel fallback, Torrente's caustic map, through FluidSections.seenRecently).
            boolean water = !com.solarbiscuit.atmosphera.lib.mesh.FluidSections.tracking() || atmos$markedFluidVisible(renderLists);
            if (water) {
                com.solarbiscuit.atmosphera.lib.mesh.FluidSections.seen(AtmosClient.frame());
            }
            boolean skip = false;
            if ((state.sceneDepth() || state.sceneColor()) && SceneTextures.skippable(state)) {
                skip = !water;
                if (!skip) {
                    SceneTextures.keptForWater();
                }
            }
            if (skip) {
                // 0.17.4 (T-16): no water on screen, so nothing reads the copies this frame.
                SceneTextures.skipFrame();
            } else {
                SceneTextures.copyBeforeTranslucent(state.sceneDepth(), state.sceneColor());
            }
            // The frame block first, so BEFORE_TRANSLUCENT passes read this frame's values (0.4.0).
            FrameUniforms.update(AtmosClient.frame());
            AtmosClient.runBeforeTranslucent(matrices.projection(), matrices.modelView());
            // GPU time of Xenon's translucent terrain (water, glass) for A/Bs of translucent snippets (0.5.0).
            com.solarbiscuit.atmosphera.lib.gpu.GpuTimers.begin("terrain_translucent");
            this.atmos$timed = true;
        }
        if (AtmosClient.stopped()) {
            return; // 0.17.9 (MIXOPT-008): no UBO or timer after shutdown
        }
        FrameUniforms.update(AtmosClient.frame());
        if (!pass.isReverseOrder()) {
            // 0.11.8: GPU time of the opaque passes (terrain snippets such as Lumis's occupancy walk shade here). One
            // section per pass kind, as GpuTimers keeps one measurement per section per frame.
            com.solarbiscuit.atmosphera.lib.gpu.GpuTimers.begin(atmos$opaqueSection(pass));
            this.atmos$timed = true;
        }
    }

    @Inject(method = "render", at = @At("RETURN"))
    private void atmos$afterPass(ChunkRenderMatrices matrices, CommandList commandList, ChunkRenderListIterable renderLists,
                                 TerrainRenderPass pass, CameraTransform camera, CallbackInfo ci) {
        if (!this.atmos$timed || AtmosClient.stopped()) {
            return;
        }
        this.atmos$timed = false;
        com.solarbiscuit.atmosphera.lib.gpu.GpuTimers.end(pass.isReverseOrder() ? "terrain_translucent" : atmos$opaqueSection(pass));
    }

    /** 0.17.4 (T-16): whether a section with a marked fluid quad is in this frame's culled draw list. */
    @org.spongepowered.asm.mixin.Unique
    private static boolean atmos$markedFluidVisible(ChunkRenderListIterable renderLists) {
        java.util.Iterator<me.jellysquid.mods.sodium.client.render.chunk.lists.ChunkRenderList> lists = renderLists.iterator(false);
        while (lists.hasNext()) {
            me.jellysquid.mods.sodium.client.render.chunk.lists.ChunkRenderList list = lists.next();
            me.jellysquid.mods.sodium.client.render.chunk.region.RenderRegion region = list.getRegion();
            long[] bits = com.solarbiscuit.atmosphera.lib.mesh.FluidSections.region(net.minecraft.core.SectionPos.asLong(
                    region.getChunkX(), region.getChunkY(), region.getChunkZ()));
            if (bits == null) {
                continue;
            }
            me.jellysquid.mods.sodium.client.util.iterator.ByteIterator sections = list.sectionsWithGeometryIterator(false);
            if (sections == null) {
                continue;
            }
            while (sections.hasNext()) {
                if (com.solarbiscuit.atmosphera.lib.mesh.FluidSections.has(bits, sections.nextByteAsInt())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The same split as the pass defines ({@code ChunkShaderOptionsMixin}): cutout passes discard fragments. */
    @org.spongepowered.asm.mixin.Unique
    private static String atmos$opaqueSection(TerrainRenderPass pass) {
        return pass.supportsFragmentDiscard() ? "terrain_cutout" : "terrain_solid";
    }
}
