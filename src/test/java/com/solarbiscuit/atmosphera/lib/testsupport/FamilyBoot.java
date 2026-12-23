package com.solarbiscuit.atmosphera.lib.testsupport;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.toml.TomlFormat;
import com.solarbiscuit.atmosphera.lib.feature.FeatureRegistry;
import com.solarbiscuit.atmosphera.lib.gpu.FrameUniforms;
import com.solarbiscuit.atmosphera.lib.mesh.VertexBits;
import com.solarbiscuit.atmosphera.lib.options.AtmosConfig;
import com.solarbiscuit.atmosphera.lib.shader.ShaderSnippets;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModContainer;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.javafmlmod.FMLModContainer;
import net.minecraftforge.fml.loading.FMLLoader;
import net.minecraftforge.fml.loading.FMLPaths;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Runs the whole family's registration code once per test JVM, the way {@code tools/common/voxy-glsl-check/AtmosDump.java}
 * does (same stand-in FML context, same no-op event buses): every {@code @Mod} class under
 * {@code <family root>/<mod>/src/main/java} is constructed as Forge would, AtmospheraLib first, with
 * {@code FMLEnvironment.dist = CLIENT}. Then the late registrations and freezes of {@code AtmosClient.setup} run (all
 * but the GL ones: {@code FrameUniforms.binding()} and {@code TerrainSamplers.freeze()}, see {@link FakeGl}), and every
 * client config gets its default values in memory, so options and feature switches can be read.
 * <p>
 * No game, no window, no GL context. The family root comes from the {@code atmos.test.root} system property (set by
 * AtmospheraLib's {@code test} task), else the parent of the working directory.
 */
public final class FamilyBoot {
    /** The six mods of the family, by mod id (docs/Testing/mctest.toml {@code ids}). */
    public static final List<String> MOD_IDS = List.of("atmospheralib", "atmosphera", "gale", "lumis", "stratos", "torrente");

    private static final Pattern MOD_CLASS = Pattern.compile("(?s)package\\s+([\\w.]+)\\s*;.*?@Mod\\s*\\(.*?(?:public\\s+)?(?:final\\s+)?class\\s+(\\w+)");
    private static final Pattern MOD_ID = Pattern.compile("@Mod\\(\\s*(?:value\\s*=\\s*)?(?:\"([^\"]+)\"|([\\w.]+))");

    /** One constructed mod: its id, {@code @Mod} class name and source folder. */
    public record ModEntry(String modId, String className, Path folder) {
    }

    private static List<ModEntry> mods;
    private static Throwable failure;

    private FamilyBoot() {
    }

    /** What {@link #withRegistries} runs. */
    public interface Body {
        void run() throws Exception;
    }

    /**
     * Runs {@code body}, which initializes classes that need the registries. They refuse to load before Bootstrap, which
     * needs Forge's launch handler; raising its flag is enough. It goes back, so that a later test touching a registry still
     * fails (T-LIB-005).
     */
    public static void withRegistries(Body body) throws Exception {
        Field flag = net.minecraft.server.Bootstrap.class.getDeclaredField("isBootstrapped");
        flag.setAccessible(true);
        boolean before = flag.getBoolean(null);
        flag.setBoolean(null, true);
        try {
            Class.forName("net.minecraft.core.registries.BuiltInRegistries"); // before Registries, which reads it
            body.run();
        } finally {
            flag.setBoolean(null, before);
        }
    }

    /** Constructs the family once (later calls return the same list, or rethrow the first failure). */
    public static synchronized List<ModEntry> boot() {
        if (failure != null) {
            throw new IllegalStateException("family boot failed earlier in this JVM", failure);
        }
        if (mods == null) {
            try {
                mods = run();
            } catch (Throwable t) {
                failure = t;
                throw new IllegalStateException("family boot failed", t);
            }
        }
        return mods;
    }

    /** The family root: the folder holding AtmospheraLib, Gale, ... and tools/. */
    public static Path root() {
        String prop = System.getProperty("atmos.test.root");
        Path root = prop != null && !prop.isBlank() ? Path.of(prop) : Path.of("").toAbsolutePath().getParent();
        if (!Files.isDirectory(root.resolve("AtmospheraLib/src/main/java"))) {
            throw new IllegalStateException("not the Atmosphera family root: " + root + " (set -Datmos.test.root)");
        }
        return root;
    }

    private static List<ModEntry> run() throws Exception {
        // AtmospheraLib 0.9.0+: no Forge networking offline; the lib skips its channel when this is set.
        System.setProperty("atmosphera.offlineDump", "true");
        // 2026-12-12 (AtmosDump): with dist left null, mods that also run on a server (Gale) skip their client
        // registrations. Set before FMLEnvironment loads, which copies it into FMLEnvironment.dist.
        Field dist = FMLLoader.class.getDeclaredField("dist");
        dist.setAccessible(true);
        dist.set(null, Dist.CLIENT);
        // A fresh folder per JVM: mc-testkit's jdk-matrix runs several JVMs on the same checkout at once.
        Path fml = Files.createTempDirectory("atmos-junit-fml");
        Runtime.getRuntime().addShutdownHook(new Thread(() -> deleteTree(fml), "atmos-junit-fml cleanup"));
        FMLPaths.loadAbsolutePaths(fml);
        net.minecraftforge.fml.loading.FMLConfig.load(); // ModConfig reads it (default fml.toml under <fml>/config)
        replaceForgeBus();

        List<ModEntry> found = modClasses(root());
        for (ModEntry mod : found) {
            ModLoadingContext.get().setActiveContainer(container(mod.modId()));
            try {
                Class.forName(mod.className()).getConstructor().newInstance();
            } finally {
                ModLoadingContext.get().setActiveContainer(null);
            }
        }
        // AtmosClient.setup: late registrations, then the layout is fixed.
        com.solarbiscuit.atmosphera.lib.world.ColumnFieldShader.registerLate();
        com.solarbiscuit.atmosphera.lib.world.SkyView.registerLate();
        com.solarbiscuit.atmosphera.lib.debug.DebugFeatures.registerLate();
        FeatureRegistry.freeze();
        VertexBits.freeze();
        ShaderSnippets.freeze();
        FrameUniforms.freeze();
        com.solarbiscuit.atmosphera.lib.gpu.PostPasses.freeze();
        for (AtmosConfig config : AtmosConfig.all()) {
            loadDefaults(spec(config));
        }
        return List.copyOf(found);
    }

    /** The built Forge spec of a registered config. */
    public static ForgeConfigSpec spec(AtmosConfig config) {
        try {
            Field f = AtmosConfig.class.getDeclaredField("spec");
            f.setAccessible(true);
            return (ForgeConfigSpec) f.get(config);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("AtmosConfig.spec changed; update FamilyBoot.spec", e);
        }
    }

    /** A TOML config holding the spec's default for every key (what Forge writes to a missing client TOML). */
    public static CommentedConfig defaults(ForgeConfigSpec spec) {
        CommentedConfig config = TomlFormat.newConfig();
        spec.correct(config);
        return config;
    }

    private static void loadDefaults(ForgeConfigSpec spec) {
        spec.acceptConfig(defaults(spec));
    }

    /** Every {@code @Mod} class of the family: AtmospheraLib first, then the others by folder name (as AtmosDump). */
    private static List<ModEntry> modClasses(Path root) throws IOException {
        List<ModEntry> out = new ArrayList<>();
        List<Path> dirs;
        try (Stream<Path> s = Files.list(root)) {
            dirs = s.filter(d -> Files.isDirectory(d.resolve("src/main/java"))).sorted((a, b) -> {
                boolean la = a.getFileName().toString().equals("AtmospheraLib");
                boolean lb = b.getFileName().toString().equals("AtmospheraLib");
                return la != lb ? (la ? -1 : 1) : a.getFileName().toString().compareTo(b.getFileName().toString());
            }).toList();
        }
        for (Path dir : dirs) {
            try (Stream<Path> s = Files.walk(dir.resolve("src/main/java"))) {
                for (Path file : s.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                    String src = Files.readString(file);
                    if (!src.contains("@Mod(")) {
                        continue;
                    }
                    Matcher m = MOD_CLASS.matcher(src);
                    if (!m.find()) {
                        continue;
                    }
                    String modId = modId(src, m.group(1) + "." + m.group(2), dir);
                    out.add(new ModEntry(modId, m.group(1) + "." + m.group(2), dir));
                }
            }
        }
        return out;
    }

    /** {@code @Mod("gale")}, or {@code @Mod(Gale.MOD_ID)} read from the class's MOD_ID constant. */
    private static String modId(String src, String className, Path dir) {
        Matcher id = MOD_ID.matcher(src);
        if (id.find() && id.group(1) != null) {
            return id.group(1);
        }
        try {
            Field f = Class.forName(className, false, FamilyBoot.class.getClassLoader()).getField("MOD_ID");
            return (String) f.get(null);
        } catch (ReflectiveOperationException e) {
            return dir.getFileName().toString().toLowerCase();
        }
    }

    /**
     * Just enough of FML's mod container for a mod constructor: {@code FMLJavaModLoadingContext.get().getModEventBus()},
     * {@code ModLoadingContext.get().registerConfig(...)}. Nothing is ever posted to the bus.
     */
    private static ModContainer container(String modId) throws Exception {
        FMLModContainer container = (FMLModContainer) unsafe().allocateInstance(FMLModContainer.class);
        set(ModContainer.class, container, "modId", modId);
        set(ModContainer.class, container, "namespace", modId);
        set(ModContainer.class, container, "activityMap", new HashMap<>());
        set(ModContainer.class, container, "extensionPoints", new java.util.IdentityHashMap<>());
        set(ModContainer.class, container, "configs", new EnumMap<>(ModConfig.Type.class));
        set(ModContainer.class, container, "configHandler", Optional.empty());
        set(FMLModContainer.class, container, "eventBus", NOOP_BUS);
        Constructor<FMLJavaModLoadingContext> ctx = FMLJavaModLoadingContext.class.getDeclaredConstructor(FMLModContainer.class);
        ctx.setAccessible(true);
        FMLJavaModLoadingContext context = ctx.newInstance(container);
        set(FMLModContainer.class, container, "context", context);
        set(ModContainer.class, container, "contextExtension", (Supplier<?>) () -> context);
        return container;
    }

    /**
     * Stands in for both event buses. Registering a listener on a real one needs ModLauncher's event transformer, and
     * no event is ever posted here, so registrations are simply dropped.
     */
    private static final IEventBus NOOP_BUS = (IEventBus) Proxy.newProxyInstance(IEventBus.class.getClassLoader(),
            new Class<?>[]{IEventBus.class}, (proxy, method, args) -> switch (method.getName()) {
                case "post" -> false;
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                case "toString" -> "FamilyBoot no-op event bus";
                default -> null;
            });

    /** {@code MinecraftForge.EVENT_BUS} is a static final field: replaced through Unsafe, before any mod is built. */
    private static void replaceForgeBus() throws Exception {
        Class<?> forge = Class.forName("net.minecraftforge.common.MinecraftForge", true, FamilyBoot.class.getClassLoader());
        Field bus = forge.getDeclaredField("EVENT_BUS"); // after <clinit>, which would otherwise overwrite it
        sun.misc.Unsafe unsafe = unsafe();
        unsafe.putObject(unsafe.staticFieldBase(bus), unsafe.staticFieldOffset(bus), NOOP_BUS);
    }

    private static void deleteTree(Path dir) {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            // a file still open (a log) stays in the temp folder
        }
    }

    static sun.misc.Unsafe unsafe() throws Exception {
        Field f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        f.setAccessible(true);
        return (sun.misc.Unsafe) f.get(null);
    }

    private static void set(Class<?> owner, Object target, String name, Object value) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }
}
