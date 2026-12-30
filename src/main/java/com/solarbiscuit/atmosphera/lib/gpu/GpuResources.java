package com.solarbiscuit.atmosphera.lib.gpu;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Every GL object AtmospheraLib (and the feature mods, through it) creates, with an owner label. Used for
 * {@code /atmosphera status} (live handle counts, to spot leaks) and to free everything at shutdown.
 * Render thread only.
 */
public final class GpuResources {
    public enum Type { BUFFER, TEXTURE, FRAMEBUFFER, PROGRAM, VERTEX_ARRAY, QUERY }

    private record Key(Type type, int handle) {
    }

    private static final class Entry {
        private final String owner;
        private final int mod;
        private long bytes;

        Entry(String owner, int mod) {
            this.owner = owner;
            this.mod = mod;
        }
    }

    private static final Map<Key, Entry> LIVE = new LinkedHashMap<>();
    // 0.16.0: per mod (Owners), for MemoryReport.
    private static final int[] HANDLES = new int[Owners.COUNT];
    private static final long[] BYTES = new long[Owners.COUNT];
    private static final long[] PEAK = new long[Owners.COUNT];

    private GpuResources() {
    }

    public static int buffer(String owner) {
        return track(Type.BUFFER, GL15C.glGenBuffers(), owner);
    }

    public static int texture(String owner) {
        return track(Type.TEXTURE, GL11C.glGenTextures(), owner);
    }

    /** 0.24.0: a texture that exists without having been bound, for direct state access; only with {@link AtmosGl#dsa()}. */
    static int createTexture(int target, String owner) {
        boolean core = org.lwjgl.opengl.GL.getCapabilities().OpenGL45;
        return track(Type.TEXTURE, core ? org.lwjgl.opengl.GL45C.glCreateTextures(target)
                : org.lwjgl.opengl.ARBDirectStateAccess.glCreateTextures(target), owner);
    }

    public static int framebuffer(String owner) {
        return track(Type.FRAMEBUFFER, GL30C.glGenFramebuffers(), owner);
    }

    public static int vertexArray(String owner) {
        return track(Type.VERTEX_ARRAY, GL30C.glGenVertexArrays(), owner);
    }

    public static int query(String owner) {
        return track(Type.QUERY, GL15C.glGenQueries(), owner);
    }

    /** Registers a program created elsewhere (for example by {@link GlslPrograms}). */
    public static int program(int handle, String owner) {
        return track(Type.PROGRAM, handle, owner);
    }

    public static void deleteBuffer(int handle) {
        if (drop(Type.BUFFER, handle)) GL15C.glDeleteBuffers(handle);
        else untracked(Type.BUFFER, handle);
    }

    public static void deleteTexture(int handle) {
        // 0.16.1: through GlStateManager, which forgets the id on its 12 units. The driver hands ids out again: with the
        // old one still in that cache, vanilla skipped the bind of the new texture and sampled whatever was there.
        if (drop(Type.TEXTURE, handle)) com.mojang.blaze3d.platform.GlStateManager._deleteTexture(handle);
        else untracked(Type.TEXTURE, handle);
    }

    public static void deleteFramebuffer(int handle) {
        if (drop(Type.FRAMEBUFFER, handle)) GL30C.glDeleteFramebuffers(handle);
        else untracked(Type.FRAMEBUFFER, handle);
    }

    public static void deleteVertexArray(int handle) {
        if (drop(Type.VERTEX_ARRAY, handle)) GL30C.glDeleteVertexArrays(handle);
        else untracked(Type.VERTEX_ARRAY, handle);
    }

    public static void deleteQuery(int handle) {
        if (drop(Type.QUERY, handle)) GL15C.glDeleteQueries(handle);
        else untracked(Type.QUERY, handle);
    }

    public static void deleteProgram(int handle) {
        if (drop(Type.PROGRAM, handle)) GL20C.glDeleteProgram(handle);
        else untracked(Type.PROGRAM, handle);
    }

    /** Records the memory a texture created here holds (its levels and format), for the status VRAM line. */
    public static void textureBytes(int texture, long bytes) {
        setBytes(Type.TEXTURE, texture, bytes);
    }

    /** Records the size of a buffer created here (0.16.0; {@link GlCalls#bufferData} does it for the bound buffer). */
    public static void bufferBytes(int buffer, long bytes) {
        setBytes(Type.BUFFER, buffer, bytes);
    }

    private static void setBytes(Type type, int handle, long bytes) {
        Entry entry = LIVE.get(new Key(type, handle));
        if (entry != null) {
            BYTES[entry.mod] += bytes - entry.bytes;
            entry.bytes = bytes;
            PEAK[entry.mod] = Math.max(PEAK[entry.mod], BYTES[entry.mod]);
        }
    }

    static long bytes(int mod) {
        return BYTES[mod];
    }

    static long peakBytes(int mod) {
        return PEAK[mod];
    }

    static int handles(int mod) {
        return HANDLES[mod];
    }

    /** The mod that created an object, or the library for one that is not tracked here (vanilla's, or 0). */
    static int modOf(Type type, int handle) {
        Entry entry = LIVE.get(new Key(type, handle));
        return entry == null ? Owners.LIB : entry.mod;
    }

    /** Total recorded texture memory in bytes. */
    public static long totalTextureBytes() {
        long total = 0;
        for (Map.Entry<Key, Entry> e : LIVE.entrySet()) {
            total += e.getKey().type() == Type.TEXTURE ? e.getValue().bytes : 0;
        }
        return total;
    }

    /** Live handle count per type, for the status command. */
    public static Map<Type, Integer> counts() {
        Map<Type, Integer> counts = new LinkedHashMap<>();
        for (Key key : LIVE.keySet()) {
            counts.merge(key.type(), 1, Integer::sum);
        }
        return counts;
    }

    public static Map<String, Integer> byOwner() {
        Map<String, Integer> owners = new LinkedHashMap<>();
        for (Entry entry : LIVE.values()) {
            owners.merge(entry.owner, 1, Integer::sum);
        }
        return owners;
    }

    /** Set by {@link #deleteAll}: mods still releasing their handles afterwards (the world unloads after it) are expected. */
    private static boolean closed;

    /** Frees whatever is still alive (shutdown). */
    public static void deleteAll() {
        closed = true;
        for (Key key : Map.copyOf(LIVE).keySet()) {
            switch (key.type()) {
                case BUFFER -> deleteBuffer(key.handle());
                case TEXTURE -> deleteTexture(key.handle());
                case FRAMEBUFFER -> deleteFramebuffer(key.handle());
                case PROGRAM -> deleteProgram(key.handle());
                case VERTEX_ARRAY -> deleteVertexArray(key.handle());
                case QUERY -> deleteQuery(key.handle());
            }
        }
    }

    private static final java.util.EnumSet<Type> WARNED = java.util.EnumSet.noneOf(Type.class);

    /**
     * 0.10.3: a delete of a handle this class does not track is skipped (it may belong to another mod, or be a
     * stale id already freed), but it means some code created a GL object without {@link GpuResources}, or deletes
     * one twice. Logged once per type, so such a leak or double free is not silent.
     */
    private static void untracked(Type type, int handle) {
        if (handle != 0 && !closed && WARNED.add(type)) {
            com.solarbiscuit.atmosphera.lib.AtmospheraLib.LOGGER.warn(
                    "GpuResources: delete of untracked {} {} skipped (created outside GpuResources, or deleted twice)",
                    type, handle, new Throwable("caller"));
        }
    }

    private static int track(Type type, int handle, String owner) {
        Entry entry = new Entry(owner, Owners.of(Owners.caller()));
        Entry old = LIVE.put(new Key(type, handle), entry);
        if (old != null) {
            release(old); // deleted without this class; the driver handed the id out again
        }
        HANDLES[entry.mod]++;
        return handle;
    }

    /** Takes an object off the record; false when it was not on it. */
    private static boolean drop(Type type, int handle) {
        Entry entry = LIVE.remove(new Key(type, handle));
        if (entry == null) {
            return false;
        }
        release(entry);
        return true;
    }

    private static void release(Entry entry) {
        HANDLES[entry.mod]--;
        BYTES[entry.mod] -= entry.bytes;
    }
}
