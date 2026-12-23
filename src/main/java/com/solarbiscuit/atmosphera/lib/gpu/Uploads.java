package com.solarbiscuit.atmosphera.lib.gpu;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL21C;

/**
 * Tight client-memory unpacking around a batch of texture uploads (0.3.23):
 * <pre>
 * Uploads.begin(4);
 * ... AtmosGl.texSubImage3D(...) per section ...
 * Uploads.end();
 * </pre>
 * {@link #begin} unbinds any pixel-unpack buffer and sets row length, skip rows, skip pixels, image height and skip
 * images to 0 and the alignment to the given value. Vanilla leaves row length and skips set after its own uploads,
 * and with them the driver reads past a small buffer.
 * <p>
 * {@link #end} puts back only the unpack buffer binding (one query per batch) and leaves the GL defaults (zeros,
 * alignment 4) instead of reading and restoring the previous values. Checked: vanilla's {@code NativeImage} and
 * NeoVoxy (model bakery, buffer uploads, occlusion traverser) set every unpack value they use before each upload.
 * <p>
 * 0.16.1: {@link GlCalls} and {@link AtmosGl} check every upload here ({@link #guard}): one made outside a batch gets a
 * batch of its own, and one whose buffer is shorter than the region is skipped and logged. Both made the driver read
 * memory that is not ours: an access violation inside the driver, with no Java error to find it by.
 * Render thread only; batches do not nest. Put {@link #end} in a {@code finally}.
 */
public final class Uploads {
    /** {@link #guard}: inside the caller's batch. */
    static final int IN_BATCH = 0;
    /** {@link #guard}: a batch was opened for this upload alone; {@link #release} closes it. */
    static final int OWN_BATCH = 1;
    /** {@link #guard}: the buffer is too short, do not upload. */
    static final int SKIP = 2;
    private static final int MAX_REPORTS = 4;

    private static int savedPbo;
    private static boolean open;
    private static int alignment = 4;
    private static int reports;

    private Uploads() {
    }

    public static void begin(int alignment) {
        if (open) {
            // 0.16.1: the last batch never ended (an exception in it). This threw, and so did every later batch of
            // every mod. Everything is set again below; the buffer bound now is the one to put back.
            report("an upload batch was never ended", true);
        }
        open = true;
        if (alignment != 1 && alignment != 2 && alignment != 4 && alignment != 8) {
            alignment = 1; // 0.18.0 (GPU-039): the only four GL takes; 1 reads any buffer right
        }
        Uploads.alignment = alignment;
        savedPbo = AtmosGl.getInteger(GL21C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        if (savedPbo != 0) {
            GlCalls.bindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, 0);
        }
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, 0);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, 0);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, 0);
        GL11C.glPixelStorei(GL12C.GL_UNPACK_IMAGE_HEIGHT, 0);
        GL11C.glPixelStorei(GL12C.GL_UNPACK_SKIP_IMAGES, 0);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, alignment);
    }

    public static void end() {
        if (!open) {
            return;
        }
        open = false;
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, 4);
        if (savedPbo != 0) {
            GlCalls.bindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, savedPbo);
        }
    }

    /**
     * Before an upload of {@code w * h * d} texels from {@code bytes} bytes of our memory (0.16.1). Returns
     * {@link #IN_BATCH}, {@link #OWN_BATCH} or {@link #SKIP}; give it to {@link #release} after the upload.
     */
    static int guard(int w, int h, int d, int format, int type, long bytes) {
        int align = open ? alignment : 1;
        long needed = bytesNeeded(w, h, d, GlCalls.texelBytes(format, type), align);
        if (bytes < needed) {
            report("skipped an upload of " + w + "x" + h + "x" + d + " (format 0x" + Integer.toHexString(format)
                    + ", type 0x" + Integer.toHexString(type) + "): it reads " + needed + " bytes, the buffer has "
                    + bytes, true);
            return SKIP;
        }
        if (open) {
            return IN_BATCH;
        }
        report("an upload outside Uploads.begin/end was given its own batch", false);
        begin(1);
        return OWN_BATCH;
    }

    static void release(int guard) {
        if (guard == OWN_BATCH) {
            end();
        }
    }

    /** What the driver reads: every row but the last is padded to the alignment. */
    static long bytesNeeded(int w, int h, int d, int texelBytes, int alignment) {
        if (w <= 0 || h <= 0 || d <= 0) {
            return 0L;
        }
        long row = (long) w * texelBytes;
        long stride = (row + alignment - 1) / alignment * alignment;
        return stride * ((long) h * d - 1) + row;
    }

    /**
     * Before a texture is allocated without data (0.16.1): with a pixel-unpack buffer bound, a null pointer means
     * "from offset 0 of that buffer", not "no data". Unbinds it and returns it for {@link #afterAllocate}.
     */
    static int beforeAllocate() {
        if (open) {
            return 0;
        }
        int bound = AtmosGl.getInteger(GL21C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        if (bound != 0) {
            GlCalls.bindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, 0);
        }
        return bound;
    }

    static void afterAllocate(int bound) {
        if (bound != 0) {
            GlCalls.bindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, bound);
        }
    }

    private static void report(String what, boolean error) {
        if (reports >= MAX_REPORTS) {
            return;
        }
        reports++;
        Throwable caller = new Throwable("caller");
        if (error) {
            com.solarbiscuit.atmosphera.lib.AtmospheraLib.LOGGER.error("Texture uploads: {}", what, caller);
        } else {
            com.solarbiscuit.atmosphera.lib.AtmospheraLib.LOGGER.warn("Texture uploads: {}", what, caller);
        }
    }
}
