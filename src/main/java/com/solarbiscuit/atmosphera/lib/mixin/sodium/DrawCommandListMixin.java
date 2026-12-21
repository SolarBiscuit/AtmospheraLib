package com.solarbiscuit.atmosphera.lib.mixin.sodium;

import com.solarbiscuit.atmosphera.lib.gpu.PerfCounters;
import me.jellysquid.mods.sodium.client.gl.device.MultiDrawBatch;
import me.jellysquid.mods.sodium.client.gl.tessellation.GlIndexType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 0.13.14 measurement build: counts Xenon/Embeddium terrain draws for {@link PerfCounters}. One
 * {@code glMultiDrawElementsBaseVertex} per chunk region and pass; counted as the batch's number of draws (what the
 * GPU front end processes). One static read while the counters are off.
 */
@Pseudo // 0.17.9 (MIXOPT-005): a Xenon internal; a renamed class skips the counter, nothing else
@Mixin(targets = "me.jellysquid.mods.sodium.client.gl.device.GLRenderDevice$ImmediateDrawCommandList", remap = false)
public abstract class DrawCommandListMixin {
    @Inject(method = "multiDrawElementsBaseVertex", at = @At("HEAD"), require = 0)
    private void atmos$countDraws(MultiDrawBatch batch, GlIndexType indexType, CallbackInfo ci) {
        if (PerfCounters.enabled) {
            PerfCounters.packDraw(batch.size());
        }
    }
}
