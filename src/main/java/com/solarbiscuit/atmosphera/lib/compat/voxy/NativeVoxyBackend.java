package com.solarbiscuit.atmosphera.lib.compat.voxy;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import com.solarbiscuit.atmosphera.lib.state.AtmosState;
import net.minecraft.world.level.block.state.BlockState;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * NeoVoxy backend: registers one {@code me.cortex.voxy.client.api.ext.LodShaderExtension} built as a reflection proxy,
 * so AtmospheraLib has no compile-time dependency on NeoVoxy and loads fine without it. Methods a newer API adds keep
 * their default implementation ({@link InvocationHandler#invokeDefault}).
 */
final class NativeVoxyBackend implements VoxyBridge.Backend {
    private static final String API = "me.cortex.voxy.client.api.ext.LodShaderExtensions";
    private static final String EXTENSION = "me.cortex.voxy.client.api.ext.LodShaderExtension";
    private static final int REQUIRE_OPAQUE_DEPTH = 1;
    private static final int REQUIRE_UNMERGED_FOLIAGE = 2;
    private static final int REQUIRE_SECTION_EMITTERS = 4;
    /** API 4: column tops per built LOD section. */
    private static final int REQUIRE_SECTION_COLUMNS = 16;
    /** API 5: this extension shades LOD water (NeoVoxy keeps vanilla water in the hand-over band only then). */
    private static final int REQUIRE_SHADES_WATER = 32;

    private final Class<?> api;
    //Material-only mode (text-patch backend on a NeoVoxy build): fills BlockModel._pad[0], adds no GLSL
    private boolean materialOnly;
    // Per-frame reads go through MethodHandles typed to ()float (0.3.22): no Method.invoke, no boxing.
    private final java.lang.invoke.MethodHandle fadeStart;
    private final java.lang.invoke.MethodHandle fadeEnd;
    private final java.lang.invoke.MethodHandle vanillaDistance;
    /** API 5: {@code lodFarDistance()}, or null on an older NeoVoxy. */
    private final java.lang.invoke.MethodHandle farDistance;
    private final Method shaderRebuild;

    private NativeVoxyBackend(Class<?> api) throws ReflectiveOperationException {
        this.api = api;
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
        Object proxy = Proxy.newProxyInstance(extension.getClassLoader(), new Class<?>[]{extension}, backend::invoke);
        // 0.13.10: read the AtmosFrame binding now, on the render thread, so glslCommon never needs GL later
        if (com.mojang.blaze3d.systems.RenderSystem.isOnRenderThread()) {
            com.solarbiscuit.atmosphera.lib.gpu.FrameUniforms.binding();
        }
        // Known before NeoVoxy asks the extension anything; 0.18.0 (COMPAT-014): forgotten again if it does not take it
        VoxyBridge.apiVersion = version;
        try {
            api.getMethod("register", extension).invoke(null, proxy);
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
        NativeVoxyBackend backend = new NativeVoxyBackend(api);
        backend.materialOnly = true;
        Object proxy = Proxy.newProxyInstance(extension.getClassLoader(), new Class<?>[]{extension}, backend::invoke);
        api.getMethod("register", extension).invoke(null, proxy);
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

    /**
     * 0.17.4: NeoVoxy's in-place remesh (API 6, NeoVoxy 1.47.2): every loaded LOD section meshes and reports again,
     * the renderer stays. False when this NeoVoxy has no such call (the caller then asks for the full rebuild).
     */
    boolean requestSectionRemesh(String reason) {
        try {
            Class.forName(API).getMethod("requestSectionRemesh", String.class).invoke(null, reason);
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        } catch (ReflectiveOperationException | LinkageError e) {
            AtmospheraLib.LOGGER.info("Could not ask NeoVoxy to remesh its LOD sections ({}): {}", reason, e.toString());
            return false;
        }
    }

    /** NeoVoxy's shader-only rebuild when its API exists; otherwise changes apply with the next renderer reload. */
    static void requestShaderRebuildIfAvailable(String reason) {
        try {
            Class.forName(API).getMethod("requestShaderRebuild", String.class).invoke(null, reason);
        } catch (ReflectiveOperationException | LinkageError e) {
            AtmospheraLib.LOGGER.info("Atmosphera LOD features changed; reload Voxy's renderer to apply ({})", reason);
        }
    }

    private Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        switch (method.getName()) {
            case "id":
                return this.materialOnly ? "atmosphera-materials" : "atmosphera";
            case "materialBitsFor":
                return VoxyBridge.materialBitsFor((BlockState) args[0]);
            case "glslCommon":
                return this.materialOnly ? "" : VoxyHostGlsl.common(AtmosState.current());
            case "glslVertex":
                return this.materialOnly ? "" : VoxyHostGlsl.vertex();
            case "glslFragment":
                return this.materialOnly ? "" : VoxyHostGlsl.fragment();
            case "requires":
                if (this.materialOnly) return 0;
                return (VoxyBridge.needsOpaqueDepth() ? REQUIRE_OPAQUE_DEPTH : 0)
                        | (VoxyBridge.needsUnmergedFoliage() ? REQUIRE_UNMERGED_FOLIAGE : 0)
                        | (VoxyBridge.needsSectionEmitters() ? REQUIRE_SECTION_EMITTERS : 0)
                        | (VoxyBridge.needsSectionColumns() ? REQUIRE_SECTION_COLUMNS : 0)
                        | (VoxyBridge.shadesWater() ? REQUIRE_SHADES_WATER : 0);
            case "emitterWordFor":
                return this.materialOnly ? 0 : VoxyBridge.emitterWordFor((BlockState) args[0]);
            case "sectionEmitters":
                if (!this.materialOnly) {
                    VoxyBridge.sectionEmitters((int) args[0], (int) args[1], (int) args[2], (int) args[3],
                            (long[]) args[4], (int) args[5]);
                }
                return null;
            case "sectionColumns":
                if (!this.materialOnly) {
                    VoxyBridge.sectionColumns((int) args[0], (int) args[1], (int) args[2], (int) args[3],
                            (short[]) args[4], (short[]) args[5]);
                }
                return null;
            case "glslFog":
                return this.materialOnly ? "" : VoxyBridge.fogGlsl();
            case "fogData":
                if (!this.materialOnly) {
                    VoxyBridge.fogData((float[]) args[0]);
                }
                return null;
            case "beforeLodDraw":
                VoxyBridge.beforeLodDraw(args != null && args.length > 0 && Boolean.TRUE.equals(args[0]));
                return null;
            // API 5 (NeoVoxy 1.45.0); an API 4 NeoVoxy never calls these
            case "targetApi":
                return 5;
            case "animationRefreshHz":
                // 0.13.7: the text-patch proxy too. animating() is the lib's on both paths, and 0 means "every frame"
                // to NeoVoxy, so material-only used to turn the still-camera LOD image reuse off while anything animated
                return VoxyBridge.animationRefreshHz();
            case "afterLodDraw":
                if (!this.materialOnly) {
                    VoxyBridge.afterLodDraw(args != null && args.length > 0 && Boolean.TRUE.equals(args[0]));
                }
                return null;
            case "beforeComposite":
                if (!this.materialOnly) {
                    VoxyBridge.beforeComposite();
                }
                return null;
            case "afterComposite":
                if (!this.materialOnly) {
                    VoxyBridge.afterComposite();
                }
                return null;
            case "animating":
                return VoxyBridge.animating();
            case "hashCode":
                return System.identityHashCode(proxy);
            case "equals":
                return proxy == args[0];
            case "toString":
                return "AtmospheraLib LOD shader extension";
            default:
                if (method.isDefault()) {
                    return InvocationHandler.invokeDefault(proxy, method, args);
                }
                throw new UnsupportedOperationException(method.toString());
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
