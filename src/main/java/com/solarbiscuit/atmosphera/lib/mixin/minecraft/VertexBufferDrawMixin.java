package com.solarbiscuit.atmosphera.lib.mixin.minecraft;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.solarbiscuit.atmosphera.lib.gpu.PerfCounters;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 0.13.14: counts vanilla draw calls (every {@code VertexBuffer.draw}: entities, block entities,
 * particles, sky, GUI, immediate-mode buffers) for {@link PerfCounters}. One static read while the counters are off.
 */
@Mixin(VertexBuffer.class)
public abstract class VertexBufferDrawMixin {
    @Inject(method = "draw", at = @At("HEAD"), require = 0)
    private void atmos$countDraw(CallbackInfo ci) {
        if (PerfCounters.enabled) {
            PerfCounters.packDraw(1);
        }
    }

    /** 0.16.0: the mesh bytes vanilla uploads. */
    @Inject(method = "upload", at = @At("HEAD"), require = 0)
    private void atmos$countUpload(BufferBuilder.RenderedBuffer buffer, CallbackInfo ci) {
        if (PerfCounters.enabled) {
            BufferBuilder.DrawState state = buffer.drawState();
            PerfCounters.packUpload((long) state.vertexBufferSize()
                    + (state.sequentialIndex() ? 0 : (long) state.indexCount() * state.indexType().bytes));
        }
    }
}
