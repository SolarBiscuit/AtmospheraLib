package com.solarbiscuit.atmosphera.lib.gpu;

import com.mojang.blaze3d.platform.GlStateManager;
import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import net.minecraftforge.fml.util.ObfuscationReflectionHelper;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;

/**
 * Reads what vanilla's {@code GlStateManager} already caches, so {@link GlStateSnapshot} does not have to ask the
 * driver (0.3.23): the active texture unit, the viewport, blend enable and functions, depth test and mask, cull,
 * scissor enable and the colour mask.
 * <p>
 * The cache is only as good as the code around it: a mod that changes GL state without {@code GlStateManager} leaves
 * it stale. So every value is checked against the driver first. The first {@link #CHECK} snapshots read both and
 * compare; a value is used from the cache only if it matched every time. After that one snapshot in
 * {@link #SPOT_EVERY} is checked again, and a value that ever differs goes back to the driver for the session, with a
 * warning. Render thread only.
 */
public final class GlStateCache {
    /** Cached values, in {@link #NAMES} order. */
    public static final int ACTIVE_TEXTURE = 0, VIEWPORT = 1, BLEND = 2, BLEND_RGB = 3, BLEND_ALPHA = 4, DEPTH_TEST = 5,
            DEPTH_MASK = 6, CULL = 7, SCISSOR = 8, COLOR_MASK = 9;
    private static final String[] NAMES = {"active texture", "viewport", "blend", "blend rgb", "blend alpha",
            "depth test", "depth mask", "cull", "scissor", "colour mask"};
    private static final int CHECK = 600;
    private static final int SPOT_EVERY = 256;

    /**
     * 0.14.0 (PF-LIB-5): vanilla's state objects and getters for their fields as static final method handles (were
     * reflective {@code Field} reads, about 17 a snapshot, seen in the audit JFR). Constant handles let the JIT turn each
     * read into a plain field load. Null where a lookup failed; then the cache is not used.
     */
    private static final Object BLEND_STATE = staticValue(GlStateManager.class, "BLEND");
    private static final Object DEPTH_STATE = staticValue(GlStateManager.class, "DEPTH");
    private static final Object COLOR_MASK_STATE = staticValue(GlStateManager.class, "COLOR_MASK");
    private static final Object BLEND_MODE = value(BLEND_STATE, "f_84577_");
    private static final Object DEPTH_MODE = value(DEPTH_STATE, "f_84626_");
    private static final Object CULL_MODE = value(staticValue(GlStateManager.class, "CULL"), "f_84621_");
    private static final Object SCISSOR_MODE = value(staticValue(GlStateManager.class, "SCISSOR"), "f_84732_");
    private static final Object VIEWPORT_STATE = staticValue(viewportClass(), "INSTANCE");
    private static final MethodHandle ENABLED = getter(BLEND_MODE, "f_84586_", boolean.class);
    private static final MethodHandle SRC_RGB = getter(BLEND_STATE, "f_84578_", int.class);
    private static final MethodHandle DST_RGB = getter(BLEND_STATE, "f_84579_", int.class);
    private static final MethodHandle SRC_ALPHA = getter(BLEND_STATE, "f_84580_", int.class);
    private static final MethodHandle DST_ALPHA = getter(BLEND_STATE, "f_84581_", int.class);
    private static final MethodHandle DEPTH_MASK_FIELD = getter(DEPTH_STATE, "f_84627_", boolean.class);
    private static final MethodHandle MASK_R = getter(COLOR_MASK_STATE, "f_84608_", boolean.class);
    private static final MethodHandle MASK_G = getter(COLOR_MASK_STATE, "f_84609_", boolean.class);
    private static final MethodHandle MASK_B = getter(COLOR_MASK_STATE, "f_84610_", boolean.class);
    private static final MethodHandle MASK_A = getter(COLOR_MASK_STATE, "f_84611_", boolean.class);
    private static final MethodHandle VIEW_X = getter(VIEWPORT_STATE, "f_84806_", int.class);
    private static final MethodHandle VIEW_Y = getter(VIEWPORT_STATE, "f_84807_", int.class);
    private static final MethodHandle VIEW_W = getter(VIEWPORT_STATE, "f_84808_", int.class);
    private static final MethodHandle VIEW_H = getter(VIEWPORT_STATE, "f_84809_", int.class);
    private static final boolean available = DEPTH_MODE != null && CULL_MODE != null && SCISSOR_MODE != null
            && ENABLED != null && SRC_RGB != null && DST_RGB != null && SRC_ALPHA != null && DST_ALPHA != null
            && DEPTH_MASK_FIELD != null && MASK_R != null && MASK_G != null && MASK_B != null && MASK_A != null
            && VIEW_X != null && VIEW_Y != null && VIEW_W != null && VIEW_H != null;
    private static String lookupProblem;

    static {
        if (!available) {
            AtmospheraLib.LOGGER.info("GlStateManager's state cache is not readable ({}); post passes query the driver.",
                    lookupProblem);
        }
    }

    private static final int[] mismatches = new int[NAMES.length];
    private static int trusted;
    private static int snapshots;
    private static boolean disabled;

    private static Class<?> viewportClass() {
        try {
            return Class.forName("com.mojang.blaze3d.platform.GlStateManager$Viewport");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            lookupProblem = e.toString();
            return null;
        }
    }

    private static Object staticValue(Class<?> owner, String srg) {
        if (owner == null) {
            return null;
        }
        try {
            return field(owner, srg).get(null);
        } catch (ReflectiveOperationException | RuntimeException e) {
            lookupProblem = e.toString();
            return null;
        }
    }

    private static Object value(Object owner, String srg) {
        if (owner == null) {
            return null;
        }
        try {
            return field(owner.getClass(), srg).get(owner);
        } catch (ReflectiveOperationException | RuntimeException e) {
            lookupProblem = e.toString();
            return null;
        }
    }

    /** A getter for an instance field of {@code owner}'s class, typed (Object) -> type for invokeExact. */
    private static MethodHandle getter(Object owner, String srg, Class<?> type) {
        if (owner == null) {
            return null;
        }
        try {
            return MethodHandles.lookup().unreflectGetter(field(owner.getClass(), srg))
                    .asType(MethodType.methodType(type, Object.class));
        } catch (ReflectiveOperationException | RuntimeException e) {
            lookupProblem = e.toString();
            return null;
        }
    }

    private GlStateCache() {
    }

    /** 0.14.0 (PF-ATM-6): vanilla's per-unit texture states and their binding field, found by type (no srg names). */
    private static Object[] textureStates;
    private static MethodHandle textureBinding;

    static {
        try {
            for (Field f : GlStateManager.class.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) && f.getType().isArray()
                        && f.getType().getComponentType().getSimpleName().contains("TextureState")) {
                    f.setAccessible(true);
                    Object[] states = (Object[]) f.get(null);
                    Field binding = null;
                    int found = 0;
                    for (Field b : f.getType().getComponentType().getDeclaredFields()) {
                        if (b.getType() == int.class && !java.lang.reflect.Modifier.isStatic(b.getModifiers())) {
                            binding = b;
                            found++;
                        }
                    }
                    // 0.18.0 (GPU-035): vanilla's class has one int; with another mod's beside it, nothing says which is which
                    if (found == 1) {
                        binding.setAccessible(true);
                        textureBinding = MethodHandles.lookup().unreflectGetter(binding)
                                .asType(MethodType.methodType(int.class, Object.class));
                        textureStates = states;
                    }
                    break;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            textureStates = null;
        }
    }

    /**
     * The 2D texture GlStateManager believes is bound on {@code unit} (0-based, below its 12 tracked units), or -1 when
     * that is not readable. No driver call: for passes that put back a vanilla-tracked unit they borrowed (0.14.0).
     */
    public static int cachedTexture2D(int unit) {
        Object[] states = textureStates;
        if (states == null || unit < 0 || unit >= states.length) {
            return -1;
        }
        try {
            return (int) textureBinding.invokeExact(states[unit]);
        } catch (Throwable e) {
            return -1;
        }
    }

    private static Field field(Class<?> owner, String srg) {
        Field f = ObfuscationReflectionHelper.findField(owner, srg);
        f.setAccessible(true);
        return f;
    }

    /** Starts a snapshot: returns whether this one must also read the driver and compare. */
    static boolean beginSnapshot() {
        snapshots++;
        if (!available || disabled) {
            return false;
        }
        if (snapshots == CHECK) {
            for (int i = 0; i < NAMES.length; i++) {
                if (mismatches[i] == 0) {
                    trusted |= 1 << i;
                }
            }
            AtmospheraLib.LOGGER.info("GL state cache check after {} snapshots: {}", CHECK, describe());
        }
        return snapshots <= CHECK || snapshots % SPOT_EVERY == 0;
    }

    /** Whether value {@code which} is read from the cache (after the check passed for it). */
    static boolean trusted(int which) {
        return available && !disabled && (trusted & 1 << which) != 0;
    }

    /** Records a comparison; a mismatch after the check takes the value back to the driver for the session. */
    static void compare(int which, boolean same) {
        if (same) {
            return;
        }
        mismatches[which]++;
        if ((trusted & 1 << which) != 0) {
            trusted &= ~(1 << which);
            AtmospheraLib.LOGGER.warn("GlStateManager's cached {} differed from the driver after the check; reading it from the driver from now on.",
                    NAMES[which]);
        }
    }

    static int activeTexture() {
        return GlStateManager._getActiveTexture();
    }

    static void viewport(int[] out) throws IllegalAccessException {
        try {
            out[0] = (int) VIEW_X.invokeExact(VIEWPORT_STATE);
            out[1] = (int) VIEW_Y.invokeExact(VIEWPORT_STATE);
            out[2] = (int) VIEW_W.invokeExact(VIEWPORT_STATE);
            out[3] = (int) VIEW_H.invokeExact(VIEWPORT_STATE);
        } catch (Throwable t) {
            throw failed(t);
        }
    }

    static boolean blend() throws IllegalAccessException {
        return enabled(BLEND_MODE);
    }

    static int blendSrcRgb() throws IllegalAccessException {
        return intOf(SRC_RGB, BLEND_STATE);
    }

    static int blendDstRgb() throws IllegalAccessException {
        return intOf(DST_RGB, BLEND_STATE);
    }

    static int blendSrcAlpha() throws IllegalAccessException {
        return intOf(SRC_ALPHA, BLEND_STATE);
    }

    static int blendDstAlpha() throws IllegalAccessException {
        return intOf(DST_ALPHA, BLEND_STATE);
    }

    static boolean depthTest() throws IllegalAccessException {
        return enabled(DEPTH_MODE);
    }

    static boolean depthMask() throws IllegalAccessException {
        try {
            return (boolean) DEPTH_MASK_FIELD.invokeExact(DEPTH_STATE);
        } catch (Throwable t) {
            throw failed(t);
        }
    }

    static boolean cull() throws IllegalAccessException {
        return enabled(CULL_MODE);
    }

    static boolean scissor() throws IllegalAccessException {
        return enabled(SCISSOR_MODE);
    }

    /** 0.18.0: whether the scissor test is on now, from the cache when it is trusted (outside a snapshot). */
    static boolean scissorNow() {
        if (GlStateSnapshot.openCount() == 0 && trusted(SCISSOR)) {
            try {
                return scissor();
            } catch (IllegalAccessException e) {
                disable(e);
            }
        }
        return AtmosGl.isEnabled(org.lwjgl.opengl.GL11C.GL_SCISSOR_TEST);
    }

    static void colorMask(boolean[] out) throws IllegalAccessException {
        try {
            out[0] = (boolean) MASK_R.invokeExact(COLOR_MASK_STATE);
            out[1] = (boolean) MASK_G.invokeExact(COLOR_MASK_STATE);
            out[2] = (boolean) MASK_B.invokeExact(COLOR_MASK_STATE);
            out[3] = (boolean) MASK_A.invokeExact(COLOR_MASK_STATE);
        } catch (Throwable t) {
            throw failed(t);
        }
    }

    private static boolean enabled(Object mode) throws IllegalAccessException {
        try {
            return (boolean) ENABLED.invokeExact(mode);
        } catch (Throwable t) {
            throw failed(t);
        }
    }

    private static int intOf(MethodHandle getter, Object owner) throws IllegalAccessException {
        try {
            return (int) getter.invokeExact(owner);
        } catch (Throwable t) {
            throw failed(t);
        }
    }

    private static IllegalAccessException failed(Throwable t) {
        IllegalAccessException e = new IllegalAccessException(t.toString());
        e.initCause(t);
        return e;
    }

    /** A read failed at runtime: stop using the cache. */
    static void disable(Exception e) {
        if (!disabled) {
            disabled = true;
            AtmospheraLib.LOGGER.warn("Reading GlStateManager's cache failed ({}); post passes query the driver.", e.toString());
        }
    }

    public static String describe() {
        if (!available || disabled) {
            return "state cache off";
        }
        if (snapshots < CHECK) {
            return "state cache: checking (" + snapshots + "/" + CHECK + ")";
        }
        StringBuilder used = new StringBuilder();
        StringBuilder driver = new StringBuilder();
        for (int i = 0; i < NAMES.length; i++) {
            StringBuilder to = (trusted & 1 << i) != 0 ? used : driver;
            to.append(to.isEmpty() ? "" : ", ").append(NAMES[i]);
            if (mismatches[i] > 0) {
                to.append(" (").append(mismatches[i]).append(" mismatches)");
            }
        }
        return "state cache used for: " + (used.isEmpty() ? "nothing" : used) + "; from the driver: "
                + (driver.isEmpty() ? "nothing" : driver);
    }
}
