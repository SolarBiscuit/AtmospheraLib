package com.solarbiscuit.atmosphera.lib.mixin.minecraft;

import com.mojang.blaze3d.platform.GlStateManager;
import com.solarbiscuit.atmosphera.lib.gpu.KnownState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 0.24.5: the vertex array vanilla bound last, for {@link KnownState}. Without this nothing is predicted and the driver is asked. */
@Mixin(GlStateManager.class)
public abstract class GlStateManagerMixin {
    @Inject(method = "_glBindVertexArray", at = @At("HEAD"), require = 0)
    private static void atmos$boundArray(int array, CallbackInfo ci) {
        KnownState.bound(array);
    }

    @Inject(method = "_glDeleteVertexArrays", at = @At("HEAD"), require = 0)
    private static void atmos$deletedArray(int array, CallbackInfo ci) {
        KnownState.deleted(array);
    }
}
