package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Fences, walls, panes and iron bars of 1.9+ clients ({@link BlockShapes} through {@link ModernBlocks}): each release's
 * joins and shapes (1.9-1.12 join them in the client, 1.13+ show ViaVersion's joins), and uncertain where they are not
 * certain.
 */
class ModernJoinsTest {

    static final int VIA = ModernBlocks.VIA_JOINS | ModernBlocks.VIA_VINES;
    static final int STONE = 1 << 4;
    static final int FENCE = 85 << 4;
    static final int NETHER_FENCE = 113 << 4;
    static final int WALL = 139 << 4;
    static final int PANE = 102 << 4;
    static final int GLASS = 20 << 4;
    static final int TORCH = 50 << 4 | 5;

    /** Cells around (0, 0, 0); everything else air. */
    static final class Cells implements PredictionWorld {
        final Map<Long, Integer> cells = new HashMap<>();

        Cells put(int x, int y, int z, int state) {
            cells.put(key(x, y, z), state);
            return this;
        }

        static long key(int x, int y, int z) {
            return ((long) x & 0xFFFF) << 32 | ((long) y & 0xFFFF) << 16 | (long) z & 0xFFFF;
        }

        @Override
        public int state(int x, int y, int z) {
            Integer s = cells.get(key(x, y, z));
            return s == null ? 0 : s;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
    }

    /** The boxes of the block at (0, 0, 0), sorted, or "uncertain". */
    static String shape(Cells c, int protocol, int via) {
        BoxList out = new BoxList();
        BlockShapes.collect(new ModernBlocks().of(c, protocol, via), 0, 0, 0, -1, -1, -1, 2, 3, 2, out);
        if (out.uncertain()) {
            return "uncertain";
        }
        List<String> boxes = new ArrayList<>();
        for (int i = 0; i < out.size(); i++) {
            boxes.add(String.format("%s %s %s %s %s %s", out.minX(i), out.minY(i), out.minZ(i), out.maxX(i),
                    out.maxY(i), out.maxZ(i)));
        }
        boxes.sort(null);
        return String.join(" | ", boxes);
    }

    static String boxes(String... b) {
        List<String> l = new ArrayList<>();
        for (String s : b) {
            l.add(s);
        }
        l.sort(null);
        return String.join(" | ", l);
    }

    @Test
    void fenceJoinsTheSameEverywhereWithStoneAndFences() {
        // North: stone, east: a fence, south: air, west: a torch (no box).
        Cells c = new Cells().put(0, 0, 0, FENCE).put(0, 0, -1, STONE).put(1, 0, 0, FENCE).put(-1, 0, 0, TORCH);
        String joined = boxes("0.375 0.0 0.375 0.625 1.5 0.625", "0.375 0.0 0.0 0.625 1.5 0.625",
                "0.375 0.0 0.375 1.0 1.5 0.625");
        for (int p : new int[] {Protocols.V1_9, Protocols.V1_11, 340, Protocols.V1_13, Protocols.V1_16_2,
            Protocols.V1_21_11}) {
            assertEquals(joined, shape(c, p, VIA), Protocols.name(p));
        }
        // 1.13+ without ViaVersion's joins known: the client may show another shape.
        assertEquals("uncertain", shape(c, Protocols.V1_14, 0));
        assertEquals(joined, shape(c, 340, 0));
    }

    @Test
    void fenceDoesNotJoinANetherFenceAndIsUnsureOfGlass() {
        Cells c = new Cells().put(0, 0, 0, FENCE).put(1, 0, 0, NETHER_FENCE);
        assertEquals("0.375 0.0 0.375 0.625 1.5 0.625", shape(c, Protocols.V1_9, VIA));
        assertEquals("0.375 0.0 0.375 0.625 1.5 0.625", shape(c, Protocols.V1_20_5, VIA));
        c.put(1, 0, 0, GLASS);
        assertEquals("uncertain", shape(c, Protocols.V1_9, VIA));
    }

    @Test
    void wallIsOneBoxUpTo112AndPostAndArmsFrom113() {
        // Straight north-south, air above.
        Cells c = new Cells().put(0, 0, 0, WALL).put(0, 0, -1, WALL).put(0, 0, 1, STONE);
        assertEquals("0.3125 0.0 0.0 0.6875 1.5 1.0", shape(c, 340, VIA));
        String arms = boxes("0.3125 0.0 0.0 0.6875 1.5 0.6875", "0.3125 0.0 0.3125 0.6875 1.5 1.0");
        assertEquals(arms, shape(c, Protocols.V1_13, VIA));
        // A block above: ViaVersion gives the straight wall its post.
        c.put(0, 1, 0, STONE);
        assertEquals(boxes("0.25 0.0 0.25 0.75 1.5 0.75", "0.3125 0.0 0.0 0.6875 1.5 0.6875",
                "0.3125 0.0 0.3125 0.6875 1.5 1.0"), shape(c, Protocols.V1_21, VIA));
        assertEquals("0.3125 0.0 0.0 0.6875 1.5 1.0", shape(c, Protocols.V1_11, VIA));
        // A torch above: ViaVersion reads it at a chunk load but not at a later update.
        c.put(0, 1, 0, TORCH);
        assertEquals("uncertain", shape(c, Protocols.V1_21, VIA));
        // A corner (north and east): 1.12 one box over the corner, 1.13 post and two arms.
        Cells corner = new Cells().put(0, 0, 0, WALL).put(0, 0, -1, STONE).put(1, 0, 0, WALL);
        assertEquals("0.25 0.0 0.0 1.0 1.5 0.75", shape(corner, 340, VIA));
        assertEquals(boxes("0.25 0.0 0.25 0.75 1.5 0.75", "0.3125 0.0 0.0 0.6875 1.5 0.6875",
                "0.3125 0.0 0.3125 1.0 1.5 0.6875"), shape(corner, Protocols.V1_13, VIA));
    }

    @Test
    void paneAloneIsAPostUpTo112AndACrossFrom113() {
        Cells c = new Cells().put(0, 0, 0, PANE);
        assertEquals("0.4375 0.0 0.4375 0.5625 1.0 0.5625", shape(c, Protocols.V1_9, VIA));
        assertEquals("0.4375 0.0 0.4375 0.5625 1.0 0.5625", shape(c, 340, VIA));
        assertEquals(boxes("0.4375 0.0 0.4375 0.5625 1.0 0.5625", "0.4375 0.0 0.0 0.5625 1.0 0.5625",
                "0.4375 0.0 0.4375 0.5625 1.0 1.0", "0.0 0.0 0.4375 0.5625 1.0 0.5625",
                "0.4375 0.0 0.4375 1.0 1.0 0.5625"), shape(c, Protocols.V1_13, VIA));
        // Glass: joined up to 1.11 and from 1.13; 1.12's rule is not certain.
        c.put(1, 0, 0, GLASS);
        String east = boxes("0.4375 0.0 0.4375 0.5625 1.0 0.5625", "0.4375 0.0 0.4375 1.0 1.0 0.5625");
        assertEquals(east, shape(c, Protocols.V1_11, VIA));
        assertEquals(east, shape(c, Protocols.V1_18_2, VIA));
        assertEquals("uncertain", shape(c, 340, VIA));
    }

    @Test
    void aNeighbourNotModelledMakesTheShapeUncertain() {
        Cells c = new Cells().put(0, 0, 0, FENCE).put(0, 0, 1, 107 << 4); // a fence gate
        assertEquals("uncertain", shape(c, Protocols.V1_9, VIA));
        c.put(0, 0, 1, 53 << 4); // stairs: 1.12 joins their back
        assertEquals("uncertain", shape(c, 340, VIA));
    }

    @Test
    void vineFixMayTurnAFreeVineIntoAir() {
        Cells c = new Cells().put(0, 0, 0, 106 << 4 | 1);
        assertEquals(BlockStates.UNKNOWN, new ModernBlocks().of(c, Protocols.V1_14, 0).state(0, 0, 0));
        assertEquals(106 << 4 | 1, new ModernBlocks().of(c, Protocols.V1_14, ModernBlocks.VIA_VINES).state(0, 0, 0));
        assertEquals(106 << 4 | 1, new ModernBlocks().of(c, 340, 0).state(0, 0, 0));
        // The same vine as one of two states (another player's change, the client's own dig): either alternative.
        int vineOrStone = BlockStates.either(106 << 4 | 1, STONE);
        int vineOrAir = BlockStates.either(106 << 4 | 1, 0);
        int stoneOrVine = BlockStates.either(STONE, 106 << 4 | 1);
        for (int s : new int[] {vineOrStone, vineOrAir, stoneOrVine}) {
            c.put(0, 0, 0, s);
            assertEquals(BlockStates.UNKNOWN, new ModernBlocks().of(c, Protocols.V1_14, 0).state(0, 0, 0));
            assertEquals(s, new ModernBlocks().of(c, Protocols.V1_14, ModernBlocks.VIA_VINES).state(0, 0, 0));
            assertEquals(s, new ModernBlocks().of(c, 340, 0).state(0, 0, 0));
        }
        c.put(0, 0, -1, STONE);
        for (int s : new int[] {vineOrStone, vineOrAir, stoneOrVine}) {
            c.put(0, 0, 0, s);
            assertEquals(s, new ModernBlocks().of(c, Protocols.V1_14, 0).state(0, 0, 0));
        }
        c.put(0, 0, 0, 106 << 4 | 1);
        assertEquals(106 << 4 | 1, new ModernBlocks().of(c, Protocols.V1_14, 0).state(0, 0, 0));
    }

    @Test
    void viaSettings() {
        assertEquals(VIA, ModernBlocks.viaFlags(true, "packet", false, false));
        assertEquals(ModernBlocks.VIA_VINES, ModernBlocks.viaFlags(true, "world", false, false));
        assertEquals(ModernBlocks.VIA_VINES, ModernBlocks.viaFlags(true, "packet", true, false));
        assertEquals(ModernBlocks.VIA_JOINS, ModernBlocks.viaFlags(true, "PACKET", false, true));
        assertEquals(ModernBlocks.VIA_VINES, ModernBlocks.viaFlags(false, "packet", false, true));
    }
}
