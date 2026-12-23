package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** The block the player stands on: how it slides, slows and bounces. */
final class Footing {

    private final PlayerPhysics p;
    private final BoxClip clip;

    private static final int SOUL_SAND = 88;
    private static final int SLIME = 165;

    /** The horizontal part of the last move ({@link #supportCells}). */
    double lastMoveX;
    double lastMoveZ;
    /**
     * 1.20+: a teleport leaves {@code mainSupportingBlockPos}, so the next tick's friction comes from the column the
     * last move ended on ({@code supportX, supportY, supportZ}: the position then), at the height of the new position.
     */
    boolean heldSupport;
    double supportX;
    double supportY;
    double supportZ;
    private int heldX;
    private int heldZ;
    /**
     * 1.20+: the last move ended over a block the client may have broken, and which block held it up hangs on it: its
     * column with that block there, and with it gone ({@link #splitSupport}). The next friction comes from the one it
     * was then, whether the block has come back since or not.
     */
    boolean supportSplit;
    int thereX;
    int thereZ;
    int goneX;
    int goneZ;
    /**
     * 1.20+, a block under the box the client may have broken: it held the client up in the last tick (1), or was gone
     * then (2); 0 not known.
     */
    int frictionPick;
    private int supportX0;
    private int supportX1;
    private int supportZ0;
    private int supportZ1;

    Footing(PlayerPhysics p, BoxClip clip) {
        this.p = p;
        this.clip = clip;
    }

    void copyFrom(Footing o) {
        frictionPick = o.frictionPick;
        heldSupport = o.heldSupport;
        supportX = o.supportX;
        supportY = o.supportY;
        supportZ = o.supportZ;
        supportSplit = o.supportSplit;
        thereX = o.thereX;
        thereZ = o.thereZ;
        goneX = o.goneX;
        goneZ = o.goneZ;
        lastMoveX = o.lastMoveX;
        lastMoveZ = o.lastMoveZ;
    }

    /**
     * 1.15+ {@code Entity.getBlockSpeedFactor} (soul sand 0.4F, every other block here 1): the block at the feet, or if
     * that is not soul sand the block at {@link Protocols#frictionY} (1.20+: under the supporting block when on the
     * ground; a box over cells that differ is uncertain).
     */
    double speedFactor(BlockStates w) {
        int feet = w.state(PlayerPhysics.floor(p.x), PlayerPhysics.floor(p.y), PlayerPhysics.floor(p.z));
        if (feet != BlockStates.UNKNOWN && !BlockStates.twoStates(feet) && Materials.water(feet >>> 4)) {
            // Water at the feet: the block below does not count.
            return 1.0D;
        }
        int at = Materials.is(feet, SOUL_SAND);
        if (at < 0) {
            p.uncertain = true;
            return 1.0D;
        }
        if (at == 1) {
            return (double) 0.4F;
        }
        int by = Protocols.frictionY(p.protocol, p.y);
        int below = p.protocol >= Protocols.V1_20 && p.onGround ? isSupport(w, by, SOUL_SAND)
                : Materials.is(w.state(PlayerPhysics.floor(p.x), by, PlayerPhysics.floor(p.z)), SOUL_SAND);
        if (below < 0) {
            p.uncertain = true;
            return 1.0D;
        }
        return below == 1 ? (double) 0.4F : 1.0D;
    }

    /** {@link Materials#is} of the block at height {@code by} in the column of the supporting block (1.20+). */
    private int isSupport(BlockStates w, int by, int id) {
        supportCells(w);
        int first = Materials.is(w.state(supportX0, by, supportZ0), id);
        for (int i = supportX0; i <= supportX1; i++) {
            for (int k = supportZ0; k <= supportZ1; k++) {
                if (Materials.is(w.state(i, by, k), id) != first) {
                    return supportCell(w) ? Materials.is(w.state(heldX, by, heldZ), id) : -1;
                }
            }
        }
        return first;
    }

    /** 1.14+: slime 0.2 under the feet ({@code Entity.getOnPosLegacy}); not known: no, and the tick is uncertain. */
    boolean onSlime(BlockStates w) {
        int by = PlayerPhysics.floor(p.y - (double) 0.2F);
        int s = p.protocol >= Protocols.V1_20 && p.onGround ? isSupport(w, by, SLIME)
                : Materials.is(w.state(PlayerPhysics.floor(p.x), by, PlayerPhysics.floor(p.z)), SLIME);
        p.uncertain |= s < 0;
        return s == 1;
    }

    /** 1.14+ {@code SlimeBlock.stepOn}: walking on it slows, unless sneaking. */
    void stepOnSlime(BlockStates w) {
        double up = Math.abs(p.motionY);
        if (p.onGround && !p.sneaking && up < 0.1D && onSlime(w)) {
            double d = 0.4D + up * 0.2D;
            p.motionX *= d;
            p.motionZ *= d;
            // 1.14 not while flying; none flies with its feet on a block for long.
            p.uncertain |= p.flying;
        }
    }

    /**
     * 1.20+, on the ground: the columns the supporting block ({@code Entity.checkSupportingBlock}) may be in. Under the
     * box, or when nothing is there (the fall ended on a block the same move then left) under the box moved back.
     */
    private void supportCells(BlockStates w) {
        double px = heldSupport ? supportX : p.x;
        double py = heldSupport ? supportY : p.y;
        double pz = heldSupport ? supportZ : p.z;
        supportX0 = PlayerPhysics.floor(px - PlayerPhysics.HALF_WIDTH);
        supportX1 = PlayerPhysics.floor(px + PlayerPhysics.HALF_WIDTH);
        supportZ0 = PlayerPhysics.floor(pz - PlayerPhysics.HALF_WIDTH);
        supportZ1 = PlayerPhysics.floor(pz + PlayerPhysics.HALF_WIDTH);
        int x0 = PlayerPhysics.floor(px - lastMoveX - PlayerPhysics.HALF_WIDTH);
        int x1 = PlayerPhysics.floor(px - lastMoveX + PlayerPhysics.HALF_WIDTH);
        int z0 = PlayerPhysics.floor(pz - lastMoveZ - PlayerPhysics.HALF_WIDTH);
        int z1 = PlayerPhysics.floor(pz - lastMoveZ + PlayerPhysics.HALF_WIDTH);
        if (x0 == supportX0 && x1 == supportX1 && z0 == supportZ0 && z1 == supportZ1) {
            return;
        }
        clip.collide(w, px - PlayerPhysics.HALF_WIDTH, py - 1.0E-6D, pz - PlayerPhysics.HALF_WIDTH, px
                + PlayerPhysics.HALF_WIDTH, py, pz + PlayerPhysics.HALF_WIDTH);
        if (clip.boxes.size() == 0) {
            supportX0 = x0;
            supportX1 = x1;
            supportZ0 = z0;
            supportZ1 = z1;
        }
    }

    // ---- surroundings -----------------------------------------------------------------------------------------------

    float slipperiness(BlockStates w) {
        if (Protocols.newerThan18(p.protocol)) {
            return slipperinessModern(w);
        }
        int s = w.state(PlayerPhysics.floor(p.x), PlayerPhysics.floor(p.y) - 1, PlayerPhysics.floor(p.z));
        if (s == BlockStates.UNKNOWN) {
            p.uncertain = true;
            return 0.6F;
        }
        return Materials.slipperiness(s >>> 4);
    }

    /**
     * 1.9+: the block at {@link Protocols#frictionY}. From 1.20 friction comes from the block that supports the box
     * ({@code mainSupportingBlockPos}), which may be another column than the centre's ({@link #supportFriction}).
     */
    private float slipperinessModern(BlockStates w) {
        int by = Protocols.frictionY(p.protocol, p.y);
        if (supportSplit) {
            return pickFriction(friction(w.state(thereX, by, thereZ)), friction(w.state(goneX, by, goneZ)));
        }
        float f = friction(w.state(PlayerPhysics.floor(p.x), by, PlayerPhysics.floor(p.z)));
        if (p.protocol >= Protocols.V1_20) {
            supportCells(w);
            f = friction(w.state(supportX0, by, supportZ0));
            for (int i = supportX0; i <= supportX1; i++) {
                for (int k = supportZ0; k <= supportZ1; k++) {
                    if (friction(w.state(i, by, k)) != f) {
                        return supportFriction(w, by);
                    }
                }
            }
        }
        return f;
    }

    /**
     * How much more or less of its move along the ground a client that starts up to {@code off} beside this one may
     * keep: the widest difference of the frictions there (the edge of ice).
     */
    float frictionBeside(BlockStates w, double off) {
        int by = Protocols.newerThan18(p.protocol) ? Protocols.frictionY(p.protocol, p.y) : PlayerPhysics.floor(p.y)
                - 1;
        // 1.20+: any block under the box may be the one that holds it up.
        double side = p.protocol >= Protocols.V1_20 ? PlayerPhysics.HALF_WIDTH + off : off;
        float least = 1.0F;
        float most = 0.0F;
        for (int i = PlayerPhysics.floor(p.x - side); i <= PlayerPhysics.floor(p.x + side); i++) {
            for (int k = PlayerPhysics.floor(p.z - side); k <= PlayerPhysics.floor(p.z + side); k++) {
                int s = w.state(i, by, k);
                float f = s == BlockStates.UNKNOWN ? 0.6F : Materials.slipperiness(BlockStates.first(s) >>> 4);
                least = Math.min(least, f);
                most = Math.max(most, f);
            }
        }
        return (most - least) * 0.91F;
    }

    /** After a tick: keeps the supporting block with the blocks the client may have broken there and gone. */
    void splitSupport(BlockStates w, DigView dig) {
        boolean air = dig.air;
        boolean unsure = p.uncertain;
        p.uncertain = false;
        dig.air = false;
        boolean found = supportCell(w);
        thereX = found ? heldX : PlayerPhysics.floor(p.x);
        thereZ = found ? heldZ : PlayerPhysics.floor(p.z);
        dig.air = true;
        found = supportCell(w);
        goneX = found ? heldX : PlayerPhysics.floor(p.x);
        goneZ = found ? heldZ : PlayerPhysics.floor(p.z);
        dig.air = air;
        supportSplit = !p.uncertain && (thereX != goneX || thereZ != goneZ);
        p.uncertain = unsure;
    }

    /** The friction of the block that held the client up, over blocks of more than one. */
    private float supportFriction(BlockStates w, int by) {
        if (!supportCell(w.there())) {
            p.uncertain = true;
            return 0.6F;
        }
        float there = friction(w.state(heldX, by, heldZ));
        if (!supportCell(w)) {
            // Nothing else held it up.
            return there;
        }
        return pickFriction(there, friction(w.state(heldX, by, heldZ)));
    }

    private float pickFriction(float there, float gone) {
        p.uncertain |= there != gone && frictionPick == 0;
        return frictionPick == 2 ? gone : there;
    }

    /**
     * 1.20+ {@code Entity.checkSupportingBlock} after the last move: the block under the box whose centre is nearest,
     * or with none there, under the box moved back. Its column is {@link #heldX}, {@link #heldZ}; false: none.
     */
    private boolean supportCell(BlockStates w) {
        double px = heldSupport ? supportX : p.x;
        double py = heldSupport ? supportY : p.y;
        double pz = heldSupport ? supportZ : p.z;
        return supportCell(w, px, py, pz, 0.0D, 0.0D) || supportCell(w, px, py, pz, lastMoveX, lastMoveZ);
    }

    private boolean supportCell(BlockStates w, double px, double py, double pz, double backX, double backZ) {
        double minX = px - PlayerPhysics.HALF_WIDTH - backX;
        double maxX = px + PlayerPhysics.HALF_WIDTH - backX;
        double minZ = pz - PlayerPhysics.HALF_WIDTH - backZ;
        double maxZ = pz + PlayerPhysics.HALF_WIDTH - backZ;
        double best = Double.MAX_VALUE;
        // Of two as near the last one in BlockPos.compareTo: y, z, x.
        for (int j = PlayerPhysics.floor(py - 1.0E-6D) - 1; j <= PlayerPhysics.floor(py); j++) {
            for (int k = PlayerPhysics.floor(minZ); k <= PlayerPhysics.floor(maxZ); k++) {
                for (int i = PlayerPhysics.floor(minX); i <= PlayerPhysics.floor(maxX); i++) {
                    clip.boxes.clear();
                    BlockShapes.collect(w, i, j, k, minX, py - 1.0E-6D, minZ, maxX, py, maxZ, clip.boxes);
                    p.uncertain |= clip.boxes.uncertain();
                    if (clip.boxes.size() == 0) {
                        continue;
                    }
                    double dx = i + 0.5D - px;
                    double dy = j + 0.5D - py;
                    double dz = k + 0.5D - pz;
                    double d = dx * dx + dy * dy + dz * dz;
                    if (d <= best) {
                        best = d;
                        heldX = i;
                        heldZ = k;
                    }
                }
            }
        }
        return best < Double.MAX_VALUE;
    }

    /** Slipperiness of a state (not known: the first one's and the tick is uncertain). */
    private float friction(int s) {
        if (s == BlockStates.UNKNOWN) {
            p.uncertain = true;
            return 0.6F;
        }
        float f = Materials.slipperiness(BlockStates.first(s) >>> 4);
        if (BlockStates.twoStates(s) && Materials.slipperiness(BlockStates.second(s) >>> 4) != f) {
            p.uncertain = true;
        }
        return f;
    }
}
