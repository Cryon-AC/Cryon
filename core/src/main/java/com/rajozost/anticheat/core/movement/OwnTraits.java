package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * What only a newer server changes in how its client moves: attributes and effects 1.8 does not have, and what it
 * wears. One tick's; {@link #PLAIN} for everybody without them.
 */
public final class OwnTraits {

    /** Nothing changed, as on every 1.8 server. Not to be written. */
    public static final OwnTraits PLAIN = new OwnTraits();

    /** {@code step_height}, as the client reads it. */
    public float stepHeight = 0.6F;
    /** {@code sneaking_speed}, also with Swift Sneak. */
    public float sneakSpeed = 0.3F;
    /** What an item in use leaves of the keys ({@code use_effects}, 1.21.11+). */
    public float usePace = 0.2F;
    /** {@code movement_efficiency}: how much of a slowing block it does not feel (Soul Speed, 1.21+). */
    public float movementEfficiency;
    /** 1.20 to 1.20.6: Soul Speed on the boots, which soul sand does not slow. */
    public boolean soulSpeed;
    /** 1.20 to 1.20.6: Aqua Affinity on the helmet, so water does not slow its digs. */
    public boolean aquaAffinity;
    /** {@code water_movement_efficiency} (1.21+), NaN: by {@link PlayerPhysics#depthStrider}. */
    public float waterEfficiency = Float.NaN;
    /** {@code gravity}. */
    public double gravity = 0.08D;
    /** {@code jump_strength}. */
    public float jumpStrength = PlayerPhysics.JUMP_MOTION;
    /** Levitation's amplifier + 1, 0 without. */
    public int levitation;
    public boolean slowFalling;
    public boolean dolphinsGrace;
    /** Weaving: a cobweb slows less. */
    public boolean weaving;
    /** It walks on powder snow. */
    public boolean leatherBoots;
    /** Something of it may have come right before the tick: its move may be another, and what it left of the motion. */
    public boolean changing;
    /** What of {@link Worn} it may have put on or taken off since. */
    private int unsure;

    /**
     * What the client's armor gives it: {@code worn} ({@link Worn}), or less or more by the bits of {@code unsure}. From
     * 1.21 it asks its armor for the leather alone and is told the rest as attributes: on an older server ViaVersion
     * makes some of them, and none for Soul Speed on soul sand, which then slows it as without.
     */
    public void wears(int protocol, int worn, int unsure) {
        boolean readsArmor = protocol < Protocols.V1_21;
        this.unsure = readsArmor ? unsure : unsure & Worn.LEATHER;
        leatherBoots = (worn & Worn.LEATHER) != 0;
        soulSpeed = readsArmor && (worn & Worn.SOUL_SPEED) != 0;
        aquaAffinity = readsArmor && (worn & Worn.AQUA_AFFINITY) != 0;
        if (readsArmor) {
            sneakSpeed = Worn.sneakSpeed(worn);
            waterEfficiency = Float.NaN;
        }
    }

    /** Whether it may or may not have the {@link Worn} {@code thing} on. */
    public boolean unsure(int thing) {
        return (unsure & thing) != 0;
    }

    /** Whether it jumps and falls as a player nobody gave anything. */
    boolean fallsPlainly() {
        return gravity == PLAIN.gravity && jumpStrength == PLAIN.jumpStrength && levitation == 0 && !slowFalling;
    }

    /** {@code LivingEntity.getEffectiveGravity} for a tick whose motion is {@code motionY}. */
    double gravity(double motionY) {
        return slowFalling && motionY <= 0.0D ? Math.min(gravity, SpecialMotion.SLOW_FALL_GRAVITY) : gravity;
    }

    /** The vertical motion after a tick in the air that moved with {@code motionY}; 0: a floor or a ceiling stopped it. */
    double fallsOn(double motionY) {
        return (levitation != 0 ? SpecialMotion.levitation(motionY, levitation - 1) : motionY - gravity(motionY))
                * TickFollower.DRAG;
    }

    /** After a move up by {@code rise} that left {@code motionY}: what it had left had a ceiling stopped it, or not. */
    double otherLift(double motionY, double rise) {
        double stopped = fallsOn(0.0D);
        return motionY > (levitation != 0 ? stopped : 0.0D) ? stopped : fallsOn(rise);
    }

    /** How much of Depth Strider's part it swims with, 0 to 1; up to 1.20.6 a third for each level, in the formula. */
    float strider(int protocol, int depthStrider) {
        return waterEfficiency == waterEfficiency ? waterEfficiency
                : protocol >= Protocols.V1_21 ? (float) (Math.min(3, depthStrider) / 3.0D)
                : (float) Math.min(3, depthStrider);
    }
}
