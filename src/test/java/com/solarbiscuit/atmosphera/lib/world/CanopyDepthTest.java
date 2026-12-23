package com.solarbiscuit.atmosphera.lib.world;

import org.junit.jupiter.api.Test;

import static com.solarbiscuit.atmosphera.lib.world.CanopyBlocks.BODY;
import static com.solarbiscuit.atmosphera.lib.world.CanopyBlocks.CAP;
import static com.solarbiscuit.atmosphera.lib.world.CanopyBlocks.FENCE;
import static com.solarbiscuit.atmosphera.lib.world.CanopyBlocks.OPEN;
import static com.solarbiscuit.atmosphera.lib.world.CanopyBlocks.STOP;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The canopy walk of the column field (lib 0.17.8): where rain stops under leaves, mushroom caps and the logs below
 * them, and where a roof keeps its rain top. Columns are written top first, index 0 at y = top.
 */
class CanopyDepthTest {
    private static int depth(int maxDepth, int... topDown) {
        int top = 100;
        return CanopyBlocks.canopyDepth(top, top - topDown.length + 1, maxDepth, y -> topDown[top - y]);
    }

    @Test
    void groundUnderLeaves() {
        // leaves, leaves, air, air, grass: the rain top drops four blocks, onto the grass.
        assertEquals(4, depth(64, CAP, CAP, OPEN, OPEN, STOP));
    }

    @Test
    void branchesAndTrunkBelowLeaves() {
        assertEquals(5, depth(64, CAP, BODY, OPEN, BODY, CAP, STOP));
    }

    @Test
    void mushroomCapOverStem() {
        assertEquals(4, depth(64, CAP, BODY, BODY, BODY, STOP));
    }

    @Test
    void roofUnderLeavesStaysARoof() {
        // leaves on a plank roof: rain stops at the roof, one block down.
        assertEquals(1, depth(64, CAP, STOP, OPEN, OPEN, STOP));
    }

    @Test
    void bareLogRoofIsNotACanopy() {
        assertEquals(0, depth(64, BODY, OPEN, OPEN, STOP));
    }

    @Test
    void ordinaryRoofOrGround() {
        assertEquals(0, depth(64, STOP, OPEN, STOP));
        assertEquals(0, depth(64, OPEN, STOP));
    }

    @Test
    void noGroundWithinReachKeepsTheRainTop() {
        assertEquals(0, depth(64, CAP, OPEN, OPEN));
        assertEquals(0, depth(2, CAP, OPEN, OPEN, STOP));
        assertEquals(3, depth(3, CAP, OPEN, OPEN, STOP));
    }

    private static int wind(int maxDepth, int... topDown) {
        int top = 100;
        return CanopyBlocks.windDepth(top, top - topDown.length + 1, maxDepth, y -> topDown[top - y]);
    }

    @Test
    void windPassesFences() {
        assertEquals(1, wind(64, FENCE, STOP));
        assertEquals(2, wind(64, FENCE, FENCE, STOP));
        // a fence hanging in the air, and one with leaves below it
        assertEquals(3, wind(64, FENCE, OPEN, OPEN, STOP));
        assertEquals(1, wind(64, FENCE, CAP, OPEN, STOP));
    }

    @Test
    void windStopsAtRoofsAndWalls() {
        assertEquals(0, wind(64, STOP, OPEN, STOP));
        // a roof on fence posts is a roof; a fence on a roof ends at the roof
        assertEquals(0, wind(64, STOP, FENCE, FENCE, STOP));
        assertEquals(1, wind(64, FENCE, STOP, OPEN, OPEN, STOP));
        assertEquals(0, wind(2, FENCE, OPEN, OPEN, STOP));
    }

    @Test
    void rainStillStopsAtAFenceUnderLeaves() {
        assertEquals(2, depth(64, CAP, OPEN, FENCE, STOP));
    }

    @Test
    void emptyColumn() {
        assertEquals(0, CanopyBlocks.canopyDepth(-65, -64, 64, y -> STOP));
    }
}
