package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * What a release changed of the blocks that were there before, for who stands in, on or beside them: every release's
 * blocks from 1.14.4 to 26.4.1 were compared with the next one's (docs/PHYSICS-ORACLE.md). One state at a time.
 */
final class ReleaseChanges {

    private static final String LEAVES = "_leaves";
    private static final String GRATE = "copper_grate";
    private static final int[] NONE = {};
    private static final int ALL_SIDES = BlockTable.STURDY * 0xF;

    /** What the state is made of, as the server has it: {@link #undo} makes it what it was. */
    int traits;
    int fluid;
    double[] outline;

    /** The releases that changed it, the latest first. */
    static int[] of(String block) {
        switch (block) {
            case "block.minecraft.fire":
            case "block.minecraft.redstone_wire":
            case "block.minecraft.snow":
                return new int[] {Protocols.V1_16};
            case "block.minecraft.soul_sand":
                return new int[] {Protocols.V1_16_2, Protocols.V1_16};
            case "block.minecraft.farmland":
            case "block.minecraft.dirt_path":
                return new int[] {Protocols.V1_16_2};
            case "block.minecraft.end_portal":
                return new int[] {Protocols.V1_17};
            case "block.minecraft.hanging_roots":
                return new int[] {Protocols.V1_18};
            case "block.minecraft.torchflower_crop":
                return new int[] {Protocols.V1_20};
            case "block.minecraft.pink_petals":
            case "block.minecraft.chorus_flower":
                return new int[] {Protocols.V1_20_2};
            case "block.minecraft.dragon_head":
                return new int[] {Protocols.V26_3};
            case ServerBlockReader.HONEY:
                return new int[] {Protocols.V26_4};
            default:
                return block.endsWith(LEAVES) ? new int[] {Protocols.V1_19, Protocols.V1_16}
                        : block.endsWith(GRATE) ? new int[] {Protocols.V26_4} : NONE;
        }
    }

    /** The state of {@code block} as it is on the other side of {@code release}, one of {@link #of}, and of the later ones. */
    void undo(String block, int release, Object state) {
        switch (block) {
            case "block.minecraft.fire":
                outline = new double[0]; // up to 1.15 a click passes it
                break;
            case "block.minecraft.redstone_wire":
                outline = wire(state);
                break;
            case "block.minecraft.snow":
                traits &= ~ALL_SIDES;
                break;
            case "block.minecraft.soul_sand":
                traits &= ~BlockTable.SUFFOCATES & (release == Protocols.V1_16 ? ~ALL_SIDES : ~0);
                break;
            case "block.minecraft.farmland":
            case "block.minecraft.dirt_path":
                traits &= ~BlockTable.SUFFOCATES;
                break;
            case "block.minecraft.end_portal":
                outline = new double[] {0.0D, 0.0D, 0.0D, 1.0D, 0.75D, 1.0D};
                break;
            case "block.minecraft.hanging_roots":
                outline = new double[] {0.25D, 0.5625D, 0.25D, 0.75D, 1.0D, 0.75D};
                break;
            case "block.minecraft.torchflower_crop":
                outline[4] = 0.625D; // in 1.19.4 as high when it is new
                break;
            case "block.minecraft.pink_petals":
                outline = new double[] {0.0D, 0.0D, 0.0D, 1.0D, 0.1875D, 1.0D}; // up to 1.20.1 as wide with one as with four
                break;
            case "block.minecraft.chorus_flower":
                traits |= ALL_SIDES; // up to 1.20.1 a flow stops at it
                break;
            case "block.minecraft.dragon_head":
                if (outline[1] == 0.0D) { // not on a wall
                    outline[4] = outline[4] == 0.5D ? 0.53125D : 0.5D;
                }
                break;
            case ServerBlockReader.HONEY:
                traits ^= ALL_SIDES; // from 26.4 on a flow stops at it
                break;
            default:
                leavesOrGrate(block, release);
        }
    }

    private void leavesOrGrate(String block, int release) {
        if (block.endsWith(LEAVES)) {
            fluid = BlockTable.DRY; // before 1.19 no leaves held water
            traits |= release == Protocols.V1_16 ? ALL_SIDES : 0; // and up to 1.15 a flow stopped at them
        } else if (fluid != BlockTable.DRY) {
            fluid ^= BlockTable.FALLING; // until 26.4 the water in a grate counts as falling
        }
    }

    /** Up to 1.15 one box, from side to side where it leads on, and across if it leads to one side alone. */
    private static double[] wire(Object state) {
        boolean north = leads(state, "north");
        boolean south = leads(state, "south");
        boolean west = leads(state, "west");
        boolean east = leads(state, "east");
        boolean alongX = (west || east) && !north && !south;
        boolean alongZ = (north || south) && !west && !east;
        return new double[] {west || alongX ? 0.0D : 0.1875D, 0.0D, north || alongZ ? 0.0D : 0.1875D,
            east || alongX ? 1.0D : 0.8125D, 0.0625D, south || alongZ ? 1.0D : 0.8125D};
    }

    private static boolean leads(Object state, String side) {
        return !ServerBlockReader.property(state, side).equals("none");
    }
}
