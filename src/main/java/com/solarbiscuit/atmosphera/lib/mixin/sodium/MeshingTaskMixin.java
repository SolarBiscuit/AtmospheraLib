package com.solarbiscuit.atmosphera.lib.mixin.sodium;

import com.solarbiscuit.atmosphera.lib.mesh.FluidSections;

import me.jellysquid.mods.sodium.client.render.chunk.compile.ChunkBuildContext;
import me.jellysquid.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import me.jellysquid.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderMeshingTask;
import me.jellysquid.mods.sodium.client.render.chunk.region.RenderRegion;
import me.jellysquid.mods.sodium.client.util.task.CancellationToken;
import net.minecraft.core.SectionPos;

import org.spongepowered.asm.mixin.Mixin;

import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 0.17.4 (T-16): records which sections hold marked fluid quads ({@link FluidSections}), once per section build. Both
 * injections are optional: where they do not apply, no build is ever seen and the scene copies are never skipped.
 */
@Mixin(value = ChunkBuilderMeshingTask.class, remap = false)
public abstract class MeshingTaskMixin {

    @Inject(method = "execute(Lme/jellysquid/mods/sodium/client/render/chunk/compile/ChunkBuildContext;"
            + "Lme/jellysquid/mods/sodium/client/util/task/CancellationToken;)"
            + "Lme/jellysquid/mods/sodium/client/render/chunk/compile/ChunkBuildOutput;", at = @At("HEAD"), require = 0)
    private void atmos$beginBuild(ChunkBuildContext context, CancellationToken token,
                                  CallbackInfoReturnable<ChunkBuildOutput> cir) {
        FluidSections.begin();
    }

    @Inject(method = "execute(Lme/jellysquid/mods/sodium/client/render/chunk/compile/ChunkBuildContext;"
            + "Lme/jellysquid/mods/sodium/client/util/task/CancellationToken;)"
            + "Lme/jellysquid/mods/sodium/client/render/chunk/compile/ChunkBuildOutput;", at = @At("RETURN"), require = 0)
    private void atmos$endBuild(ChunkBuildContext context, CancellationToken token,
                                CallbackInfoReturnable<ChunkBuildOutput> cir) {
        ChunkBuildOutput output = cir.getReturnValue();
        if (output == null) {
            return; // canceled: the section keeps its last mesh
        }
        RenderRegion region = output.render.getRegion();
        FluidSections.end(SectionPos.asLong(region.getChunkX(), region.getChunkY(), region.getChunkZ()),
                output.render.getSectionIndex());
    }
}
