package com.solarbiscuit.atmosphera.lib.mixin.sodium;

import com.solarbiscuit.atmosphera.lib.gpu.PerfCounters;
import me.jellysquid.mods.sodium.client.gl.buffer.GlBuffer;
import me.jellysquid.mods.sodium.client.gl.device.CommandList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.ByteBuffer;

/**
 * 0.16.0: counts the chunk mesh bytes Xenon/Embeddium sends to the GPU, for {@link PerfCounters}. One static read while
 * the counters are off. A mod that brings its own chunk upload path (NeoVoxy's LODs) is not counted.
 */
@Pseudo // 0.17.9 (MIXOPT-005): Xenon internals; a renamed class skips the counter, nothing else
@Mixin(targets = {"me.jellysquid.mods.sodium.client.gl.arena.staging.MappedStagingBuffer",
        "me.jellysquid.mods.sodium.client.gl.arena.staging.FallbackStagingBuffer"}, remap = false)
public abstract class StagingBufferMixin {
    @Inject(method = "enqueueCopy", at = @At("HEAD"), require = 0)
    private void atmos$countUpload(CommandList commands, ByteBuffer data, GlBuffer target, long offset, CallbackInfo ci) {
        if (PerfCounters.enabled) {
            PerfCounters.packCopy(data.remaining());
        }
    }

    @Inject(method = "enqueueCopy", at = @At("RETURN"), require = 0)
    private void atmos$counted(CommandList commands, ByteBuffer data, GlBuffer target, long offset, CallbackInfo ci) {
        if (PerfCounters.enabled) {
            PerfCounters.packCopyDone();
        }
    }
}
