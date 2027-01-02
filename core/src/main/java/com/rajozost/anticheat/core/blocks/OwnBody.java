package com.rajozost.anticheat.core.blocks;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.self.SelfState;

/**
 * The player in the way of its own block: {@code World.canBlockBePlaced} sets none whose box meets an entity, the player
 * who places it among them.
 */
public final class OwnBody {

    /** {@link #at}: in the way of nothing, or not known where. */
    public static final int AWAY = 0;

    /** What a client may have moved without telling, and a little for what its box lost on the way ({@code float}s). */
    private static final double SLACK = SelfState.OMITTED_POSITION_RADIUS + 0.001D;
    private static final double HALF = 0.3D - SLACK;
    private static final double HEIGHT = 1.8D - SLACK;
    private static final int CAULDRON_ITEM = 380;
    private static final int CAULDRON = 118;

    private OwnBody() {
    }

    /**
     * Network thread, at a click with {@code item} on side {@code face} of the block: a bit for each cell the item's block
     * cannot go to for the player's own body, from the lowest the clicked one, the next one and the one behind.
     */
    public static int at(PlayerContext player, int item, int x, int y, int z, int face, long nanos) {
        if (!player.standsWhereItSaid(nanos)) {
            return AWAY;
        }
        SelfState self = player.self();
        int block = item == CAULDRON_ITEM ? CAULDRON : item;
        int cells = 0;
        for (int i = 0; i < 3; i++) {
            if (blocks(block, self.baseX() - x, self.baseY() - y, self.baseZ() - z)) {
                cells |= 1 << i;
            }
            x += face == 4 ? -1 : face == 5 ? 1 : 0;
            y += face == 0 ? -1 : face == 1 ? 1 : 0;
            z += face == 2 ? -1 : face == 3 ? 1 : 0;
        }
        return cells;
    }

    /** Whether a body with its feet there, from the cell's lowest corner, is for certain in the way of the block. */
    static boolean blocks(int block, double x, double y, double z) {
        boolean cube = BlockShapes.fullCube(block);
        double side = cube ? 0.5D : half(block);
        return Math.abs(x - 0.5D) < side + HALF && Math.abs(z - 0.5D) < side + HALF
                && (cube ? y + SLACK < 1.0D && y + HEIGHT > 0.0D : y + SLACK < 0.5D && y + HEIGHT > 0.5D);
    }

    /**
     * The client asks for the box of the block's default state, which for many is the one that the last block of its kind
     * had ({@code Block.setBlockBounds}): half the width that each of them has around the middle of the cell, where they all
     * reach half its height from below or from above. {@code NaN} for a block without a box or with a lower one.
     */
    private static double half(int block) {
        switch (block) {
            case 29: case 33: case 44: case 88: case 116: case CAULDRON: case 120: case 126: case 154: case 182:
                return 0.5D;
            case 54: case 81: case 122: case 130: case 146:
                return 0.4375D;
            case 145:
                return 0.375D;
            case 139:
                return 0.1875D;
            case 85: case 107: case 113: case 183: case 184: case 185: case 186: case 187: case 188: case 189: case 190:
            case 191: case 192:
                return 0.125D;
            case 53: case 67: case 101: case 102: case 108: case 109: case 114: case 128: case 134: case 135: case 136:
            case 156: case 160: case 163: case 164: case 180:
                // An eighth of the stair, or half a pane.
                return 0.0D;
            default:
                return Double.NaN;
        }
    }
}
