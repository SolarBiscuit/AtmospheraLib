package com.solarbiscuit.atmosphera.lib.world;

import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.compat.lod.LodUnits;
import com.solarbiscuit.atmosphera.lib.compat.voxy.VoxyBridge;
import com.solarbiscuit.atmosphera.lib.gpu.AtmosGl;
import com.solarbiscuit.atmosphera.lib.gpu.GpuResources;
import com.solarbiscuit.atmosphera.lib.gpu.NativeMemory;
import com.solarbiscuit.atmosphera.lib.gpu.Textures;
import com.solarbiscuit.atmosphera.lib.gpu.Uploads;
import com.solarbiscuit.atmosphera.lib.util.LatestQueue;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;

import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 0.12.0 (NV-8): one shared field of distant terrain heights for the whole family, so each mod no longer keeps its own
 * copy of NeoVoxy's column reports (Lumis's far shadows built one; Torrente used a fixed LOD water depth instead).
 * <p>
 * For 8-block cells, 2048 blocks across around the camera, it holds the top of the highest shadow-casting voxel and
 * the top of the highest water voxel ({@link VoxyBridge.LodColumns}, NeoVoxy API 4). NeoVoxy reports a section only
 * when it builds the section's mesh, so the cells are kept in world-anchored tiles (32x32 cells) within
 * {@value #KEEP_BLOCKS} blocks and the window is refilled from them when the camera moves. Per cell the finest LOD level
 * that reported it wins; within a level the highest section, and a section reporting nothing clears what it gave
 * before. Tops and water tops follow that rule separately.
 * <p>
 * <b>Use:</b> {@link #acquire} while a feature needs it and {@link #release} when done (the field stops and frees
 * everything once nobody holds it). Then {@link #topAt}/{@link #waterTopAt} on the CPU, {@link #texture} on the GPU:
 * RG32F {@value #N}x{@value #N}, toroidal (texel = cell & 255), r top and g water top in world y, below -1000 where
 * unknown. LOD shaders include {@link #GLSL_DECL} and call {@code atmos_lodTerrainAt}; the lib binds the texture before
 * every LOD draw.
 * <p>
 * 0.12.1: the lib drives the field itself ({@link #frame}, at the frame start): it follows the camera, keeps the texture
 * current and asks NeoVoxy for one rebuild when the field starts and after a level change (reports come only from
 * builds). Users no longer call {@link #update} or ask for that rebuild. Derived data is rebuilt when {@link #uploads}
 * changes, against the uploaded window center ({@link #uploadedCenterCellX}).
 * <p>
 * 0.13.0: Distant Horizons is a source too ({@code compat.dh.DhTerrainFeed}: one column of DH's terrain repository per
 * cell, read on a worker thread and handed in with {@link #offerCell}). Render thread, except the reports.
 */
public final class LodTerrain {
    public static final int CELL = 8;
    public static final int N = 256;
    private static final int TILE = 32;
    private static final int KEEP_BLOCKS = 3072;
    private static final int RECENTER_CELLS = 16;
    private static final int REPORT_BUDGET = 512;
    private static final long UPLOAD_INTERVAL_NS = 200_000_000L;
    private static final short NONE = Short.MIN_VALUE;
    private static final byte NO_LOD = (byte) 127;
    private static final float EMPTY = -1e4f;

    /**
     * 0.14.0: up to 32x32 cells (levels 0-3) the section comes already reduced to its cells (world y or NONE, reduced
     * on the offering thread); at level 4 a voxel spans two cells, so the reduced grid would be larger than the
     * section and the raw 32x32 columns are kept ({@code cells > 32}) for apply() to reduce.
     */
    private record Report(int lod, int sx, int sy, int sz, int cells, short[] top, short[] water) {
    }

    private static final class Tile {
        final short[] top = new short[TILE * TILE];
        final byte[] topLod = new byte[TILE * TILE];
        final short[] topSy = new short[TILE * TILE];
        final short[] water = new short[TILE * TILE];
        final byte[] waterLod = new byte[TILE * TILE];
        final short[] waterSy = new short[TILE * TILE];

        Tile() {
            Arrays.fill(top, NONE);
            Arrays.fill(water, NONE);
            Arrays.fill(topLod, NO_LOD);
            Arrays.fill(waterLod, NO_LOD);
        }
    }

    private static final LatestQueue<Report> REPORTS = new LatestQueue<>();
    /** 0.13.0: Distant Horizons cells (world y tops per cell), keyed by cell. */
    private record Cell(int x, int z, short top, short water, int epoch) {
    }

    private static final LatestQueue<Cell> CELLS = new LatestQueue<>();
    private static final int CELL_BUDGET = 4096;
    /** DH cells are the finest source (level 0) and replace what they gave before (one fixed "section"). */
    private static final short DH_SECTION = Short.MIN_VALUE + 1;
    private static final Long2ObjectOpenHashMap<Tile> TILES = new Long2ObjectOpenHashMap<>();
    private static final Set<String> USERS = new LinkedHashSet<>();
    private static volatile boolean wanted;
    private static boolean hooked;
    private static long updatedFrame = Long.MIN_VALUE;

    private static int centerCellX = Integer.MIN_VALUE;
    private static int centerCellZ;
    /**
     * 0.13.12 (TA-10.2): the window center for the mesh threads, (x &lt;&lt; 32 | z) in cells, {@link #NO_CENTER} for none;
     * one volatile long, so x and z are never torn apart.
     */
    private static final long NO_CENTER = Long.MIN_VALUE;
    private static volatile long sharedCenter = NO_CENTER;
    /** A section this much (blocks) past the kept range is still taken: the camera may move before it is applied. */
    private static final int OFFER_MARGIN = RECENTER_CELLS * CELL;
    /** Interleaved (top, water) per texel, toroidal. */
    private static float[] window;
    private static final boolean[] DIRTY_ROWS = new boolean[N];
    private static boolean allDirty;
    private static boolean dirty;
    private static long revision;

    private static boolean textureWanted;
    private static int texture;
    private static FloatBuffer upload;
    private static long uploadedAt;
    private static long uploadedRevision = -1;
    /** 0.12.1: texture uploads so far, and the window center the texture holds (it lags the CPU window by &lt;= 200 ms). */
    private static long uploads;
    private static int uploadedCellX = Integer.MIN_VALUE;
    private static int uploadedCellZ;
    /** 0.12.1: ask NeoVoxy for one rebuild at the next frame (the field started or the level changed). */
    private static volatile boolean rebuildWanted;

    private static long applied;
    private static long cellsSet;

    private LodTerrain() {
    }

    // ---- users ---------------------------------------------------------------------------------------------------

    /**
     * {@code user} needs the field. True when this started it. Since 0.12.1 the lib asks NeoVoxy for the rebuild that
     * makes every section report, so callers need not act on the result. Any thread (render thread usually).
     */
    public static synchronized boolean acquire(String user) {
        hook();
        boolean started = USERS.isEmpty();
        USERS.add(user);
        if (started) {
            wanted = true;
            window = new float[N * N * 2];
            Arrays.fill(window, EMPTY);
            centerCellX = Integer.MIN_VALUE;
            sharedCenter = NO_CENTER;
            rebuildWanted = true;
        }
        return started && available();
    }

    public static synchronized void release(String user) {
        if (USERS.remove(user) && USERS.isEmpty()) {
            stop();
        }
    }

    /** 0.19.0: the game closes: the worker ends and the field is freed, whoever still holds it. Render thread. */
    public static synchronized void shutdown() {
        if (!USERS.isEmpty()) {
            USERS.clear();
            stop();
        }
    }

    /** NeoVoxy reports column tops (API 4) and someone holds the field. */
    public static boolean running() {
        return wanted && available();
    }

    public static boolean available() {
        return VoxyBridge.lodColumnsAvailable() || com.solarbiscuit.atmosphera.lib.compat.dh.DhTerrainFeed.available();
    }

    private static void hook() {
        if (hooked) {
            return;
        }
        hooked = true;
        AtmosClient.onLeaveLevel(LodTerrain::clear);
        VoxyBridge.addBeforeLodDraw(LodTerrain::bindForLods);
    }

    /** Before every LOD draw: the live texture on {@link LodUnits#LOD_TERRAIN} for {@link #GLSL_DECL}. */
    private static void bindForLods() {
        if (texture != 0 && uploadedRevision >= 0 && running()) {
            AtmosGl.bindTextureUnit(LodUnits.LOD_TERRAIN, GL11C.GL_TEXTURE_2D, texture);
        }
    }

    /** Mesh threads (from {@code VoxyBridge}): whether column reports are wanted. */
    public static boolean wanted() {
        return wanted;
    }

    /** Mesh threads (from {@code VoxyBridge}): one section's column tops; copied. */
    public static void offer(int lod, int sx, int sy, int sz, short[] top, short[] water) {
        if (!wanted || lod > 6) {
            return; // a section over 2048 blocks wide adds nothing the window could hold
        }
        // 0.13.12 (TA-10.2): a section wholly outside the kept range is dropped here, before its arrays are copied
        // (merge() would drop every cell of it later anyway).
        long center = sharedCenter;
        if (center != NO_CENTER) {
            int size = 32 << lod;
            int ox = (sx << 5) << lod;
            int oz = (sz << 5) << lod;
            int cx = (int) (center >> 32) * CELL;
            int cz = (int) center * CELL;
            int dx = Math.max(Math.max(ox - cx, cx - (ox + size - 1)), 0);
            int dz = Math.max(Math.max(oz - cz, cz - (oz + size - 1)), 0);
            if (dx > KEEP_BLOCKS + OFFER_MARGIN || dz > KEEP_BLOCKS + OFFER_MARGIN) {
                return;
            }
        }
        // 0.14.0 (PF-LIB-11): the section is reduced to its cells here, on the mesh thread, instead of copying two
        // 32x32 arrays for the render thread to reduce (1.7 % of render-thread samples, 3.4 MB/s in the audit). A
        // section of more than 64x64 cells (level 5 and up) was always dropped by apply(); now before any work.
        int voxel = 1 << lod;
        int cells = Math.max(1, 32 * voxel / CELL);
        if (cells > 64) {
            return;
        }
        int baseY = (sy << 5) << lod;
        // 0.12.1: either array may be missing (a backend without water tops)
        Report report = cells > 32
                ? new Report(lod, sx, sy, sz, cells, top == null ? null : top.clone(), water == null ? null : water.clone())
                : new Report(lod, sx, sy, sz, cells, reduce(top, voxel, cells, baseY), reduce(water, voxel, cells, baseY));
        REPORTS.offer(com.solarbiscuit.atmosphera.lib.compat.lod.LodSectionKey.of(lod, sx, sy, sz), report);
    }

    private static short[] reduce(short[] in, int voxel, int cells, int baseY) {
        short[] out = new short[cells * cells];
        Arrays.fill(out, NONE);
        aggregate(in, out, voxel, cells, baseY);
        return out;
    }

    private static final short[] SCRATCH_TOP = new short[64 * 64];
    private static final short[] SCRATCH_WATER = new short[64 * 64];

    /**
     * 0.13.0: one cell's (top, water top) in world y, {@link Short#MIN_VALUE} for none, from a source that reads whole
     * columns (Distant Horizons). Replaces what that source gave the cell before. Any thread.
     */
    public static void offerCell(int cellX, int cellZ, short top, short water) {
        offerCell(cellX, cellZ, top, water, epoch);
    }

    /** 0.18.0: like the other one, for a reader on its own thread: {@code epoch} is {@link #epoch} from before it read. */
    public static void offerCell(int cellX, int cellZ, short top, short water, int epoch) {
        if (!wanted || epoch != LodTerrain.epoch) {
            return;
        }
        CELLS.offer((long) cellX << 32 | (cellZ & 0xFFFFFFFFL), new Cell(cellX, cellZ, top, water, epoch));
    }

    // ---- per frame -----------------------------------------------------------------------------------------------

    /**
     * 0.12.1: the lib's step at the frame start ({@code AtmosClient}): while someone holds the field and NeoVoxy reports
     * columns, keeps the texture, asks for the start-up rebuild (not while the level is being left: the renderer is
     * shutting down) and follows the camera. Render thread.
     */
    public static void frame() {
        if (!running()) {
            return;
        }
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        net.minecraft.client.multiplayer.ClientLevel level = mc.level;
        if (level == null || AtmosClient.leaving(level)) {
            return;
        }
        texture();
        if (rebuildWanted) {
            rebuildWanted = false;
            if (VoxyBridge.lodColumnsAvailable()) {
                // 0.17.4: a remesh in place, not a renderer rebuild. NeoVoxy builds its renderer at join before the
                // field is held, so the sections built until then never reported; the rebuild threw away that
                // renderer 2-3 s after it was made, and NeoVoxy logged "Tried executing on a dead service" for the
                // mesh jobs still being offered to it (RatPack 2.9, 2026-12-15). NeoVoxy before 1.47.2 still rebuilds;
                // 0.20.0: NeoVoxy 1.49.0 only reports, without meshing anything
                VoxyBridge.requestSectionRemesh("AtmospheraLib LOD terrain: collect distant terrain heights");
            }
            com.solarbiscuit.atmosphera.lib.compat.dh.DhTerrainFeed.restart();
        }
        net.minecraft.world.phys.Vec3 camera = mc.gameRenderer.getMainCamera().getPosition();
        update(camera.x, camera.z);
        com.solarbiscuit.atmosphera.lib.compat.dh.DhTerrainFeed.follow(centerCellX, centerCellZ);
    }

    /**
     * The field round the camera (later calls in the same frame return at once). The lib calls it at the frame start
     * since 0.12.1; a user calling it too does no harm. Render thread.
     */
    public static void update(double camX, double camZ) {
        long frame = AtmosClient.frame();
        if (frame == updatedFrame || !running()) {
            return;
        }
        updatedFrame = frame;
        int camCellX = Math.floorDiv((int) Math.floor(camX), CELL);
        int camCellZ = Math.floorDiv((int) Math.floor(camZ), CELL);
        if (centerCellX == Integer.MIN_VALUE || Math.abs(camCellX - centerCellX) >= RECENTER_CELLS
                || Math.abs(camCellZ - centerCellZ) >= RECENTER_CELLS) {
            recenter(camCellX - Math.floorMod(camCellX, RECENTER_CELLS), camCellZ - Math.floorMod(camCellZ, RECENTER_CELLS));
        }
        for (int i = 0; i < REPORT_BUDGET; i++) {
            Report r = REPORTS.poll();
            if (r == null) {
                break;
            }
            apply(r);
        }
        for (int i = 0; i < CELL_BUDGET; i++) {
            Cell c = CELLS.poll();
            if (c == null) {
                break;
            }
            if (c.epoch() != epoch) {
                continue; // of a level that was left while the reader was at it
            }
            applied++;
            merge(c.x(), c.z(), c.top(), c.water(), (byte) 0, DH_SECTION);
        }
        if (dirty) {
            revision++;
            dirty = false;
        }
        if (textureWanted) {
            long now = System.nanoTime();
            if (uploadedRevision != revision && now - uploadedAt > UPLOAD_INTERVAL_NS) {
                uploadWindow();
                uploadedAt = now;
            }
        }
    }

    // ---- reads ---------------------------------------------------------------------------------------------------

    /** Top of the highest shadow-casting LOD voxel over this block column (world y), or NaN where unknown. */
    public static float topAt(int blockX, int blockZ) {
        return read(blockX, blockZ, 0);
    }

    /** Top of the highest LOD water voxel over this block column (world y), or NaN where there is none or unknown. */
    public static float waterTopAt(int blockX, int blockZ) {
        return read(blockX, blockZ, 1);
    }

    private static float read(int blockX, int blockZ, int channel) {
        float[] w = window;
        if (w == null || centerCellX == Integer.MIN_VALUE) {
            return Float.NaN;
        }
        int cx = Math.floorDiv(blockX, CELL);
        int cz = Math.floorDiv(blockZ, CELL);
        if (Math.abs(cx - centerCellX) >= N / 2 || Math.abs(cz - centerCellZ) >= N / 2) {
            return Float.NaN;
        }
        float v = w[((cz & (N - 1)) * N + (cx & (N - 1))) * 2 + channel];
        return v > -1e3f ? v : Float.NaN;
    }

    /**
     * The window as a texture (see the class comment), or 0 before the first upload. Asking for it makes the field keep
     * the texture up to date (at most 5 uploads a second, changed rows only).
     */
    public static int texture() {
        if (!running()) {
            return 0;
        }
        if (!textureWanted) {
            textureWanted = true;
            texture = Textures.create2D("AtmospheraLib LOD terrain", N, N, GL30C.GL_RG32F, GL30C.GL_RG, GL11C.GL_FLOAT,
                    GL11C.GL_NEAREST, GL11C.GL_REPEAT);
            upload = NativeMemory.allocFloat(N * N * 2);
            allDirty = true;
            uploadedRevision = -1;
        }
        return uploadedRevision >= 0 ? texture : 0;
    }

    /** Changes whenever a cell or the window moved: rebuild what is derived from the field when it differs. */
    public static long revision() {
        return revision;
    }

    /** The world x (blocks) of the window center's cell corner; texel of a block = floorDiv(block, CELL) & 255. */
    public static double centerX() {
        return centerCellX == Integer.MIN_VALUE ? 0.0 : centerCellX * (double) CELL;
    }

    public static double centerZ() {
        return centerCellX == Integer.MIN_VALUE ? 0.0 : centerCellZ * (double) CELL;
    }

    /** The name until 0.19.0; use {@link #centerX}. Goes with the family-wide spelling pass. */
    @Deprecated
    public static double centreX() {
        return centerX();
    }

    /** The name until 0.19.0; use {@link #centerZ}. Goes with the family-wide spelling pass. */
    @Deprecated
    public static double centreZ() {
        return centerZ();
    }

    public static int centerCellX() {
        return centerCellX;
    }

    public static int centerCellZ() {
        return centerCellZ;
    }

    /** 0.12.1: texture uploads so far: rebuild what is derived from {@link #texture} when it changes. */
    public static long uploads() {
        return uploads;
    }

    /** 0.12.1: the window center cell the texture holds ({@code Integer.MIN_VALUE} before the first upload). */
    public static int uploadedCenterCellX() {
        return uploadedCellX;
    }

    public static int uploadedCenterCellZ() {
        return uploadedCellZ;
    }

    /** The name until 0.19.0; use {@link #centerCellX}. Goes with the family-wide spelling pass. */
    @Deprecated
    public static int centreCellX() {
        return centerCellX();
    }

    /** The name until 0.19.0; use {@link #centerCellZ}. Goes with the family-wide spelling pass. */
    @Deprecated
    public static int centreCellZ() {
        return centerCellZ();
    }

    /** The name until 0.19.0; use {@link #uploadedCenterCellX}. Goes with the family-wide spelling pass. */
    @Deprecated
    public static int uploadedCentreCellX() {
        return uploadedCenterCellX();
    }

    /** The name until 0.19.0; use {@link #uploadedCenterCellZ}. Goes with the family-wide spelling pass. */
    @Deprecated
    public static int uploadedCentreCellZ() {
        return uploadedCenterCellZ();
    }

    /**
     * 0.12.1: the {@code atmos_LodTerrain} frame slot: xy the uploaded window's center corner minus the camera (blocks),
     * z the center texel packed as (x &amp; 255) + 256 * (z &amp; 255), w 1 while the texture is live (0 otherwise).
     */
    public static void writeSlot(float[] out) {
        if (texture == 0 || uploadedRevision < 0 || uploadedCellX == Integer.MIN_VALUE || !running()) {
            return;
        }
        net.minecraft.world.phys.Vec3 camera =
                net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        out[0] = (float) (uploadedCellX * (double) CELL - camera.x);
        out[1] = (float) (uploadedCellZ * (double) CELL - camera.z);
        out[2] = (uploadedCellX & (N - 1)) + 256 * (uploadedCellZ & (N - 1));
        out[3] = 1f;
    }

    /**
     * 0.12.1: for {@code LOD_DECL} snippets (GLSL 4.60, the AtmosFrame block in scope). {@code atmos_lodTerrainAt(rel)}
     * gives (top, water top) in world y for a camera-relative xz position, -1e4 where unknown or outside the window.
     * Guarded, so several features may include it. Keep the field held ({@link #acquire}) while it is used.
     */
    public static final String GLSL_DECL = """
            #ifndef ATMOS_LOD_TERRAIN_DECL
            #define ATMOS_LOD_TERRAIN_DECL
            layout(binding = %d) uniform sampler2D atmos_LodTerrainTex;
            vec2 atmos_lodTerrainAt(vec2 rel) {
                if (atmos_LodTerrain.w < 0.5) return vec2(-1e4);
                vec2 c = floor((rel - atmos_LodTerrain.xy) / %d.0);
                if (any(lessThan(c, vec2(-%d.0))) || any(greaterThanEqual(c, vec2(%d.0)))) return vec2(-1e4);
                int o = int(atmos_LodTerrain.z);
                ivec2 t = (ivec2(c) + ivec2(o & 255, o >> 8)) & 255;
                return texelFetch(atmos_LodTerrainTex, t, 0).rg;
            }
            #endif
            """.formatted(LodUnits.LOD_TERRAIN, CELL, N / 2, N / 2);

    // ---- lifecycle -----------------------------------------------------------------------------------------------

    /** 0.18.0: counts the levels left, so that what a reader brings late is not taken for the next one's. */
    private static volatile int epoch;

    public static int epoch() {
        return epoch;
    }

    /** Level change or leave: forget every cell (users keep holding the field). Render thread. */
    public static synchronized void clear() {
        com.solarbiscuit.atmosphera.lib.compat.dh.DhTerrainFeed.stop();
        epoch++; // after the stop: a worker that reads the new number finds that it is no longer in charge
        // 0.18.0: the texture still holds the level just left; shaders read "unknown" until the next upload
        uploadedRevision = -1;
        uploadedCellX = Integer.MIN_VALUE;
        REPORTS.clear();
        CELLS.clear();
        TILES.clear();
        centerCellX = Integer.MIN_VALUE;
        sharedCenter = NO_CENTER;
        if (window != null) {
            Arrays.fill(window, EMPTY);
        }
        allDirty = true;
        dirty = true;
        // 0.12.1: the next level's sections report only from builds, so ask once there (as Lumis did on its own)
        rebuildWanted = !USERS.isEmpty();
    }

    private static void stop() {
        wanted = false;
        clear();
        window = null;
        if (texture != 0) {
            GpuResources.deleteTexture(texture);
            texture = 0;
        }
        if (upload != null) {
            NativeMemory.free(upload);
            upload = null;
        }
        textureWanted = false;
        rebuildWanted = false;
    }

    /** One line for {@code /atmosphera status}. */
    public static synchronized String describe() {
        if (!running()) {
            return "LOD terrain: " + (USERS.isEmpty() ? "not used"
                    : "waiting for NeoVoxy column reports (API 4) or Distant Horizons terrain data");
        }
        int tops = 0;
        int waters = 0;
        float[] w = window;
        if (w != null) {
            for (int i = 0; i < w.length; i += 2) {
                if (w[i] > -1e3f) tops++;
                if (w[i + 1] > -1e3f) waters++;
            }
        }
        return String.format(java.util.Locale.ROOT, "LOD terrain for %s: %d reports (%d queued), %d cell changes, "
                        + "%d/%d cells with tops, %d with water, %d tiles, texture %s",
                String.join(", ", USERS), applied, REPORTS.size() + CELLS.size(), cellsSet, tops, N * N, waters, TILES.size(),
                textureWanted ? (uploadedRevision >= 0 ? "live" : "waiting") : "not asked")
                + com.solarbiscuit.atmosphera.lib.compat.dh.DhTerrainFeed.describe();
    }

    // ---- reports -------------------------------------------------------------------------------------------------

    private static void apply(Report r) {
        applied++;
        int originX = (r.sx() << 5) << r.lod();
        int originZ = (r.sz() << 5) << r.lod();
        int cells = r.cells();
        int cellX0 = Math.floorDiv(originX, CELL);
        int cellZ0 = Math.floorDiv(originZ, CELL);
        short[] top = r.top(), water = r.water();
        if (cells > 32) {
            int voxel = 1 << r.lod();
            int baseY = (r.sy() << 5) << r.lod();
            Arrays.fill(SCRATCH_TOP, 0, cells * cells, NONE);
            Arrays.fill(SCRATCH_WATER, 0, cells * cells, NONE);
            aggregate(top, SCRATCH_TOP, voxel, cells, baseY);
            aggregate(water, SCRATCH_WATER, voxel, cells, baseY);
            top = SCRATCH_TOP;
            water = SCRATCH_WATER;
        }
        byte lod = (byte) r.lod();
        short sy = (short) r.sy();
        for (int cz = 0; cz < cells; cz++) {
            for (int cx = 0; cx < cells; cx++) {
                int i = cz * cells + cx;
                merge(cellX0 + cx, cellZ0 + cz, top[i], water[i], lod, sy);
            }
        }
    }

    /** Section columns (voxel y 0-31 or -1) to the highest world y per cell. */
    private static void aggregate(short[] in, short[] out, int voxel, int cells, int baseY) {
        if (in == null) {
            return;
        }
        for (int z = 0; z < 32; z++) {
            for (int x = 0; x < 32; x++) {
                int t = in[z << 5 | x];
                if (t < 0) {
                    continue;
                }
                short y = (short) Math.min(Short.MAX_VALUE, baseY + (t + 1) * voxel);
                int c0x = x * voxel / CELL;
                int c1x = ((x + 1) * voxel - 1) / CELL;
                int c0z = z * voxel / CELL;
                int c1z = ((z + 1) * voxel - 1) / CELL;
                for (int cz = c0z; cz <= c1z; cz++) {
                    for (int cx = c0x; cx <= c1x; cx++) {
                        int i = cz * cells + cx;
                        if (y > out[i]) {
                            out[i] = y;
                        }
                    }
                }
            }
        }
    }

    private static void merge(int cellX, int cellZ, short top, short water, byte lod, short sy) {
        if (centerCellX != Integer.MIN_VALUE && (Math.abs((cellX - centerCellX) * CELL) > KEEP_BLOCKS
                || Math.abs((cellZ - centerCellZ) * CELL) > KEEP_BLOCKS)) {
            return;
        }
        long key = (long) Math.floorDiv(cellX, TILE) << 32 | (Math.floorDiv(cellZ, TILE) & 0xFFFFFFFFL);
        Tile tile = TILES.get(key);
        if (tile == null) {
            if (top == NONE && water == NONE) {
                return;
            }
            tile = new Tile();
            TILES.put(key, tile);
        }
        int i = Math.floorMod(cellZ, TILE) * TILE + Math.floorMod(cellX, TILE);
        boolean topChanged = mergeOne(tile.top, tile.topLod, tile.topSy, i, top, lod, sy);
        boolean waterChanged = mergeOne(tile.water, tile.waterLod, tile.waterSy, i, water, lod, sy);
        if (topChanged || waterChanged) {
            cellsSet++;
            writeWindow(cellX, cellZ, tile.top[i], tile.water[i]);
        }
    }

    /** A finer level wins; the same level keeps its highest section, or the section that gave the value. */
    private static boolean mergeOne(short[] values, byte[] lods, short[] sys, int i, short v, byte lod, short sy) {
        byte stLod = lods[i];
        boolean change = v != NONE
                ? stLod == NO_LOD || lod < stLod || lod == stLod && (v >= values[i] || sys[i] == sy)
                : stLod == lod && sys[i] == sy;
        if (!change) {
            return false;
        }
        values[i] = v;
        lods[i] = v == NONE ? NO_LOD : lod;
        sys[i] = sy;
        return true;
    }

    private static void writeWindow(int cellX, int cellZ, short top, short water) {
        float[] w = window;
        if (w == null || centerCellX == Integer.MIN_VALUE
                || Math.abs(cellX - centerCellX) >= N / 2 || Math.abs(cellZ - centerCellZ) >= N / 2) {
            return;
        }
        int t = ((cellZ & (N - 1)) * N + (cellX & (N - 1))) * 2;
        w[t] = top == NONE ? EMPTY : top;
        w[t + 1] = water == NONE ? EMPTY : water;
        DIRTY_ROWS[cellZ & (N - 1)] = true;
        dirty = true;
    }

    private static void recenter(int cellX, int cellZ) {
        centerCellX = cellX;
        centerCellZ = cellZ;
        sharedCenter = (long) cellX << 32 | (cellZ & 0xFFFFFFFFL);
        int keepTiles = KEEP_BLOCKS / (TILE * CELL) + 1;
        int tcx = Math.floorDiv(cellX, TILE);
        int tcz = Math.floorDiv(cellZ, TILE);
        TILES.long2ObjectEntrySet().removeIf(e -> {
            int tx = (int) (e.getLongKey() >> 32);
            int tz = (int) e.getLongKey();
            return Math.abs(tx - tcx) > keepTiles || Math.abs(tz - tcz) > keepTiles;
        });
        float[] w = window;
        if (w == null) {
            return;
        }
        // 0.13.12 (TA-10.1): tile by tile (about 81 lookups), not one lookup per cell (65,536).
        int x0 = cellX - N / 2;
        int z0 = cellZ - N / 2;
        int x1 = x0 + N;
        int z1 = z0 + N;
        for (int tz = Math.floorDiv(z0, TILE); tz <= Math.floorDiv(z1 - 1, TILE); tz++) {
            int cz0 = Math.max(z0, tz * TILE);
            int cz1 = Math.min(z1, tz * TILE + TILE);
            for (int tx = Math.floorDiv(x0, TILE); tx <= Math.floorDiv(x1 - 1, TILE); tx++) {
                int cx0 = Math.max(x0, tx * TILE);
                int cx1 = Math.min(x1, tx * TILE + TILE);
                Tile tile = TILES.get((long) tx << 32 | (tz & 0xFFFFFFFFL));
                for (int cz = cz0; cz < cz1; cz++) {
                    int row = (cz & (N - 1)) * N;
                    int ti = (cz - tz * TILE) * TILE - tx * TILE;
                    for (int cx = cx0; cx < cx1; cx++) {
                        int t = (row + (cx & (N - 1))) * 2;
                        if (tile == null) {
                            w[t] = EMPTY;
                            w[t + 1] = EMPTY;
                        } else {
                            short top = tile.top[ti + cx];
                            short water = tile.water[ti + cx];
                            w[t] = top == NONE ? EMPTY : top;
                            w[t + 1] = water == NONE ? EMPTY : water;
                        }
                    }
                }
            }
        }
        allDirty = true;
        dirty = true;
    }

    /** Changed texel rows only, as runs of whole rows; a recenter uploads all of them. */
    private static void uploadWindow() {
        float[] w = window;
        if (w == null || texture == 0 || upload == null) {
            return;
        }
        Uploads.begin(4);
        try {
            int row = 0;
            while (row < N) {
                if (!allDirty && !DIRTY_ROWS[row]) {
                    row++;
                    continue;
                }
                int end = row + 1;
                while (end < N && (allDirty || DIRTY_ROWS[end])) {
                    end++;
                }
                upload.clear();
                upload.put(row * N * 2, w, row * N * 2, (end - row) * N * 2);
                upload.position(row * N * 2).limit(end * N * 2);
                AtmosGl.texSubImage2D(15, texture, 0, row, N, end - row, GL30C.GL_RG, GL11C.GL_FLOAT, upload);
                row = end;
            }
        } finally {
            Uploads.end();
            upload.clear();
        }
        Arrays.fill(DIRTY_ROWS, false);
        allDirty = false;
        uploadedRevision = revision;
        uploadedCellX = centerCellX;
        uploadedCellZ = centerCellZ;
        uploads++;
    }
}
