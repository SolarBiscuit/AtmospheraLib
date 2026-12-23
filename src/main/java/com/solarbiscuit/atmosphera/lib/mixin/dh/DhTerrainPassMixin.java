package com.solarbiscuit.atmosphera.lib.mixin.dh;

import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainRenderPass;
import com.seibel.distanthorizons.api.objects.util.IDhApiReadOnlyList;
import com.seibel.distanthorizons.core.render.RenderParam;
import com.solarbiscuit.atmosphera.lib.compat.dh.DhTerrainProgram;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 0.13.2: tells {@link DhTerrainProgram} which terrain pass Distant Horizons draws next. DH 3.4.0 sets its terrain
 * program up once (one {@code fillUniformData}, render pass "opaque and transparent"), then draws the opaque and the
 * transparent pass through its own program's {@code render(RenderParam, EDhApiTerrainRenderPass, list)}, binding the
 * program of the frame before every buffer: the pass is only known here. Applied only when DH is installed
 * (AtmosMixinPlugin); require = 0, so a DH without this method leaves the pass to the blend state (DhTerrainProgram).
 */
@Pseudo
@Mixin(targets = {
        "com.seibel.distanthorizons.common.render.openGl.terrain.GlDhTerrainShaderProgram_forge",
        "com.seibel.distanthorizons.common.render.openGl.terrain.GlDhTerrainShaderProgram"}, remap = false)
public abstract class DhTerrainPassMixin {
    // With the parameters (0.18.0): another DH's render() of a different shape is passed over instead of failing the class
    @Inject(method = "render(Lcom/seibel/distanthorizons/core/render/RenderParam;"
            + "Lcom/seibel/distanthorizons/api/enums/rendering/EDhApiTerrainRenderPass;"
            + "Lcom/seibel/distanthorizons/api/objects/util/IDhApiReadOnlyList;)V", at = @At("HEAD"), require = 0)
    private void atmos$pass(RenderParam param, EDhApiTerrainRenderPass pass, IDhApiReadOnlyList<?> buffers,
                            CallbackInfo ci) {
        DhTerrainProgram.beginPass(pass == EDhApiTerrainRenderPass.TRANSPARENT);
    }
}
