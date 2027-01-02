package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * 1.14+ {@code LocalPlayer.moveTowardsClosestSpace} (up to 1.16.1 {@code checkInBlock}) among a modern server's blocks: a player with a corner in a block
 * that suffocates goes to the nearest side without one.
 */
final class PushOut {

    /** {@code this.getBbWidth() * 0.35}. */
    private static final double CORNER = (double) 0.6F * 0.35D;
    private static final double PUSH = 0.1D;
    private static final double HAIR = 1.0E-7D;

    private final PlayerPhysics p;
    private final PlayerBox box;
    private BlockStates w;

    /** The motion it leaves along the axis, NaN: as it was. */
    double x;
    double z;
    /** A block that decides it is not known. */
    boolean uncertain;

    PushOut(PlayerPhysics p, PlayerBox box) {
        this.p = p;
        this.box = box;
    }

    void scan(BlockStates w) {
        this.w = w;
        x = Double.NaN;
        z = Double.NaN;
        uncertain = false;
        corner(p.x - CORNER, p.z + CORNER);
        corner(p.x - CORNER, p.z - CORNER);
        corner(p.x + CORNER, p.z - CORNER);
        corner(p.x + CORNER, p.z + CORNER);
        this.w = null;
    }

    private void corner(double px, double pz) {
        int bx = PlayerPhysics.floor(px);
        int bz = PlayerPhysics.floor(pz);
        if (!suffocates(bx, bz)) {
            return;
        }
        double inX = px - (double) bx;
        double inZ = pz - (double) bz;
        double least = Double.MAX_VALUE;
        int side = 0;
        if (!suffocates(bx - 1, bz)) {
            least = inX;
            side = 1;
        }
        if (1.0D - inX < least && !suffocates(bx + 1, bz)) {
            least = 1.0D - inX;
            side = 2;
        }
        if (inZ < least && !suffocates(bx, bz - 1)) {
            least = inZ;
            side = 3;
        }
        if (1.0D - inZ < least && !suffocates(bx, bz + 1)) {
            side = 4;
        }
        if (side == 1 || side == 2) {
            x = side == 1 ? -PUSH : PUSH;
        } else if (side != 0) {
            z = side == 3 ? -PUSH : PUSH;
        }
    }

    /**
     * {@code suffocatesAt}: a block in the column that suffocates, at the height of the box; up to 1.16.1 ({@code
     * blocked}) one in any cell that the box reaches into.
     */
    private boolean suffocates(int bx, int bz) {
        double hair = p.protocol < Protocols.V1_16_2 ? 0.0D : HAIR;
        double bottom = p.y + hair;
        double top = p.y + box.height() - hair;
        for (int by = PlayerPhysics.floor(bottom); (double) by < top; by++) {
            int s = w.state(bx, by, bz);
            if (s == 0) {
                continue;
            }
            if (s == BlockStates.UNKNOWN) {
                uncertain = true;
                continue;
            }
            boolean there = reaches(BlockStates.first(s), by, bottom, top);
            uncertain |= BlockStates.twoStates(s) && there != reaches(BlockStates.second(s), by, bottom, top);
            if (there) {
                return true;
            }
        }
        return false;
    }

    private boolean reaches(int state, int by, double bottom, double top) {
        BlockTable table = w.table();
        if (state == 0 || !table.is(state, BlockTable.SUFFOCATES)) {
            return false;
        }
        if (table.is(state, BlockTable.UNSURE)) {
            uncertain |= table.kind(state) == 0;
            return false;
        }
        if (p.protocol < Protocols.V1_16_2) {
            return true;
        }
        double[] b = table.boxes(state);
        for (int i = 0; i < b.length; i += 6) {
            if (bottom < (double) by + b[i + 4] && top > (double) by + b[i + 1]) {
                return true;
            }
        }
        return false;
    }
}
