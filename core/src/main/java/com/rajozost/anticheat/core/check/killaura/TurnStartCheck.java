package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.util.Angles;

import java.util.function.Consumer;

/**
 * AimH, second rule: how a turn onto a player starts. The first rule needs one fixed share of the angle left, so
 * smoothing that draws a new share every tick, or aims at a wandering point, passes it. Such smoothing still closes a
 * share of the whole angle in its very first tick, which is therefore its fastest. A hand starts somewhere inside a
 * tick and has to speed up first.
 */
final class TurnStartCheck implements Consumer<TrackedPlayer> {

    /** Degrees per tick: less, or the other way, is no part of a move. */
    static final double STILL = 1.0D;
    static final double MIN_ANGLE = 25.0D;
    /**
     * The largest turn of a move: less in a tick is following a player, not turning onto one, or a small correction that
     * a fast hand has done within one tick.
     */
    static final double MIN_LARGEST = 15.0D;
    /** The largest turn this many ticks after the first or sooner: the move sped up as a hand's. */
    static final int LATE_START = 3;
    static final int ATTACK_WINDOW = 20;
    static final int WINDOW = 12;
    static final int LIMIT = 7;
    /** What a failure adds: at a threshold of 3.5 to 4 the second one confirms. */
    static final double WEIGHT = 2.25D;
    /** Ticks closer together ran in one frame, which turned for only one of them. */
    static final int MIN_GAP_MILLIS = 35;
    /** The degrees a move may end beside the hitbox. */
    private static final double LANDING = 2.0D;
    private static final long MIN_GAP_NANOS = MIN_GAP_MILLIS * 1_000_000L;

    private final SubCheck check;

    // The move under way; ticks 0: none.
    private int ticks;
    private double sign;
    private double first;
    private double second;
    private double total;
    private double largest;
    private int largestAt;
    private boolean evenTicks;
    /** The player attacked last during the move, or -1. */
    private int attackedInMove = -1;

    /** The judged move that waits for an attack on its player, or -1. */
    private int waitingFor = -1;
    private boolean waitingFull;
    private long waitingUntil;
    private double waitingFirst;
    private double waitingTotal;

    /** The last {@link #WINDOW} judged moves, newest in bit 0: 1 = started at full speed. */
    private int window;
    private int mostFull;

    // Scratch for accept().
    private AimTick scan;
    private int landedOn;
    private double landedError;

    TurnStartCheck(SubCheck check) {
        this.check = check;
    }

    void onTick(AimTick t) {
        if (t.turned()) {
            follow(t);
        } else {
            ticks = 0;
            waitingFor = -1;
        }
        if (t.attackedPlayer >= 0) {
            attackedInMove = t.attackedPlayer;
        }
        if (waitingFor >= 0) {
            if (waitingFor == t.attackedPlayer) {
                judge(t);
            } else if (t.clock > waitingUntil) {
                waitingFor = -1;
            }
        }
    }

    /** Ends or extends the move under way with this tick's turn, or starts one. */
    private void follow(AimTick t) {
        double turn = t.yawTurn;
        if (ticks > 0) {
            evenTicks &= even(t);
            if (turn * sign < STILL) {
                end(t);
            } else if (t.gap == 0) {
                grow(turn * sign);
            } else {
                // One move, or two with a tick without a turn between them.
                ticks = 0;
            }
        }
        // The turn before is NaN after a tick that says nothing: no start is known then.
        double before = t.before().yawTurn;
        if (ticks == 0 && Math.abs(turn) >= STILL && (Math.abs(before) < STILL || before * turn < 0.0D)) {
            sign = Math.signum(turn);
            first = turn * sign;
            second = 0.0D;
            total = first;
            largest = first;
            largestAt = 0;
            ticks = 1;
            evenTicks = even(t) && even(t.before());
            attackedInMove = -1;
        }
    }

    private static boolean even(AimTick t) {
        return t.nanos - t.before().nanos >= MIN_GAP_NANOS;
    }

    private void grow(double turn) {
        if (ticks == 1) {
            second = turn;
        }
        if (turn > largest) {
            largest = turn;
            largestAt = ticks;
        }
        total += turn;
        ticks++;
    }

    /** The move ended with the tick before: if it says something and ended on a player, its attack decides. */
    private void end(AimTick t) {
        ticks = 0;
        boolean full = largestAt == 0 && first * (total - first) >= second * total;
        boolean hand = largestAt >= 1 && largestAt <= LATE_START;
        if (!evenTicks || total < MIN_ANGLE || largest < MIN_LARGEST || !full && !hand) {
            return;
        }
        landedOn = -1;
        landedError = Double.POSITIVE_INFINITY;
        scan = t;
        t.player.entities().forEach(this);
        if (landedOn < 0) {
            return;
        }
        waitingFor = landedOn;
        waitingFull = full;
        waitingUntil = t.clock + ATTACK_WINDOW;
        waitingFirst = first;
        waitingTotal = total;
        if (landedOn == attackedInMove) {
            judge(t);
        }
    }

    /** Scans one tracked player during {@link #end}; no allocation. */
    @Override
    public void accept(TrackedPlayer target) {
        if (target.branchCount() == 0 || target.degraded()
                || !target.spawnedOnClient(scan.player.latency().ackedSequence())) {
            return;
        }
        double dx = target.branchX(0) - scan.x;
        double dz = target.branchZ(0) - scan.z;
        double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance < AimTick.MIN_DISTANCE || distance > AimTick.MAX_DISTANCE) {
            return;
        }
        double error = Math.abs(Angles.wrap(Angles.bearing(dx, dz) - scan.before().yaw));
        double halfWidth = AimTick.crosshairHalfWidth(scan.player, target);
        if (error <= Math.toDegrees(Math.atan2(halfWidth, distance)) + LANDING && error < landedError) {
            landedError = error;
            landedOn = target.entityId();
        }
    }

    private void judge(AimTick t) {
        check.judged++;
        window = (window << 1 | (waitingFull ? 1 : 0)) & (1 << WINDOW) - 1;
        int full = Integer.bitCount(window);
        mostFull = Math.max(mostFull, full);
        if (full >= LIMIT && waitingFull) {
            check.failWeighted(t.player, WEIGHT, 1.0D, String.format(
                    "%d of the last %d turns onto a player were at full speed from their first tick (last: %.1f of %.1f"
                            + " deg in it, then #%d attacked)", full, WINDOW, waitingFirst, waitingTotal, waitingFor));
        } else {
            check.pass();
        }
        waitingFor = -1;
    }

    /** The most of {@value #WINDOW} judged moves in a row that started at full speed (tests). */
    int mostFull() {
        return mostFull;
    }
}
