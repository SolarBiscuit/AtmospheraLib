package com.solarbiscuit.atmosphera.lib.compat.dh;

import com.seibel.distanthorizons.api.interfaces.block.IDhApiBlockStateWrapper;
import com.seibel.distanthorizons.api.interfaces.data.IDhApiTerrainDataCache;
import com.seibel.distanthorizons.api.interfaces.data.IDhApiTerrainDataRepo;
import com.seibel.distanthorizons.api.interfaces.world.IDhApiLevelWrapper;
import com.seibel.distanthorizons.api.objects.DhApiResult;
import com.seibel.distanthorizons.api.objects.data.DhApiTerrainDataPoint;
import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import com.solarbiscuit.atmosphera.lib.world.LodTerrain;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * 0.13.0: Distant Horizons as a source of the shared LOD terrain field ({@link LodTerrain}). DH has no per-section
 * reports like NeoVoxy's; instead a worker thread reads DH's terrain repository ({@code DhApi.Delayed.terrainRepo}),
 * one column per {@value LodTerrain#CELL}-block cell (its center), nearest cells first, at most
 * {@value #COLUMNS_PER_SECOND} columns a second, and hands each cell's top and water top to
 * {@link LodTerrain#offerCell}. Cells DH has no data for yet are tried again on the next pass (every
 * {@value #PASS_PAUSE_MS} ms), so the field fills in as DH loads and generates its LODs. A full window is 65,536 columns
 * (about 11 s); moving on reads only the cells not read yet.
 * <p>
 * Runs only while the field is held ({@link LodTerrain#acquire}) and DH is rendering a level. Loaded only when DH is
 * installed (it uses DH API types). The worker owns the scan state; the render thread only posts the window center.
 */
public final class DhTerrainFeed {
    private static final int COLUMNS_PER_SECOND = 6000;
    private static final int PASS_PAUSE_MS = 5000;
    private static final int TILE = 32;
    private static final int KEEP_CELLS = 3072 / LodTerrain.CELL;
    private static final byte WATER = 12; // EDhApiBlockMaterial.WATER
    private static final short NONE = Short.MIN_VALUE;

    private static volatile int centerX = Integer.MIN_VALUE;
    private static volatile int centerZ;
    private static volatile long generation;
    /** The worker in charge; one that finds another here, or none, ends (0.18.0). */
    private static volatile Thread worker;
    private static volatile boolean failed;

    private static volatile long columnsRead;
    private static volatile long cellsFilled;
    private static volatile long emptyReads;
    private static volatile String problem;

    private DhTerrainFeed() {
    }

    /** DH's terrain repository is reachable (DH installed and its API bound). Any thread. */
    public static boolean available() {
        return DhBridge.terrainRepo() != null;
    }

    /** The level changed or the field started over: read every cell again. */
    public static void restart() {
        generation++;
    }

    /** Render thread, each frame the field runs: the window center cell; starts the worker when needed. */
    public static synchronized void follow(int cellX, int cellZ) {
        if (cellX == Integer.MIN_VALUE || !available()) {
            return;
        }
        centerX = cellX;
        centerZ = cellZ;
        if (failed) {
            return; // 0.18.0 (COMPAT-022): until the level changes; it was started again, and failed again, every frame
        }
        Thread current = worker;
        if (current == null || !current.isAlive()) {
            Thread next = new Thread(DhTerrainFeed::run, "Atmosphera DH terrain");
            next.setDaemon(true);
            next.setPriority(Thread.MIN_PRIORITY);
            worker = next; // before it starts: it runs while it is this one
            next.start();
        }
    }

    /**
     * The field stopped, or the client leaves the level (0.18.0, COMPAT-005): end the worker, which kept asking about the
     * closed level on the title screen. {@link #follow} starts another in the next level.
     */
    public static synchronized void stop() {
        centerX = Integer.MIN_VALUE;
        failed = false;
        problem = null;
        Thread current = worker;
        worker = null; // it ends at its next look, whatever it is doing (COMPAT-006)
        if (current != null) {
            current.interrupt();
        }
    }

    /** Whether the calling worker is still the one in charge. */
    private static boolean mine() {
        return worker == Thread.currentThread();
    }

    /** Appended to the field's status line. */
    public static String describe() {
        if (worker == null) {
            return "";
        }
        return String.format(java.util.Locale.ROOT, " | DH: %d columns read, %d cells filled, %d without data yet%s",
                columnsRead, cellsFilled, emptyReads, problem == null ? "" : " (" + problem + ")");
    }

    // ---- worker -------------------------------------------------------------------------------------------------

    private static void run() {
        Long2ObjectOpenHashMap<long[]> scanned = new Long2ObjectOpenHashMap<>();
        long myGeneration = Long.MIN_VALUE;
        Object myLevel = null;
        IDhApiTerrainDataCache cache = null;
        int lastX = Integer.MIN_VALUE;
        int lastZ = Integer.MIN_VALUE;
        try {
            while (mine()) {
                int cx = centerX;
                int cz = centerZ;
                Object levelObject = DhBridge.levelWrapper();
                IDhApiTerrainDataRepo repo = DhBridge.terrainRepo();
                if (cx == Integer.MIN_VALUE || !(levelObject instanceof IDhApiLevelWrapper level) || repo == null) {
                    Thread.sleep(500);
                    continue;
                }
                if (generation != myGeneration || levelObject != myLevel) {
                    myGeneration = generation;
                    myLevel = levelObject;
                    scanned.clear();
                    cache = null;
                }
                if (cx != lastX || cz != lastZ) {
                    prune(scanned, cx, cz);
                    lastX = cx;
                    lastZ = cz;
                }
                if (cache == null) {
                    cache = repo.createSoftCache();
                }
                boolean complete = pass(repo, level, cache, scanned, cx, cz, myGeneration);
                if (complete) {
                    cache = null; // let the soft cache go between passes
                    Thread.sleep(PASS_PAUSE_MS);
                }
            }
        } catch (InterruptedException e) {
            // stopped
        } catch (RuntimeException | LinkageError e) {
            synchronized (DhTerrainFeed.class) {
                if (!mine()) {
                    return; // the level closed under it
                }
                failed = true;
                problem = e.toString();
            }
            AtmospheraLib.LOGGER.warn("[Atmosphera] Distant Horizons terrain feed stopped until the level changes", e);
        }
    }

    /**
     * One pass over the window, nearest rings first. False when the center or generation changed on the way (the next
     * pass starts again from the nearest cells; what was read stays read).
     */
    private static boolean pass(IDhApiTerrainDataRepo repo, IDhApiLevelWrapper level, IDhApiTerrainDataCache cache,
                                Long2ObjectOpenHashMap<long[]> scanned, int cx, int cz, long gen) throws InterruptedException {
        int half = LodTerrain.N / 2;
        int epoch = LodTerrain.epoch();
        if (!mine()) {
            return false; // after the epoch: an epoch of the next level cannot go with this level's columns
        }
        long budgetStart = System.nanoTime();
        int budgetUsed = 0;
        for (int r = 0; r < half; r++) {
            int side = 2 * r;
            int count = r == 0 ? 1 : 4 * side;
            for (int k = 0; k < count; k++) {
                if (!mine() || centerX != cx || centerZ != cz || generation != gen) {
                    return false;
                }
                int dx;
                int dz;
                if (r == 0) {
                    dx = 0;
                    dz = 0;
                } else {
                    int edge = k / side;
                    int t = k % side;
                    switch (edge) {
                        case 0 -> { dx = -r + t; dz = -r; }
                        case 1 -> { dx = r; dz = -r + t; }
                        case 2 -> { dx = r - t; dz = r; }
                        default -> { dx = -r; dz = r - t; }
                    }
                }
                int x = cx + dx;
                int z = cz + dz;
                if (isScanned(scanned, x, z)) {
                    continue;
                }
                if (read(repo, level, cache, x, z, epoch)) {
                    mark(scanned, x, z);
                }
                if (++budgetUsed >= 64) {
                    long due = budgetStart + budgetUsed * 1_000_000_000L / COLUMNS_PER_SECOND;
                    long wait = due - System.nanoTime();
                    if (wait > 0) {
                        Thread.sleep(wait / 1_000_000L, (int) (wait % 1_000_000L));
                    }
                    if (budgetUsed >= COLUMNS_PER_SECOND) {
                        budgetStart = System.nanoTime();
                        budgetUsed = 0;
                    }
                }
            }
        }
        return true;
    }

    /** One cell from the column at its center. True when DH had data there. */
    private static boolean read(IDhApiTerrainDataRepo repo, IDhApiLevelWrapper level, IDhApiTerrainDataCache cache,
                                int cellX, int cellZ, int epoch) {
        int bx = cellX * LodTerrain.CELL + LodTerrain.CELL / 2;
        int bz = cellZ * LodTerrain.CELL + LodTerrain.CELL / 2;
        columnsRead++;
        DhApiResult<DhApiTerrainDataPoint[]> result = repo.getColumnDataAtBlockPos(level, bx, bz, cache);
        if (result == null || !result.success || result.payload == null || result.payload.length == 0) {
            emptyReads++;
            return false;
        }
        int top = NONE;
        int water = NONE;
        boolean any = false;
        for (DhApiTerrainDataPoint point : result.payload) {
            if (point == null) {
                continue;
            }
            any = true;
            IDhApiBlockStateWrapper block = point.blockStateWrapper;
            if (block == null || block.isAir()) {
                continue;
            }
            int y = point.topYBlockPos;
            if (block.getMaterialId() == WATER) {
                water = Math.max(water, y);
            } else if (!block.isLiquid()) {
                top = Math.max(top, y);
            }
        }
        if (!any) {
            emptyReads++;
            return false;
        }
        LodTerrain.offerCell(cellX, cellZ, clamp(top), clamp(water), epoch);
        cellsFilled++;
        return true;
    }

    private static short clamp(int y) {
        return y == NONE ? NONE : (short) Math.max(Short.MIN_VALUE + 2, Math.min(Short.MAX_VALUE, y));
    }

    private static boolean isScanned(Long2ObjectOpenHashMap<long[]> scanned, int x, int z) {
        long[] bits = scanned.get(tileKey(x, z));
        if (bits == null) {
            return false;
        }
        int i = Math.floorMod(z, TILE) * TILE + Math.floorMod(x, TILE);
        return (bits[i >> 6] & 1L << (i & 63)) != 0;
    }

    private static void mark(Long2ObjectOpenHashMap<long[]> scanned, int x, int z) {
        long key = tileKey(x, z);
        long[] bits = scanned.get(key);
        if (bits == null) {
            bits = new long[TILE * TILE / 64];
            scanned.put(key, bits);
        }
        int i = Math.floorMod(z, TILE) * TILE + Math.floorMod(x, TILE);
        bits[i >> 6] |= 1L << (i & 63);
    }

    /** Forget tiles the field no longer keeps (they are read again if the camera comes back). */
    private static void prune(Long2ObjectOpenHashMap<long[]> scanned, int cx, int cz) {
        scanned.long2ObjectEntrySet().removeIf(e -> {
            long key = e.getLongKey();
            int tx = (int) (key >> 32);
            int tz = (int) key;
            return Math.abs(tx * TILE + TILE / 2 - cx) > KEEP_CELLS || Math.abs(tz * TILE + TILE / 2 - cz) > KEEP_CELLS;
        });
    }

    private static long tileKey(int x, int z) {
        return (long) Math.floorDiv(x, TILE) << 32 | (Math.floorDiv(z, TILE) & 0xFFFFFFFFL);
    }
}
