package com.solarbiscuit.atmosphera.lib.compat.voxy;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * NeoVoxy backend: registers one {@code me.cortex.voxy.client.api.ext.LodShaderExtension} ({@link NeoVoxyExtensions}) and
 * calls NeoVoxy's API class by reflection, so AtmospheraLib loads fine without NeoVoxy and works with every version of
 * its API.
 */
final class NativeVoxyBackend implements VoxyBridge.Backend {
    private static final String API = "me.cortex.voxy.client.api.ext.LodShaderExtensions";
    private static final String EXTENSION = "me.cortex.voxy.client.api.ext.LodShaderExtension";
    /** NeoVoxy's calls that make every loaded section report again, the cheapest first (see {@link #askSections}). */
    private static final String[] SECTION_REQUESTS = {
            "requestSectionReport",   // API 7 (NeoVoxy 1.49.0): reports only
            "requestSectionRemesh",   // API 6 (1.47.2): meshes every section too, the renderer stays
            "requestRendererRebuild"  // before: a new renderer
    };

    // Per-frame reads go through MethodHandles typed to ()float (0.3.22): no Method.invoke, no boxing.
    private final java.lang.invoke.MethodHandle fadeStart;
    private final java.lang.invoke.MethodHandle fadeEnd;
    private final java.lang.invoke.MethodHandle vanillaDistance;
    /** API 5: {@code lodFarDistance()}, or null on an older NeoVoxy. */
    private final java.lang.invoke.MethodHandle farDistance;
    private final Method shaderRebuild;

    private NativeVoxyBackend(Class<?> api) throws ReflectiveOperationException {
        this.fadeStart = floatGetter(api.getMethod("boundaryFadeStart"));
        this.fadeEnd = floatGetter(api.getMethod("boundaryFadeEnd"));
        this.vanillaDistance = floatGetter(api.getMethod("vanillaRenderDistanceBlocks"));
        java.lang.invoke.MethodHandle far = null;
        try {
            far = floatGetter(api.getMethod("lodFarDistance"));
        } catch (NoSuchMethodException e) {
            // NeoVoxy before 1.45.0 (API 4)
        }
        this.farDistance = far;
        this.shaderRebuild = api.getMethod("requestShaderRebuild", String.class);
    }

    /** Registers the extension, or null when this Voxy has no (compatible) extension API. */
    static VoxyBridge.Backend tryRegister() throws ReflectiveOperationException {
        Class<?> api;
        Class<?> extension;
        try {
            api = Class.forName(API);
            extension = Class.forName(EXTENSION);
        } catch (ClassNotFoundException e) {
            return null;
        }
        int version = (int) api.getMethod("apiVersion").invoke(null);
        if (version < 1) {
            return null;
        }
        NativeVoxyBackend backend = new NativeVoxyBackend(api);
        // 0.13.10: read the AtmosFrame binding now, on the render thread, so glslCommon never needs GL later
        if (com.mojang.blaze3d.systems.RenderSystem.isOnRenderThread()) {
            com.solarbiscuit.atmosphera.lib.gpu.FrameUniforms.binding();
        }
        // Known before NeoVoxy asks the extension anything; 0.18.0 (COMPAT-014): forgotten again if it does not take it
        VoxyBridge.apiVersion = version;
        try {
            api.getMethod("register", extension).invoke(null, NeoVoxyExtensions.full());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            VoxyBridge.apiVersion = 0;
            throw e;
        }
        return backend;
    }

    /**
     * Text-patch backend on NeoVoxy: registers an extension that only provides material words, so NeoVoxy writes them
     * into BlockModel._pad[0] for the patched shaders to read. False when there is no NeoVoxy API.
     */
    static boolean tryRegisterMaterialOnly() throws ReflectiveOperationException {
        Class<?> api;
        Class<?> extension;
        try {
            api = Class.forName(API);
            extension = Class.forName(EXTENSION);
        } catch (ClassNotFoundException e) {
            return false;
        }
        api.getMethod("register", extension).invoke(null, NeoVoxyExtensions.materials());
        return true;
    }

    /** NeoVoxy's full renderer rebuild (shaders, models, meshes). */
    void requestRendererRebuild(String reason) {
        try {
            Class.forName(API).getMethod("requestRendererRebuild", String.class).invoke(null, reason);
        } catch (ReflectiveOperationException | LinkageError e) {
            AtmospheraLib.LOGGER.info("Could not ask NeoVoxy to rebuild its renderer ({}): {}", reason, e.toString());
        }
    }

    /** 0.20.0: every loaded LOD section reports its columns and emitters again, the cheapest way this NeoVoxy has. */
    void requestSectionReports(String reason) {
        try {
            askSections(Class.forName(API), reason);
        } catch (ReflectiveOperationException | LinkageError e) {
            AtmospheraLib.LOGGER.info("Could not ask NeoVoxy for its LOD sections ({}): {}", reason, e.toString());
        }
    }

    /**
     * Calls the first of {@link #SECTION_REQUESTS} that {@code api} has and that does not fail, and returns its name;
     * null when none worked.
     */
    static String askSections(Class<?> api, String reason) {
        for (String name : SECTION_REQUESTS) {
            try {
                api.getMethod(name, String.class).invoke(null, reason);
                return name;
            } catch (NoSuchMethodException e) {
                // an older NeoVoxy: the next one
            } catch (InvocationTargetException e) {
                AtmospheraLib.LOGGER.info("NeoVoxy's {} failed ({}): {}", name, reason, String.valueOf(e.getCause()));
            } catch (ReflectiveOperationException | LinkageError e) {
                AtmospheraLib.LOGGER.info("Could not call NeoVoxy's {} ({}): {}", name, reason, e.toString());
            }
        }
        return null;
    }

    /** NeoVoxy's shader-only rebuild when its API exists; otherwise changes apply with the next renderer reload. */
    static void requestShaderRebuildIfAvailable(String reason) {
        try {
            Class.forName(API).getMethod("requestShaderRebuild", String.class).invoke(null, reason);
        } catch (ReflectiveOperationException | LinkageError e) {
            AtmospheraLib.LOGGER.info("Atmosphera LOD features changed; reload Voxy's renderer to apply ({})", reason);
        }
    }

    @Override
    public String name() {
        return "NeoVoxy LOD shader extension API";
    }

    @Override
    public void requestShaderRebuild(String reason) {
        try {
            this.shaderRebuild.invoke(null, reason);
        } catch (ReflectiveOperationException e) {
            AtmospheraLib.LOGGER.warn("Could not ask NeoVoxy to recompile its LOD shaders: {}", e.toString());
        }
    }

    @Override
    public float fadeStart() {
        refreshFades();
        return this.cachedFadeStart;
    }

    @Override
    public float fadeEnd() {
        refreshFades();
        return this.cachedFadeEnd;
    }

    @Override
    public float vanillaDistance() {
        return call(this.vanillaDistance);
    }

    @Override
    public float farDistance() {
        return this.farDistance == null ? 0f : call(this.farDistance);
    }

    private float cachedFadeStart;
    private float cachedFadeEnd;
    private long fadeFrame = Long.MIN_VALUE;
    private int fadeKey = -1;

    /**
     * 0.17.2 (LB-8): NeoVoxy's fade distances, asked again only when what they depend on changes (render distance,
     * camera submerged or detached, camera entity) and at least every 60 frames for its own settings and shaders.
     * NeoVoxy caches the distances itself, but tests the camera's fluid on every call, which built about a dozen
     * vectors per call (0.39 MB/s, the lib's largest garbage, at 250 fps).
     */
    private void refreshFades() {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        net.minecraft.client.Camera camera = mc.gameRenderer.getMainCamera();
        long now = com.solarbiscuit.atmosphera.lib.client.AtmosClient.frame();
        int key = mc.options.getEffectiveRenderDistance() << 3
                | (com.solarbiscuit.atmosphera.lib.client.CameraFluid.get(camera)
                        != net.minecraft.world.level.material.FogType.NONE ? 1 : 0)
                | (camera.isDetached() ? 2 : 0) | (mc.getCameraEntity() != mc.player ? 4 : 0);
        if (key != this.fadeKey || now - this.fadeFrame >= 60 || now < this.fadeFrame) {
            this.fadeKey = key;
            this.fadeFrame = now;
            this.cachedFadeStart = call(this.fadeStart);
            this.cachedFadeEnd = call(this.fadeEnd);
        }
    }

    /** A ()float handle for a public static getter; falls back to reflection if the handle cannot be made. */
    private static java.lang.invoke.MethodHandle floatGetter(Method method) {
        try {
            return java.lang.invoke.MethodHandles.publicLookup().unreflect(method)
                    .asType(java.lang.invoke.MethodType.methodType(float.class));
        } catch (ReflectiveOperationException | RuntimeException e) {
            AtmospheraLib.LOGGER.debug("NeoVoxy getter {} through reflection: {}", method.getName(), e.toString());
            try {
                java.lang.invoke.MethodHandle invoke = java.lang.invoke.MethodHandles.publicLookup()
                        .findVirtual(Method.class, "invoke", java.lang.invoke.MethodType.methodType(Object.class,
                                Object.class, Object[].class))
                        .bindTo(method);
                return java.lang.invoke.MethodHandles.insertArguments(invoke, 0, null, new Object[0])
                        .asType(java.lang.invoke.MethodType.methodType(float.class));
            } catch (ReflectiveOperationException e2) {
                return java.lang.invoke.MethodHandles.constant(float.class, 0f);
            }
        }
    }

    private static float call(java.lang.invoke.MethodHandle handle) {
        try {
            return (float) handle.invokeExact();
        } catch (Throwable e) {
            com.solarbiscuit.atmosphera.lib.util.FaultLog.once("NeoVoxy's fade distance", "the blend from chunks to LODs is not matched", e);
            return 0f;
        }
    }
}
