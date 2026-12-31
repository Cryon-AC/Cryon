package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.util.Angles;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;

/**
 * One client tick as the aim checks see it, measured once for all of them: the look and its turn, and where the
 * opponent (the player attacked last) stood. The last {@value #KEPT} ticks stay readable. O(1) per tick, no allocation
 * after construction.
 */
final class AimTick {

    static final int KEPT = 32;
    /** Nearer or farther than this (blocks, horizontally) the angle to the opponent says nothing. */
    static final double MIN_DISTANCE = 1.0D;
    static final double MAX_DISTANCE = 6.0D;
    /** Half a player's width with the border the 1.8 pick adds. */
    static final double HALF_WIDTH = 0.4D;
    /** A shift key pressed or let go moves the eye within so many ticks. */
    static final int POSE_TICKS = 2;

    private final AimTick[] ring;
    private final int slot;

    PlayerContext player;
    long nanos;
    /**
     * The most ticks the client can have run so far: one per flying packet and the {@link #gap} before it, those
     * without one ({@link com.rajozost.anticheat.core.TickSpans#tickGap}; always 0 for a client that ends every tick
     * with one). They did not turn, so a turn is always one tick's.
     */
    long clock;
    int gap;
    boolean hasLook;
    /** The look is the client's own: not the server's rotation, a spectator's or another entity's camera. */
    boolean look;
    /** So is the position, and the player rides nothing. */
    boolean usable;
    float yaw;
    float pitch;
    double x;
    double z;
    /** The height of the eyes; NaN unless {@link #usable} and it is known for sure: standing, for a while already. */
    double eye;
    /** Turned since the tick before, in degrees; NaN unless both were {@link #usable}. */
    double yawTurn;
    double pitchTurn;

    /** This tick attacked something the client knows; the first player and the first end crystal of it, or -1. */
    boolean attack;
    int attackedPlayer;
    int attackedCrystal;
    /** The player attacked last, or -1, and the {@link #clock} then. */
    int opponent;
    long lastAttack;
    /** The opponent while its position is known, else null. Only for the tick in progress. */
    TrackedPlayer target;
    /** From the player to the opponent: blocks (horizontally) and the yaw of a look at its centre; NaN if unknown. */
    double distance;
    double bearing;
    /** Where the opponent stood when the tick ended; NaN if unknown, or if it may have stood somewhere else. */
    double targetX;
    double targetY;
    double targetZ;
    /** Degrees from the crosshair to the opponent's centre (yaw); NaN unless {@link #inRange}. */
    double offset;

    private AimTick(AimTick[] ring, int slot) {
        this.ring = ring;
        this.slot = slot;
        opponent = -1;
        lastAttack = Long.MIN_VALUE / 2;
        yawTurn = Double.NaN;
        pitchTurn = Double.NaN;
        distance = Double.NaN;
        offset = Double.NaN;
        targetX = Double.NaN;
        eye = Double.NaN;
        ring[slot] = this;
    }

    /** The tick before a connection's first. */
    static AimTick first() {
        AimTick[] ring = new AimTick[KEPT];
        for (int i = 0; i < KEPT; i++) {
            new AimTick(ring, i);
        }
        return ring[0];
    }

    /** The tick {@code k} before this one, up to {@value #KEPT} - 1. */
    AimTick back(int k) {
        return ring[slot - k & KEPT - 1];
    }

    AimTick before() {
        return back(1);
    }

    /** Measures the tick that just ended; {@code unknown}: a spectator's, or its camera was elsewhere. */
    AimTick next(PlayerContext p, long now, int ticksWithout, boolean unknown, boolean attacks, int playerHit,
                 int crystalHit) {
        AimTick t = ring[slot + 1 & KEPT - 1];
        SelfState self = p.self();
        t.player = p;
        t.nanos = now;
        t.gap = ticksWithout;
        t.clock = clock + 1L + ticksWithout;
        t.hasLook = self.hasLook();
        t.look = t.hasLook && !unknown && !p.rotationForcedThisTick();
        t.usable = t.look && self.hasPosition() && !p.selfPossiblyRiding();
        t.yaw = self.yaw();
        t.pitch = self.pitch();
        t.x = self.x();
        t.z = self.z();
        t.eye = t.usable ? standingEye(p, self) : Double.NaN;
        boolean turned = t.usable && usable;
        t.yawTurn = turned ? Angles.wrap((double) t.yaw - (double) yaw) : Double.NaN;
        t.pitchTurn = turned ? (double) t.pitch - (double) pitch : Double.NaN;
        t.attack = attacks;
        t.attackedPlayer = playerHit;
        t.attackedCrystal = crystalHit;
        t.opponent = playerHit >= 0 ? playerHit : opponent;
        t.lastAttack = playerHit >= 0 ? t.clock : lastAttack;
        t.follow();
        return t;
    }

    private static double standingEye(PlayerContext p, SelfState self) {
        ModernSelf modern = p.modernSelf();
        double scale = modern == null ? 1.0D : modern.eyeScale(false, p.latency());
        return self.sneaking() || self.sneakChangedWithin(POSE_TICKS) ? Double.NaN
                : self.y() + SelfState.EYE_HEIGHT * scale;
    }

    private void follow() {
        TrackedPlayer p = usable && opponent >= 0 ? player.entities().get(opponent) : null;
        if (p == null || p.branchCount() == 0 || p.degraded()) {
            target = null;
            distance = Double.NaN;
            bearing = Double.NaN;
            offset = Double.NaN;
            targetX = Double.NaN;
            return;
        }
        target = p;
        targetX = p.branchCount() == 1 ? p.branchX(0) : Double.NaN;
        targetY = p.branchY(0);
        targetZ = p.branchZ(0);
        double dx = p.branchX(0) - x;
        double dz = p.branchZ(0) - z;
        distance = Math.sqrt(dx * dx + dz * dz);
        bearing = Angles.bearing(dx, dz);
        offset = inRange() ? Angles.wrap(bearing - yaw) : Double.NaN;
    }

    /** Both this tick and the one before were {@link #usable}: the turn is a hand's. */
    boolean turned() {
        return yawTurn == yawTurn;
    }

    /** The opponent's position is known, and it is near enough and far enough for the angle to it to say something. */
    boolean inRange() {
        return distance >= MIN_DISTANCE && distance <= MAX_DISTANCE;
    }

    /** The opponent was surely attacked within this many ticks. */
    boolean fighting(int ticks) {
        return clock - lastAttack <= ticks;
    }

    /** The same opponent as in the tick before, which was surely the one before. */
    boolean follows() {
        return gap == 0 && opponent == before().opponent;
    }

    /**
     * Half the width the crosshair hits on a player, seen from the eye: up to 1.8 its box and the 0.1 the pick adds on
     * each side, from 1.9 its own box alone ({@link Protocols#pickBorder}), from 1.21.11 with that 0.1 again for the
     * items that pick with it ({@link Protocols#picksWithItemRange}).
     */
    static double crosshairHalfWidth(PlayerContext player, TrackedPlayer target) {
        int protocol = player.protocol();
        if (!Protocols.newerThan18(protocol)) {
            return HALF_WIDTH;
        }
        return Protocols.picksWithItemRange(protocol) ? target.halfWidth() + (HALF_WIDTH - Aabb.PLAYER_HALF_WIDTH)
                : target.halfWidth();
    }
}
