package com.solarbiscuit.atmosphera.lib;

import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraftforge.fml.loading.FMLLoader;
import net.minecraftforge.fml.loading.targets.ForgeClientUserdevLaunchHandler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Gale 0.13.0 {@code AirFaces} and {@code AirFlood}: which faces of a block stop air, and how far the wind gets into a house.
 * The house: walls round x 40..60, z 40..60, floor at y 20, roof at y 26, ground at y 20 outside; the wind blows to +x.
 * By reflection: Gale is on the test runtime path only.
 */
class GaleAirFloodTest {
    private static final int W = 1, E = 2, D = 4, U = 8, N = 16, S = 32, SOLID = 63, SLOW = 64, NATURAL = 128;
    private static final float INDOOR = 0.08f;
    private static Class<?> type;
    private static Method of, run;

    private Object flood;
    private byte[] faces;
    private float[] tops;
    private byte[] layer;

    @BeforeAll
    static void find() throws Exception {
        type = Class.forName("com.solarbiscuit.atmosphera.gale.indoor.AirFlood");
        of = Class.forName("com.solarbiscuit.atmosphera.gale.indoor.AirFaces").getMethod("of", BlockState.class);
        run = type.getMethod("run", float.class, float.class, float.class, int.class, int.class, int.class, byte[].class);
    }

    @BeforeEach
    void house() throws Exception {
        flood = type.getConstructor().newInstance();
        faces = (byte[]) type.getField("faces").get(flood);
        tops = (float[]) type.getField("tops").get(flood);
        layer = new byte[128 * 64 * 128 * 2];
        Arrays.fill(tops, 21f);
        for (int z = 0; z < 128; z++) {
            for (int x = 0; x < 128; x++) {
                for (int y = 0; y <= 20; y++) {
                    set(x, y, z, SOLID | NATURAL);
                }
            }
        }
        for (int z = 40; z <= 60; z++) {
            for (int x = 40; x <= 60; x++) {
                boolean wall = x == 40 || x == 60 || z == 40 || z == 60;
                for (int y = 21; y <= 26; y++) {
                    set(x, y, z, wall || y == 26 ? SOLID : 0);
                }
                tops[z << 7 | x] = 27f;
            }
        }
    }

    private void set(int x, int y, int z, int f) {
        faces[y << 14 | z << 7 | x] = (byte) f;
    }

    private void door(int x, int z, int f) {
        set(x, 21, z, f);
        set(x, 22, z, f);
    }

    private void flood(float windX, float windZ) throws Exception {
        run.invoke(flood, windX, windZ, INDOOR, 0, 0, 0, layer);
    }

    private float at(int x, int y, int z) {
        return (layer[(y << 14 | z << 7 | x) * 2] & 255) / 255f;
    }

    /**
     * With the block registry. The family boots first: loading Blocks fixes Forge's dist for the whole test JVM, and the
     * other tests need it to be the client. On a client, blocks ask Forge's launch handler whether this is a data run.
     */
    private static void withBlocks(FamilyBoot.Body body) throws Exception {
        FamilyBoot.boot();
        Field handler = FMLLoader.class.getDeclaredField("commonLaunchHandler");
        handler.setAccessible(true);
        Object before = handler.get(null);
        handler.set(null, new ForgeClientUserdevLaunchHandler());
        try {
            FamilyBoot.withRegistries(body);
        } finally {
            handler.set(null, before);
        }
    }

    private static int faces(BlockState state) throws Exception {
        state.initCache(); // the game does this at start; it holds the fluid
        return (int) of.invoke(null, state) & 63;
    }

    @Test
    void blocksCloseTheRightFaces() throws Exception {
        withBlocks(GaleAirFloodTest::blockFaces);
    }

    private static void blockFaces() throws Exception {
        assertEquals(0, faces(Blocks.AIR.defaultBlockState()));
        assertEquals(SOLID, faces(Blocks.STONE.defaultBlockState()));
        assertEquals(SOLID, faces(Blocks.GLASS.defaultBlockState()));
        assertEquals(SOLID, faces(Blocks.FARMLAND.defaultBlockState()));
        assertEquals(SOLID, faces(Blocks.WATER.defaultBlockState()));
        assertEquals(0, faces(Blocks.GRASS.defaultBlockState()));
        assertEquals(D, faces(Blocks.WHITE_CARPET.defaultBlockState()));
        assertEquals(D, faces(Blocks.OAK_SLAB.defaultBlockState()));
        assertEquals(U, faces(Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP)));
        assertEquals(SLOW, (int) of.invoke(null, Blocks.OAK_LEAVES.defaultBlockState()));
        assertEquals(0, faces(Blocks.OAK_FENCE.defaultBlockState()));
        assertEquals(0, faces(Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.OPEN, false)));
        assertEquals(0, faces(Blocks.IRON_BARS.defaultBlockState()));
    }

    @Test
    void doorsAndShutters() throws Exception {
        withBlocks(GaleAirFloodTest::doorFaces);
    }

    private static void doorFaces() throws Exception {
        for (Direction facing : Direction.Plane.HORIZONTAL) {
            BlockState door = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, facing);
            int across = facing.getAxis() == Direction.Axis.X ? W | E : N | S;
            int closed = faces(door);
            assertEquals(1, Integer.bitCount(closed), "a closed door closes one face");
            assertTrue((closed & across) != 0, "closed door facing " + facing + ": " + closed);
            assertEquals(0, faces(door.setValue(DoorBlock.OPEN, true)) & across, "open door facing " + facing);
            BlockState trapdoor = Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.FACING, facing);
            assertEquals(D, faces(trapdoor));
            assertTrue((faces(trapdoor.setValue(TrapDoorBlock.OPEN, true)) & across) != 0, "a shutter over a window");
            // A stair: closed below, behind and at both sides; open above and in front, so a stair roof does not leak.
            int stair = faces(Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, facing));
            int back = switch (facing) {
                case WEST -> W;
                case EAST -> E;
                case NORTH -> N;
                default -> S;
            };
            int front = back == W || back == N ? back << 1 : back >> 1;
            assertEquals(SOLID & ~U & ~front, stair, "stairs facing " + facing);
        }
        assertFalse(faces(Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.NORTH)) == SOLID);
    }

    @Test
    void closedHouseIsCalmAndOutdoorsIsNot() throws Exception {
        flood(1f, 0f);
        assertEquals(1f, at(30, 21, 50));
        assertEquals(1f, at(50, 27, 50));
        for (int x = 41; x < 60; x++) {
            assertEquals(INDOOR, at(x, 21, 50), 0.01f, "x " + x);
        }
    }

    @Test
    void theWindwardDoorBlowsFurthest() throws Exception {
        door(40, 50, 0);
        flood(1f, 0f);
        assertTrue(at(41, 21, 50) > 0.95f, "at the door " + at(41, 21, 50));
        assertTrue(at(46, 21, 50) > 0.7f && at(46, 21, 50) < 0.95f, "6 blocks in: " + at(46, 21, 50));
        assertTrue(at(58, 21, 50) < at(46, 21, 50), "falls with the distance");
        assertTrue(at(43, 21, 59) < 0.3f, "the corner beside the door is calm: " + at(43, 21, 59));
        float windward = at(43, 21, 50);

        house();
        door(50, 40, 0); // a side door
        flood(1f, 0f);
        float side = at(50, 21, 43);
        house();
        door(60, 50, 0); // the lee door
        flood(1f, 0f);
        float lee = at(57, 21, 50);
        assertTrue(windward > side + 0.2f && side > lee + 0.2f,
                "3 blocks in: windward " + windward + " side " + side + " lee " + lee);
        assertEquals(INDOOR, lee, 0.02f, "3 blocks in from the lee door");
    }

    @Test
    void aClosedDoorStopsItAndTheChangeIsReported() throws Exception {
        door(40, 50, W);
        flood(1f, 0f);
        assertEquals(INDOOR, at(42, 21, 50), 0.01f, "panel outside");
        door(40, 50, E);
        flood(1f, 0f);
        assertEquals(INDOOR, at(42, 21, 50), 0.01f, "panel inside");
        door(40, 50, N); // open: the panel is at the side
        flood(1f, 0f);
        assertTrue(at(42, 21, 50) > 0.9f);
        boolean[] changed = (boolean[]) type.getField("changed").get(flood);
        assertTrue(changed[2 | 1 << 3 | 3 << 5], "the section behind the door");
        assertFalse(changed[7 | 3 << 3 | 7 << 5], "a section far away");
        flood(1f, 0f);
        for (boolean c : changed) {
            assertFalse(c, "nothing changed the second time");
        }
    }

    @Test
    void aSlantedWindStillEntersAndTheAirTurns() throws Exception {
        door(50, 40, 0); // in the north wall; air comes in towards +z
        flood((float) Math.sqrt(0.5), (float) Math.sqrt(0.5));
        assertTrue(at(50, 21, 46) > 0.6f, "45 degrees: " + at(50, 21, 46));
        flood(1f, 0f);
        int flow = layer[(21 << 14 | 44 << 7 | 50) * 2 + 1] & 255;
        float z = (float) type.getMethod("unpackZ", int.class).invoke(null, flow);
        assertTrue(z > 0.6f, "three blocks in, the draft runs into the room: " + z);
        assertEquals(0, layer[(21 << 14 | 50 << 7 | 20) * 2 + 1], "outdoors: as the wind blows");
    }

    @Test
    void leavesSlowIt() throws Exception {
        door(40, 50, 0);
        flood(1f, 0f);
        float open = at(44, 21, 50);
        door(41, 50, SLOW);
        for (int z = 41; z < 60; z++) {
            for (int y = 21; y < 26; y++) {
                set(41, y, z, SLOW);
            }
        }
        flood(1f, 0f);
        assertTrue(at(44, 21, 50) < open - 0.1f && at(44, 21, 50) > INDOOR + 0.1f, "through a hedge " + at(44, 21, 50));
    }

    @Test
    void groundAndCeilingAnswerForTheRoom() throws Exception {
        flood(1f, 0f);
        assertEquals(INDOOR, at(50, 20, 50), 0.01f, "the floor block under an indoor plant");
        assertEquals(1f, at(30, 20, 50), "the ground outside");
        assertEquals(INDOOR, at(40, 23, 50), 0.01f, "a wall takes the calmer side");
        assertEquals(1f, at(100, 5, 100), "buried ground");
    }

    @Test
    void deepNaturalCavesKeepTheirSway() throws Exception {
        for (int x = 80; x < 90; x++) {
            set(x, 2, 80, 0);
            set(x, 15, 80, 0);
        }
        set(85, 3, 80, SOLID); // a built ceiling
        flood(1f, 0f);
        assertEquals(0.35f, at(82, 2, 80), 0.01f, "deep, under stone");
        assertEquals(INDOOR, at(85, 2, 80), 0.01f, "deep, under planks");
        assertEquals(INDOOR, at(82, 15, 80), 0.01f, "a cellar just below the ground");
    }

    @Test
    void theWindowWrapsAndUnknownColumnsAreOutdoors() throws Exception {
        door(40, 50, 0);
        Arrays.fill(tops, 0, 128 * 10, -1e9f);
        run.invoke(flood, 1f, 0f, INDOOR, -48, -16, 96, layer);
        // window (46, 21, 50) is block (-2, 5, 146)
        int at = ((5 & 63) << 14 | (146 & 127) << 7 | -2 & 127) * 2;
        assertTrue((layer[at] & 255) > 178, "6 blocks in, in the wrapped layer");
        int unknown = ((3 - 16 & 63) << 14 | (5 + 96 & 127) << 7 | 20 - 48 & 127) * 2;
        assertEquals(255, layer[unknown] & 255);
    }

    @Test
    void aFloodIsQuick() throws Exception {
        door(40, 50, 0);
        for (int i = 0; i < 5; i++) {
            flood(1f, 0f);
        }
        long start = System.nanoTime();
        flood(1f, 0f);
        double ms = (System.nanoTime() - start) / 1e6;
        System.out.printf("one flood: %.1f ms%n", ms);
        assertTrue(ms < 200.0, "one flood took " + ms + " ms");
    }
}
