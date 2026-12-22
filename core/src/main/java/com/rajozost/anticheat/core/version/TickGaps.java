package com.rajozost.anticheat.core.version;

import com.rajozost.anticheat.core.self.SelfState;

/**
 * Whether a flying packet of a client that skips idle ticks ({@link Protocols#skipsTicks}: 1.9-1.21.1, and 1.21.2+
 * without the translator's tick end) came in the tick right after the previous one. Such a client sends nothing in a
 * tick that moved it at most the move threshold ({@link Protocols#movementThreshold}) from its last sent position,
 * kept its rotation and left onGround as it was ({@code LocalPlayer.sendPosition}); a skipped tick is therefore
 * certain not to have happened only when the client's own motion carries it further than that. For a client that
 * sends every tick (1.8, 1.7, 1.21.2+ with the tick end) every packet is adjacent.
 *
 * <p>Two proofs, from the move into the previous packet (both positions sent, the client in the air after it):
 * <ul>
 *   <li>{@link #adjacent()}: the fall alone. In the air the next motion y is {@code (dy - 0.08) * 0.98} whatever the
 *   keys; a ceiling only makes it fall sooner, and a landing changes onGround, which is sent. Holds anywhere but in a
 *   cobweb, on a ladder or vine while sneaking, or entering a liquid near the top of a jump (rare and short).</li>
 *   <li>{@link #adjacentInOpenAir()}: also the horizontal motion, which in the air keeps 0.91 of itself (0.6 per
 *   attack in that tick) and gains at most 0.026 of input. Valid only where the caller proves no block touched the
 *   player in both ticks (Velocity: the main thread's clear box).</li>
 *   <li>{@link #adjacentInFreeFall()}: the fall, for a caller that does not know the world (Timer): the move into the
 *   previous packet must also be the air step from the move before it, which proves the player falls freely. Flight
 *   (a hover keeps its height), water (1.13+ sinks 0.025 a tick, under the threshold), a ladder or a cobweb break the
 *   chain, and the fall proof would be wrong there.</li>
 * </ul>
 * After a packet without its position the last sent one may be up to the threshold away, so the move must clear twice
 * the threshold. Fixed fields, no allocation; network thread.
 */
public final class TickGaps {

    /** Air friction and the strongest air input ({@code EntityPlayer.speedInAir} x 1.3, sprinting). */
    private static final double AIR_FRICTION = (double) 0.91F;
    private static final double AIR_INPUT = (double) 0.026F;
    private static final double GRAVITY = 0.08D;
    private static final double DRAG = (double) 0.98F;
    /** Most attack slowdowns counted in one tick (the Velocity checks' bound). */
    private static final int MAX_SLOWDOWNS = 4;
    /** Float arithmetic and timestamp-free rounding of the positions. */
    private static final double EPSILON = 0.002D;
    /** Below this the client sets the motion y to 0 before it moves (1.8.9: 0.005; 1.9+: 0.003). */
    private static final double ZEROED = 0.005D;
    /** Rounding of a move taken as the difference of two sent positions (doubles near the world's heights). */
    private static final double EXACT = 1.0E-9D;

    private boolean has;
    private double lastX;
    private double lastY;
    private double lastZ;
    private boolean lastExact;
    /** The move into the last packet, when the client was in the air after it and both ends were sent; else NaN. */
    private double airDy = Double.NaN;
    private double airH;
    /**
     * The move into the last packet may span skipped ticks, so it may be up to the threshold more or less than its last
     * tick's motion: as far as the fall alone tells, and as far as the open-air proof tells.
     */
    private boolean airDrift;
    private boolean airDriftOpen;
    /** The move into the packet before the last one, under the same conditions as {@link #airDy}; else NaN. */
    private double airDyBefore = Double.NaN;
    private boolean adjacent = true;
    private boolean adjacentOpen = true;
    private boolean adjacentFall = true;
    private boolean exactFall = true;

    /**
     * After the flying packet of a tick (the position in {@code self} is the packet's).
     *
     * @param skips   the client may skip idle ticks ({@code PlayerContext.skipsTicks})
     * @param protocol the client's protocol (its move threshold)
     * @param attacks attacks counted since the previous packet (each may slow the motion by 0.6)
     * @param reset   something other than the client's own motion moved it since the previous packet (a teleport, a
     *                respawn, riding): no proof from that move
     */
    public void onTick(boolean skips, int protocol, SelfState self, int attacks, boolean reset) {
        double threshold = Protocols.movementThreshold(protocol);
        if (!skips) {
            adjacent = true;
            adjacentOpen = true;
            adjacentFall = true;
        } else if (!has || reset || Double.isNaN(airDy)) {
            adjacent = false;
            adjacentOpen = false;
            adjacentFall = false;
        } else {
            // The last sent position may lie up to the threshold from the last packet's when that one had none.
            double needed = (lastExact ? threshold : 2.0D * threshold) + EPSILON;
            double drift = airDrift ? threshold : 0.0D;
            double driftOpen = airDriftOpen ? threshold : 0.0D;
            // The move into the last packet was its motion y (in the air nothing but a ceiling stops it, and then the
            // motion is 0), give or take the drift; the next motion is (v - 0.08) * 0.98 whatever the keys.
            double fall = Math.max(0.0D, (GRAVITY - airDy - drift) * DRAG);
            adjacent = fall > needed;
            double lo = airDy - driftOpen;
            double hi = airDy + driftOpen;
            // In open air also a rise counts (no ceiling), and the horizontal motion.
            double vertical = lo <= GRAVITY && hi >= GRAVITY ? 0.0D
                    : Math.min(Math.abs((lo - GRAVITY) * DRAG), Math.abs((hi - GRAVITY) * DRAG));
            double slow = 1.0D;
            for (int k = 0; k < Math.min(attacks, MAX_SLOWDOWNS); k++) {
                slow *= 0.6D;
            }
            double h = Math.max(0.0D, (airH - driftOpen) * AIR_FRICTION * slow - AIR_INPUT);
            adjacentOpen = adjacent || Math.sqrt(h * h + vertical * vertical) > needed;
            adjacentFall = adjacent && !Double.isNaN(airDyBefore) && airStep(airDyBefore, airDy);
        }
        boolean exact = self.positionExact();
        if (!skips) {
            exactFall = true;
        } else {
            // The move into this packet is the next motion y of the move into the last one, to the rounding of the
            // positions: as one tick moves (see exactFall()).
            exactFall = has && exact && lastExact && !reset && !Double.isNaN(airDy)
                    && Math.abs(self.y() - lastY - (airDy - GRAVITY) * DRAG) <= EXACT;
        }
        if (has && exact && lastExact && !self.onGround() && !reset) {
            double dx = self.x() - lastX;
            double dz = self.z() - lastZ;
            airDyBefore = airDy;
            airDy = self.y() - lastY;
            airH = Math.sqrt(dx * dx + dz * dz);
            airDrift = skips && !adjacent;
            airDriftOpen = skips && !adjacentOpen;
        } else {
            airDyBefore = Double.NaN;
            airDy = Double.NaN;
        }
        has = self.hasPosition();
        lastX = self.x();
        lastY = self.y();
        lastZ = self.z();
        lastExact = exact;
    }

    /**
     * The packet certainly came in the tick right after the previous one, anywhere (see the class comment). Always
     * true for a client that sends every tick.
     */
    public boolean adjacent() {
        return adjacent;
    }

    /** As {@link #adjacent}, also from the horizontal motion: valid only where no block touched the player. */
    public boolean adjacentInOpenAir() {
        return adjacentOpen;
    }

    /**
     * As {@link #adjacent}, and the two moves before this packet were air steps one from the other: the player was
     * certainly falling freely (not flying, in a liquid, on a ladder or in a cobweb), wherever it is. Always true for a
     * client that sends every tick.
     */
    public boolean adjacentInFreeFall() {
        return adjacentFall;
    }

    /**
     * {@code next} is the air step from {@code previous}: {@code (previous - 0.08) * 0.98}, or 0 when that is so small
     * the client zeroes it (below 0.005 on 1.8, 0.003 from 1.9).
     */
    static boolean airStep(double previous, double next) {
        double expected = (previous - GRAVITY) * DRAG;
        return Math.abs(next - expected) <= EPSILON || Math.abs(expected) < ZEROED && Math.abs(next) <= EPSILON;
    }

    /**
     * The packet certainly came in the tick right after the previous one: the move into it is exactly
     * {@code (dy - 0.08) * 0.98} of the move {@code dy} into the previous one, which left the client in the air. One
     * tick of free flight moves so (1.8 and every later release: {@code motionY -= 0.08; motionY *= 0.98F}); two ticks
     * move by the sum of two such motions, never by the first alone. If the move {@code dy} spanned skipped ticks,
     * it matches only when they left the height as it was (standing before a jump or a knockback), and then
     * {@code dy} was its last tick's motion. A ceiling, a landing, a liquid, a ladder, a cobweb, an effect (levitation,
     * slow falling), a velocity or the near-zero motion a release clears before its tick ({@code 0.005} or
     * {@code 0.003}) breaks the match: no proof, never a false one. No ceiling needs ruling out, so it also proves a
     * rise, and it does not depend on when the packets arrived. Always true for a client that sends every tick.
     */
    public boolean exactFall() {
        return exactFall;
    }
}
