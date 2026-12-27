package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * {@code Entity.moveEntity} of 1.8 to 1.13: the axes one after the other, the edge a sneaking player keeps to, and the
 * step.
 */
final class LegacyMove {

    private final PlayerPhysics p;
    private final BoxClip clip;
    private final InsideBlocks inside;
    private final MoveLimit limit;
    private final PlayerBox box;
    private final WaterFlow flowing;

    /** The move {@link #step} took. */
    private double movedX;
    private double movedY;
    private double movedZ;

    LegacyMove(PlayerPhysics p, BoxClip clip, InsideBlocks inside, MoveLimit limit, PlayerBox box, WaterFlow flowing) {
        this.p = p;
        this.clip = clip;
        this.inside = inside;
        this.limit = limit;
        this.box = box;
        this.flowing = flowing;
    }

    void move(BlockStates w, double dx, double dy, double dz) {
        p.unsureMotion = p.uncertain;
        p.freeH = Math.sqrt(dx * dx + dz * dz);
        if (p.legacy) {
            p.ySize *= 0.4F;
        }
        box.build();
        if (p.inWeb) {
            p.inWeb = false;
            dx *= 0.25D;
            dy *= 0.05000000074505806D;
            dz *= 0.25D;
            p.motionX = 0.0D;
            p.motionY = 0.0D;
            p.motionZ = 0.0D;
        }
        if (limit.tooFar(dx, dy, dz) || limit.outOfReach(dx, dy, dz)) {
            return;
        }
        double ox = dx;
        double oy = dy;
        double oz = dz;
        double dx0 = dx;
        double dz0 = dz;
        if (p.onGround && p.sneaking) {
            hold(w, dx, dz);
            dx = p.wantedX;
            dz = p.wantedZ;
            ox = dx;
            oz = dz;
        }
        p.edged = ox != dx0 || oz != dz0;
        p.bumped = p.edged;
        p.wantedX = dx;
        p.wantedY = dy;
        p.wantedZ = dz;
        double sMinX = box.minX;
        double sMinY = box.minY;
        double sMinZ = box.minZ;
        double sMaxX = box.maxX;
        double sMaxY = box.maxY;
        double sMaxZ = box.maxZ;
        clip.collide(w, box.minX + Math.min(0, dx), box.minY + Math.min(0, dy), box.minZ + Math.min(0, dz),
                box.maxX + Math.max(0, dx), box.maxY + Math.max(0, dy), box.maxZ + Math.max(0, dz));
        for (int i = 0; i < clip.boxes.size(); i++) {
            dy = clip.yOffset(i, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, dy);
        }
        box.minY += dy;
        box.maxY += dy;
        boolean stepOk = p.onGround || oy != dy && oy < 0.0D;
        for (int i = 0; i < clip.boxes.size(); i++) {
            dx = clip.xOffset(i, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, dx);
        }
        box.minX += dx;
        box.maxX += dx;
        if (box.pastX && dx != 0.0D) {
            // Off the face, or well into its block.
            box.marginX = PlayerBox.TOUCH;
        }
        for (int i = 0; i < clip.boxes.size(); i++) {
            dz = clip.zOffset(i, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, dz);
        }
        box.minZ += dz;
        box.maxZ += dz;
        // 1.7.10: EntityPlayerSP sets ySize to 0.2 while the sneak key is held, moveEntity first multiplies it by 0.4,
        // and the step needs ySize < 0.05 unless the player sneaks on the ground.
        boolean stepTried = stepOk && (!p.legacy || p.ySize < 0.05F || p.onGround && p.sneaking)
                && (ox != dx || oz != dz);
        boolean stepped = false;
        if (stepTried) {
            stepped = step(w, ox, oz, dx, dy, dz, sMinX, sMinY, sMinZ, sMaxX, sMaxY, sMaxZ);
            dx = movedX;
            dy = movedY;
            dz = movedZ;
        }
        // resetPositionToBB
        p.x = (box.minX + box.maxX) / 2.0D;
        p.y = box.minY;
        p.z = (box.minZ + box.maxZ) / 2.0D;
        boolean hitX = (ox != dx) != ((p.grazed & WallProbe.FACE_X) != 0);
        boolean hitZ = (oz != dz) != ((p.grazed & WallProbe.FACE_Z) != 0);
        p.collidedHorizontally = hitX || hitZ;
        p.grazed = 0;
        p.clipH = Math.max(Math.abs(ox - dx), Math.abs(oz - dz));
        if (ox != 0.0D || dx != 0.0D) {
            box.slipX = p.around.pushedX() || ox != dx && p.protocol < Protocols.V1_13
                    && PlayerBox.slipped(dx, ox < 0.0D ? box.minX : box.maxX);
            box.pastX = false;
        }
        if (oz != 0.0D || dz != 0.0D) {
            box.slipZ = p.around.pushedZ() || oz != dz && p.protocol < Protocols.V1_13
                    && PlayerBox.slipped(dz, oz < 0.0D ? box.minZ : box.maxZ);
            box.pastZ = false;
        }
        if (p.collidedHorizontally || dy > oy || stepped) {
            p.floorOnly = !p.bumped && !p.collidedHorizontally && !stepTried && oy < 0.0D && dy <= 0.0D;
            p.bumped = true;
        }
        if (p.flying && dy < oy) {
            // A ceiling stops a flying move but not its motion (moveEntityWithHeading keeps 0.6 of the one before):
            // inputs that end against it alike leave different motions.
            p.bumped = true;
            p.ceilingHeld = true;
        }
        boolean collidedVertically = oy != dy;
        p.onGround = collidedVertically && oy < 0.0D;
        // The block the player stands on (a fence, wall or gate one below an air block counts).
        int bx = PlayerPhysics.floor(p.x);
        int by = PlayerPhysics.floor(p.y - 0.20000000298023224D);
        int bz = PlayerPhysics.floor(p.z);
        int under = w.state(bx, by, bz);
        if (under == 0) {
            int below = w.state(bx, by - 1, bz);
            int id = below >>> 4;
            if (below != BlockStates.UNKNOWN && Materials.fenceLike(id)) {
                under = below;
            }
        }
        if (under == BlockStates.UNKNOWN) {
            p.uncertain = true;
        }
        int underId = under >>> 4;
        p.bounced = underId == 165 && collidedVertically && !p.sneaking;
        if (p.bounced && oy > 0.0D) {
            // A jump and a bounce stopped by a ceiling or a step alike go on with different motions.
            p.bumped = true;
            p.floorOnly = false;
        }
        // EntityLivingBase.updateFallState: out of water, the moved box is tested again (and pushed along the flow)
        // before the collided axes stop; the push then takes the branch's friction. A fall into water is pushed twice.
        if (!p.inWater && flowing.waterPush(w, !p.flying)) {
            p.inWater = true;
        }
        if (hitX) {
            p.motionX = 0.0D;
        }
        if (hitZ) {
            p.motionZ = 0.0D;
        }
        if (oy != dy) {
            // Block.onLanded: slime bounces (unless sneaking), everything else stops.
            if (underId == 165 && !p.sneaking) {
                if (p.motionY < 0.0D) {
                    p.motionY = -p.motionY;
                }
            } else {
                p.motionY = 0.0D;
            }
        }
        if (!p.flying && !(p.onGround && p.sneaking) && p.onGround && underId == 165) {
            // BlockSlime.onEntityCollidedWithBlock (walking on slime), behind canTriggerWalking: not while flying.
            if (Math.abs(p.motionY) < 0.1D && !p.sneaking) {
                double d0 = 0.4D + Math.abs(p.motionY) * 0.2D;
                p.motionX *= d0;
                p.motionZ *= d0;
            }
        }
        inside.blockCollisions(w);
    }

    /**
     * {@code Entity.moveEntity}: a sneaking player on the ground is held at an edge, the move shortened in steps of
     * 0.05 ({@link PlayerPhysics#wantedX}, {@link PlayerPhysics#wantedZ}). Apart from {@link #move}, as {@link #step}:
     * rare, and the small method is the one the JIT inlines the block reads into.
     */
    private void hold(BlockStates w, double dx, double dz) {
        double d6 = 0.05D;
        // 1.11+ looks one step height down instead of a block.
        double drop = Protocols.sneakEdgeDrop(p.protocol);
        while (dx != 0.0D
                && clip.empty(w, box.minX + dx, box.minY - drop, box.minZ, box.maxX + dx, box.maxY - drop, box.maxZ)) {
            if (dx < d6 && dx >= -d6) {
                dx = 0.0D;
            } else if (dx > 0.0D) {
                dx -= d6;
            } else {
                dx += d6;
            }
        }
        while (dz != 0.0D
                && clip.empty(w, box.minX, box.minY - drop, box.minZ + dz, box.maxX, box.maxY - drop, box.maxZ + dz)) {
            if (dz < d6 && dz >= -d6) {
                dz = 0.0D;
            } else if (dz > 0.0D) {
                dz -= d6;
            } else {
                dz += d6;
            }
        }
        while (dx != 0.0D && dz != 0.0D
                && clip.empty(w, box.minX + dx, box.minY - drop, box.minZ + dz, box.maxX + dx, box.maxY - drop, box.maxZ
                        + dz)) {
            if (dx < d6 && dx >= -d6) {
                dx = 0.0D;
            } else if (dx > 0.0D) {
                dx -= d6;
            } else {
                dx += d6;
            }
            if (dz < d6 && dz >= -d6) {
                dz = 0.0D;
            } else if (dz > 0.0D) {
                dz -= d6;
            } else {
                dz += d6;
            }
        }
        p.wantedX = dx;
        p.wantedZ = dz;
    }

    /**
     * {@code Entity.moveEntity}'s step: the wanted move ({@code ox}, {@code oz}) again from the start box ({@code
     * s...}) lifted by the step height, kept if it gets farther than the plain one ({@code dx}, {@code dy}, {@code dz},
     * whose end the box is at). True if it stepped; the move taken is in {@link #movedX}, {@link #movedY}, {@link
     * #movedZ}.
     */
    private boolean step(BlockStates w, double ox, double oz, double dx, double dy, double dz, double sMinX,
                         double sMinY, double sMinZ, double sMaxX, double sMaxY, double sMaxZ) {
        double keepX = dx;
        double keepY = dy;
        double keepZ = dz;
        double kMinX = box.minX;
        double kMinY = box.minY;
        double kMinZ = box.minZ;
        double kMaxX = box.maxX;
        double kMaxY = box.maxY;
        double kMaxZ = box.maxZ;
        if (box.pastX) {
            box.marginX = -PlayerBox.TOUCH;
        }
        double stepHeight = p.legacy ? PlayerPhysics.LEGACY_STEP_HEIGHT : PlayerPhysics.STEP_HEIGHT;
        dy = stepHeight;
        clip.collide(w, sMinX + Math.min(0, ox), sMinY, sMinZ + Math.min(0, oz), sMaxX + Math.max(0, ox),
                sMaxY + dy, sMaxZ + Math.max(0, oz));
        // Variant 1: the lift is found for the box swept by the horizontal move.
        double eMinX = sMinX + Math.min(0, ox);
        double eMaxX = sMaxX + Math.max(0, ox);
        double eMinZ = sMinZ + Math.min(0, oz);
        double eMaxZ = sMaxZ + Math.max(0, oz);
        double d9 = dy;
        for (int i = 0; i < clip.boxes.size(); i++) {
            d9 = clip.yOffset(i, eMinX, sMinY, eMinZ, eMaxX, sMaxY, eMaxZ, d9);
        }
        double aMinX = sMinX;
        double aMinY = sMinY + d9;
        double aMinZ = sMinZ;
        double aMaxX = sMaxX;
        double aMaxY = sMaxY + d9;
        double aMaxZ = sMaxZ;
        double d15 = ox;
        for (int i = 0; i < clip.boxes.size(); i++) {
            d15 = clip.xOffset(i, aMinX, aMinY, aMinZ, aMaxX, aMaxY, aMaxZ, d15);
        }
        aMinX += d15;
        aMaxX += d15;
        double d16 = oz;
        for (int i = 0; i < clip.boxes.size(); i++) {
            d16 = clip.zOffset(i, aMinX, aMinY, aMinZ, aMaxX, aMaxY, aMaxZ, d16);
        }
        aMinZ += d16;
        aMaxZ += d16;
        // Variant 2: the lift is found for the box where it stands.
        double d17 = dy;
        for (int i = 0; i < clip.boxes.size(); i++) {
            d17 = clip.yOffset(i, sMinX, sMinY, sMinZ, sMaxX, sMaxY, sMaxZ, d17);
        }
        double cMinX = sMinX;
        double cMinY = sMinY + d17;
        double cMinZ = sMinZ;
        double cMaxX = sMaxX;
        double cMaxY = sMaxY + d17;
        double cMaxZ = sMaxZ;
        double d18 = ox;
        for (int i = 0; i < clip.boxes.size(); i++) {
            d18 = clip.xOffset(i, cMinX, cMinY, cMinZ, cMaxX, cMaxY, cMaxZ, d18);
        }
        cMinX += d18;
        cMaxX += d18;
        double d19 = oz;
        for (int i = 0; i < clip.boxes.size(); i++) {
            d19 = clip.zOffset(i, cMinX, cMinY, cMinZ, cMaxX, cMaxY, cMaxZ, d19);
        }
        cMinZ += d19;
        cMaxZ += d19;
        // 1.7.10 has only the second variant and steps down by the full step height, not by the lift.
        if (!p.legacy && d15 * d15 + d16 * d16 > d18 * d18 + d19 * d19) {
            dx = d15;
            dz = d16;
            dy = -d9;
            box.minX = aMinX;
            box.minY = aMinY;
            box.minZ = aMinZ;
            box.maxX = aMaxX;
            box.maxY = aMaxY;
            box.maxZ = aMaxZ;
        } else {
            dx = d18;
            dz = d19;
            dy = p.legacy ? -stepHeight : -d17;
            box.minX = cMinX;
            box.minY = cMinY;
            box.minZ = cMinZ;
            box.maxX = cMaxX;
            box.maxY = cMaxY;
            box.maxZ = cMaxZ;
        }
        for (int i = 0; i < clip.boxes.size(); i++) {
            dy = clip.yOffset(i, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, dy);
        }
        box.minY += dy;
        box.maxY += dy;
        if (keepX * keepX + keepZ * keepZ >= dx * dx + dz * dz) {
            dx = keepX;
            dy = keepY;
            dz = keepZ;
            box.minX = kMinX;
            box.minY = kMinY;
            box.minZ = kMinZ;
            box.maxX = kMaxX;
            box.maxY = kMaxY;
            box.maxZ = kMaxZ;
            movedX = dx;
            movedY = dy;
            movedZ = dz;
            return false;
        }
        movedX = dx;
        movedY = dy;
        movedZ = dz;
        return true;
    }
}
