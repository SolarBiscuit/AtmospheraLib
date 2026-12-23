package com.solarbiscuit.atmosphera.lib.compat.dh;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import com.solarbiscuit.atmosphera.lib.client.LibConfig;
import com.solarbiscuit.atmosphera.lib.compat.AtmosCompat;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Distant Horizons for the Atmosphera mods (0.7.0 depth; 0.12.0 events, fog and the surface pass). DH draws its LODs
 * into a color and a depth texture of its own, with its own projection (other near and far planes), then composites
 * them into the frame. Everything is reached by reflection, except the listeners ({@link DhRenderListener},
 * {@link DhEventListeners}), which are compiled against stand-ins of DH API classes ({@code src/stubs}) and loaded
 * only when DH is installed.
 * <ul>
 *   <li><b>Depth</b> for post passes that must stop at distant terrain (Atmosphera haze, Lumis shafts):
 *       {@link #depthTexture}, {@link #GLSL}. Frame slot {@code atmos_Dh}: x near plane, y far plane (blocks), z 1
 *       while DH drew LODs this frame or the last one.</li>
 *   <li><b>Textures</b> (0.12.0): the ids are re-read when DH recreates its textures
 *       ({@code DhApiColorDepthTextureCreatedEvent}) or unloads a level, not polled every 60 frames (still the
 *       fallback when the event cannot be bound).</li>
 *   <li><b>Fog</b> (0.12.0): while a {@link com.solarbiscuit.atmosphera.lib.compat.lod.LodFogChain} provider owns the
 *       LOD fog (Atmosphera's haze), DH's own fog is canceled ({@code DhApiBeforeFogRenderEvent}), so the LODs are not
 *       fogged twice.</li>
 *   <li><b>Surface pass</b> (0.12.0): {@link DhSurfacePass} runs on {@code DhApiBeforeApplyShaderRenderEvent}, after
 *       DH drew and fogged its LODs and before it composites them.</li>
 * </ul>
 * Checked against the DH 3.2.0 API (API major version 7). Off with {@code dh_support = OFF}.
 */
public final class DhBridge {
    public enum Mode { AUTO, OFF }

    private static boolean initialized;
    private static boolean available;
    private static Object renderProxy;
    private static Method depthTextureMethod;
    private static Method colorTextureMethod;
    private static Field resultSuccess;
    private static Field resultPayload;
    private static int depthTexture;
    private static int colorTexture;
    private static int refreshCountdown;
    private static int lastWidth;
    private static int lastHeight;
    /** 0.12.0: true while the texture-created event is bound (no periodic re-read needed). */
    private static boolean texturesByEvent;
    private static volatile boolean texturesDirty = true;
    private static String status = "not installed";
    private static final List<String> BOUND = new ArrayList<>();

    static volatile float near;
    static volatile float far;
    /** 0.11.1: far in the past without overflow ({@code frame - Long.MIN_VALUE} wrapped negative: "rendering"). */
    static volatile long lastRenderFrame = -1_000_000L;
    /** 0.12.0: fog cancels counted for the status line. */
    static volatile long fogCancels;
    /** 0.13.0: DH's client level wrapper of the last frame it drew (an {@code IDhApiLevelWrapper}). */
    static volatile Object levelWrapper;
    private static volatile Object terrainRepo;
    private static volatile boolean terrainRepoLooked;
    private static volatile Field terrainRepoField;
    /** 0.18.0 (COMPAT-012/013): when what DH has not set up yet is asked for again. */
    private static volatile long terrainRepoRetry = System.nanoTime();
    private static long textureRetry = System.nanoTime();
    private static final long RETRY_NS = 500_000_000L;

    private DhBridge() {
    }

    /** Client setup: binds the listeners when DH is installed. Safe to call more than once. */
    public static synchronized void init() {
        if (initialized) {
            return;
        }
        initialized = true;
        if (!AtmosCompat.isLoaded("distanthorizons")) {
            return;
        }
        if (LibConfig.dhSupport != null && LibConfig.dhSupport.get() == Mode.OFF) {
            status = "off (dh_support = OFF)";
            return;
        }
        try {
            Class<?> api = Class.forName("com.seibel.distanthorizons.api.DhApi");
            int major = (int) api.getMethod("getApiMajorVersion").invoke(null);
            Object events = api.getField("events").get(null);
            Method bind = null;
            for (Method m : events.getClass().getMethods()) {
                if (m.getName().equals("bind") && m.getParameterCount() == 2) {
                    bind = m;
                    break;
                }
            }
            if (bind == null) {
                throw new NoSuchMethodException("IDhApiEventInjector.bind");
            }
            String abstractEvents = "com.seibel.distanthorizons.api.methods.events.abstractEvents.";
            // The render listener is required; the 0.12.0 ones are optional (an older DH may lack one).
            bind.invoke(events, Class.forName(abstractEvents + "DhApiBeforeRenderEvent"), new DhRenderListener());
            BOUND.add("render");
            available = true;
            if (tryBind(bind, events, abstractEvents + "DhApiColorDepthTextureCreatedEvent",
                    "textures", DhEventListeners::textures)) {
                texturesByEvent = true;
            }
            tryBind(bind, events, abstractEvents + "DhApiLevelUnloadEvent", "level unload", DhEventListeners::levelUnload);
            tryBind(bind, events, abstractEvents + "DhApiBeforeFogRenderEvent", "fog", DhEventListeners::fog);
            tryBind(bind, events, abstractEvents + "DhApiBeforeApplyShaderRenderEvent", "surface pass",
                    DhEventListeners::surface);
            bindTerrainProgram(api);
            if (BOUND.contains("surface pass")) {
                net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(DhSurfacePass::captureMatrices);
                com.solarbiscuit.atmosphera.lib.options.AtmosReload.register("atmospheralib:dh_surface", DhSurfacePass::release);
            }
            status = "API " + major + ", events: " + String.join(", ", BOUND);
            AtmospheraLib.LOGGER.info("[Atmosphera] Distant Horizons API {}: bound {}", major, String.join(", ", BOUND));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            status = "API not usable: " + e;
            AtmospheraLib.LOGGER.warn("[Atmosphera] Distant Horizons is installed but its API could not be used ({}); "
                    + "haze and shafts will not stop at DH terrain", e.toString());
        }
    }

    /**
     * 0.13.0: binds {@link DhTerrainProgram} as DH's terrain shader-program override ({@code DhApi.overrides}). Always
     * bound when DH is there; it decides each frame whether DH draws with it. An older DH without the override API
     * keeps its own program.
     */
    private static void bindTerrainProgram(Class<?> api) {
        try {
            Object overrides = api.getField("overrides").get(null);
            Method bind = null;
            for (Method m : overrides.getClass().getMethods()) {
                if (m.getName().equals("bind") && m.getParameterCount() == 2) {
                    bind = m;
                    break;
                }
            }
            if (bind == null) {
                throw new NoSuchMethodException("IOverrideInjector.bind");
            }
            Class<?> program = Class.forName("com.seibel.distanthorizons.api.interfaces.override.rendering.IDhApiShaderProgram");
            bind.invoke(overrides, program, DhTerrainProgram.create());
            BOUND.add("terrain program");
            if (!com.solarbiscuit.atmosphera.lib.compat.voxy.VoxyBridge.isActive()) {
                com.solarbiscuit.atmosphera.lib.gpu.FrameUniforms.setLodSource(DhTerrainProgram::writeLod);
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            AtmospheraLib.LOGGER.info("[Atmosphera] Distant Horizons terrain program not bound ({}); DH LODs keep DH's look",
                    e.toString());
        }
    }

    private static boolean tryBind(Method bind, Object events, String eventClass, String name,
                                   java.util.function.Supplier<Object> listener) {
        try {
            bind.invoke(events, Class.forName(eventClass), listener.get());
            BOUND.add(name);
            return true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            AtmospheraLib.LOGGER.info("[Atmosphera] Distant Horizons event {} not bound ({})", name, e.toString());
            return false;
        }
    }

    /** Whether DH drew LODs in this frame or the one before (render thread). */
    public static boolean rendering(long frame) {
        return available && frame - lastRenderFrame <= 1;
    }

    /**
     * DH's depth texture (window depth, 1 = no LOD), or 0 while DH does not render. Render thread.
     */
    public static int depthTexture(long frame) {
        if (!rendering(frame)) {
            return 0;
        }
        refreshTextures();
        return depthTexture;
    }

    /** 0.12.0: DH's LOD color texture (before DH composites it), or 0 while DH does not render. Render thread. */
    public static int colorTexture(long frame) {
        if (!rendering(frame)) {
            return 0;
        }
        refreshTextures();
        return colorTexture;
    }

    /** The name until 0.19.0; use {@link #colorTexture}. Goes with the family-wide spelling pass. */
    @Deprecated
    public static int colourTexture(long frame) {
        return colorTexture(frame);
    }

    private static void refreshTextures() {
        var target = net.minecraft.client.Minecraft.getInstance().getMainRenderTarget();
        if (target.width != lastWidth || target.height != lastHeight) {
            lastWidth = target.width;
            lastHeight = target.height;
            texturesDirty = true; // DH recreates its textures on resize, often with new ids
        }
        if (!texturesByEvent && --refreshCountdown <= 0) {
            refreshCountdown = 60;
            texturesDirty = true;
        }
        long now = System.nanoTime();
        if (texturesDirty || depthTexture == 0 && now - textureRetry >= 0) {
            texturesDirty = false;
            textureRetry = now + RETRY_NS;
            depthTexture = queryTexture(true);
            colorTexture = available ? queryTexture(false) : 0;
        }
    }

    /** Forces the texture ids to be re-read next frame (resize, DH's texture event, level unload). */
    public static void invalidate() {
        texturesDirty = true;
        refreshCountdown = 0;
    }

    /** Level unload (DH's event): forget the frame state too. */
    static void levelUnloaded() {
        invalidate();
        levelWrapper = null;
        depthTexture = 0;
        colorTexture = 0;
        lastRenderFrame = -1_000_000L;
        DhSurfacePass.forget();
    }

    private static int queryTexture(boolean depth) {
        try {
            if (renderProxy == null) {
                Class<?> delayed = Class.forName("com.seibel.distanthorizons.api.DhApi$Delayed");
                renderProxy = delayed.getField("renderProxy").get(null);
                if (renderProxy == null) {
                    return 0;
                }
                Class<?> proxy = Class.forName("com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderProxy");
                depthTextureMethod = proxy.getMethod("getDhDepthTextureId");
                try {
                    colorTextureMethod = proxy.getMethod("getDhColorTextureId");
                } catch (NoSuchMethodException e) {
                    colorTextureMethod = null;
                }
            }
            Method method = depth ? depthTextureMethod : colorTextureMethod;
            if (method == null) {
                return 0;
            }
            Object result = method.invoke(renderProxy);
            if (result == null) {
                return 0;
            }
            if (resultSuccess == null || resultPayload == null) {
                resultPayload = result.getClass().getField("payload");
                resultSuccess = result.getClass().getField("success");
            }
            if (!resultSuccess.getBoolean(result)) {
                return 0;
            }
            Object payload = resultPayload.get(result);
            return payload instanceof Integer id ? id : 0;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            if (!depth) {
                // 0.18.0: only the surface pass needs the color; the depth keeps haze and shafts right
                AtmospheraLib.LOGGER.info("[Atmosphera] Distant Horizons color texture not readable ({}); no surface pass", e.toString());
                colorTextureMethod = null;
            } else if (available) {
                available = false;
                status = "textures not readable: " + e;
                AtmospheraLib.LOGGER.warn("[Atmosphera] Distant Horizons textures not readable ({}); DH support off", e.toString());
            }
            return 0;
        }
    }

    /** atmos_Dh: x near, y far, z rendering, w 0. */
    public static void writeSlot(float[] out, long frame) {
        if (!rendering(frame)) {
            return;
        }
        out[0] = near;
        out[1] = far;
        out[2] = 1f;
    }

    /** 0.13.0: DH's client level wrapper of the last frame it drew, or null. */
    static Object levelWrapper() {
        return available ? levelWrapper : null;
    }

    /**
     * 0.13.0: DH's terrain repository ({@code DhApi.Delayed.terrainRepo}), or null without DH or before DH set it up.
     * Typed by the caller ({@link DhTerrainFeed}), so this class stays loadable without DH.
     */
    @SuppressWarnings("unchecked")
    static <T> T terrainRepo() {
        if (!available) {
            return null;
        }
        Object repo = terrainRepo;
        if (repo == null) {
            long now = System.nanoTime();
            if (terrainRepoLooked || now - terrainRepoRetry < 0) {
                return null;
            }
            terrainRepoRetry = now + RETRY_NS;
            try {
                Field field = terrainRepoField;
                if (field == null) {
                    field = Class.forName("com.seibel.distanthorizons.api.DhApi$Delayed").getField("terrainRepo");
                    terrainRepoField = field;
                }
                repo = field.get(null);
                terrainRepo = repo;
            } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
                if (!terrainRepoLooked) {
                    terrainRepoLooked = true;
                    AtmospheraLib.LOGGER.info("[Atmosphera] Distant Horizons terrain repository not reachable ({})", e.toString());
                }
                return null;
            }
        }
        return (T) repo;
    }

    /** DH's near and far clip planes of the last frame it drew (blocks). */
    public static float nearPlane() {
        return near;
    }

    public static float farPlane() {
        return far;
    }

    /** One line for {@code /atmosphera status}. */
    public static String status() {
        if (!available) {
            return status;
        }
        return status + (fogCancels > 0 ? " | DH fog replaced" : "")
                + (BOUND.contains("terrain program") ? " | LOD shading: " + DhTerrainProgram.status() : "")
                + " | " + DhSurfacePass.describe();
    }

    /**
     * Post-program GLSL: {@code atmos_dhDistance(uv)} is the view distance (blocks, along the view axis) to DH's LOD
     * terrain at this screen uv, or 1e9 where there is none or DH is not rendering. Safe to include twice.
     */
    public static final String GLSL = """
            #ifndef ATMOS_DH_DECL
            #define ATMOS_DH_DECL
            uniform sampler2D atmos_DhDepth;
            float atmos_dhDistance(vec2 atmosUv) {
                if (atmos_Dh.z < 0.5) {
                    return 1e9;
                }
                float atmosD = texture(atmos_DhDepth, atmosUv).r;
                if (atmosD >= 1.0) {
                    return 1e9;
                }
                float atmosN = atmos_Dh.x;
                float atmosF = atmos_Dh.y;
                float atmosNdc = atmosD * 2.0 - 1.0;
                return 2.0 * atmosN * atmosF / max(atmosF + atmosN - atmosNdc * (atmosF - atmosN), 1e-6);
            }
            #endif
            """;
}
