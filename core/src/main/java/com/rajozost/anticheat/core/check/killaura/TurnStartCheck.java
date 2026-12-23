package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

import java.util.function.Consumer;

/**
 * AimH, second rule: how a turn onto a player starts. The first rule needs one fixed share of the angle left, so
 * smoothing that draws a new share every tick, or aims at a wandering point, passes it. Such smoothing still closes a
 * share of the whole angle in its very first tick, which is therefore its fastest. A hand starts somewhere inside a tick
 * and has to speed up first.
 *
 * <p>A move is a row of ticks whose yaw turns at least {@value #STILL} degree the same way, after a tick that did not. It
 * is judged when it turned {@value #MIN_ANGLE}+ degrees, {@value #MIN_LARGEST}+ of them in one tick, ended on a player
 * {@value #MIN_DISTANCE}-{@value #MAX_DISTANCE} blocks away and that player is attacked during it or within
 * {@value #ATTACK_WINDOW} ticks. It started at full speed if its first tick is its largest turn and covered at least the
 * share of the move that the second covers of the rest; it started as a hand's if the largest turn came up to
 * {@value #LATE_START} ticks later. Anything else says nothing: a hand's quick flick with a correction behind it, or a
 * flick over in two ticks (real ones cover up to 97 % in the first). The check fails while {@value #LIMIT} of the last
 * {@value #WINDOW} judged moves started at full speed.
 *
 * <p>Measured 2026-12-22 (docs/checks/aim.md): traces without an aim cheat 1 of 204 moves, simulated hands up to 13 %,
 * smoothing by a random share 53-87 %. A move with two flying packets under {@value #MIN_GAP_MILLIS} ms apart is not
 * judged: below about 40 frames per second a tick gets the mouse of one frame or of two. A server rotation, riding or an
 * unknown look drops the move, not the window. No allocation after construction; the players are scanned once per move
 * that turned far enough.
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
    static final int MIN_GAP_MILLIS = 35;
    static final double MIN_DISTANCE = 1.0D;
    static final double MAX_DISTANCE = 6.0D;
    /** Half the hitbox with its border (up to 1.8), and the degrees a move may end beside it. */
    private static final double HALF_WIDTH = 0.4D;
    private static final double LANDING = 2.0D;
    private static final long MIN_GAP_NANOS = MIN_GAP_MILLIS * 1_000_000L;

    private final SubCheck check = new SubCheck(CheckType.AIM_H);

    private boolean havePrev;
    private float prevYaw;
    private double prevTurn;
    private long prevNanos;
    private boolean prevGapOk;
    private long tick;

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
    private long judged;
    private int mostFull;

    // Scratch for accept().
    private double scanX;
    private double scanZ;
    private float scanYaw;
    private PlayerContext scanFor;
    private long scanAcked;
    private int landedOn;
    private double landedError;

    /**
     * Called once per tick-ending flying with the first player attacked in the tick, or -1. {@code gap}: the most ticks
     * without a flying packet, so without a turn, that may lie before this one ({@link PlayerContext#tickGap}).
     */
    void onTick(PlayerContext player, CheckSettings s, int attacked, boolean unknown, boolean forced, int gap,
                long nanos, ViolationSink sink) {
        tick += 1L + gap;
        SelfState self = player.self();
        boolean usable = s.enabled && self.hasLook() && self.hasPosition() && !unknown && !forced
                && !player.selfPossiblyRiding();
        float yaw = self.yaw();
        boolean gapOk = nanos - prevNanos >= MIN_GAP_NANOS;
        if (usable && havePrev) {
            double turn = Math.IEEEremainder((double) yaw - (double) prevYaw, 360.0D);
            if (ticks > 0) {
                evenTicks &= gapOk;
                if (turn * sign < STILL) {
                    end(player, s, sink);
                } else if (gap == 0) {
                    grow(turn * sign);
                } else {
                    // One move, or two with a tick without a turn between them.
                    ticks = 0;
                }
            }
            if (ticks == 0 && Math.abs(turn) >= STILL && (Math.abs(prevTurn) < STILL || prevTurn * turn < 0.0D)) {
                sign = Math.signum(turn);
                first = turn * sign;
                second = 0.0D;
                total = first;
                largest = first;
                largestAt = 0;
                ticks = 1;
                evenTicks = gapOk && prevGapOk;
                attackedInMove = -1;
            }
            prevTurn = turn;
        } else {
            ticks = 0;
            waitingFor = -1;
            // The turn into the next tick starts from nothing known.
            prevTurn = Double.NaN;
        }
        havePrev = usable;
        prevYaw = yaw;
        prevNanos = nanos;
        prevGapOk = gapOk;
        if (attacked >= 0) {
            attackedInMove = attacked;
        }
        if (waitingFor >= 0) {
            if (waitingFor == attacked) {
                judge(player, s, sink);
            } else if (tick > waitingUntil) {
                waitingFor = -1;
            }
        }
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
    private void end(PlayerContext player, CheckSettings s, ViolationSink sink) {
        boolean full = largestAt == 0 && first * (total - first) >= second * total;
        boolean hand = largestAt >= 1 && largestAt <= LATE_START;
        if (evenTicks && total >= MIN_ANGLE && largest >= MIN_LARGEST && (full || hand)) {
            landedOn = -1;
            landedError = Double.POSITIVE_INFINITY;
            scanX = player.self().x();
            scanZ = player.self().z();
            scanYaw = prevYaw;
            scanFor = player;
            scanAcked = player.latency().ackedSequence();
            player.entities().forEach(this);
            if (landedOn >= 0) {
                waitingFor = landedOn;
                waitingFull = full;
                waitingUntil = tick + ATTACK_WINDOW;
                waitingFirst = first;
                waitingTotal = total;
                if (landedOn == attackedInMove) {
                    judge(player, s, sink);
                }
            }
        }
        ticks = 0;
    }

    /** Scans one tracked player during {@link #end}; no allocation. */
    @Override
    public void accept(TrackedPlayer target) {
        if (target.branchCount() == 0 || target.degraded() || !target.spawnedOnClient(scanAcked)) {
            return;
        }
        double dx = target.branchX(0) - scanX;
        double dz = target.branchZ(0) - scanZ;
        double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance < MIN_DISTANCE || distance > MAX_DISTANCE) {
            return;
        }
        double error = Math.abs(Math.IEEEremainder(Math.toDegrees(Math.atan2(dz, dx)) - 90.0D - scanYaw, 360.0D));
        double halfWidth = KillAuraChecks.crosshairHalfWidth(scanFor, target, HALF_WIDTH);
        if (error <= Math.toDegrees(Math.atan2(halfWidth, distance)) + LANDING && error < landedError) {
            landedError = error;
            landedOn = target.entityId();
        }
    }

    private void judge(PlayerContext player, CheckSettings s, ViolationSink sink) {
        judged++;
        window = (window << 1 | (waitingFull ? 1 : 0)) & (1 << WINDOW) - 1;
        int full = Integer.bitCount(window);
        mostFull = Math.max(mostFull, full);
        if (full >= LIMIT && waitingFull) {
            check.failWeighted(player, s, sink, WEIGHT, 1.0D, String.format(
                    "%d of the last %d turns onto a player were at full speed from their first tick (last: %.1f of %.1f"
                            + " deg in it, then #%d attacked)", full, WINDOW, waitingFirst, waitingTotal, waitingFor));
        } else {
            check.pass(s);
        }
        waitingFor = -1;
    }

    SubCheck check() {
        return check;
    }

    /** Turns onto an attacked player judged. */
    long judged() {
        return judged;
    }

    /** The most of {@value #WINDOW} judged moves in a row that started at full speed (research). */
    int mostFull() {
        return mostFull;
    }
}
