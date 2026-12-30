package com.solarbiscuit.atmosphera.lib.gpu;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import net.minecraftforge.fml.loading.FMLPaths;
import org.lwjgl.opengl.ARBPipelineStatisticsQuery;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GLCapabilities;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Measurement build counters (0.13.14, "Audacity" audit): CPU time, draw calls, GL state calls, GL state reads and
 * fragment-shader invocations per section, for every {@link GpuTimers} section (post passes, terrain passes, LOD
 * draws, scene copies, the mods' own sub-sections) plus a whole-frame {@code frame} row.
 * <ul>
 *   <li><b>CPU:</b> {@code System.nanoTime} from {@code begin} to {@code end}, summed over every call in a frame
 *       (unlike the GPU timer, which keeps one measurement a frame).</li>
 *   <li><b>Draws:</b> the family's fullscreen draws ({@link GlslPrograms#drawFullscreen}), vanilla's
 *       {@code VertexBuffer.draw} (every vanilla/entity/GUI draw) and Xenon's multi-draw batches (one per chunk
 *       region; counted as the batch's draw count). NeoVoxy's indirect LOD draws and Distant Horizons' own draws are
 *       not visible here (their sections still get CPU time).</li>
 *   <li><b>State calls / reads:</b> {@link GlStateSnapshot} saves and restores and every counted
 *       {@link AtmosGl} query (glGet*, glIsEnabled). Raw GL calls made elsewhere are not counted.</li>
 *   <li><b>Fragment invocations:</b> {@code GL_FRAGMENT_SHADER_INVOCATIONS} (GL 4.6 or
 *       ARB_pipeline_statistics_query), for the outermost active section only (one query per target can be active),
 *       read three frames late like the GPU timers. Shows passes that shade pixels for nothing.</li>
 *   <li><b>Debug groups:</b> each section is a {@code KHR_debug} group (GL 4.3), so an external frame capture
 *       (RenderDoc, Radeon tools) shows the family's passes by name.</li>
 * </ul>
 * <p>
 * 0.16.0: the family's GL work per mod (draws, binds, uploaded bytes; {@link GlCalls}) goes to
 * {@code logs/atmospheralib-gl.csv} ({@code time,mod,frames,draws,tex_binds,buf_binds,prog_binds,fbo_binds,vao_binds,
 * tex_upload_b,buf_upload_b}, per frame). A call belongs to the mod of the innermost open section, else to the mod that
 * created the object. The {@code pack} row holds vanilla's and Xenon's draws and their mesh uploads; their binds are not
 * visible here. Memory per mod: {@link MemoryReport}.
 * <p>
 * Counts go to the innermost open section and to {@code frame}. Every 10 s the per-frame averages go to
 * {@code logs/atmospheralib-cpu.csv} ({@code time,section,frames,cpu_ms_avg,draws,state_calls,gl_reads,fs_invocations};
 * each value is per frame in which the section ran). Off unless {@code general.perf_counters} is on. Render thread.
 */
public final class PerfCounters {
    private static final int RING = 4;
    private static final int MAX_DEPTH = 32;
    private static final long WINDOW_NANOS = 10_000_000_000L;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final Map<String, Section> SECTIONS = new LinkedHashMap<>();
    private static final Map<String, Section> LOOKUP = new HashMap<>();
    private static final Section FRAME = new Section("frame");
    private static final Section[] OPEN = new Section[MAX_DEPTH];
    private static final boolean[] PUSHED = new boolean[MAX_DEPTH];
    private static int depth;

    /** Read on hot paths (draw counters in mixins): a plain static, set on the render thread. */
    public static boolean enabled;
    private static long frame;
    private static long windowStart;
    private static long frameStart;
    private static int pipeline = -1;
    private static boolean debugGroups;
    private static Section queryOwner;

    private static final int DRAWS = 0;
    private static final int TEX_BINDS = 1;
    private static final int BUF_BINDS = 2;
    private static final int PROG_BINDS = 3;
    private static final int FBO_BINDS = 4;
    private static final int VAO_BINDS = 5;
    private static final int TEX_BYTES = 6;
    private static final int BUF_BYTES = 7;
    private static final String GL_HEADER = "time,mod,frames,draws,tex_binds,buf_binds,prog_binds,fbo_binds,vao_binds,"
            + "tex_upload_b,buf_upload_b\n";
    /** GL work per mod ({@link Owners}) since the window began, by the constants above. */
    private static final long[][] GL_WORK = new long[Owners.COUNT][8];
    private static int glFrames;
    private static String lastGl = "";

    private PerfCounters() {
    }

    public static void setEnabled(boolean value) {
        if (enabled && !value) {
            deleteAll();
        }
        enabled = value && !com.solarbiscuit.atmosphera.lib.client.AtmosClient.stopped();
    }

    public static boolean isEnabled() {
        return enabled;
    }

    /** From {@link GpuTimers#begin}. */
    static void begin(String name) {
        Section s = LOOKUP.get(name);
        if (s == null) {
            s = new Section(name);
            LOOKUP.put(name, s);
            SECTIONS.put(name, s);
        }
        if (depth < MAX_DEPTH) {
            OPEN[depth] = s;
            PUSHED[depth] = debugGroups;
            depth++;
            if (debugGroups) { // 0.18.0: only what end() can pop again
                GL43C.glPushDebugGroup(GL43C.GL_DEBUG_SOURCE_APPLICATION, 0, name);
            }
        }
        if (queryOwner == null && pipelineStats()) {
            s.beginQuery();
            queryOwner = s;
        }
        s.started = System.nanoTime();
    }

    /** From {@link GpuTimers#end}. Ends the innermost open section with that name (and any left open above it). */
    static void end(String name) {
        long now = System.nanoTime();
        for (int i = depth - 1; i >= 0; i--) {
            if (OPEN[i].name.equals(name)) {
                while (depth > i) {
                    depth--;
                    close(OPEN[depth], now, PUSHED[depth]);
                    OPEN[depth] = null;
                }
                return;
            }
        }
    }

    private static void close(Section s, long now, boolean pushed) {
        if (s.started != 0) {
            s.cpuNanos += now - s.started;
            s.started = 0;
            s.ranThisFrame = true;
        }
        if (queryOwner == s) {
            s.endQuery();
            queryOwner = null;
        }
        if (pushed) {
            GL43C.glPopDebugGroup();
        }
    }

    /** A draw call of the family (or {@code n} draws of one multi-draw). */
    public static void draw(int n) {
        if (enabled) {
            countDraws(n);
            GL_WORK[mod(Owners.LIB)][DRAWS] += n;
        }
    }

    /** 0.16.0: draws of vanilla or the terrain renderer. */
    public static void packDraw(int n) {
        if (enabled) {
            countDraws(n);
            GL_WORK[Owners.PACK][DRAWS] += n;
        }
    }

    private static boolean inPackCopy;

    /**
     * 0.18.0 (MIXOPT-006): a copy into Xenon's staging buffer begins; when that is full it hands the same bytes on to the
     * fallback buffer, whose call must not count them again. {@link #packCopyDone} at its end.
     */
    public static void packCopy(long bytes) {
        if (!inPackCopy) {
            inPackCopy = true;
            packUpload(bytes);
        }
    }

    public static void packCopyDone() {
        inPackCopy = false;
    }

    /** 0.16.0: mesh bytes vanilla or the terrain renderer sends to the GPU. */
    public static void packUpload(long bytes) {
        if (enabled) {
            GL_WORK[Owners.PACK][BUF_BYTES] += bytes;
        }
    }

    private static void countDraws(int n) {
        FRAME.draws += n;
        if (depth > 0) {
            OPEN[depth - 1].draws += n;
        }
    }

    /** The mod whose pass is running; inside a terrain section, or outside any, the one given. */
    private static int mod(int otherwise) {
        int section = depth > 0 ? OPEN[depth - 1].mod : Owners.PACK;
        return section == Owners.PACK ? otherwise : section;
    }

    static void bindTexture(int texture) {
        GL_WORK[mod(GpuResources.modOf(GpuResources.Type.TEXTURE, texture))][TEX_BINDS]++;
    }

    static void bindBuffer(int buffer) {
        GL_WORK[mod(GpuResources.modOf(GpuResources.Type.BUFFER, buffer))][BUF_BINDS]++;
    }

    static void useProgram(int program) {
        GL_WORK[mod(GpuResources.modOf(GpuResources.Type.PROGRAM, program))][PROG_BINDS]++;
    }

    static void bindFramebuffer(int framebuffer) {
        GL_WORK[mod(GpuResources.modOf(GpuResources.Type.FRAMEBUFFER, framebuffer))][FBO_BINDS]++;
    }

    static void bindVertexArray(int array) {
        GL_WORK[mod(GpuResources.modOf(GpuResources.Type.VERTEX_ARRAY, array))][VAO_BINDS]++;
    }

    static void uploadTexture(int texture, long bytes) {
        GL_WORK[mod(GpuResources.modOf(GpuResources.Type.TEXTURE, texture))][TEX_BYTES] += bytes;
    }

    static void uploadBoundTexture(long bytes) {
        uploadTexture(GlCalls.boundTexture, bytes);
    }

    static void uploadBuffer(long bytes) {
        GL_WORK[mod(GpuResources.modOf(GpuResources.Type.BUFFER, GlCalls.boundBuffer))][BUF_BYTES] += bytes;
    }

    /** {@code n} GL state-setting calls. */
    public static void state(int n) {
        if (enabled) {
            FRAME.states += n;
            if (depth > 0) {
                OPEN[depth - 1].states += n;
            }
        }
    }

    /** One GL state read (glGet*, glIsEnabled): a possible driver round trip. */
    public static void read() {
        if (enabled) {
            FRAME.reads++;
            if (depth > 0) {
                OPEN[depth - 1].reads++;
            }
        }
    }

    /** Once a frame from {@code AtmosClient.startFrame}, after {@link GpuTimers#newFrame}. */
    public static void newFrame() {
        if (!enabled) {
            return;
        }
        long now = System.nanoTime();
        inPackCopy = false; // 0.24.0: a copy that threw never said it was done, and nothing was counted after it
        // Sections a pass left open (an exception, or an end that never ran) close at the frame's end.
        while (depth > 0) {
            depth--;
            close(OPEN[depth], now, PUSHED[depth]);
            OPEN[depth] = null;
        }
        if (frameStart != 0) {
            FRAME.cpuNanos += now - frameStart;
            FRAME.ranThisFrame = true;
        }
        frameStart = now;
        frame++;
        glFrames++;
        FRAME.endFrame();
        for (Section s : SECTIONS.values()) {
            s.endFrame();
            s.collect();
        }
        debugGroups = debugGroupsAvailable();
        if (windowStart == 0) {
            windowStart = now;
            JvmStats.start();
        } else if (now - windowStart >= WINDOW_NANOS) {
            double seconds = (now - windowStart) / 1.0e9;
            windowStart = now;
            writeWindow();
            JvmStats.window(LocalDateTime.now().format(TIME), seconds);
        }
    }

    /** "frame: 4.1 ms CPU, 812 draws, 240 state, 31 reads" style summary of the last window, for the status. */
    public static String describe() {
        StringBuilder b = new StringBuilder("Perf counters (last 10 s, per frame): ");
        appendShort(b, FRAME);
        for (Section s : SECTIONS.values()) {
            if (s.lastCpuMs > 0.0005 || s.lastDraws > 0) {
                b.append(" | ");
                appendShort(b, s);
            }
        }
        return b.append(lastGl).toString();
    }

    private static void appendShort(StringBuilder b, Section s) {
        b.append(s.name).append(' ').append(String.format(java.util.Locale.ROOT, "%.3f ms", s.lastCpuMs));
        if (s.lastDraws > 0) {
            b.append(String.format(java.util.Locale.ROOT, " %.0fd", s.lastDraws));
        }
        if (s.lastReads > 0) {
            b.append(String.format(java.util.Locale.ROOT, " %.1fr", s.lastReads));
        }
    }

    public static void deleteAll() {
        // 0.18.0 (GPU-022): switched off inside a section: its query ends and its debug group is popped first
        long now = System.nanoTime();
        while (depth > 0) {
            depth--;
            close(OPEN[depth], now, PUSHED[depth]);
        }
        for (Section s : SECTIONS.values()) {
            s.deleteQueries();
        }
        SECTIONS.clear();
        LOOKUP.clear();
        java.util.Arrays.fill(OPEN, null);
        depth = 0;
        enabled = false; // 0.24.0: also at the shutdown, where frames still come
        inPackCopy = false;
        queryOwner = null;
        frameStart = 0;
        windowStart = 0;
        clearGl();
    }

    private static void clearGl() {
        for (long[] work : GL_WORK) {
            java.util.Arrays.fill(work, 0);
        }
        glFrames = 0;
    }

    private static boolean pipelineStats() {
        if (pipeline < 0) {
            try {
                GLCapabilities caps = GL.getCapabilities();
                pipeline = caps.OpenGL46 || caps.GL_ARB_pipeline_statistics_query ? 1 : 0;
            } catch (IllegalStateException noContext) {
                return false;
            }
        }
        return pipeline == 1;
    }

    private static boolean debugGroupsAvailable() {
        try {
            GLCapabilities caps = GL.getCapabilities();
            return caps.OpenGL43 || caps.GL_KHR_debug;
        } catch (IllegalStateException noContext) {
            return false;
        }
    }

    private static void writeWindow() {
        StringBuilder lines = new StringBuilder();
        String time = LocalDateTime.now().format(TIME);
        FRAME.closeWindow(lines, time);
        for (Section s : SECTIONS.values()) {
            s.closeWindow(lines, time);
        }
        String rows = lines.toString();
        String gl = glWindow(time);
        WRITER.execute(() -> {
            append("atmospheralib-cpu.csv", CPU_HEADER, rows);
            append("atmospheralib-gl.csv", GL_HEADER, gl);
        });
        MemoryReport.window(time);
    }

    private static String glWindow(String time) {
        StringBuilder rows = new StringBuilder();
        StringBuilder shown = new StringBuilder(" || GL per frame:");
        double n = Math.max(glFrames, 1);
        for (int m = 0; m < Owners.COUNT; m++) {
            long[] work = GL_WORK[m];
            rows.append(time).append(',').append(Owners.NAMES[m]).append(',').append(glFrames);
            for (long value : work) {
                rows.append(String.format(java.util.Locale.ROOT, ",%.2f", value / n));
            }
            rows.append('\n');
            long binds = work[TEX_BINDS] + work[BUF_BINDS] + work[PROG_BINDS] + work[FBO_BINDS] + work[VAO_BINDS];
            if (work[DRAWS] + binds > 0) {
                shown.append(String.format(java.util.Locale.ROOT, " %s %.0f draws %.0f binds %.1f KB up", Owners.NAMES[m],
                        work[DRAWS] / n, binds / n, (work[TEX_BYTES] + work[BUF_BYTES]) / n / 1024));
            }
        }
        lastGl = shown.toString();
        clearGl();
        return rows.toString();
    }

    static final java.util.concurrent.ExecutorService WRITER =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "atmospheralib-cpu-csv");
                t.setDaemon(true);
                return t;
            });

    private static final String CPU_HEADER = "time,section,frames,cpu_ms_avg,draws,state_calls,gl_reads,fs_invocations\n";

    /** A row for one of the CSVs in {@code logs/}, written on the writer thread. */
    static void log(String name, String header, String row) {
        WRITER.execute(() -> append(name, header, row));
    }

    private static void append(String name, String header, String rows) {
        try {
            Path file = FMLPaths.GAMEDIR.get().resolve("logs").resolve(name);
            if (!Files.exists(file)) {
                Files.writeString(file, header);
            }
            Files.writeString(file, rows, StandardOpenOption.APPEND);
        } catch (IOException e) {
            AtmospheraLib.LOGGER.debug("Could not write {}: {}", name, e.toString());
        }
    }

    private static final class Section {
        private final String name;
        private final int mod;
        private long started;
        private boolean ranThisFrame;
        private long cpuNanos;
        private long draws;
        private long states;
        private long reads;
        // Window totals.
        private long frames;
        private long wCpuNanos;
        private long wDraws;
        private long wStates;
        private long wReads;
        private long wFsFrames;
        private long wFs;
        private double lastCpuMs;
        private double lastDraws;
        private double lastReads;
        // Pipeline-statistics ring.
        private int[] queries;
        private final long[] issuedFrame = {-1, -1, -1, -1};
        private final boolean[] ended = new boolean[RING];

        Section(String name) {
            this.name = name;
            this.mod = Owners.ofSection(name);
        }

        void endFrame() {
            if (ranThisFrame || draws > 0 || states > 0 || reads > 0) {
                frames++;
                wCpuNanos += cpuNanos;
                wDraws += draws;
                wStates += states;
                wReads += reads;
            }
            ranThisFrame = false;
            cpuNanos = draws = states = reads = 0;
        }

        void beginQuery() {
            int slot = (int) (frame % RING);
            if (issuedFrame[slot] >= 0) {
                return; // counted this frame already, or the GPU is still at the last one (0.18.0)
            }
            if (queries == null) {
                queries = new int[RING];
                for (int i = 0; i < RING; i++) {
                    queries[i] = GpuResources.query("perf counter " + name);
                }
            }
            issuedFrame[slot] = frame;
            ended[slot] = false;
            GL15C.glBeginQuery(ARBPipelineStatisticsQuery.GL_FRAGMENT_SHADER_INVOCATIONS_ARB, queries[slot]);
        }

        void endQuery() {
            int slot = (int) (frame % RING);
            if (issuedFrame[slot] == frame && !ended[slot]) {
                GL15C.glEndQuery(ARBPipelineStatisticsQuery.GL_FRAGMENT_SHADER_INVOCATIONS_ARB);
                ended[slot] = true;
            }
        }

        void collect() {
            if (queries == null) {
                return;
            }
            for (int slot = 0; slot < RING; slot++) {
                long issued = issuedFrame[slot];
                if (issued < 0 || frame - issued < RING - 1) {
                    continue;
                }
                if (!ended[slot]) {
                    issuedFrame[slot] = -1;
                    continue;
                }
                if (GL15C.glGetQueryObjecti(queries[slot], GL15C.GL_QUERY_RESULT_AVAILABLE) == 0) {
                    continue;
                }
                wFs += org.lwjgl.opengl.GL33C.glGetQueryObjecti64(queries[slot], GL15C.GL_QUERY_RESULT);
                wFsFrames++;
                issuedFrame[slot] = -1;
            }
        }

        void closeWindow(StringBuilder lines, String time) {
            if (frames == 0) {
                lastCpuMs = lastDraws = lastReads = 0;
                return;
            }
            lastCpuMs = wCpuNanos / 1.0e6 / frames;
            lastDraws = (double) wDraws / frames;
            lastReads = (double) wReads / frames;
            double fs = wFsFrames == 0 ? 0.0 : (double) wFs / wFsFrames;
            lines.append(time).append(',').append(name).append(',').append(frames).append(',')
                    .append(String.format(java.util.Locale.ROOT, "%.4f,%.2f,%.2f,%.2f,%.0f\n", lastCpuMs, lastDraws,
                            (double) wStates / frames, lastReads, fs));
            frames = wCpuNanos = wDraws = wStates = wReads = wFsFrames = wFs = 0;
        }

        void deleteQueries() {
            if (queries != null) {
                for (int q : queries) {
                    GpuResources.deleteQuery(q);
                }
                queries = null;
            }
        }
    }
}
