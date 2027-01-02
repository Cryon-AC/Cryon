package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** The block the player stands on: how it slides, slows and bounces. */
final class Footing {

    private final PlayerPhysics p;
    private final BoxClip clip;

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
     * 1.20+: the column of the block that held the client up when its last move ended ({@link #hold}): with the block it
     * may have broken there, and with it gone. The next friction comes from what is in that column now, also if the
     * block has gone or come back since.
     */
    boolean supportKnown;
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
        supportKnown = o.supportKnown;
        thereX = o.thereX;
        thereZ = o.thereZ;
        goneX = o.goneX;
        goneZ = o.goneZ;
        lastMoveX = o.lastMoveX;
        lastMoveZ = o.lastMoveZ;
    }

    /**
     * 1.15+ {@code Entity.getBlockSpeedFactor} (soul sand and honey 0.4F, every other block 1): the block at the feet,
     * or if that does not slow the one at {@link Protocols#frictionY}.
     */
    double speedFactor(BlockStates w) {
        int feet = w.state(PlayerPhysics.floor(p.x), PlayerPhysics.floor(p.y), PlayerPhysics.floor(p.z));
        float f = property(w, feet, BlockEffects.SPEED);
        // Water at the feet: the block below does not count (a waterlogged block is not water here).
        if (f == 1.0F && !isWater(w, feet)) {
            f = under(w, Protocols.frictionY(p.protocol, p.y), BlockEffects.SPEED);
        }
        if (f == 1.0F) {
            return 1.0D;
        }
        p.uncertain |= p.own.unsure(Worn.SOUL_SPEED) && onSoulSand(w);
        return p.own.soulSpeed && onSoulSand(w) ? 1.0D : (double) (f + p.own.movementEfficiency * (1.0F - f));
    }

    /**
     * Soul Speed counts for the block under the feet, which honey slows with it as without. Up to 1.16.1 that is the one
     * 0.2 under them, the one they bounce on: none any more as soon as they are off the ground.
     */
    private boolean onSoulSand(BlockStates w) {
        int by = p.protocol < Protocols.V1_16_2 ? PlayerPhysics.floor(p.y - (double) 0.2F)
                : Protocols.frictionY(p.protocol, p.y);
        return under(w, by, BlockEffects.SPEED) != 1.0F && under(w, by, BlockEffects.JUMP) == 1.0F;
    }

    private static boolean isWater(BlockStates w, int feet) {
        if (feet <= 0 || BlockStates.twoStates(feet) || !BlockEffects.water(w, feet)) {
            return false;
        }
        return !BlockEffects.tabled(w, feet) || w.table().is(feet, BlockTable.LIQUID);
    }

    /** {@code Entity.getBlockJumpFactor}: honey's half, at the feet or under them. */
    float jumpFactor(BlockStates w) {
        if (w.table() == null) {
            return 1.0F;
        }
        int feet = w.state(PlayerPhysics.floor(p.x), PlayerPhysics.floor(p.y), PlayerPhysics.floor(p.z));
        float f = property(w, feet, BlockEffects.JUMP);
        return f == 1.0F ? under(w, Protocols.frictionY(p.protocol, p.y), BlockEffects.JUMP) : f;
    }

    /**
     * 1.14+: what throws a player back 0.2 under its feet ({@code Entity.getOnPosLegacy}), {@link BlockTable#SLIME} or
     * {@link BlockTable#BED}; not known: 0, and the tick is uncertain.
     */
    int bounce(BlockStates w) {
        return (int) under(w, PlayerPhysics.floor(p.y - (double) 0.2F), BlockEffects.BOUNCE);
    }

    /**
     * {@link BlockEffects#property} of the block at height {@code by} the player stands on or floats over: from 1.20 on
     * the ground in the column of the block that supports its box ({@code mainSupportingBlockPos}), which may be another
     * than its centre's.
     */
    private float under(BlockStates w, int by, int property) {
        if (p.protocol < Protocols.V1_20 || !p.onGround) {
            return property(w, w.state(PlayerPhysics.floor(p.x), by, PlayerPhysics.floor(p.z)), property);
        }
        if (supportKnown) {
            return ofEither(property(w, w.state(thereX, by, thereZ), property),
                    property(w, w.state(goneX, by, goneZ), property), property);
        }
        supportCells(w);
        float f = property(w, w.state(supportX0, by, supportZ0), property);
        for (int i = supportX0; i <= supportX1; i++) {
            for (int k = supportZ0; k <= supportZ1; k++) {
                if (property(w, w.state(i, by, k), property) != f) {
                    return supported(w, by, property);
                }
            }
        }
        return f;
    }

    /** {@link #under} over blocks of more than one: that of the block that held the client up. */
    private float supported(BlockStates w, int by, int property) {
        if (!supportCell(w.there())) {
            p.uncertain = true;
            return property(w, 0, property);
        }
        float there = property(w, w.state(heldX, by, heldZ), property);
        if (!supportCell(w)) {
            // Nothing else held it up.
            return there;
        }
        return ofEither(there, property(w, w.state(heldX, by, heldZ), property), property);
    }

    /** With the block the client may have broken there, or gone: {@link #frictionPick} says which, if it is known. */
    private float ofEither(float there, float gone, int property) {
        boolean friction = property == BlockEffects.FRICTION;
        p.uncertain |= there != gone && (!friction || frictionPick == 0);
        return friction && frictionPick != 2 ? there : gone;
    }

    /** 1.14+ {@code SlimeBlock.stepOn}: walking on it slows, unless sneaking. */
    void stepOnSlime(BlockStates w) {
        double up = Math.abs(p.motionY);
        if (p.onGround && !p.sneaking && up < 0.1D && bounce(w) == BlockTable.SLIME) {
            double d = 0.4D + up * 0.2D;
            p.motionX *= d;
            p.motionZ *= d;
            // 1.14 not while flying; none flies with its feet on a block for long.
            p.uncertain |= p.flying;
        }
    }

    /**
     * 1.20+, on the ground: the columns the supporting block ({@code Entity.checkSupportingBlock}) may be in. Under the
     * box, or when nothing is there (the fall ended on a block the same move then left) under the box moved back. With
     * nothing there either (a step up, and off the block it was onto) its centre's ({@code Entity.getOnPos}).
     * Where the box was before the move is known but for the rounding: a block it touched may count.
     */
    private void supportCells(BlockStates w) {
        double px = heldSupport ? supportX : p.x;
        double py = heldSupport ? supportY : p.y;
        double pz = heldSupport ? supportZ : p.z;
        supportX0 = PlayerPhysics.floor(px - PlayerPhysics.HALF_WIDTH);
        supportX1 = PlayerPhysics.floor(px + PlayerPhysics.HALF_WIDTH);
        supportZ0 = PlayerPhysics.floor(pz - PlayerPhysics.HALF_WIDTH);
        supportZ1 = PlayerPhysics.floor(pz + PlayerPhysics.HALF_WIDTH);
        int x0 = PlayerPhysics.floor(px - lastMoveX - PlayerPhysics.HALF_WIDTH - Margins.LANDED);
        int x1 = PlayerPhysics.floor(px - lastMoveX + PlayerPhysics.HALF_WIDTH + Margins.LANDED);
        int z0 = PlayerPhysics.floor(pz - lastMoveZ - PlayerPhysics.HALF_WIDTH - Margins.LANDED);
        int z1 = PlayerPhysics.floor(pz - lastMoveZ + PlayerPhysics.HALF_WIDTH + Margins.LANDED);
        if (x0 == supportX0 && x1 == supportX1 && z0 == supportZ0 && z1 == supportZ1) {
            return;
        }
        if (holds(w, px, py, pz, PlayerPhysics.HALF_WIDTH)) {
            return;
        }
        boolean back = holds(w, px - lastMoveX, py, pz - lastMoveZ, PlayerPhysics.HALF_WIDTH + Margins.LANDED);
        supportX0 = back ? x0 : PlayerPhysics.floor(p.x);
        supportX1 = back ? x1 : supportX0;
        supportZ0 = back ? z0 : PlayerPhysics.floor(p.z);
        supportZ1 = back ? z1 : supportZ0;
    }

    /** A block is right under a box there. */
    private boolean holds(BlockStates w, double x, double y, double z, double half) {
        clip.blocks(w, x - half, y - 1.0E-6D, z - half, x + half, y, z + half);
        return clip.boxes.size() != 0;
    }

    // ---- surroundings -----------------------------------------------------------------------------------------------

    float slipperiness(BlockStates w) {
        if (Protocols.newerThan18(p.protocol)) {
            return under(w, Protocols.frictionY(p.protocol, p.y), BlockEffects.FRICTION);
        }
        int s = w.state(PlayerPhysics.floor(p.x), PlayerPhysics.floor(p.y) - 1, PlayerPhysics.floor(p.z));
        if (s == BlockStates.UNKNOWN) {
            p.uncertain = true;
            return 0.6F;
        }
        return Materials.slipperiness(s >>> 4);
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
                float f = s == BlockStates.UNKNOWN ? 0.6F
                        : BlockEffects.property(w, BlockStates.first(s), BlockEffects.FRICTION);
                least = Math.min(least, f);
                most = Math.max(most, f);
            }
        }
        return (most - least) * 0.91F;
    }

    /** After a tick on the ground: keeps the column of the supporting block; not if the rounding decides it. */
    void hold(BlockStates w) {
        boolean unsure = p.uncertain;
        p.uncertain = false;
        boolean found = supportCell(w);
        thereX = goneX = found ? heldX : PlayerPhysics.floor(p.x);
        thereZ = goneZ = found ? heldZ : PlayerPhysics.floor(p.z);
        supportKnown = !p.uncertain;
        p.uncertain = unsure;
    }

    /** {@link #hold} with the blocks the client may have broken there and gone. */
    void hold(BlockStates w, DigView dig) {
        if (dig.touched == 0) {
            hold(w);
            return;
        }
        boolean air = dig.air;
        dig.air = true;
        hold(w);
        int x = thereX;
        int z = thereZ;
        boolean known = supportKnown;
        dig.air = false;
        hold(w);
        goneX = x;
        goneZ = z;
        supportKnown &= known;
        dig.air = air;
    }

    /**
     * 1.20+ {@code Entity.checkSupportingBlock} after the last move: the block under the box whose centre is nearest,
     * or with none there, under the box moved back. Its column is {@link #heldX}, {@link #heldZ}; false: none. Uncertain
     * if the rounding of the move decides it.
     */
    private boolean supportCell(BlockStates w) {
        double px = heldSupport ? supportX : p.x;
        double py = heldSupport ? supportY : p.y;
        double pz = heldSupport ? supportZ : p.z;
        if (supportCell(w, px, py, pz, 0.0D, 0.0D, PlayerPhysics.HALF_WIDTH)) {
            return true;
        }
        boolean touched = supportCell(w, px, py, pz, lastMoveX, lastMoveZ, PlayerPhysics.HALF_WIDTH + Margins.LANDED);
        int x = heldX;
        int z = heldZ;
        boolean found = supportCell(w, px, py, pz, lastMoveX, lastMoveZ, PlayerPhysics.HALF_WIDTH - Margins.LANDED);
        p.uncertain |= touched && !(found && x == heldX && z == heldZ);
        return found;
    }

    private boolean supportCell(BlockStates w, double px, double py, double pz, double backX, double backZ,
                                double half) {
        double minX = px - half - backX;
        double maxX = px + half - backX;
        double minZ = pz - half - backZ;
        double maxZ = pz + half - backZ;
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

    /** {@link BlockEffects#property} of any state (not known: air's or the first one's, and the tick is uncertain). */
    private float property(BlockStates w, int s, int property) {
        if (s == BlockStates.UNKNOWN) {
            p.uncertain = true;
            return BlockEffects.property(w, 0, property);
        }
        float f = BlockEffects.property(w, BlockStates.first(s), property);
        if (BlockStates.twoStates(s) && BlockEffects.property(w, BlockStates.second(s), property) != f) {
            p.uncertain = true;
        }
        return f;
    }
}
