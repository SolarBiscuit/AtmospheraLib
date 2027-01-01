package com.solarbiscuit.atmosphera.lib.mixin.sodium;

import com.solarbiscuit.atmosphera.lib.mesh.AtmosMaterial;
import com.solarbiscuit.atmosphera.lib.mesh.FluidMeshHook;
import com.solarbiscuit.atmosphera.lib.state.AtmosState;
import me.jellysquid.mods.sodium.client.render.chunk.compile.ChunkBuildBuffers;
import me.jellysquid.mods.sodium.client.render.chunk.compile.pipeline.FluidRenderer;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.material.Material;
import me.jellysquid.mods.sodium.client.world.WorldSlice;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Fluid mesh hooks: material bits for fluid quads. The material chosen in render() is passed on to renderVanilla(). */
@Mixin(value = FluidRenderer.class, remap = false)
public abstract class FluidRendererMixin {
    @Unique private int atmos$materialBits;
    /** 0.17.3 (LB-10): light bits of spilled material fields, written into the fluid's vertices. */
    @Unique private int atmos$spillLight;
    /** 0.18.0: this fluid block's section is marked already (a thread-local lookup per quad before). */
    @Unique private boolean atmos$marked;

    @Inject(method = "render", at = @At("HEAD"))
    private void atmos$classify(WorldSlice world, FluidState fluidState, BlockPos blockPos, BlockPos offset,
                                ChunkBuildBuffers buffers, CallbackInfo ci) {
        FluidMeshHook[] hooks = AtmosState.current().fluidHooks();
        int bits = 0;
        for (FluidMeshHook hook : hooks) {
            bits |= hook.materialBits(fluidState, blockPos, world);
        }
        int spill = com.solarbiscuit.atmosphera.lib.mesh.VertexBits.spillLight(bits);
        this.atmos$spillLight = spill;
        this.atmos$marked = false;
        this.atmos$materialBits = spill == 0 ? bits : bits & com.solarbiscuit.atmosphera.lib.mesh.VertexBits.MATERIAL_MASK;
    }

    @org.spongepowered.asm.mixin.injection.ModifyArg(method = "writeQuad", at = @At(value = "INVOKE",
            target = "Lme/jellysquid/mods/sodium/client/render/chunk/vertex/builder/ChunkMeshBufferBuilder;push([Lme/jellysquid/mods/sodium/client/render/chunk/vertex/format/ChunkVertexEncoder$Vertex;Lme/jellysquid/mods/sodium/client/render/chunk/terrain/material/Material;)V"),
            index = 0)
    private me.jellysquid.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder.Vertex[] atmos$spill(
            me.jellysquid.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder.Vertex[] vertices) {
        int spill = this.atmos$spillLight;
        if (!this.atmos$marked && (spill != 0 || this.atmos$materialBits != 0)) {
            this.atmos$marked = true;
            // 0.17.4 (T-16): this section holds a marked fluid quad (the scene copies are kept while it is on screen).
            com.solarbiscuit.atmosphera.lib.mesh.FluidSections.mark();
        }
        if (spill != 0) {
            for (me.jellysquid.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder.Vertex vertex : vertices) {
                vertex.light = com.solarbiscuit.atmosphera.lib.mesh.VertexBits.packLight(vertex.light, spill);
            }
        }
        return vertices;
    }

    /**
     * 0.24.3: changed where the material is first used, not where it is first stored. Emberbium stores the answer of its
     * cache first, null for a fluid it has not met, and puts the material in the cache afterwards: neither may see ours.
     */
    @ModifyVariable(method = "render", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lme/jellysquid/mods/sodium/client/render/chunk/compile/ChunkBuildBuffers;get(Lme/jellysquid/mods/sodium/client/render/chunk/terrain/material/Material;)Lme/jellysquid/mods/sodium/client/render/chunk/compile/buffers/ChunkModelBuilder;"),
            ordinal = 0)
    private Material atmos$materialVariant(Material material) {
        int bits = this.atmos$materialBits;
        return bits == 0 ? material : ((AtmosMaterial) material).atmos$withExtraBits(bits);
    }
}
