package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** 1.14+: the liquids a tick starts in, and the travel in them. */
final class FluidTravel {

    private final PlayerPhysics p;
    private final PlayerBox box;
    private final PoseFit poses;
    private final StartScan around;
    private final WallProbe walls;

    private ModernStart ownStart;
    private ModernFluid fluid;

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
     * PlayerPhysics#airSprinting} (its sprint); {@link PlayerPhysics#tick} calls it unless the caller did, once for all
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
        s.inWater = false;
        s.inLava = false;
        s.water = s.waterX = s.waterY = s.waterZ = 0.0D;
        s.lava = s.lavaX = s.lavaY = s.lavaZ = 0.0D;
        s.dry = p.dry;
        int b = p.body & ~Body.UNSURE;
        boolean flewBefore = p.flyToggle == 0 ? p.flying : p.flyToggle == PlayerPhysics.TOGGLE_STOP;
        boolean eyes = false;
        if (!p.dry) {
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
            if (p.protocol >= Protocols.V1_16) {
                f.scan(w, p.protocol, true, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, true);
                p.uncertain |= f.uncertain;
                double strength = w.ultraWarm() ? 0.007D : 0.0023333333333333335D;
                s.inLava = f.height > 0.0D;
                s.lava = f.height;
                s.lavaX = f.flowX * strength;
                s.lavaY = f.flowY * strength;
                s.lavaZ = f.flowZ * strength;
            } else {
                s.inLava = (b & Body.TOUCHED_LAVA) != 0;
            }
            eyes = eyesInWater(w, f);
            p.uncertain |= f.uncertain;
        }
        // Entity.updateSwimming (Player: never while flying). 1.16+ LocalPlayer.isUnderWater is the last tick's.
        boolean under = p.protocol >= Protocols.V1_16 ? (b & Body.EYES_WET) != 0 : eyes;
        boolean swims = p.airSprinting && !flewBefore && ((b & Body.SWIMS) != 0 ? s.inWater
                : under && (p.protocol < Protocols.V1_17_1 || waterAtFeet(w)));
        b = b & ~(Body.SWIMS | Body.EYES_WET) | (swims ? Body.SWIMS : 0) | (eyes ? Body.EYES_WET : 0);
        if (!p.airSprinting || !s.inWater) {
            b &= ~Body.SWIM_UNSEEN;
        }
        double room = poses.headroom(w);
        int pose = b & Body.POSE;
        if (!poses.fits(room, box.height())) {
            // Inside a block (one placed or pushed onto the player).
            p.uncertain = true;
        }
        boolean crawls = pose == Body.SWIMMING && !s.inWater;
        s.slow = crawls || !p.flying && !swims && poses.fits(room, (double) 1.5F)
                && (p.crouched || !poses.fits(room, PlayerPhysics.HEIGHT));
        around.pushOutModern(w);
        s.body = b;
        s.uncertain = p.uncertain;
        p.uncertain = wasUncertain;
        p.start = s;
    }

    private boolean waterAtFeet(BlockStates w) {
        int s = w.state(PlayerPhysics.floor(p.x), PlayerPhysics.floor(p.y), PlayerPhysics.floor(p.z));
        return s != BlockStates.UNKNOWN && Materials.water(BlockStates.first(s) >>> 4);
    }

    /** The eyes of the pose under the water's surface ({@code Entity.isEyeInFluid}, 1.14 {@code isUnderLiquid}). */
    private boolean eyesInWater(BlockStates w, ModernFluid f) {
        int pose = p.body & Body.POSE;
        double eye = p.y + (double) (pose == Body.STANDING ? 1.62F : pose == Body.CROUCHING ? 1.27F : 0.4F);
        if (p.protocol >= Protocols.V1_16 && p.protocol < Protocols.V1_20_5) {
            eye -= (double) 0.11111111F;
        }
        double surface = f.surface(w, PlayerPhysics.floor(p.x), PlayerPhysics.floor(eye), PlayerPhysics.floor(p.z));
        if (p.protocol < Protocols.V1_16) {
            surface = (double) ((float) surface + 0.11111111F);
        }
        return eye < surface;
    }

    /** A liquid's push. 1.16+: a player almost still is pushed at least 0.0045. */
    void flowPush(double px, double py, double pz) {
        if (px == 0.0D && py == 0.0D && pz == 0.0D) {
            return;
        }
        if (p.protocol >= Protocols.V1_16 && Math.abs(p.motionX) < 0.003D && Math.abs(p.motionZ) < 0.003D) {
            double lsq = px * px + py * py + pz * pz;
            double len = p.protocol >= Protocols.V1_17 ? Math.sqrt(lsq) : (double) (float) Math.sqrt(lsq);
            if (len < 0.0045000000000000005D) {
                double k = len < (p.protocol >= Protocols.V1_21_2 ? (double) 1.0E-5F : 1.0E-4D) ? 0.0D : 1.0D / len;
                px = px * k * 0.0045000000000000005D;
                py = py * k * 0.0045000000000000005D;
                pz = pz * k * 0.0045000000000000005D;
            }
        }
        p.motionX += px;
        p.motionY += py;
        p.motionZ += pz;
    }

    /** The water test and push of {@code LivingEntity.checkFallDamage} where the move ended. */
    void enterWater(BlockStates w) {
        if (fluid == null) {
            fluid = new ModernFluid();
        }
        box.build();
        fluid.scan(w, p.protocol, false, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, true);
        p.uncertain |= fluid.uncertain;
        if (fluid.found) {
            p.inWater = true;
            p.fallDistance = 0.0D;
            p.fallSlack = 0.0D;
            if (!p.flying) {
                flowPush(fluid.flowX * 0.014D, fluid.flowY * 0.014D, fluid.flowZ * 0.014D);
            }
        }
    }

    /**
     * 1.14+ {@code LivingEntity.aiStep} with the jump key: up in a liquid deeper than 0.4 (or off the ground), else a
     * jump.
     */
    void jump(ModernStart s) {
        if (p.flying) {
            return;
        }
        boolean shallow;
        if (p.protocol >= Protocols.V1_16) {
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
            p.jump();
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
                int id = BlockStates.first(head) >>> 4;
                if (head != BlockStates.UNKNOWN && (Materials.water(id) || Materials.lava(id))) {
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
        boolean falling = p.motionY <= 0.0D;
        if (s.inWater) {
            float friction = p.sprinting ? 0.9F : 0.8F;
            float speed = 0.02F;
            // 1.21+: an attribute, a third for each level.
            boolean attribute = p.protocol >= Protocols.V1_21;
            float strider = attribute ? (float) (Math.min(3, p.depthStrider) / 3.0D)
                    : (float) Math.min(3, p.depthStrider);
            if (!p.onGround) {
                strider *= 0.5F;
            }
            if (strider > 0.0F) {
                friction += attribute ? (0.54600006F - friction) * strider : (0.54600006F - friction) * strider / 3.0F;
                speed += attribute ? (p.moveSpeed - speed) * strider : (p.moveSpeed - speed) * strider / 3.0F;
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
            sink(falling);
        } else {
            p.keys.push(strafe, forward, 0.02F);
            p.correct();
            p.moveAny(w, p.motionX, p.motionY, p.motionZ);
            p.motionX *= 0.5D;
            p.motionZ *= 0.5D;
            if (p.protocol >= Protocols.V1_16 && s.lava <= 0.4D) {
                p.motionY *= (double) 0.8F;
                sink(falling);
            } else {
                p.motionY *= 0.5D;
            }
            p.motionY += -0.08D / 4.0D;
        }
        p.otherMotionY = PlayerPhysics.LIFT;
        if (p.collidedHorizontally && walls.offsetFree(w, p.motionX, p.motionY + (double) 0.6F - p.y + y0, p.motionZ)) {
            p.otherMotionY = p.motionY;
            p.motionY = PlayerPhysics.LIFT;
        }
        return true;
    }

    /** {@code LivingEntity.getFluidFallingAdjustedMovement}: gravity in a liquid, none while sprinting. */
    private void sink(boolean falling) {
        if (p.sprinting) {
            return;
        }
        if (falling && Math.abs(p.motionY - 0.005D) >= 0.003D && Math.abs(p.motionY - 0.08D / 16.0D) < 0.003D) {
            p.motionY = -0.003D;
        } else {
            p.motionY -= 0.08D / 16.0D;
        }
    }
}
