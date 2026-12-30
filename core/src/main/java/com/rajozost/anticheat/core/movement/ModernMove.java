package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** {@code Entity.move} of 1.14+. */
final class ModernMove {

    private final PlayerPhysics p;
    private final BoxClip clip;
    private final FluidTravel fluids;
    private final Footing footing;
    private final InsideBlocks inside;
    private final MoveLimit limit;
    private final PlayerBox box;

    /** 1.21+. */
    private final StepHeights heights = new StepHeights();

    ModernMove(PlayerPhysics p, BoxClip clip, FluidTravel fluids, Footing footing, InsideBlocks inside, MoveLimit limit,
            PlayerBox box) {
        this.p = p;
        this.clip = clip;
        this.fluids = fluids;
        this.footing = footing;
        this.inside = inside;
        this.limit = limit;
        this.box = box;
    }

    /**
     * {@code Player.isAboveGround} (MC-2404, 1.16.2+): on the ground, or ground within the step height less the fall.
     */
    private boolean aboveGround(BlockStates w) {
        if (p.onGround) {
            return true;
        }
        if (!Protocols.sneakEdgeInAir(p.protocol)) {
            return false;
        }
        double step = (double) p.own.stepHeight;
        if (!Protocols.countsFall(p.protocol)) {
            return !canFall(w, 0.0D, 0.0D, step);
        }
        if (Double.isNaN(p.fallDistance)) {
            // Not known: ground within the step height holds or not by the fall distance.
            if (!canFall(w, 0.0D, 0.0D, step)) {
                p.uncertain = true;
            }
            return false;
        }
        boolean above = groundAfterFall(w, p.fallDistance);
        if (p.fallSlack > 0.0D) {
            double other = above ? p.fallDistance + p.fallSlack : Math.max(0.0D, p.fallDistance - p.fallSlack);
            p.uncertain |= groundAfterFall(w, other) != above;
        }
        return above;
    }

    private boolean groundAfterFall(BlockStates w, double fall) {
        double step = (double) p.own.stepHeight;
        double left = p.protocol >= Protocols.V1_21_5 ? step - fall : (double) (p.own.stepHeight - (float) fall);
        return fall < step && !canFall(w, 0.0D, 0.0D, left);
    }

    /**
     * {@code Player.canFallAtLeast}: nothing to stand on within {@code h} below the box moved by {@code ox, oz}.
     * 1.20.5+ only the space under the feet; before, the whole box moved down.
     */
    private boolean canFall(BlockStates w, double ox, double oz, double h) {
        if (Protocols.sneakEdgeUnderFeet(p.protocol)) {
            double below = p.protocol >= Protocols.V1_21_5 ? 1.0E-7D : (double) 1.0E-5F;
            clip.meet(w, box.minX + 1.0E-7D + ox, box.minY - h - below, box.minZ + 1.0E-7D + oz,
                    box.maxX - 1.0E-7D + ox, box.minY - 1.0E-7D, box.maxZ - 1.0E-7D + oz, null);
            return clip.boxes.size() == 0;
        }
        // From 1.17 the box is made from the position, so a wall that touches it holds it when their bounds overlap by
        // an ulp (AABB.intersects); before, it is the client's own.
        boolean made = p.protocol >= Protocols.V1_17;
        double x = made ? 0.0D : box.marginX;
        double y = made ? 0.0D : box.marginY;
        double z = made ? 0.0D : box.marginZ;
        clip.meet(w, box.minX + ox + x, box.minY - h + y, box.minZ + oz + z, box.maxX + ox - x, box.maxY - h - y,
                box.maxZ + oz - z, null);
        if (clip.boxes.size() > 0) {
            return false;
        }
        if (!made) {
            clip.collide(w, box.minX + ox - PlayerBox.TOUCH, box.minY - h, box.minZ + oz - PlayerBox.TOUCH, box.maxX
                    + ox + PlayerBox.TOUCH, box.maxY - h, box.maxZ + oz + PlayerBox.TOUCH);
            p.uncertain |= clip.boxes.size() > 0;
        }
        return true;
    }

    /**
     * Whether an edge may have held a sneaking move that went {@code dx, dz}: it takes 0.05 at a time ({@code
     * Player.maybeBackOffFromEdge}), so a little farther there is nothing to stand on.
     */
    boolean mayBeHeld(BlockStates w, double dx, double dz) {
        double drop = (double) p.own.stepHeight;
        box.build();
        for (int side = 0; side < 4; side++) {
            double x = dx + ((side & 1) == 0 ? -0.05D : 0.05D);
            double z = dz + ((side & 2) == 0 ? -0.05D : 0.05D);
            if (canFall(w, x, 0.0D, drop) || canFall(w, 0.0D, z, drop) || canFall(w, x, z, drop)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 1.14+ {@code Entity.move} and {@code Entity.collide} (from 1.14 the step and the clip rules of the release; the
     * sneak edge with {@link #aboveGround}; a crouching or crawling pose under blocks is uncertain).
     */
    void move(BlockStates w, double dx, double dy, double dz) {
        p.unsureMotion = p.uncertain;
        p.freeH = Math.sqrt(dx * dx + dz * dz);
        box.build();
        if (p.inWeb) {
            // Entity.stuckSpeedMultiplier, set by the cobweb the last move ended in.
            p.inWeb = false;
            double side = stuckSide(p.stuckIn);
            dx *= side;
            dy *= stuckUp(p.stuckIn);
            dz *= side;
            p.motionX = 0.0D;
            p.motionY = 0.0D;
            p.motionZ = 0.0D;
        }
        if (limit.tooFar(dx, dy, dz) || limit.outOfReach(dx, dy, dz)) {
            return;
        }
        double x0 = p.x;
        double y0 = p.y;
        double z0 = p.z;
        double dx0 = dx;
        double dz0 = dz;
        if (!p.flying && p.sneaking && (dy <= 0.0D || !Protocols.sneakEdgeOnlyDown(p.protocol)) && aboveGround(w)) {
            // Player.maybeBackOffFromEdge.
            double drop = (double) p.own.stepHeight;
            double d6 = 0.05D;
            while (dx != 0.0D && canFall(w, dx, 0.0D, drop)) {
                if (dx < d6 && dx >= -d6) {
                    dx = 0.0D;
                } else if (dx > 0.0D) {
                    dx -= d6;
                } else {
                    dx += d6;
                }
            }
            while (dz != 0.0D && canFall(w, 0.0D, dz, drop)) {
                if (dz < d6 && dz >= -d6) {
                    dz = 0.0D;
                } else if (dz > 0.0D) {
                    dz -= d6;
                } else {
                    dz += d6;
                }
            }
            while (dx != 0.0D && dz != 0.0D && canFall(w, dx, dz, drop)) {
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
        }
        p.edged = dx != dx0 || dz != dz0;
        p.bumped = p.edged;
        p.wantedX = dx;
        p.wantedY = dy;
        p.wantedZ = dz;
        double ox = dx;
        double oy = dy;
        double oz = dz;
        double sMinX = box.minX;
        double sMinY = box.minY;
        double sMinZ = box.minZ;
        double sMaxX = box.maxX;
        double sMaxY = box.maxY;
        double sMaxZ = box.maxZ;
        clip.collideAll(w, sMinX, sMinY, sMinZ, sMaxX, sMaxY, sMaxZ, ox, oy, oz);
        double rx = clip.dx;
        double ry = clip.dy;
        double rz = clip.dz;
        // Shapes.collide leaves out a move this small, but only where there is any block to test.
        boolean atRest = Math.abs(oy) < 1.0E-7D && clip.boxes.size() > 0;
        boolean vClip = oy != ry;
        boolean stepTried = (p.onGround || vClip && oy < 0.0D) && (ox != rx || oz != rz);
        boolean stepped = false;
        if (stepTried) {
            double step = (double) p.own.stepHeight;
            if (Protocols.candidateStep(p.protocol)) {
                // 1.21+: from the box as the fall left it, each height of the boxes met, lowest first.
                boolean fell = vClip && oy < 0.0D;
                double lift = fell ? ry : 0.0D;
                double aMinY = sMinY + lift;
                double aMaxY = sMaxY + lift;
                double qMinY = aMinY + (fell ? 0.0D : (double) -1.0E-5F);
                heights.begin(p, aMinY, (float) ry);
                clip.meet(w, sMinX + Math.min(0, ox), qMinY, sMinZ + Math.min(0, oz), sMaxX + Math.max(0, ox),
                        aMaxY + step, sMaxZ + Math.max(0, oz), heights);
                double h0 = rx * rx + rz * rz;
                for (int c = 0; c < heights.count(); c++) {
                    clip.collideBoxes(sMinX, aMinY, sMinZ, sMaxX, aMaxY, sMaxZ, ox, heights.get(c), oz);
                    if (clip.dx * clip.dx + clip.dz * clip.dz > h0) {
                        rx = clip.dx;
                        ry = clip.dy + lift;
                        rz = clip.dz;
                        stepped = true;
                        break;
                    }
                }
            } else {
                // 1.14-1.20.6: up and across; up from the box grown along the move, then across; then down again.
                clip.collideAll(w, sMinX, sMinY, sMinZ, sMaxX, sMaxY, sMaxZ, ox, step, oz);
                double ax = clip.dx;
                double ay = clip.dy;
                double az = clip.dz;
                double gMinX = sMinX + Math.min(0, ox);
                double gMinZ = sMinZ + Math.min(0, oz);
                double gMaxX = sMaxX + Math.max(0, ox);
                double gMaxZ = sMaxZ + Math.max(0, oz);
                clip.collideAll(w, gMinX, sMinY, gMinZ, gMaxX, sMaxY, gMaxZ, 0.0D, step, 0.0D);
                double up = clip.upTo(w, heights, gMinX, gMinZ, gMaxX, gMaxZ, sMaxY, clip.dy);
                if (up < step) {
                    clip.collideAll(w, sMinX, sMinY + up, sMinZ, sMaxX, sMaxY + up, sMaxZ, ox, 0.0D, oz);
                    if (clip.dx * clip.dx + clip.dz * clip.dz > ax * ax + az * az) {
                        ax = clip.dx;
                        ay = clip.dy + up;
                        az = clip.dz;
                    }
                }
                if (ax * ax + az * az > rx * rx + rz * rz) {
                    clip.collideAll(w, sMinX + ax, sMinY + ay, sMinZ + az, sMaxX + ax, sMaxY + ay, sMaxZ + az,
                            0.0D, -ay + oy, 0.0D);
                    rx = ax;
                    ry = ay + clip.dy;
                    rz = az;
                    stepped = true;
                }
            }
        }
        double lsq = rx * rx + ry * ry + rz * rz;
        if (lsq > 1.0E-7D || p.protocol >= Protocols.V1_21_2 && ox * ox + oy * oy + oz * oz - lsq < 1.0E-7D) {
            p.falls.along(w, rx, ry, rz);
            p.x += rx;
            p.y += ry;
            p.z += rz;
        }
        footing.heldSupport = false;
        footing.supportSplit = false;
        footing.lastMoveX = rx;
        footing.lastMoveZ = rz;
        boolean xClip = Protocols.clipByEpsilon(p.protocol) ? Math.abs(rx - ox) >= (double) 1.0E-5F : ox != rx;
        boolean zClip = Protocols.clipByEpsilon(p.protocol) ? Math.abs(rz - oz) >= (double) 1.0E-5F : oz != rz;
        // 1.14-1.18.1 stop the motion of every clipped axis, but horizontalCollision is Mth.equal's from 1.14 on: a
        // sideways move under 1.0E-7, which the collision leaves out, is no wall and does not stop a sprint.
        p.clipH = Math.max(Math.abs(ox - rx), Math.abs(oz - rz));
        p.collidedHorizontally = p.clipH >= (double) 1.0E-5F;
        boolean wall = xClip && Math.abs(ox) >= 1.0E-7D || zClip && Math.abs(oz) >= 1.0E-7D;
        if (wall || ry > oy || stepped) {
            p.floorOnly = !p.bumped && !wall && !stepTried && oy < 0.0D && ry <= 0.0D;
            p.bumped = true;
        }
        if (p.flying && ry < oy) {
            p.bumped = true;
            p.ceilingHeld = true;
        }
        boolean collidedVertically = oy != ry;
        if (stepped && p.toldGround != 0 && oy < 0.0D && Math.abs(oy - ry) < 1.0E-9D && p.protocol < Protocols.V1_21) {
            // Stepped off an edge and all the way down again: whether that sum is the fall it wanted to the last bit
            // decides the on-ground, and a motion followed from positions is not known to that bit.
            collidedVertically = p.toldGround > 0;
        }
        p.onGround = collidedVertically && oy < 0.0D;
        if (atRest && (p.inWater || p.inLava)) {
            // The jump key against the sinking of a liquid leaves a rest (or none) whose sign decides the on-ground.
            p.uncertain = true;
        }
        if (!p.inWater && p.protocol != Protocols.V1_21_4
                && !(p.dry && Math.abs(rx) <= 0.7D && Math.abs(rz) <= 0.7D && ry <= 0.2D && ry >= -1.0D)) {
            // LivingEntity.checkFallDamage: a player not in water is tested, and pushed, again where the move ended.
            fluids.enterWater(w);
        }
        if (p.protocol < Protocols.V26_4) {
            p.falls.moved(ry);
        }
        if (xClip && zClip && Protocols.cornerKeepsX(p.protocol)) {
            // The kept x motion follows the keys of a tick that moved nowhere, so nothing tells which they were.
            p.uncertain = true;
        } else if (xClip) {
            p.motionX = 0.0D;
        }
        if (zClip) {
            p.motionZ = 0.0D;
        }
        if (collidedVertically && p.protocol >= Protocols.V26_2) {
            p.bounced = false;
            p.motionY = p.onGround ? restitution(w, ry) : 0.0D;
        } else if (collidedVertically) {
            // Block.updateEntityAfterFallOn: slime bounces, a bed by two thirds, unless sneaking.
            int bounce = p.sneaking ? 0 : footing.bounce(w);
            p.bounced = bounce != 0;
            p.motionY = !p.bounced ? 0.0D : bounce == BlockTable.BED && p.motionY < 0.0D
                    ? -p.motionY * (double) 0.66F : Math.abs(p.motionY);
            if (p.bounced && oy > 0.0D) {
                // A jump and a bounce stopped by a ceiling or a step alike go on with different motions.
                p.bumped = true;
                p.floorOnly = false;
            }
        }
        box.build();
        if (p.protocol < Protocols.V1_21_2) {
            footing.stepOnSlime(w);
            inside.enter(w, x0, y0, z0);
        }
        if (p.protocol >= Protocols.V1_15 && !p.flying && (p.body & Body.GLIDES) == 0) {
            // Entity.move: setDeltaMovement(getDeltaMovement().multiply(f, 1.0D, f)), f = getBlockSpeedFactor().
            double f = footing.speedFactor(w);
            p.motionX *= f;
            p.motionZ *= f;
        }
    }

    /**
     * 26.2+ {@code Entity.restituteMovementAfterCollisions}: a fall faster than one tick's gravity (26.2: as fast) comes
     * back as it would be had the tick ended at the ground, whole from slime, three quarters from a bed.
     */
    private double restitution(BlockStates w, double moved) {
        double gravity = p.own.gravity(p.motionY);
        boolean slow = p.protocol >= Protocols.V26_3 ? -p.motionY <= gravity : -p.motionY < gravity;
        int bounce = slow || p.sneaking ? 0 : footing.bounce(w);
        if (bounce == 0) {
            return 0.0D;
        }
        p.bounced = true;
        double part = moved / p.motionY;
        double drag = 1.0D + part * ((double) 0.98F - 1.0D);
        return (part * gravity - p.motionY) * drag * (bounce == BlockTable.BED ? 0.75D : 1.0D);
    }

    /** What {@code makeStuckInBlock} multiplies a move along the ground by ({@link PlayerPhysics#stuckIn}). */
    private static double stuckSide(int stuckIn) {
        switch (stuckIn) {
            case BlockTable.BERRY_BUSH:
                return (double) 0.8F;
            case BlockTable.POWDER_SNOW:
                return (double) 0.9F;
            case InsideWalk.WEAVING_WEB:
                return 0.5D;
            default:
                return 0.25D;
        }
    }

    private static double stuckUp(int stuckIn) {
        switch (stuckIn) {
            case BlockTable.BERRY_BUSH:
                return 0.75D;
            case BlockTable.POWDER_SNOW:
                return WebHold.SNOW_UP;
            case InsideWalk.WEAVING_WEB:
                return 0.25D;
            default:
                return (double) 0.05F;
        }
    }
}
