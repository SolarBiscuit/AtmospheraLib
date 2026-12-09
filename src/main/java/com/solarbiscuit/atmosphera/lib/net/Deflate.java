package com.solarbiscuit.atmosphera.lib.net;

import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Small deflate helper for packed fields (0.11.9, the synoptic cloud field's keyframes and save tiles). Safe from any
 * thread: each thread keeps its own {@link Deflater}, {@link Inflater} and scratch buffers, so a call allocates only
 * its result.
 * <p>
 * {@code stride} enables a "sub" filter before deflating: each byte is stored as its difference to the byte
 * {@code stride} places before it (the same channel of the previous cell, for interleaved data). Slowly varying
 * fields deflate about 10% smaller (synoptic P0). 0 means no filter. {@link #inflate} undoes it with the same stride.
 */
public final class Deflate {
    private static final ThreadLocal<State> STATE = ThreadLocal.withInitial(State::new);

    private Deflate() {
    }

    /** Deflates {@code raw[off, off + len)}; {@code level} 0-9 (1 is fast and nearly as small for fields). */
    public static byte[] deflate(byte[] raw, int off, int len, int level, int stride) {
        if (off < 0 || len < 0 || off + len > raw.length) {
            throw new IndexOutOfBoundsException("deflate " + off + "+" + len + " of " + raw.length);
        }
        State s = STATE.get();
        byte[] in = raw;
        int inOff = off;
        if (stride > 0) {
            in = s.scratch(len);
            inOff = 0;
            for (int i = 0; i < len; i++) {
                in[i] = (byte) (i < stride ? raw[off + i] : raw[off + i] - raw[off + i - stride]);
            }
        }
        Deflater d = s.deflater;
        d.reset();
        d.setLevel(Math.max(0, Math.min(9, level)));
        d.setInput(in, inOff, len);
        d.finish();
        byte[] out = s.out(len + (len >> 3) + 64);
        int n = 0;
        while (!d.finished()) {
            if (n == out.length) {
                out = s.grow();
            }
            n += d.deflate(out, n, out.length - n);
        }
        return Arrays.copyOf(out, n);
    }

    /**
     * Inflates into a new array of exactly {@code expected} bytes. Throws {@link DataFormatException} when the data
     * is corrupt, ends early, or holds more than {@code expected} bytes (a bad or hostile packet never makes it
     * allocate more than the caller allows).
     */
    public static byte[] inflate(byte[] packed, int expected, int stride) throws DataFormatException {
        State s = STATE.get();
        Inflater f = s.inflater;
        f.reset();
        f.setInput(packed);
        byte[] out = new byte[expected];
        int n = 0;
        while (n < expected) {
            int got = f.inflate(out, n, expected - n);
            if (got == 0) {
                // Finished early, truncated (needs input) or wants a dictionary: never more to come.
                throw new DataFormatException("inflated " + n + " of " + expected + " bytes");
            }
            n += got;
        }
        if (!f.finished()) {
            // Exactly full but the stream goes on: more data than allowed, or no end marker yet.
            byte[] probe = s.out(1);
            if (f.inflate(probe, 0, 1) != 0 || !f.finished()) {
                throw new DataFormatException("more than " + expected + " bytes");
            }
        }
        if (stride > 0) {
            for (int i = stride; i < expected; i++) {
                out[i] = (byte) (out[i] + out[i - stride]);
            }
        }
        return out;
    }

    private static final class State {
        final Deflater deflater = new Deflater();
        final Inflater inflater = new Inflater();
        byte[] scratch = new byte[0];
        byte[] out = new byte[0];

        byte[] scratch(int n) {
            if (scratch.length < n) {
                scratch = new byte[n];
            }
            return scratch;
        }

        byte[] out(int n) {
            if (out.length < n) {
                out = new byte[n];
            }
            return out;
        }

        byte[] grow() {
            out = Arrays.copyOf(out, out.length * 2);
            return out;
        }
    }
}
