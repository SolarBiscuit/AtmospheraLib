package com.solarbiscuit.atmosphera.lib.testsupport;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.APIUtil;
import org.lwjgl.system.Callback;
import org.lwjgl.system.CallbackI;
import org.lwjgl.system.Configuration;
import org.lwjgl.system.FunctionProvider;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.libffi.FFICIF;
import org.lwjgl.system.libffi.LibFFI;

import java.lang.reflect.Constructor;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;

/**
 * A "GL context" on the current thread that answers {@code glGetIntegerv} from a table and nothing else, so library
 * code that asks the driver for a limit (TerrainSamplers) runs headless. Every other GL function has address 0: code
 * that calls one fails a LWJGL check or crashes the JVM, so install this only around a call that reads integers, and
 * {@link #close()} right after.
 * <p>
 * LWJGL 3.3.1 (Minecraft 1.20.1): no window, no driver; {@code GL} is put in explicit-init mode so it never loads the
 * system OpenGL library, and the capabilities object is built directly with a function provider that only knows
 * {@code glGetIntegerv}, implemented by a libffi upcall into {@link #integers}.
 */
public final class FakeGl implements AutoCloseable {
    private final GetIntegerv callback;

    private FakeGl(Map<Integer, Integer> integers) {
        callback = new GetIntegerv(integers);
    }

    /** Makes a context current on this thread that answers {@code glGetInteger(pname)} with {@code integers.get(pname)}. */
    public static FakeGl install(Map<Integer, Integer> integers) {
        Configuration.OPENGL_EXPLICIT_INIT.set(true);
        FakeGl gl = new FakeGl(integers);
        long address = gl.callback.address();
        FunctionProvider provider = new FunctionProvider() {
            @Override
            public long getFunctionAddress(ByteBuffer name) {
                return MemoryUtil.memASCII(name).equals("glGetIntegerv") ? address : 0L;
            }

            @Override
            public long getFunctionAddress(CharSequence name) {
                return "glGetIntegerv".contentEquals(name) ? address : 0L;
            }
        };
        try {
            Constructor<GLCapabilities> c = GLCapabilities.class.getDeclaredConstructor(FunctionProvider.class, Set.class,
                    boolean.class, IntFunction.class);
            c.setAccessible(true);
            IntFunction<org.lwjgl.PointerBuffer> buffers = org.lwjgl.BufferUtils::createPointerBuffer;
            // LWJGL looks up a version's entry points only when that version is in the set (and keeps the ones found
            // even when others are missing); forward-compatible, so the deprecated 1.1 functions are not asked for.
            Set<String> versions = new java.util.HashSet<>(Set.of("OpenGL11"));
            GL.setCapabilities(c.newInstance(provider, versions, true, buffers));
        } catch (ReflectiveOperationException e) {
            gl.callback.free();
            throw new IllegalStateException("LWJGL's GLCapabilities constructor changed; update FakeGl", e);
        }
        return gl;
    }

    @Override
    public void close() {
        GL.setCapabilities(null);
        callback.free();
    }

    /** {@code void glGetIntegerv(GLenum pname, GLint *data)}. */
    private interface GetIntegervI extends CallbackI {
        FFICIF CIF = APIUtil.apiCreateCIF(LibFFI.FFI_DEFAULT_ABI, LibFFI.ffi_type_void, LibFFI.ffi_type_uint32,
                LibFFI.ffi_type_pointer);

        @Override
        default FFICIF getCallInterface() {
            return CIF;
        }

        @Override
        default void callback(long ret, long args) {
            int pname = MemoryUtil.memGetInt(MemoryUtil.memGetAddress(args));
            long data = MemoryUtil.memGetAddress(MemoryUtil.memGetAddress(args + org.lwjgl.system.Pointer.POINTER_SIZE));
            MemoryUtil.memPutInt(data, value(pname));
        }

        int value(int pname);
    }

    private static final class GetIntegerv extends Callback implements GetIntegervI {
        private final Map<Integer, Integer> integers;

        GetIntegerv(Map<Integer, Integer> integers) {
            super(CIF);
            this.integers = integers;
        }

        /** Never throws: an exception must not unwind through the native frame. Unknown names answer 0 and are kept. */
        @Override
        public int value(int pname) {
            Integer v = integers.get(pname);
            if (v == null) {
                unknown.add(pname);
                return 0;
            }
            return v;
        }
    }

    private static final java.util.List<Integer> unknown = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** The {@code glGetIntegerv} names asked since the last call that were not in the table (hex), then forgets them. */
    public static java.util.List<String> drainUnknown() {
        java.util.List<String> out = unknown.stream().map(p -> "0x" + Integer.toHexString(p)).toList();
        unknown.clear();
        return out;
    }
}
