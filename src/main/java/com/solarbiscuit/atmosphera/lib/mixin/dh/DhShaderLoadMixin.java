package com.solarbiscuit.atmosphera.lib.mixin.dh;

import com.solarbiscuit.atmosphera.lib.compat.dh.DhTerrainProgram;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 0.13.0: hands the source of Distant Horizons' terrain shaders to {@link DhTerrainProgram} while it builds its own
 * copies of DH's terrain program (only then: other DH programs and DH's own terrain program get the file unchanged).
 * DH 3.4.0 reads every shader through the static {@code GlShader.loadFile(String, boolean)}. Applied only when DH is
 * installed (AtmosMixinPlugin); require = 0, so a DH without this method leaves the lib's DH terrain program off.
 */
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.render.openGl.glObject.shader.GlShader", remap = false)
public abstract class DhShaderLoadMixin {
    @Inject(method = "loadFile(Ljava/lang/String;Z)Ljava/lang/String;", at = @At("RETURN"), cancellable = true, require = 0)
    private static void atmos$terrainSource(String path, boolean absolute, CallbackInfoReturnable<String> cir) {
        String patched = DhTerrainProgram.patchSource(path, cir.getReturnValue());
        if (patched != cir.getReturnValue()) {
            cir.setReturnValue(patched);
        }
    }
}
