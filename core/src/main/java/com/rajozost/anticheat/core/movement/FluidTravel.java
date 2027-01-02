package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** 1.14+: the liquids a tick starts in, and the travel in them. */
final class FluidTravel {

    /** {@code 0.0045000000000000005}: the least a liquid pushes who is almost still. */
    private static final double LEAST = 0.0045000000000000005D;

    private final PlayerPhysics p;
    private final PlayerBox box;
    private final PoseFit poses;
    private final StartScan around;
    private final WallProbe walls;

    private ModernStart ownStart;
    private ModernFluid fluid;
    /** 26.1 and 26.3: the liquids where the move ended, made when first needed, and the depth of the lava then. */
    private ModernStart after;
    private double lavaAfter;
    /** Only a modern server's players have one. */
    private PushOut out;

    FluidTravel(PlayerPhysics p, PlayerBox box, PoseFit poses, StartScan around, WallProbe walls) {
        this.p = p;
        this.box = box;
        this.poses = poses;
        this.around = around;
        this.walls = walls;
    }

    /**
     * 1.14+ {@code Entity.baseTick} and the start of {@code LocalPlayer.aiStep}, as far as no key of the tick matters:
     * the liquids at the box and their pushes, the eyes, swimming, the slow walk of the pose and the push out of
     * blocks. Reads {@link PlayerPhysics#body}, {@link PlayerPhysics#crouched} (the last tick's shift key) and {@link
     * PlayerPhysics#airSprinting} (its sprint, unless {@link PlayerPhysics#struck}); {@link PlayerPhysics#tick} calls it unless the caller did, once for all
     * inputs from this start.
     */
    void begin(BlockStates w) {
        if (ownStart == null) {
            ownStart = new ModernStart();
        }
        ModernStart s = ownStart;
        p.protocol = w.protocol();
        boolean wasUncertain = p.uncertain;
        p.uncertain = (p.body & Body.UNSURE) != 0;
        s.clear();
        s.dry = p.dry;
        int b = p.body & ~Body.UNSURE;
        boolean flewBefore = p.flyToggle == 0 ? p.flying : p.flyToggle == PlayerPhysics.TOGGLE_STOP;
        boolean eyes = !p.dry && read(w, s);
        // Entity.updateSwimming (Player: never while flying). 1.16-26.3 LocalPlayer.isUnderWater is the last tick's.
        boolean last = p.protocol >= Protocols.V1_16 && p.protocol < Protocols.V26_4;
        boolean under = last ? (b & Body.EYES_WET) != 0 : eyes;
        boolean sprinted = p.airSprinting && !p.struck;
        boolean swims = sprinted && !flewBefore && ((b & Body.SWIMS) != 0 ? s.inWater
                : under && maySwim(w));
        b = b & ~(Body.SWIMS | Body.EYES_WET) | (swims ? Body.SWIMS : 0) | (eyes ? Body.EYES_WET : 0);
        if (!sprinted || !s.inWater) {
            b &= ~Body.SWIM_UNSEEN;
        }
        // Its eyes were in the water in a lower pose, which begins a swim: that of a block not known, or of the swim that
        // ends here and is not known either.
        boolean ends = !sprinted && (p.body & Body.SWIM_UNSEEN) != 0;
        boolean lower = (p.body & Body.UNSURE) != 0 && !eyes
                || ends && (!eyes || (p.body & Body.SWIMS) != 0 && !deep(w));
        if (lower && !swims && !flewBefore && (sprinted || last) && maySwim(w)) {
            b = b & ~Body.EYES_WET | Body.SWIM_UNSEEN;
        }
        double room = poses.headroom(w);
        int pose = b & Body.POSE;
        // Inside a block (one placed or pushed onto the player).
        p.uncertain |= !poses.fits(room, box.height()) && (w.table() == null || poses.insideParts(w));
        // LivingEntity.isVisuallySwimming: also the pose of a glide that just ended.
        boolean crawls = (pose == Body.SWIMMING || pose == Body.LYING && (b & (Body.GLIDES | Body.SPUN)) == 0) && !s.inWater;
        s.slow = crawls || !p.flying && !swims && poses.fits(room, (double) 1.5F)
                && (p.crouched || !poses.fits(room, PlayerPhysics.HEIGHT));
        s.outX = Double.NaN;
        s.outZ = Double.NaN;
        if (w.table() == null) {
            around.pushOutModern(w);
        } else {
            pushOut(w, s);
        }
        // Not known until a pose fits again (PoseFit.endPose).
        s.body = b | p.body & Body.UNSURE;
        s.uncertain = p.uncertain;
        p.uncertain = wasUncertain;
        p.start = s;
    }

    /** The liquids at the box and their pushes; whether the eyes are in water. */
    private boolean read(BlockStates w, ModernStart s) {
        if (fluid == null) {
            fluid = new ModernFluid();
        }
        ModernFluid f = fluid;
        box.build();
        f.scan(w, p.protocol, false, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, true);
        p.uncertain |= f.uncertain;
        s.inWater = f.found;
        s.water = f.height;
        s.waterX = f.flowX * 0.014D;
        s.waterY = f.flowY * 0.014D;
        s.waterZ = f.flowZ * 0.014D;
        if (p.protocol >= Protocols.V1_16_2 || p.protocol >= Protocols.V1_16 && !s.inWater) {
            f.scan(w, p.protocol, true, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, true);
            p.uncertain |= f.uncertain;
            double strength = w.ultraWarm() ? 0.007D : 0.0023333333333333335D;
            s.lava = f.height;
            s.lavaX = f.flowX * strength;
            s.lavaY = f.flowY * strength;
            s.lavaZ = f.flowZ * strength;
        }
        s.inLava = p.protocol >= Protocols.V1_16_2 ? s.lava > 0.0D : (p.body & Body.TOUCHED_LAVA) != 0;
        boolean eyes = eyesInWater(w, f);
        p.uncertain |= f.uncertain;
        return eyes;
    }

    private void pushOut(BlockStates w, ModernStart s) {
        if (out == null) {
            out = new PushOut(p, box);
        }
        out.scan(w);
        p.uncertain |= out.uncertain;
        s.outX = out.x;
        s.outZ = out.z;
    }

    private boolean waterAtFeet(BlockStates w) {
        int s = w.state(PlayerPhysics.floor(p.x), PlayerPhysics.floor(p.y), PlayerPhysics.floor(p.z));
        return s != BlockStates.UNKNOWN && BlockEffects.water(w, BlockStates.first(s));
    }

    /** The surface of the lava in the block, NaN without any. */
    double lavaTop(BlockStates w, int x, int y, int z) {
        if (fluid == null) {
            fluid = new ModernFluid();
        }
        double top = fluid.lavaSurface(w, x, y, z);
        p.uncertain |= fluid.uncertain;
        return top;
    }

    /** The surface of the water in the block, NaN without any; {@code own}: whatever water is above. */
    double waterTop(BlockStates w, int x, int y, int z, boolean own) {
        if (fluid == null) {
            fluid = new ModernFluid();
        }
        double top = own ? fluid.ownSurface(w, x, y, z) : fluid.surface(w, x, y, z, false);
        p.uncertain |= fluid.uncertain;
        return top;
    }

    /** The eyes of the pose under the water's surface ({@code Entity.isEyeInFluid}, 1.14 {@code isUnderLiquid}). */
    private boolean eyesInWater(BlockStates w, ModernFluid f) {
        return f.covers(w, p.protocol, p.x, p.y + eyeHeight(p.body & Body.POSE), p.z);
    }

    /** Whether the eyes are in water also of one that does not swim. */
    private boolean deep(BlockStates w) {
        return !p.dry && fluid.covers(w, p.protocol, p.x, p.y + eyeHeight(p.crouched ? Body.CROUCHING : Body.STANDING), p.z);
    }

    /** Whether a client that sprints with its eyes in the water swims from here. */
    boolean maySwim(BlockStates w) {
        return p.protocol < Protocols.V1_17_1 || waterAtFeet(w);
    }

    static double eyeHeight(int pose) {
        return (double) (pose == Body.STANDING ? 1.62F : pose == Body.CROUCHING ? 1.27F : 0.4F);
    }

    /** {@code Entity.isPushedByFluid}: the pushes of the tick's start, from 26.4 on as one. */
    void push(ModernStart s) {
        if (p.protocol < Protocols.V26_4) {
            flowPush(s.waterX, s.waterY, s.waterZ);
            flowPush(s.lavaX, s.lavaY, s.lavaZ);
            return;
        }
        double px = s.waterX + s.lavaX;
        double py = s.waterY + s.lavaY;
        double pz = s.waterZ + s.lavaZ;
        double x = p.motionX + px;
        double z = p.motionZ + pz;
        double len = Math.sqrt(px * px + py * py + pz * pz);
        if (x * x + z * z < 9.0E-6D && len > (double) 1.0E-5F && len < LEAST) {
            px = px / len * LEAST;
            py = py / len * LEAST;
            pz = pz / len * LEAST;
        }
        p.motionX += px;
        p.motionY += py;
        p.motionZ += pz;
    }

    /** A liquid's push. 1.16+: a player almost still is pushed at least {@link #LEAST}. */
    private void flowPush(double px, double py, double pz) {
        if (px == 0.0D && py == 0.0D && pz == 0.0D) {
            return;
        }
        if (p.protocol >= Protocols.V1_16 && Math.abs(p.motionX) < 0.003D && Math.abs(p.motionZ) < 0.003D) {
            double lsq = px * px + py * py + pz * pz;
            double len = p.protocol >= Protocols.V1_17 ? Math.sqrt(lsq) : (double) (float) Math.sqrt(lsq);
            if (len < LEAST) {
                double k = len < (p.protocol >= Protocols.V1_21_2 ? (double) 1.0E-5F : 1.0E-4D) ? 0.0D : 1.0D / len;
                px = px * k * LEAST;
                py = py * k * LEAST;
                pz = pz * k * LEAST;
            }
        }
        p.motionX += px;
        p.motionY += py;
        p.motionZ += pz;
    }

    /**
     * The water test and push of {@code LivingEntity.checkFallDamage} where the move ended; 26.1 and 26.3 test and push
     * as at the tick's start, by lava too, and later releases not at all.
     */
    void enterWater(BlockStates w) {
        if (p.protocol >= Protocols.V26_1) {
            if (p.protocol < Protocols.V26_4) {
                enterFluids(w);
            }
            return;
        }
        if (fluid == null) {
            fluid = new ModernFluid();
        }
        box.build();
        fluid.scan(w, p.protocol, false, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, true);
        p.uncertain |= fluid.uncertain;
        if (fluid.found) {
            p.inWater = true;
            p.falls.reset();
            if (!p.flying) {
                flowPush(fluid.flowX * 0.014D, fluid.flowY * 0.014D, fluid.flowZ * 0.014D);
            }
        }
    }

    private void enterFluids(BlockStates w) {
        if (after == null) {
            after = new ModernStart();
        }
        after.clear();
        boolean eyes = read(w, after);
        lavaAfter = after.lava;
        p.inWater = after.inWater;
        p.inLava = after.inLava;
        p.body = p.body & ~Body.EYES_WET | (eyes ? Body.EYES_WET : 0);
        if (p.inWater) {
            p.falls.reset();
        }
        if (!p.flying) {
            push(after);
        }
    }

    /**
     * 1.14+ {@code LivingEntity.aiStep} with the jump key: up in a liquid deeper than 0.4 (or off the ground), else a
     * jump.
     */
    void jump(BlockStates w, ModernStart s) {
        if (p.flying) {
            return;
        }
        boolean shallow;
        if (p.protocol >= Protocols.V26_4) {
            if (Math.max(s.water, s.lava) > (p.onGround ? 0.4D : 0.0D)) {
                p.motionY += 0.03999999910593033D;
                return;
            }
            shallow = false;
        } else if (p.protocol >= Protocols.V1_16) {
            double depth = s.inLava ? s.lava : s.water;
            boolean wet = s.inWater && depth > 0.0D;
            if ((wet || s.inLava) && (!p.onGround || depth > 0.4D)) {
                p.motionY += 0.03999999910593033D;
                return;
            }
            shallow = wet;
        } else {
            if (s.inLava || s.water > 0.0D && (!p.onGround || s.water > 0.4D)) {
                p.motionY += 0.03999999910593033D;
                return;
            }
            shallow = s.water > 0.0D;
        }
        if ((p.onGround || shallow) && p.jumpTicks == 0) {
            p.jump(w);
            p.jumpTicks = 10;
        }
    }

    /**
     * 1.14+ {@code Player.travel} and {@code LivingEntity.travel} in water or lava (not flying); false if the player is
     * in neither.
     */
    boolean travel(BlockStates w, ModernStart s, float strafe, float forward) {
        if ((p.body & Body.SWIMS) != 0) {
            // A swimmer's vertical motion turns to its look; up only with the jump key or under water.
            double look = -(double) p.keys.sin(p.pitch * 0.017453292F);
            if (look > 0.0D && !p.jumpKey) {
                int head = w.state(PlayerPhysics.floor(p.x), PlayerPhysics.floor(p.y + 1.0D - 0.1D),
                        PlayerPhysics.floor(p.z));
                if (head == BlockStates.UNKNOWN || BlockStates.twoStates(head)) {
                    p.uncertain = true;
                }
                if (head != BlockStates.UNKNOWN && BlockEffects.liquid(w, BlockStates.first(head))) {
                    p.motionY += (look - p.motionY) * 0.06D;
                }
            } else {
                p.motionY += (look - p.motionY) * (look < -0.2D ? 0.085D : 0.06D);
            }
        }
        if (!s.inWater && !s.inLava) {
            return false;
        }
        double y0 = p.y;
        lavaAfter = s.lava;
        boolean falling = p.motionY <= 0.0D;
        double gravity = p.own.gravity(p.motionY);
        if (s.inWater) {
            float friction = p.sprinting ? 0.9F : 0.8F;
            float speed = 0.02F;
            // 1.21+: an attribute, a third for each level.
            boolean attribute = p.protocol >= Protocols.V1_21;
            float strider = p.own.strider(p.protocol, p.depthStrider);
            if (!p.onGround) {
                strider *= 0.5F;
            }
            if (strider > 0.0F) {
                friction += attribute ? (0.54600006F - friction) * strider : (0.54600006F - friction) * strider / 3.0F;
                speed += attribute ? (p.moveSpeed - speed) * strider : (p.moveSpeed - speed) * strider / 3.0F;
            }
            if (p.own.dolphinsGrace) {
                friction = 0.96F;
            }
            p.keys.push(strafe, forward, speed);
            p.correct();
            p.moveAny(w, p.motionX, p.motionY, p.motionZ);
            if (p.collidedHorizontally && around.onLadder(w)) {
                p.motionY = 0.2D;
            }
            p.motionX *= (double) friction;
            p.motionY *= (double) 0.8F;
            p.motionZ *= (double) friction;
            sink(falling, gravity);
        } else {
            p.keys.push(strafe, forward, 0.02F);
            p.correct();
            p.moveAny(w, p.motionX, p.motionY, p.motionZ);
            p.motionX *= 0.5D;
            p.motionZ *= 0.5D;
            if (p.protocol >= Protocols.V1_16 && lavaAfter <= 0.4D) {
                p.motionY *= (double) 0.8F;
                sink(falling, gravity);
            } else {
                p.motionY *= 0.5D;
            }
            p.motionY += -gravity / 4.0D;
        }
        p.otherMotionY = PlayerPhysics.LIFT;
        boolean mayLift = p.protocol < Protocols.V26_4 || p.jumpKey || (p.body & Body.SWIMS) != 0;
        if (mayLift && p.collidedHorizontally && walls.offsetFree(w, p.motionX, p.motionY + (double) 0.6F
                - p.y + y0, p.motionZ)) {
            p.otherMotionY = p.motionY;
            p.motionY = PlayerPhysics.LIFT;
        }
        return true;
    }

    /** {@code LivingEntity.getFluidFallingAdjustedMovement}: gravity in a liquid, none while sprinting. */
    private void sink(boolean falling, double gravity) {
        if (p.sprinting || gravity == 0.0D) {
            return;
        }
        if (falling && Math.abs(p.motionY - 0.005D) >= 0.003D && Math.abs(p.motionY - gravity / 16.0D) < 0.003D) {
            p.motionY = -0.003D;
        } else {
            p.motionY -= gravity / 16.0D;
        }
    }
}
