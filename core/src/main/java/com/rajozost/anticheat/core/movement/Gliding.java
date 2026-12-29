package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * The flight of a player with an elytra ({@code LivingEntity.travelFallFlying}), and what a rocket does to it. Whether it
 * glides is {@link Body#GLIDES}: the client begins by itself, and only the server's word ends it, but on a ladder.
 */
final class Gliding {

    /** {@code TridentItem.releaseUsing}. */
    private static final int SPIN_TICKS = 20;

    private final PlayerPhysics p;
    private final StartScan around;
    private final FallCount falls;
    private final SpecialMotion motion = new SpecialMotion();

    Gliding(PlayerPhysics p, StartScan around, FallCount falls) {
        this.p = p;
        this.around = around;
        this.falls = falls;
    }

    void copyFrom(PlayerPhysics o) {
        p.startsGlide = o.startsGlide;
        p.lift = o.lift;
        p.spin = o.spin;
        p.glided = o.glided;
    }

    /** {@code Player.tryToStartFallFlying}: the client said in this tick that it began to glide. */
    void begin(BlockStates w) {
        boolean liquid = p.inWater || p.inLava && p.protocol >= Protocols.V26_1;
        if (!p.onGround && !liquid && p.own.levitation == 0 && !p.flying && !around.onLadder(w)) {
            p.body |= Body.GLIDES;
        }
    }

    /** {@code LivingEntity.updateFallFlying}, for whoever glides, also in a liquid. */
    void falls() {
        if (p.protocol >= Protocols.V1_21_2 && (p.body & Body.GLIDES) != 0) {
            falls.glides();
        }
    }

    /** The tick's travel, if the player glides; false if it moves as any other. */
    boolean travel(BlockStates w) {
        if ((p.body & Body.GLIDES) == 0) {
            return false;
        }
        if (p.protocol >= Protocols.V1_21_5 && around.startLadder(w)) {
            p.walk(w);
            p.body &= ~Body.GLIDES;
            return true;
        }
        if (p.protocol < Protocols.V1_21_2) {
            falls.glides();
        }
        motion.set(p.motionX, p.motionY, p.motionZ).glide(p.protocol, p.trig, p.yaw, p.pitch, p.own.gravity(p.motionY));
        take();
        p.onLadder = false;
        p.glided = true;
        p.correct();
        p.moveAny(w, p.motionX, p.motionY, p.motionZ);
        p.otherMotionY = p.motionY;
        return true;
    }

    /** {@code FireworkRocketEntity.tick} of {@code rockets} that carry the player, each after the player's own tick. */
    void boost(int rockets) {
        if ((p.body & Body.GLIDES) == 0) {
            return;
        }
        motion.set(p.motionX, p.motionY, p.motionZ);
        for (int i = 0; i < rockets; i++) {
            motion.firework(p.protocol, p.trig, p.yaw, p.pitch);
        }
        take();
    }

    /**
     * {@code TridentItem.releaseUsing}, before the tick: thrown along its look by {@code strength}, off the ground first
     * ({@code Player.startAutoSpinAttack}).
     */
    void riptide(BlockStates w, float strength) {
        motion.set(p.motionX, p.motionY, p.motionZ).riptide(p.protocol, p.trig, p.yaw, p.pitch, strength);
        take();
        p.start = null;
        p.spin = SPIN_TICKS;
        if (p.onGround) {
            double y0 = p.y;
            p.moveAny(w, 0.0D, SpecialMotion.RIPTIDE_GROUND_LIFT, 0.0D);
            p.lift = p.y - y0;
        }
    }

    private void take() {
        p.motionX = motion.motionX;
        p.motionY = motion.motionY;
        p.motionZ = motion.motionZ;
    }
}
