package com.solarbiscuit.atmosphera.lib.gpu;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.lwjgl.opengl.EXTTextureFilterAnisotropic;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;

/**
 * Large images streamed into textures (0.11.0 "Shared"; the moon map, nebulae and night-sky photographs each had a
 * copy): decoded off the render thread with stb_image, scaled down to a detail size, uploaded in strips of rows over
 * several frames so no frame stalls, then mipmapped with up to 8x anisotropy.
 * <p>
 * {@link #decode}, {@link #halve} and {@link #fit} run on any thread; {@link #allocate} and {@link #uploadRows} on the render
 * thread. A {@link Decoded} holds native memory until {@link Decoded#free}.
 */
public final class StreamedImage {
    private StreamedImage() {
    }

    /** A decoded image: rows top to bottom, {@code channels} bytes per pixel. */
    public static final class Decoded {
        public final ByteBuffer pixels;
        public final int width;
        public final int height;
        public final int channels;
        private final boolean stb;
        private boolean freed;

        Decoded(ByteBuffer pixels, int width, int height, int channels, boolean stb) {
            this.pixels = pixels;
            this.width = width;
            this.height = height;
            this.channels = channels;
            this.stb = stb;
        }

        /** Frees the pixels; the image must not be used afterwards. A second call does nothing (0.18.0). */
        public synchronized void free() {
            if (freed) {
                return;
            }
            freed = true;
            if (stb) {
                NativeMemory.forget(pixels);
                STBImage.stbi_image_free(pixels);
            } else {
                NativeMemory.free(pixels);
            }
        }
    }

    /**
     * Decodes a JPEG or PNG resource to {@code channels} channels and scales it down until its larger side is at most
     * {@code maxSide}: halved while it is at least twice that, then scaled to it exactly. Returns null (logged as a warning naming {@code what}) when it is missing or unreadable.
     */
    public static Decoded decode(ResourceManager manager, ResourceLocation id, int channels, int maxSide, Logger logger,
                                 String what) {
        if (channels < 1 || channels > 4 || maxSide < 1) {
            throw new IllegalArgumentException("image " + id + ": " + channels + " channels, at most " + maxSide + " pixels");
        }
        try {
            Resource resource = manager.getResource(id).orElse(null);
            if (resource == null) {
                logger.warn("[Atmosphera] The {} {} is missing.", what, id);
                return null;
            }
            byte[] bytes;
            try (InputStream in = resource.open()) {
                bytes = in.readAllBytes();
            }
            ByteBuffer file = NativeMemory.alloc(bytes.length);
            Decoded image;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                file.put(bytes).flip();
                IntBuffer w = stack.mallocInt(1);
                IntBuffer h = stack.mallocInt(1);
                IntBuffer comp = stack.mallocInt(1);
                ByteBuffer pixels = STBImage.stbi_load_from_memory(file, w, h, comp, channels);
                if (pixels == null) {
                    logger.warn("[Atmosphera] Could not read the {} {}: {}", what, id, STBImage.stbi_failure_reason());
                    return null;
                }
                long size = (long) w.get(0) * h.get(0) * channels;
                if (size > Integer.MAX_VALUE) { // 0.18.0 (GPU-007): the sizes below are ints
                    STBImage.stbi_image_free(pixels);
                    logger.warn("[Atmosphera] The {} {} is too large ({}x{}).", what, id, w.get(0), h.get(0));
                    return null;
                }
                NativeMemory.adopt(pixels, size);
                image = new Decoded(pixels, w.get(0), h.get(0), channels, true);
            } finally {
                NativeMemory.free(file);
            }
            try {
                // 0.17.1 (LB-11): halving alone took a photo just over the limit to half its size (violet_core 4639 to
                // 2319 pixels on HIGH, 4096); the last step now lands on the limit.
                while (Math.max(image.width, image.height) >= 2 * maxSide) {
                    image = halve(image);
                }
                if (Math.max(image.width, image.height) > maxSide) {
                    image = fit(image, maxSide);
                }
            } catch (Throwable e) {
                // 0.11.1: the image being halved is freed (it leaked when halving ran out of memory).
                image.free();
                throw e;
            }
            return image;
        } catch (Throwable e) {
            logger.warn("[Atmosphera] Could not load the {} {}", what, id, e);
            return null;
        }
    }

    /** A 2x2 box filter per channel (odd edges reuse their last row or column); frees {@code in}. */
    public static Decoded halve(Decoded in) {
        int c = in.channels;
        int w = Math.max(1, in.width / 2);
        int h = Math.max(1, in.height / 2);
        ByteBuffer out = NativeMemory.alloc(w * h * c);
        ByteBuffer src = in.pixels;
        int stride = in.width * c;
        for (int y = 0; y < h; y++) {
            int row0 = (2 * y) * stride;
            int row1 = Math.min(2 * y + 1, in.height - 1) * stride;
            for (int x = 0; x < w; x++) {
                int a = row0 + 2 * c * x;
                int b = Math.min(a + c, row0 + stride - c);
                int d0 = row1 + 2 * c * x;
                int d1 = Math.min(d0 + c, row1 + stride - c);
                for (int k = 0; k < c; k++) {
                    int sum = (src.get(a + k) & 0xFF) + (src.get(b + k) & 0xFF) + (src.get(d0 + k) & 0xFF)
                            + (src.get(d1 + k) & 0xFF);
                    out.put((y * w + x) * c + k, (byte) ((sum + 2) >> 2));
                }
            }
        }
        in.free();
        return new Decoded(out, w, h, c, false);
    }

    /**
     * Scales {@code in} down so that its larger side is {@code maxSide} (by less than 2; the other side keeps the aspect
     * ratio, rounded): each output pixel is the area-weighted mean of the source pixels it covers. Frees {@code in}.
     */
    public static Decoded fit(Decoded in, int maxSide) {
        int big = Math.max(in.width, in.height);
        int w = Math.max(1, (int) Math.round((double) in.width * maxSide / big));
        int h = Math.max(1, (int) Math.round((double) in.height * maxSide / big));
        int c = in.channels;
        Taps tx = new Taps(in.width, w);
        Taps ty = new Taps(in.height, h);
        ByteBuffer out = NativeMemory.alloc(w * h * c);
        ByteBuffer src = in.pixels;
        int stride = in.width * c;
        float[] sum = new float[w * c];
        for (int y = 0; y < h; y++) {
            java.util.Arrays.fill(sum, 0f);
            float[] wy = ty.weight[y];
            for (int k = 0; k < wy.length; k++) {
                int row = (ty.first[y] + k) * stride;
                for (int x = 0; x < w; x++) {
                    float[] wx = tx.weight[x];
                    int at = row + tx.first[x] * c;
                    for (int ch = 0; ch < c; ch++) {
                        float v = 0f;
                        for (int t = 0; t < wx.length; t++) {
                            v += wx[t] * (src.get(at + t * c + ch) & 0xFF);
                        }
                        sum[x * c + ch] += wy[k] * v;
                    }
                }
            }
            int base = y * w * c;
            for (int i = 0; i < sum.length; i++) {
                out.put(base + i, (byte) Math.min(255, Math.round(sum[i])));
            }
        }
        in.free();
        return new Decoded(out, w, h, c, false);
    }

    /** For each output pixel of one axis: the first source pixel it covers and the share of each covered pixel. */
    private static final class Taps {
        final int[] first;
        final float[][] weight;

        Taps(int src, int dst) {
            first = new int[dst];
            weight = new float[dst][];
            double step = (double) src / dst;
            for (int i = 0; i < dst; i++) {
                double a = i * step;
                double b = Math.min(src, (i + 1) * step);
                int j0 = (int) Math.floor(a);
                int j1 = Math.max(j0, Math.min(src - 1, (int) Math.ceil(b) - 1));
                float[] share = new float[j1 - j0 + 1];
                for (int j = j0; j <= j1; j++) {
                    share[j - j0] = (float) ((Math.min(j + 1, b) - Math.max(j, a)) / (b - a));
                }
                first[i] = j0;
                weight[i] = share;
            }
        }
    }

    /**
     * An empty texture the size of {@code image} (linear, clamped; mipmaps follow when the last rows arrive), bound
     * on {@code unit} only while it is set up. Its memory is recorded with mipmaps (×4/3).
     */
    public static int allocate(String owner, Decoded image, int unit, int internalFormat, int format) {
        int texture = GpuResources.texture(owner);
        try {
            allocateBound(texture, image, unit, internalFormat, format);
        } catch (RuntimeException | Error e) {
            GpuResources.deleteTexture(texture); // 0.18.0 (GPU-026)
            throw e;
        }
        GpuResources.textureBytes(texture, (long) image.width * image.height * Textures.bytesPerTexel(internalFormat) * 4 / 3);
        return texture;
    }

    private static void allocateBound(int texture, Decoded image, int unit, int internalFormat, int format) {
        Textures.with2D(unit, texture, () -> {
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_LINEAR);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
            GlCalls.texImage2D(GL11C.GL_TEXTURE_2D, 0, internalFormat, image.width, image.height, 0, format,
                    GL11C.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        });
    }

    /**
     * Uploads up to {@code maxRows} rows of {@code image} from row {@code fromRow} into {@code texture} (bound on
     * {@code unit} meanwhile) and returns how many it uploaded. After the last row it builds the mipmaps and turns on
     * trilinear filtering and up to 8x anisotropy.
     */
    public static int uploadRows(int texture, Decoded image, int fromRow, int maxRows, int unit, int format) {
        int rows = Math.min(maxRows, image.height - fromRow);
        if (rows <= 0 || fromRow < 0) {
            return 0;
        }
        Textures.with2D(unit, texture, () -> {
            Uploads.begin(1);
            try {
                ByteBuffer strip = MemoryUtil.memSlice(image.pixels, fromRow * image.width * image.channels,
                        rows * image.width * image.channels);
                GlCalls.texSubImage2D(GL11C.GL_TEXTURE_2D, 0, 0, fromRow, image.width, rows, format,
                        GL11C.GL_UNSIGNED_BYTE, strip);
            } finally {
                Uploads.end();
            }
            if (fromRow + rows >= image.height) {
                GL30C.glGenerateMipmap(GL11C.GL_TEXTURE_2D);
                GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR_MIPMAP_LINEAR);
                if (GL.getCapabilities().GL_EXT_texture_filter_anisotropic) {
                    float max = GL11C.glGetFloat(EXTTextureFilterAnisotropic.GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT);
                    GL11C.glTexParameterf(GL11C.GL_TEXTURE_2D, EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT,
                            Math.min(8f, max));
                }
            }
        });
        return rows;
    }
}
