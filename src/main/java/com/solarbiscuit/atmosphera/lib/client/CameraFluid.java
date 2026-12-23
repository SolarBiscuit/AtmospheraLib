package com.solarbiscuit.atmosphera.lib.client;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;

/**
 * 0.17.2 (LB-8): {@link Camera#getFluidInCamera()}, asked once per camera setup instead of once per caller.
 * <p>
 * Vanilla's method builds about a dozen vectors and block positions on every call, and twelve callers in the family
 * asked it every frame: about 70 % of the family's garbage in the fly benchmark (2026-12-14). The answer is kept while
 * the camera and the camera's position object stay the same. Vanilla makes a new position object at every camera
 * setup, moved or not, so the answer is the one the vanilla call would give. (A key on the lib's frame counter as well
 * missed once more per frame: that counter moves on after the sky, between the fog color and the terrain.) Off the
 * render thread it simply asks vanilla.
 */
public final class CameraFluid {
    private static Camera camera;
    private static Vec3 position;

    private static FogType fluid = FogType.NONE;

    private CameraFluid() {
    }

    /** 0.18.0 (CORE-005): the client leaves its level: the camera (which holds it) is let go. Render thread. */
    static void clear() {
        camera = null;
        position = null;
        fluid = FogType.NONE;
    }

    /** The fluid (or powder snow) the main camera is in. */
    public static FogType get() {
        return get(Minecraft.getInstance().gameRenderer.getMainCamera());
    }

    /** The fluid (or powder snow) the given camera is in. */
    public static FogType get(Camera cam) {
        if (!RenderSystem.isOnRenderThread()) {
            return cam.getFluidInCamera();
        }
        Vec3 pos = cam.getPosition();
        if (cam != camera || pos != position) {
            fluid = cam.getFluidInCamera();
            camera = cam;
            position = pos;
        }
        return fluid;
    }
}
