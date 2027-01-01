package com.solarbiscuit.atmosphera.lib.client;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import com.solarbiscuit.atmosphera.lib.compat.AtmosCompat;
import com.solarbiscuit.atmosphera.lib.compat.PackProfiles;
import com.solarbiscuit.atmosphera.lib.debug.DebugFeatures;
import com.solarbiscuit.atmosphera.lib.debug.RatTestBridge;
import com.solarbiscuit.atmosphera.lib.debug.StatusCommand;
import com.solarbiscuit.atmosphera.lib.feature.FeatureRegistry;
import com.solarbiscuit.atmosphera.lib.gpu.FrameUniforms;
import com.solarbiscuit.atmosphera.lib.gpu.GpuResources;
import com.solarbiscuit.atmosphera.lib.gpu.GpuTimers;
import com.solarbiscuit.atmosphera.lib.gpu.PostPasses;
import com.solarbiscuit.atmosphera.lib.gpu.SceneTextures;
import com.solarbiscuit.atmosphera.lib.mesh.VertexBits;
import com.solarbiscuit.atmosphera.lib.options.OptionsPage;
import com.solarbiscuit.atmosphera.lib.shader.ShaderPatcher;
import com.solarbiscuit.atmosphera.lib.shader.ShaderSnippets;
import com.solarbiscuit.atmosphera.lib.state.AtmosState;
import com.solarbiscuit.atmosphera.lib.state.ChunkRebuilds;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraftforge.client.event.CustomizeGuiOverlayEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

/** Client-side wiring of the library. Never loaded on a dedicated server. */
public final class AtmosClient {
    /** Written on the render thread, read by mesh and worker threads (volatile since 0.18.0). */
    private static volatile long frame;
    private static long ticks;

    private AtmosClient() {
    }

    /** "Reload Atmosphera" (0.8.0): unbound by default, so it clashes with nothing. */
    public static final net.minecraft.client.KeyMapping RELOAD_KEY = new net.minecraft.client.KeyMapping(
            "key.atmospheralib.reload", com.mojang.blaze3d.platform.InputConstants.UNKNOWN.getValue(), "key.categories.atmosphera");

    /** Frame counter, advanced when the sky of a new frame has been drawn. */
    public static long frame() {
        return frame;
    }

    /**
     * 0.10.3: runs a listener on the main thread each time the client leaves a level: a dimension change, a logout, a
     * switch of world. Mods drop what they hold of that level there (the level itself, its entities, block entities,
     * chunks), so a world that was left is not kept in memory until the next one starts. A listener may run more than
     * once for one departure (a logout also unloads the level), so it must be safe to repeat. Register once, at setup.
     * 0.19.0: {@link AtmosLifecycle#onLeave} also says which dimension was left, and whether the session ends.
     */
    public static void onLeaveLevel(Runnable listener) {
        java.util.Objects.requireNonNull(listener, "listener");
        AtmosLifecycle.onLeave(listener.getClass().getName(), (dimension, disconnect) -> listener.run());
    }

    /** From the logout to the next login: a level unloaded in between is left for good. */
    private static boolean loggingOut;

    /** 0.11.4: the level the client last left, held weakly (see {@link #leaving}). */
    private static volatile java.lang.ref.WeakReference<net.minecraft.client.multiplayer.ClientLevel> left =
            new java.lang.ref.WeakReference<>(null);

    /**
     * 0.11.4 (integration test IT-7): true while {@code level} is the level the client is leaving. The leave hook runs
     * before the client drops it, and a frame or two still render with it (the disconnect screen), where features that
     * start by themselves restarted: the column field reallocated and NeoVoxy was asked for rebuilds while it shut down.
     */
    public static boolean leaving(net.minecraft.client.multiplayer.ClientLevel level) {
        return level != null && level == left.get();
    }

    /** 0.18.0 (CORE-004, CORE-023): {@code level} is the one being left. */
    private static void leaveLevel(net.minecraft.client.multiplayer.ClientLevel level, boolean disconnect) {
        left = new java.lang.ref.WeakReference<>(level);
        // 0.11.1: the lib's own per-world state. The column field kept the level, its arrays, a native buffer and its
        // texture until the next world rendered; the synced weather of a dimension nobody publishes for any more
        // stayed in use on the way back (the server sends the new dimension's state after this, when it has one).
        // 0.18.0: only that dimension's; a logout clears them all.
        if (level != null) {
            com.solarbiscuit.atmosphera.lib.world.Weather.dropSynced(level.dimension());
        }
        letGo(level == null ? null : level.dimension(), disconnect);
        // 0.24.4: a level unloaded after the logout is drawn again until the world has been saved (see worldGone)
        lastLeft = level == null ? null : level.dimension();
        letGoAgain = disconnect;
    }

    /** 0.24.4: what was left at the logout has to be let go once more, when its last frame has been drawn. */
    private static boolean letGoAgain;
    private static net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> lastLeft;

    /**
     * 0.24.4: the first frame after a logout that has no level. In a single-player world Minecraft sends the logout and the
     * unload first, then draws that world until its server has stopped, and only then drops it. Whatever keeps the level it
     * last worked with (the wind's cache, a mod's "has the level changed?") had it back by then, and the whole world
     * stayed in memory at the title screen.
     */
    private static void worldGone() {
        if (letGoAgain && !stopped && net.minecraft.client.Minecraft.getInstance().level == null) {
            letGoAgain = false;
            letGo(lastLeft, true);
        }
    }

    /** Everything held of a level: the library's own, then what the mods registered. Safe to repeat. */
    private static void letGo(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension, boolean disconnect) {
        CameraFluid.clear();
        com.solarbiscuit.atmosphera.lib.wind.ClientClock.leaveLevel();
        // 0.17.10: the sandstorm at the camera belongs to the level left behind.
        com.solarbiscuit.atmosphera.lib.world.SandSignal.clear();
        com.solarbiscuit.atmosphera.lib.world.SnowSignal.clear(); // 0.19.3
        // 0.17.0: the wind's per-frame cache held the level until the next world rendered.
        com.solarbiscuit.atmosphera.lib.wind.Wind.leaveLevel();
        // At shutdown the library has freed the texture already; the delete is then skipped quietly.
        com.solarbiscuit.atmosphera.lib.world.ColumnField.release();
        // 0.17.4: the sections that hold water are those of the next level's builds.
        com.solarbiscuit.atmosphera.lib.mesh.FluidSections.clear();
        AtmosLifecycle.left(dimension, disconnect);
    }

    public static void init(IEventBus modBus) {
        LibConfig.init();
        modBus.addListener(AtmosClient::setup);
        modBus.addListener(AtmosClient::reloadListeners);
        modBus.addListener(RatTestBridge::send); // 0.20.1
        modBus.addListener((net.minecraftforge.client.event.RegisterKeyMappingsEvent e) -> e.register(RELOAD_KEY));
        MinecraftForge.EVENT_BUS.addListener(AtmosClient::clientTick);
        // Before anything of the frame reads the world clock (uniforms, wind for particles).
        MinecraftForge.EVENT_BUS.addListener((TickEvent.RenderTickEvent e) -> {
            if (e.phase == TickEvent.Phase.START) {
                worldGone();
                compileEarly();
                com.solarbiscuit.atmosphera.lib.wind.ClientClock.update(net.minecraft.client.Minecraft.getInstance());
                ChunkRebuilds.frameStarts(); // 0.23.7: chunk rebuilds asked since the last frame, as one
                // 0.11.4: LOD rebuilds asked during the last frame go to NeoVoxy as one.
                com.solarbiscuit.atmosphera.lib.compat.voxy.VoxyBridge.flushRendererRebuild();
            }
        });
        // AFTER_SKY at high priority (0.7.2): the frame starts and the SKY stage runs before other mods' AFTER_SKY work
        // (Atmospherics copies the sky there for its horizon fade, so it copies the sky drawn here).
        MinecraftForge.EVENT_BUS.addListener(net.minecraftforge.eventbus.api.EventPriority.HIGH, false,
                RenderLevelStageEvent.class, AtmosClient::skyStage);
        MinecraftForge.EVENT_BUS.addListener(AtmosClient::renderStage);
        MinecraftForge.EVENT_BUS.addListener((RegisterClientCommandsEvent e) -> StatusCommand.register(e.getDispatcher()));
        MinecraftForge.EVENT_BUS.addListener(AtmosClient::debugText);
        if (DevFlags.CAMERA_SWEEP != null) {
            MinecraftForge.EVENT_BUS.addListener(StatusCommand::sweep);
        }
        MinecraftForge.EVENT_BUS.addListener(AtmosClient::shutdown);
        // Column field (0.5.0): client chunks and logins (block-state ids are reassigned per server).
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.level.ChunkEvent.Load e) -> {
            if (e.getLevel().isClientSide() && e.getChunk() instanceof net.minecraft.world.level.chunk.LevelChunk chunk) {
                com.solarbiscuit.atmosphera.lib.world.ColumnField.onChunkLoad(chunk);
            }
        });
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.level.ChunkEvent.Unload e) -> {
            if (e.getLevel().isClientSide() && e.getChunk() instanceof net.minecraft.world.level.chunk.LevelChunk chunk) {
                com.solarbiscuit.atmosphera.lib.world.ColumnField.onChunkUnload(chunk);
            }
        });
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingIn e) -> {
            loggingOut = false;
            letGoAgain = false;
            // 0.18.0 (CORE-023): also when the last session ended without a logout. The server's messages come after this.
            com.solarbiscuit.atmosphera.lib.world.Weather.clearSynced();
            com.solarbiscuit.atmosphera.lib.net.ServerSettings.clear();
            com.solarbiscuit.atmosphera.lib.world.CasterTable.reset();
            com.solarbiscuit.atmosphera.lib.world.CanopyBlocks.reset();
        });
        // 0.23.7: LOWEST, once every mod has its tables for this session.
        MinecraftForge.EVENT_BUS.addListener(net.minecraftforge.eventbus.api.EventPriority.LOWEST, false,
                net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingIn.class, e -> ChunkRebuilds.loggedIn());
        // 0.17.8: the canopy kinds read the leaves and logs tags, which the server sends after the login.
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.TagsUpdatedEvent e) -> {
            if (e.getUpdateCause() == net.minecraftforge.event.TagsUpdatedEvent.UpdateCause.CLIENT_PACKET_RECEIVED) {
                com.solarbiscuit.atmosphera.lib.world.CanopyBlocks.reset();
            }
        });
        // 0.9.0: what a server sent (its weather, its mods' settings) ends with the session.
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingOut e) -> {
            com.solarbiscuit.atmosphera.lib.world.Weather.clearSynced();
            com.solarbiscuit.atmosphera.lib.net.ServerSettings.clear();
            loggingOut = true;
            leaveLevel(net.minecraft.client.Minecraft.getInstance().level, true);
        });
        // 0.10.3: the client leaves a level (dimension change, logout, world switch).
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.level.LevelEvent.Unload e) -> {
            // 0.19.0: only the level the player is in. Another mod may keep client levels of its own (a preview, a view into
            // another dimension); closing one of those ended the weather, the fields and the effects of the world played in.
            if (e.getLevel() instanceof net.minecraft.client.multiplayer.ClientLevel level
                    && (level == net.minecraft.client.Minecraft.getInstance().level || leaving(level))) {
                leaveLevel(level, loggingOut);
                // 0.16.0: what every mod still holds once the level is let go.
                com.solarbiscuit.atmosphera.lib.gpu.MemoryReport.worldLeft(level.dimension().location().toString());
            }
        });
        if (AtmosCompat.hasSodiumPort()) {
            OptionsPage.register();
        } else {
            AtmospheraLib.LOGGER.warn("No Xenon/Embeddium found: Atmosphera terrain features stay off.");
            // 0.10.0: without Embeddium's pages, vanilla Video Settings gets a button to the library's settings screen.
            MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.client.event.ScreenEvent.Init.Post e) -> {
                if (e.getScreen() instanceof net.minecraft.client.gui.screens.VideoSettingsScreen screen) {
                    e.addListener(net.minecraft.client.gui.components.Button.builder(
                                    net.minecraft.network.chat.Component.translatableWithFallback("atmosphera.options.button",
                                            "Atmosphera..."),
                                    b -> net.minecraft.client.Minecraft.getInstance().setScreen(
                                            com.solarbiscuit.atmosphera.lib.options.AtmosSettingsScreen.open(screen, null)))
                            .bounds(screen.width - 106, 6, 100, 20).build());
                }
            });
        }
        AtmosState.addListener((state, tier) -> {
            try {
                GpuTimers.setEnabled(RatTestBridge.timers(LibConfig.gpuTimers.get()));
                com.solarbiscuit.atmosphera.lib.gpu.PerfCounters.setEnabled(LibConfig.perfCounters.get());
                ShaderPatcher.setDumpShaders(RatTestBridge.dump(LibConfig.dumpShaders.get()));
            } catch (IllegalStateException notLoaded) {
                // 0.18.0 (CORE-021): a refresh before the configs are read; the load refreshes again
            }
        });
    }

    private static void setup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            // Every Atmosphera mod has been constructed by now: late registrations, then the layout is fixed.
            com.solarbiscuit.atmosphera.lib.world.ColumnFieldShader.registerLate();
            com.solarbiscuit.atmosphera.lib.world.SkyView.registerLate();
            com.solarbiscuit.atmosphera.lib.world.CloudShadowShader.registerLate();
            DebugFeatures.registerLate();
            FeatureRegistry.freeze();
            VertexBits.freeze();
            ShaderSnippets.freeze();
            FrameUniforms.freeze();
            // 0.17.0: read here, on the render thread, so a mod's worker thread never has to be answered with the fallback.
            FrameUniforms.binding();
            PostPasses.freeze();
            com.solarbiscuit.atmosphera.lib.gpu.TerrainSamplers.freeze();
            AtmosState.refreshNow();
            com.solarbiscuit.atmosphera.lib.compat.voxy.VoxyBridge.init();
            com.solarbiscuit.atmosphera.lib.compat.dh.DhBridge.init();
            AtmospheraLib.LOGGER.info("AtmospheraLib ready: {} features, {} vertex-bit fields, {} snippets.",
                    FeatureRegistry.all().size(), VertexBits.fields().size(), ShaderSnippets.count());
        });
    }

    private static void reloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) manager -> {
            PackProfiles.reload(manager);
            com.solarbiscuit.atmosphera.lib.options.Profiles.reload(manager);
            com.solarbiscuit.atmosphera.lib.options.AtmosConfig.holdLock();
            AtmosState.requestRefresh();
        });
    }

    private static void clientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            AtmosState.tick(ticks++);
            StatusCommand.tick();
            if (ticks % 200 == 0) { // every ten seconds
                net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                if (mc.level != null && mc.player != null) {
                    com.solarbiscuit.atmosphera.lib.mesh.FluidSections.prune(mc.player.chunkPosition().x,
                            mc.player.chunkPosition().z, mc.options.renderDistance().get());
                }
            }
            boolean reload = false;
            while (RELOAD_KEY.consumeClick()) {
                reload = true; // 0.18.0 (CORE-022): one reload, however often the key was pressed
            }
            if (reload) {
                // 0.8.0: the "Reload Atmosphera" key: settings and shaders, with the summary in chat.
                com.solarbiscuit.atmosphera.lib.options.AtmosReload.Summary summary =
                        com.solarbiscuit.atmosphera.lib.options.AtmosReload.reload(true);
                net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                if (mc.player != null) {
                    mc.player.displayClientMessage(net.minecraft.network.chat.Component.literal(summary.line())
                            .withStyle(net.minecraft.ChatFormatting.AQUA), false);
                }
            }
            if (DevFlags.SHOT_FILE) {
                shotRequest();
            }
            if (DevFlags.HIDE_GUI) {
                net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                if (mc.level != null) {
                    mc.options.hideGui = true;
                }
            }
        }
    }

    /** {@link DevFlags#SHOT_FILE}: a screenshot per request file, without needing keyboard focus. */
    private static void shotRequest() {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        java.nio.file.Path request = mc.gameDirectory.toPath().resolve("atmos_shot.request");
        try {
            if (java.nio.file.Files.deleteIfExists(request)) {
                net.minecraft.client.Screenshot.grab(mc.gameDirectory, mc.getMainRenderTarget(),
                        message -> com.solarbiscuit.atmosphera.lib.AtmospheraLib.LOGGER.info("Test screenshot: {}", message.getString()));
            }
        } catch (java.io.IOException e) {
            com.solarbiscuit.atmosphera.lib.AtmospheraLib.LOGGER.warn("Test screenshot request failed: {}", e.toString());
        }
    }

    /**
     * 0.15.0: true once the shutdown clean-up ran. Minecraft keeps drawing frames while it saves the world after that; the
     * post passes, scene copies and feature textures stay off then, as their GL objects are gone (each frame logged
     * GL errors). Any thread.
     */
    public static boolean stopped() {
        return stopped;
    }

    private static volatile boolean stopped;

    private static void skyStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_SKY || stopped) {
            return;
        }
        // 0.19.0: the frame's block may be written before the first terrain pass (LODs, sky passes); it had the last frame's
        FrameUniforms.setProjection(event.getProjectionMatrix());
        startFrame();
        runPosts(PostPasses.Stage.SKY, event);
    }

    /** The frame's start, at AFTER_SKY (moved from renderStage in 0.7.2; same order of work). */
    private static void startFrame() {
        frame++;
        com.solarbiscuit.atmosphera.lib.options.AtmosOption.invalidateAll();
        com.solarbiscuit.atmosphera.lib.wind.Wind.newFrame();
        GpuTimers.newFrame();
        com.solarbiscuit.atmosphera.lib.gpu.PerfCounters.newFrame();
        com.solarbiscuit.atmosphera.lib.gpu.AtmosGl.newFrame();
        com.solarbiscuit.atmosphera.lib.gpu.TerrainSamplers.resolve();
        com.solarbiscuit.atmosphera.lib.world.ColumnField.frame(frame);
        // 0.12.1: the shared LOD terrain field follows the camera here (before the frame block reads its slot)
        com.solarbiscuit.atmosphera.lib.world.LodTerrain.frame();
        if (com.solarbiscuit.atmosphera.lib.compat.voxy.VoxyBridge.isActive()) {
            //Voxy draws its LODs with the AtmosFrame block too, also in frames where no Xenon program was patched
            FrameUniforms.update(frame);
        }
    }

    /** 0.24.6: one program a frame, on the title screen and the menus before a world. */
    private static void compileEarly() {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (!stopped && mc.level == null && mc.getOverlay() == null && mc.screen != null) {
            com.solarbiscuit.atmosphera.lib.gpu.PostProgram.compileEarly();
        }
    }

    private static void renderStage(RenderLevelStageEvent event) {
        if (stopped) {
            return;
        }
        RenderLevelStageEvent.Stage stage = event.getStage();
        // AFTER_SKY (the frame's start and the SKY stage) is handled by skyStage, at high priority.
        if (stage == RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            runPosts(PostPasses.Stage.AFTER_TRANSLUCENT, event);
        } else if (stage == RenderLevelStageEvent.Stage.AFTER_PARTICLES) {
            runPosts(PostPasses.Stage.CLOUDS, event);
        } else if (stage == RenderLevelStageEvent.Stage.AFTER_WEATHER) {
            // The world matrices for the FINAL stage, after the hand (0.6.4): copied, no allocation.
            FINAL_PROJECTION.set(event.getProjectionMatrix());
            FINAL_VIEW.set(event.getPoseStack().last().pose());
            finalCamera = event.getCamera().getPosition();
            finalPartial = event.getPartialTick();
            finalFrame = frame;
            runPosts(PostPasses.Stage.AFTER_WEATHER, event);
        }
    }

    private static final org.joml.Matrix4f FINAL_PROJECTION = new org.joml.Matrix4f();
    private static final org.joml.Matrix4f FINAL_VIEW = new org.joml.Matrix4f();
    private static net.minecraft.world.phys.Vec3 finalCamera;
    private static float finalPartial;
    private static long finalFrame = -1;

    /**
     * The {@link PostPasses.Stage#FINAL} stage (0.6.4), from the end of {@code GameRenderer.renderLevel}: the hand is
     * drawn, vanilla's post effects and the GUI are not. Only in frames whose AFTER_WEATHER stage ran.
     */
    public static void runFinal() {
        PostPasses.Stage stage = PostPasses.Stage.FINAL;
        if (!stopped && finalFrame == frame && finalCamera != null && PostPasses.count() > 0 && PostPasses.anyActive(stage)) {
            finalFrame = -1; // 0.18.0: once per frame
            PostPasses.Context context = POST_CONTEXTS[stage.ordinal()].set(FINAL_PROJECTION, FINAL_VIEW, finalPartial,
                    finalCamera);
            PostPasses.run(stage, context);
        }
    }

    /** One reused context per stage (0.3.22: no matrices allocated per frame). */
    private static final PostPasses.Context[] POST_CONTEXTS = new PostPasses.Context[PostPasses.Stage.values().length];

    static {
        for (int i = 0; i < POST_CONTEXTS.length; i++) {
            POST_CONTEXTS[i] = new PostPasses.Context();
        }
    }

    private static void runPosts(PostPasses.Stage stage, RenderLevelStageEvent event) {
        if (PostPasses.count() > 0 && PostPasses.anyActive(stage)) {
            PostPasses.Context context = POST_CONTEXTS[stage.ordinal()].set(event.getPoseStack(),
                    event.getProjectionMatrix(), event.getPartialTick(), event.getCamera().getPosition());
            PostPasses.run(stage, context);
        }
    }

    /**
     * The {@link PostPasses.Stage#BEFORE_TRANSLUCENT} stage, from the start of Xenon's translucent terrain pass right
     * after the scene copies (0.4.0).
     */
    public static void runBeforeTranslucent(org.joml.Matrix4fc projection, org.joml.Matrix4fc modelView) {
        PostPasses.Stage stage = PostPasses.Stage.BEFORE_TRANSLUCENT;
        if (!stopped && PostPasses.count() > 0 && PostPasses.anyActive(stage)) {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            PostPasses.Context context = POST_CONTEXTS[stage.ordinal()].set(projection, modelView, mc.getFrameTime(),
                    mc.gameRenderer.getMainCamera().getPosition());
            PostPasses.run(stage, context);
        }
    }

    private static void debugText(CustomizeGuiOverlayEvent.DebugText event) {
        if (LibConfig.debugLine == null || !LibConfig.debugLine.get() || FeatureRegistry.all().isEmpty()) {
            return;
        }
        AtmosState state = AtmosState.current();
        String pack = state.env() != null && state.env().pack().active() ? ", shaderpack on" : "";
        event.getRight().add("Atmosphera: " + state.activeCount() + "/" + FeatureRegistry.all().size() + " features" + pack);
    }

    private static void shutdown(GameShuttingDownEvent event) {
        stopped = true; // nothing draws from here on
        // 0.19.0: in this order, each on its own (one that failed kept everything after it from being freed): what may still
        // use the library first, what others use last
        AtmosLifecycle.shutdown();
        AtmosLifecycle.attempt("closing the distant terrain", com.solarbiscuit.atmosphera.lib.world.LodTerrain::shutdown);
        AtmosLifecycle.attempt("freeing the column field", com.solarbiscuit.atmosphera.lib.world.ColumnField::release);
        AtmosLifecycle.attempt("freeing the scene copies", SceneTextures::deleteAll);
        AtmosLifecycle.attempt("freeing shared GL objects", com.solarbiscuit.atmosphera.lib.gpu.RenderTargets::deleteShared);
        AtmosLifecycle.attempt("freeing the vertex array", com.solarbiscuit.atmosphera.lib.gpu.GlslPrograms::deleteShared);
        AtmosLifecycle.attempt("freeing the frame block", FrameUniforms::delete);
        AtmosLifecycle.attempt("freeing GPU timers", GpuTimers::deleteAll);
        AtmosLifecycle.attempt("closing the counters", com.solarbiscuit.atmosphera.lib.gpu.PerfCounters::deleteAll);
        AtmosLifecycle.attempt("clearing the GLSL guard", com.solarbiscuit.atmosphera.lib.gpu.GlslVersion::disarm);
        AtmosLifecycle.attempt("the memory report", com.solarbiscuit.atmosphera.lib.gpu.MemoryReport::shutdown);
        AtmosLifecycle.attempt("freeing the rest", GpuResources::deleteAll);
    }
}
