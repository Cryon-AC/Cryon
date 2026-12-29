package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * The blocks of a modern server that stop a player by where and how it is ({@code EntityCollisionContext}): scaffolding
 * and powder snow. The same in every release from 1.20.5 on.
 */
final class PlayerShapes {

    /** {@code 1.0E-5F} of {@code isAbove}, as the client widens it to a double. */
    private static final double ABOVE = (double) 1.0E-5F;
    /** How high powder snow stands to who falls on it. */
    private static final double CAUGHT = (double) 0.9F;
    /** Above it powder snow catches who falls. */
    private static final double CATCHING_FALL = 2.5D;

    private PlayerShapes() {
    }

    static void add(BlockTable table, int state, int y, BoxList out, BlockShapes.Adder a) {
        PlayerPhysics p = out.asker;
        int kind = table.kind(state);
        if (p == null || kind != BlockTable.SCAFFOLDING && kind != BlockTable.POWDER_SNOW) {
            out.markUncertain();
        } else if (kind == BlockTable.POWDER_SNOW) {
            powderSnow(p, y, out, a);
        } else if (above(p, y + 1) && !p.sneaking) {
            // The table asks for the shape of nobody, who is above every block.
            double[] b = table.boxes(state);
            for (int i = 0; i < b.length; i += 6) {
                a.box(b[i], b[i + 1], b[i + 2], b[i + 3], b[i + 4], b[i + 5]);
            }
        } else if (table.is(state, BlockTable.HANGS) && above(p, y)) {
            a.box(0, 0, 0, 1, 0.125D, 1);
        }
    }

    private static void powderSnow(PlayerPhysics p, int y, BoxList out, BlockShapes.Adder a) {
        // A fall not known counts as short, unless it may be long.
        if (catchUnsure(p)) {
            out.markUncertain();
        }
        boolean over = above(p, y + 1) && !p.sneaking;
        if (p.own.unsure(Worn.LEATHER) && over) {
            out.markUncertain();
        }
        if (p.fallDistance > CATCHING_FALL) {
            a.box(0, 0, 0, 1, CAUGHT, 1);
        } else if (p.own.leatherBoots && over) {
            a.box(0, 0, 0, 1, 1, 1);
        }
    }

    private static boolean catchUnsure(PlayerPhysics p) {
        return Double.isNaN(p.fallDistance)
                || p.fallDistance <= CATCHING_FALL != p.fallDistance + p.fallSlack <= CATCHING_FALL
                || p.fallDistance <= CATCHING_FALL != p.fallDistance - p.fallSlack <= CATCHING_FALL;
    }

    /**
     * 1.21.5+ {@code PowderSnowBlock.getEntityInsideCollisionShape}: powder snow that catches a fall holds only who is in
     * the box it does it with, not in the rest of the block over it. {@code low}: the lowest the feet were.
     */
    static boolean overSnow(PlayerPhysics p, double low, int y) {
        if (p.protocol < Protocols.V1_21_5 || low < (double) y + CAUGHT - 1.0E-7D) {
            return false;
        }
        p.uncertain |= catchUnsure(p);
        return p.fallDistance > CATCHING_FALL;
    }

    /** {@code CollisionContext.isAbove}: the player's feet over the height {@code top}. */
    private static boolean above(PlayerPhysics p, int top) {
        return p.y > (double) top - ABOVE;
    }

    /** The quarter of a piston head's arm in the cell of its piston, which faces {@code facing}. */
    static void arm(BlockStates w, BlockTable table, int facing, int x, int y, int z, BlockShapes.Adder a) {
        int way = (facing & 1) == 0 ? -1 : 1;
        int dx = facing >= 4 ? way : 0;
        int dy = facing < 2 ? way : 0;
        int dz = facing >> 1 == 1 ? way : 0;
        int head = w.state(x + dx, y + dy, z + dz);
        if (head == BlockStates.UNKNOWN || BlockStates.twoStates(head)) {
            a.uncertain();
        } else if (BlockTable.holds(head) && table.kind(head) == BlockTable.PISTON_HEAD
                && table.facing(head) == facing) {
            a.box(low(dx), low(dy), low(dz), high(dx), high(dy), high(dz));
        }
    }

    private static double low(int way) {
        return way == 0 ? 0.375D : way < 0 ? 0.0D : 0.75D;
    }

    private static double high(int way) {
        return way == 0 ? 0.625D : way < 0 ? 0.25D : 1.0D;
    }
}
