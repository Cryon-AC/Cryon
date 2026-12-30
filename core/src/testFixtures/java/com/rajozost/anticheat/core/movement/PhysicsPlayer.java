package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/**
 * A 1.21.11 or 1.21.1 client's own player ({@code LocalPlayer.aiStep}): its keys, when a sprint starts and stops, the
 * item in its hand, and what the server's packets set of it, moved by {@link PlayerPhysics}. One {@link #tick} per
 * client tick.
 */
public final class PhysicsPlayer {

    /** {@code Input}'s flags. */
    public static final int FORWARD = 1;
    public static final int BACKWARD = 2;
    public static final int LEFT = 4;
    public static final int RIGHT = 8;
    public static final int JUMP = 16;
    public static final int SHIFT = 32;
    public static final int SPRINT = 64;

    /** {@code Options.sprintWindow}. */
    private static final int SPRINT_WINDOW = 7;
    private static final String SPRINTING = "minecraft:sprinting";
    /** {@code isHorizontalCollisionMinor}. */
    private static final double MINOR = (double) 0.13962634F;

    public final PlayerPhysics body = new PlayerPhysics();
    private int keys;
    private boolean sprinting;
    private boolean minorWall;
    private int sprintTrigger;
    /** Up to 1.21.4: {@code hasEnoughImpulseToStartSprinting} of the last tick, by the keys as the tick slowed them. */
    private boolean impulseBefore;
    private boolean using;
    /** {@code startedUsingItem}. */
    private boolean started;
    private int drawn;
    private double baseSpeed = 0.1D;
    /** {@code movement_speed}'s modifiers by id: amount and operation. */
    private final Map<String, double[]> speeds = new HashMap<>();
    public int food = 20;
    /** What a speed cheat makes of its speed. */
    public float boost = 1.0F;

    /** What the server gave it: attributes and effects. */
    public final OwnTraits own = new OwnTraits();

    public PhysicsPlayer() {
        body.own = own;
    }

    /** The keys it held in its last tick. */
    public int keys() {
        return keys;
    }

    public boolean sprinting() {
        return sprinting;
    }

    public boolean using() {
        return using;
    }

    /** {@code LivingEntity.getTicksUsingItem}: from the last start, also one by the server's word. */
    public int drawn() {
        return drawn;
    }

    /** How high its box is in this pose. */
    public double height() {
        return body.box.height();
    }

    /** The server's teleport ended here, with this motion. What held it up before does for one more step. */
    public void placed(double x, double y, double z, double motionX, double motionY, double motionZ) {
        body.place(x, y, z);
        body.motionX = motionX;
        body.motionY = motionY;
        body.motionZ = motionZ;
    }

    /** The server's shared flags for it ({@code Entity.DATA_SHARED_FLAGS_ID}), which it takes as its own. */
    public void flags(int flags) {
        sprinting = (flags & 1 << 3) != 0;
        has(Body.SWIMS, (flags & 1 << 4) != 0);
        has(Body.GLIDES, (flags & 1 << 7) != 0);
    }

    private void has(int flag, boolean now) {
        body.body = now ? body.body | flag : body.body & ~flag;
    }

    /** The server's pose for it ({@link Body#POSE}, {@link Body#SPUN}), whose box it has until the next tick ends. */
    public void pose(int pose) {
        body.body = body.body & ~(Body.POSE | Body.SPUN) | pose;
    }

    /** {@code LivingEntity.isFallFlying}. */
    public boolean glides() {
        return (body.body & Body.GLIDES) != 0;
    }

    /** The jump key went down in the air, with an elytra on: it glides from its next tick on if it can. */
    public void glide() {
        body.startsGlide = true;
    }

    /** {@code TridentItem.releaseUsing} of a drawn trident with Riptide, before the tick; looking there. */
    public void thrown(BlockStates world, float yaw, float pitch, float strength) {
        body.yaw = yaw;
        body.pitch = pitch;
        body.riptide(world, strength);
    }

    /** The server has it spin, or no more ({@code LivingEntity.isAutoSpinAttack}). */
    public void spins(boolean spins) {
        has(Body.SPINS, spins);
    }

    /**
     * {@code LivingEntity.checkAutoSpinAttack}, right after the tick's move.
     *
     * @param hit somebody was in the way
     * @param charged and the weapon in its hand was charged: a hit like any other
     * @return whether that turned it around
     */
    public boolean spun(boolean hit, boolean charged) {
        if (body.spin == 0) {
            return false;
        }
        body.spin = hit || body.collidedHorizontally ? 0 : body.spin - 1;
        if (hit) {
            if (charged) {
                hits();
            }
            body.motionX *= -0.2D;
            body.motionY *= -0.2D;
            body.motionZ *= -0.2D;
        }
        return hit;
    }

    /** {@code FireworkRocketEntity.tick} of those that carry it, after its own tick. */
    public void rockets(int rockets) {
        body.rockets(rockets);
    }

    /** {@code LocalPlayer.onSyncedDataUpdated}: whether the server has it use an item. */
    public void usesItem(boolean uses) {
        if (uses != started) {
            using = uses;
            drawn = 0;
            started = uses;
        }
    }

    /** The use key went down on an item that can be used. */
    public void startUse() {
        if (!using) {
            using = true;
            started = true;
            drawn = 0;
        }
    }

    public void stopUse() {
        using = false;
        started = false;
    }

    /** {@code ClientboundUpdateAttributesPacket}: {@code movement_speed}, all its modifiers replaced. */
    public void speed(double base, Map<String, double[]> modifiers) {
        baseSpeed = base;
        speeds.clear();
        speeds.putAll(modifiers);
    }

    /** {@code Player.attack} with a charged weapon, before the tick's move: a sprint ends, and slows down. */
    public void hits() {
        if (sprinting) {
            body.motionX *= 0.6D;
            body.motionZ *= 0.6D;
            sprint(false);
        }
    }

    private void sprint(boolean now) {
        sprinting = now;
        speeds.remove(SPRINTING);
        if (now) {
            speeds.put(SPRINTING, new double[] {(double) 0.3F, 2});
        }
    }

    /** {@code AttributeInstance.calculateValue}, of an attribute between 0 and 1. */
    public static double value(double base, Collection<double[]> modifiers) {
        return Math.min(1.0D, sum(base, modifiers));
    }

    /** The same for one without a bound that matters. */
    public static double sum(double base, Collection<double[]> modifiers) {
        double added = base;
        for (double[] m : modifiers) {
            added += m[1] == 0 ? m[0] : 0.0D;
        }
        double value = added;
        for (double[] m : modifiers) {
            value += m[1] == 1 ? added * m[0] : 0.0D;
        }
        for (double[] m : modifiers) {
            value *= m[1] == 2 ? 1.0D + m[0] : 1.0D;
        }
        return Math.max(0.0D, Math.min(1024.0D, value));
    }

    /** {@code LocalPlayer.tick} with these keys down, looking there. */
    public void tick(BlockStates world, int held, float yaw, float pitch) {
        PlayerPhysics p = body;
        boolean forwardBefore = forward(keys) > 0;
        boolean eyesWet = (p.body & Body.EYES_WET) != 0;
        p.yaw = yaw;
        p.pitch = pitch;
        p.airSprinting = sprinting; // Entity.updateSwimming: also what the server's flags just made it
        p.crouched = p.sneaking;
        p.dry = false;
        p.start = null;
        p.fluids.begin(world);
        p.airSprinting = p.sprinting; // the last tick's, whatever ended its sprint since
        boolean water = p.start.inWater;
        boolean swims = (p.start.body & Body.SWIMS) != 0;
        boolean slow = p.start.slow;

        keys = held;
        if (sprintTrigger > 0) {
            sprintTrigger--;
        }
        boolean forward = forward(keys) > 0;
        // $$1 of aiStep is the shift key of the tick before.
        if (p.sneaking || using || (keys & BACKWARD) != 0) {
            sprintTrigger = 0;
        }
        boolean fed = food > 6;
        boolean impulse = forward && (eyesWet || !slow && !using);
        boolean flies = glides() && (p.protocol <= Protocols.V1_21_4 || !eyesWet);
        if (!sprinting && !flies && forward && fed && !(water && !eyesWet) && !using && (!slow || eyesWet)) {
            boolean pressed = p.protocol <= Protocols.V1_21_4
                    ? !impulseBefore && !p.sneaking && (p.onGround || eyesWet) : !forwardBefore;
            if (pressed) {
                if (sprintTrigger > 0) {
                    sprint(true);
                } else {
                    sprintTrigger = SPRINT_WINDOW;
                }
            }
            if ((keys & SPRINT) != 0) {
                sprint(true);
            }
        }
        impulseBefore = impulse;
        if (sprinting) {
            boolean stops = swims ? !fed || !water || !forward && !p.onGround && (keys & SHIFT) == 0
                    : !fed || water && !eyesWet || !forward || p.collidedHorizontally && !minorWall;
            if (stops) {
                sprint(false);
            }
        }
        p.sprinting = sprinting;
        p.sneaking = (keys & SHIFT) != 0;
        p.moveSpeed = (float) sum(baseSpeed, speeds.values()) * boost;
        double x = p.x;
        double z = p.z;
        int strafe = strafe(keys);
        int ahead = forward(keys);
        drawn += using ? 1 : 0;
        p.tick(world, ahead, strafe, (keys & JUMP) != 0, using);
        p.startsGlide = false;
        minorWall = p.collidedHorizontally && Protocols.minorWallKeepsSprint(p.protocol)
                && minor(yaw, strafe, ahead, p.x - x, p.z - z);
        p.endPose(world);
    }

    private static int forward(int keys) {
        return (keys & FORWARD) / FORWARD - (keys & BACKWARD) / BACKWARD;
    }

    private static int strafe(int keys) {
        return (keys & LEFT) / LEFT - (keys & RIGHT) / RIGHT;
    }

    private static boolean minor(float yaw, int strafe, int forward, double mx, double mz) {
        double rad = (double) (yaw * 0.017453292F);
        double x = strafe * Math.cos(rad) - forward * Math.sin(rad);
        double z = forward * Math.cos(rad) + strafe * Math.sin(rad);
        double input = x * x + z * z;
        double moved = mx * mx + mz * mz;
        return input >= 1.0E-5D && moved >= 1.0E-5D && Math.acos((x * mx + z * mz) / Math.sqrt(input * moved)) < MINOR;
    }

    /**
     * {@code LivingEntity.pushEntities}: another player stands in its box ({@code Entity.push}); after the tick's move.
     *
     * @param dx from it to the other one
     */
    public void pushedBy(double dx, double dz) {
        double far = Math.max(Math.abs(dx), Math.abs(dz));
        if (far < (double) 0.01F) {
            return;
        }
        far = Math.sqrt(far);
        double strength = Math.min(1.0D, 1.0D / far) * (double) 0.05F / far;
        body.motionX -= dx * strength;
        body.motionZ -= dz * strength;
    }

    /** Whether its next move or its last one was not all the client's own (a block not modelled or not known). */
    public boolean unsure() {
        return body.uncertain;
    }
}
