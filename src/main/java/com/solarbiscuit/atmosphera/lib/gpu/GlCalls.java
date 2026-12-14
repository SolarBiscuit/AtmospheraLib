package com.solarbiscuit.atmosphera.lib.gpu;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL31C;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

/**
 * The OpenGL calls that {@link PerfCounters} counts per mod (0.16.0): binds, uploads and draws. Each does exactly what the
 * GL call of the same name does; while the counters are off it costs one static read. The lib and its mods use these
 * instead of calling LWJGL, so a pass that binds or uploads too much shows in {@code logs/atmospheralib-gl.csv}.
 * Uploads with a null source only reserve memory and count as 0 bytes. 0.16.1: the texture uploads also go through
 * {@link Uploads#guard}. Render thread only.
 */
public final class GlCalls {
    /** The texture and buffer bound last through this class (an upload names only its target). */
    static int boundTexture;
    static int boundBuffer;

    private GlCalls() {
    }

    public static void bindTexture(int target, int texture) {
        boundTexture = texture;
        if (PerfCounters.enabled) {
            PerfCounters.bindTexture(texture);
        }
        GL11C.glBindTexture(target, texture);
    }

    public static void bindImageTexture(int unit, int texture, int level, boolean layered, int layer, int access, int format) {
        if (PerfCounters.enabled) {
            PerfCounters.bindTexture(texture);
        }
        org.lwjgl.opengl.GL42C.glBindImageTexture(unit, texture, level, layered, layer, access, format);
    }

    public static void bindBuffer(int target, int buffer) {
        boundBuffer = buffer;
        if (PerfCounters.enabled) {
            PerfCounters.bindBuffer(buffer);
        }
        GL15C.glBindBuffer(target, buffer);
    }

    public static void bindBufferBase(int target, int index, int buffer) {
        if (PerfCounters.enabled) {
            PerfCounters.bindBuffer(buffer);
        }
        GL30C.glBindBufferBase(target, index, buffer);
    }

    public static void bindFramebuffer(int target, int framebuffer) {
        if (PerfCounters.enabled) {
            PerfCounters.bindFramebuffer(framebuffer);
        }
        GL30C.glBindFramebuffer(target, framebuffer);
    }

    public static void bindVertexArray(int array) {
        if (PerfCounters.enabled) {
            PerfCounters.bindVertexArray(array);
        }
        GL30C.glBindVertexArray(array);
    }

    public static void useProgram(int program) {
        if (PerfCounters.enabled) {
            PerfCounters.useProgram(program);
        }
        GL20C.glUseProgram(program);
    }

    public static void drawArrays(int mode, int first, int count) {
        PerfCounters.draw(1);
        GL11C.glDrawArrays(mode, first, count);
    }

    public static void drawArraysInstanced(int mode, int first, int count, int instances) {
        PerfCounters.draw(1);
        GL31C.glDrawArraysInstanced(mode, first, count, instances);
    }

    public static void bufferData(int target, long size, int usage) {
        GL15C.glBufferData(target, size, usage);
        GpuResources.bufferBytes(boundBuffer, size);
    }

    public static void bufferSubData(int target, long offset, FloatBuffer data) {
        if (PerfCounters.enabled) {
            PerfCounters.uploadBuffer(data.remaining() * 4L);
        }
        GL15C.glBufferSubData(target, offset, data);
    }

    public static void texImage2D(int target, int level, int internal, int w, int h, int border, int format, int type,
                                  ByteBuffer pixels) {
        if (pixels == null) {
            int bound = Uploads.beforeAllocate();
            GL11C.glTexImage2D(target, level, internal, w, h, border, format, type, pixels);
            Uploads.afterAllocate(bound);
            return;
        }
        int guard = Uploads.guard(w, h, 1, format, type, pixels.remaining());
        if (guard == Uploads.SKIP) {
            return;
        }
        if (PerfCounters.enabled) {
            PerfCounters.uploadBoundTexture((long) w * h * texelBytes(format, type));
        }
        GL11C.glTexImage2D(target, level, internal, w, h, border, format, type, pixels);
        Uploads.release(guard);
    }

    public static void texImage2D(int target, int level, int internal, int w, int h, int border, int format, int type,
                                  ShortBuffer pixels) {
        if (pixels == null) {
            int bound = Uploads.beforeAllocate();
            GL11C.glTexImage2D(target, level, internal, w, h, border, format, type, pixels);
            Uploads.afterAllocate(bound);
            return;
        }
        int guard = Uploads.guard(w, h, 1, format, type, pixels.remaining() * 2L);
        if (guard == Uploads.SKIP) {
            return;
        }
        if (PerfCounters.enabled) {
            PerfCounters.uploadBoundTexture((long) w * h * texelBytes(format, type));
        }
        GL11C.glTexImage2D(target, level, internal, w, h, border, format, type, pixels);
        Uploads.release(guard);
    }

    public static void texImage2D(int target, int level, int internal, int w, int h, int border, int format, int type,
                                  int[] pixels) {
        if (pixels == null) {
            int bound = Uploads.beforeAllocate();
            GL11C.glTexImage2D(target, level, internal, w, h, border, format, type, pixels);
            Uploads.afterAllocate(bound);
            return;
        }
        int guard = Uploads.guard(w, h, 1, format, type, pixels.length * 4L);
        if (guard == Uploads.SKIP) {
            return;
        }
        if (PerfCounters.enabled) {
            PerfCounters.uploadBoundTexture((long) w * h * texelBytes(format, type));
        }
        GL11C.glTexImage2D(target, level, internal, w, h, border, format, type, pixels);
        Uploads.release(guard);
    }

    public static void texImage3D(int target, int level, int internal, int w, int h, int d, int border, int format, int type,
                                  ByteBuffer pixels) {
        if (pixels == null) {
            int bound = Uploads.beforeAllocate();
            GL12C.glTexImage3D(target, level, internal, w, h, d, border, format, type, pixels);
            Uploads.afterAllocate(bound);
            return;
        }
        int guard = Uploads.guard(w, h, d, format, type, pixels.remaining());
        if (guard == Uploads.SKIP) {
            return;
        }
        if (PerfCounters.enabled) {
            PerfCounters.uploadBoundTexture((long) w * h * d * texelBytes(format, type));
        }
        GL12C.glTexImage3D(target, level, internal, w, h, d, border, format, type, pixels);
        Uploads.release(guard);
    }

    public static void texSubImage2D(int target, int level, int x, int y, int w, int h, int format, int type, ByteBuffer pixels) {
        int guard = Uploads.guard(w, h, 1, format, type, pixels.remaining());
        if (guard == Uploads.SKIP) {
            return;
        }
        if (PerfCounters.enabled) {
            PerfCounters.uploadBoundTexture((long) w * h * texelBytes(format, type));
        }
        GL11C.glTexSubImage2D(target, level, x, y, w, h, format, type, pixels);
        Uploads.release(guard);
    }

    public static void texSubImage2D(int target, int level, int x, int y, int w, int h, int format, int type, ShortBuffer pixels) {
        int guard = Uploads.guard(w, h, 1, format, type, pixels.remaining() * 2L);
        if (guard == Uploads.SKIP) {
            return;
        }
        if (PerfCounters.enabled) {
            PerfCounters.uploadBoundTexture((long) w * h * texelBytes(format, type));
        }
        GL11C.glTexSubImage2D(target, level, x, y, w, h, format, type, pixels);
        Uploads.release(guard);
    }

    public static void texSubImage3D(int target, int level, int x, int y, int z, int w, int h, int d, int format, int type,
                                     ByteBuffer pixels) {
        int guard = Uploads.guard(w, h, d, format, type, pixels.remaining());
        if (guard == Uploads.SKIP) {
            return;
        }
        if (PerfCounters.enabled) {
            PerfCounters.uploadBoundTexture((long) w * h * d * texelBytes(format, type));
        }
        GL12C.glTexSubImage3D(target, level, x, y, z, w, h, d, format, type, pixels);
        Uploads.release(guard);
    }

    /** Bytes one texel takes in the source memory (the formats the family uses; packed types as a whole). */
    static int texelBytes(int format, int type) {
        int size = switch (type) {
            case GL11C.GL_UNSIGNED_BYTE, GL11C.GL_BYTE -> 1;
            case GL11C.GL_UNSIGNED_SHORT, GL11C.GL_SHORT, GL30C.GL_HALF_FLOAT -> 2;
            default -> 4;
        };
        int channels = switch (format) {
            case GL11C.GL_RED, GL30C.GL_RED_INTEGER, GL11C.GL_DEPTH_COMPONENT -> 1;
            case GL30C.GL_RG, GL30C.GL_RG_INTEGER -> 2;
            case GL11C.GL_RGB, GL30C.GL_RGB_INTEGER -> 3;
            default -> 4;
        };
        return size * channels;
    }
}
