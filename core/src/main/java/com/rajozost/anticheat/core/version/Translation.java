package com.rajozost.anticheat.core.version;

/**
 * What reaches a client of the server's packets that move its player, where ViaVersion or ViaBackwards stands between
 * two releases: each writes a motion in the way its packet has room for. The server's motion goes in, {@link #x},
 * {@link #y} and {@link #z} are the client's; between two of the same release they are the same. The other way, what
 * reaches the server of a right click on an entity ({@link #oneRightClick}). Network thread.
 */
public final class Translation {

    /** What {@code ClientboundSetEntityMotionPacket} counts in before 1.21.9: 8000 a block per tick, a short. */
    private static final double SHORTS = 8000.0D;

    /** What the translator does with a motion. */
    private enum Carries {
        AS_IT_IS, LOW_PRECISION, SHORT, FLOAT
    }

    private Carries velocity = Carries.AS_IT_IS;
    private Carries push = Carries.AS_IT_IS;
    private boolean motionApart;
    private boolean oneRightClick;

    private double x;
    private double y;
    private double z;

    /** As the translators of ViaVersion 5.13 do it. */
    public void between(int client, int server) {
        velocity = Protocols.lowPrecisionVelocity(client) == Protocols.lowPrecisionVelocity(server) ? Carries.AS_IT_IS
                : Protocols.lowPrecisionVelocity(client) ? Carries.LOW_PRECISION : Carries.SHORT;
        push = client >= Protocols.V26_4 && server < Protocols.V26_4 ? Carries.LOW_PRECISION
                : client < Protocols.V1_21_2 && server >= Protocols.V1_21_2 ? Carries.FLOAT : Carries.AS_IT_IS;
        motionApart = client < Protocols.V1_21_2 && server >= Protocols.V1_21_2;
        oneRightClick = Math.max(client, server) >= Protocols.V26_1;
    }

    /**
     * Whether everything that moves a client's player is followed for it on a modern server. The
     * attributes that ViaVersion makes itself only in a packet whose id is known.
     */
    public static boolean follows(int client, int server) {
        return Protocols.followedOnModern(client) && server >= Protocols.V1_20
                && (!makesAttributes(client, server) || Protocols.attributesPacketId(client) >= 0);
    }

    /**
     * Whether ViaVersion makes attributes for the client that the server has none of: reach and a jump's height from
     * 1.20.5, what gear does from 1.21.
     */
    public static boolean makesAttributes(int client, int server) {
        return client >= Protocols.V1_21 && server < Protocols.V1_21
                || client >= Protocols.V1_20_5 && server < Protocols.V1_20_5;
    }

    /** Whether the client takes none for the levels below none that the server's effects may have. */
    public static boolean clampsEffects(int client, int server) {
        return client >= Protocols.V1_20_5 && server < Protocols.V1_20_5;
    }

    /** The motion that a packet sets. */
    public void velocity(double x, double y, double z) {
        carry(velocity, x, y, z);
    }

    /** The motion that an explosion adds. */
    public void push(double x, double y, double z) {
        carry(push, x, y, z);
    }

    /**
     * A 1.21.2+ server's teleport carries a motion, which an older client gets in a packet of its own after it, as an
     * explosion's push where all axes keep theirs. Its teleport sets the motion of the axes whose place it sets to 0.
     */
    public boolean motionApart() {
        return motionApart;
    }

    /** {@link #motionApart}: the motion of one that sets it on every axis, rounded as {@code toLegacyVelocity} does. */
    public void teleportVelocity(double x, double y, double z) {
        carry(Carries.SHORT, x, y, z);
    }

    /**
     * Whether a right click on an entity is one packet on its way, not {@code INTERACT_AT} and {@code INTERACT}: a
     * 26.1+ client sends one, of which ViaVersion makes the two for an older server, and a 26.1+ server gets one, for
     * which ViaBackwards takes an older client's {@code INTERACT_AT} and drops its {@code INTERACT}.
     */
    public boolean oneRightClick() {
        return oneRightClick;
    }

    /** The farthest such a click's hit point can be from the client's own, beyond a float's rounding. */
    public double hitPointRounding(float x, float y, float z) {
        return oneRightClick ? LowPrecisionVelocity.rounding(x, y, z) : 0.0D;
    }

    private void carry(Carries how, double x, double y, double z) {
        double scale = how == Carries.LOW_PRECISION ? LowPrecisionVelocity.scale(x, y, z) : 0.0D;
        this.x = carry(how, x, scale);
        this.y = carry(how, y, scale);
        this.z = carry(how, z, scale);
    }

    private static double carry(Carries how, double value, double scale) {
        switch (how) {
            case LOW_PRECISION:
                return LowPrecisionVelocity.component(value, scale);
            case SHORT:
                long shorts = Math.round(value * SHORTS);
                return Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, shorts)) / SHORTS;
            case FLOAT:
                return (float) value;
            default:
                return value;
        }
    }

    public double x() {
        return x;
    }

    public double y() {
        return y;
    }

    public double z() {
        return z;
    }
}
