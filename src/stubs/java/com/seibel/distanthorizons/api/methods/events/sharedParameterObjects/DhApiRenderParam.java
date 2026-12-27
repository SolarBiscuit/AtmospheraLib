package com.seibel.distanthorizons.api.methods.events.sharedParameterObjects;

/** Compile-only stand-in for Distant Horizons' API class (see DhApiBeforeRenderEvent): the fields AtmospheraLib reads. */
public class DhApiRenderParam {
    public com.seibel.distanthorizons.api.enums.rendering.EDhApiRenderPass renderPass;
    public com.seibel.distanthorizons.api.interfaces.world.IDhApiLevelWrapper clientLevelWrapper;
    public float partialTicks;
    public float nearClipPlane;
    public float farClipPlane;
    public final com.seibel.distanthorizons.api.objects.math.DhApiMat4f dhProjectionMatrix = new com.seibel.distanthorizons.api.objects.math.DhApiMat4f();
}
