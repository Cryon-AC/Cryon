package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.util.Angles;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.Arrays;
import java.util.function.Consumer;

/**
 * KillAuraF: a snap onto a player. In one tick the yaw turns by at least {@value #MIN_TURN} degrees and ends within
 * {@value #LANDING} degrees of the horizontal direction to a player's centre, the camera stays on it (each next tick
 * turns by at most {@value #SETTLE} degree, or lands within {@value #LANDING} degrees of the same player's centre
 * again), and the player attacks that player in the snap tick or one of the next {@value #MAX_WAIT} it stays on. An aura that
 * rotates computes its yaw with {@code atan2} towards the target's position and sends it in one tick, and keeps doing
 * so while it tracks; a mouse flick of 15+ degrees is spread over several ticks (it speeds up and slows down) and ends
 * degrees off the centre.
 *
 * <p>Judged per turn of {@value #MIN_TURN}+ degrees with a player {@value AimTick#MIN_DISTANCE}-{@value AimTick#MAX_DISTANCE} blocks
 * away horizontally: a pass, or one failure. The landing is measured from both eye positions of the tick (before and
 * after its move) to every candidate position of every tracked player, and the closest counts. Not judged: ticks with a
 * server-set rotation, spans that are not judged (spectator, camera on another entity), unknown look or position, and
 * while riding. {@code margin} narrows the landing window by that many degrees.
 *
 * <p>On a jittery line the player's candidate positions lie apart, so together their windows cover more of the circle
 * and an ordinary turn ends in one of them by chance: 0.3 % of a legit player's turns at one or two candidates, 2-3 %
 * where they cover 4 degrees or more. A failure there weighs less, by the angle covered ({@value #CALM_WINDOWS}
 * windows, two candidates seen from two eye positions, still weigh a whole one).
 *
 * <p>A 1.11+ client picks with the yaw of the tick itself ({@link Protocols#picksWithHeadYaw}), so a click handled in
 * the first tick after a frame's turn hits with it; the clicks of a frame are all handled in that tick, and the frame's
 * other ticks do not turn. At a frame rate under 20 a one-frame flick that ends on the centre by chance is then
 * attacked in the snap tick and stays there: a snap whose attack came in the snap tick and whose next tick did not
 * turn (or may not have: a skipped tick) is not judged for such a client. 1.8.9 picks with the yaw of the tick before,
 * so its click in the snap tick misses.
 *
 * <p>For a 1.9+ client an end crystal counts like a player: crystal auras turn onto the centre of the next one.
 */
final class SnapCheck implements Consumer<TrackedPlayer> {

    /** Smallest yaw turn in one tick that is judged, in degrees. */
    static final double MIN_TURN = 15.0D;
    /** Largest rotation in the tick after the turn, in degrees (yaw and pitch combined). */
    static final double SETTLE = 1.0D;
    /** Largest horizontal angle between the yaw after the turn and a player's centre, in degrees. */
    static final double LANDING = 0.15D;
    /** Ticks after the snap that may bring the attack while the camera stays on the player. */
    static final int MAX_WAIT = 3;
    /** Landing windows (each 2 * {@value #LANDING} degrees wide) one player's candidates may cover at full weight. */
    static final int CALM_WINDOWS = 4;
    /** A failure at full weight: two of them within a few turns are confirmed. */
    static final double FULL_WEIGHT = 2.0D;

    private final SubCheck check;

    // A turn waiting for the next ticks: ticks since it.
    private boolean pending;
    private int pendingTicks;
    private boolean pendingAttack;
    /** The attack came in the snap tick itself. */
    private boolean attackInSnapTick;
    /** The most ticks since the turn: {@link #pendingTicks} plus those a tick-skipping client may have run between. */
    private long pendingMost;
    private double pendingTurn;
    private double pendingError;
    private int pendingTarget;
    private double pendingDistance;
    private int pendingWindows;

    // Scratch for accept(): the tick of the turn; the closest landing found.
    private AimTick scan;
    private double bestError;
    private int bestTarget;
    private double bestDistance;
    private int bestWindows;
    /** One bit per landing window around the circle: those the scanned player's candidates lie in. */
    private final long[] windows = new long[(int) (360.0D / (2.0D * LANDING)) / 64 + 1];

    SnapCheck(SubCheck check) {
        this.check = check;
    }

    /** {@code targets[0..attacks)}: the entity ids attacked in this tick. */
    void onTick(AimTick t, int[] targets, int attacks) {
        if (!t.turned()) {
            pending = false;
            return;
        }
        if (pending && waits(t, targets, attacks) || Math.abs(t.yawTurn) < MIN_TURN) {
            return;
        }
        lookAt(t);
        t.player.entities().forEach(this);
        if (t.player.mobs().size() > 0 && Protocols.newerThan18(t.player.protocol())) {
            t.player.mobs().forEach(this);
        }
        if (bestTarget >= 0) {
            pending = true;
            pendingTicks = 0;
            pendingMost = 0L;
            pendingAttack = attacked(targets, attacks, bestTarget);
            attackInSnapTick = pendingAttack;
            pendingTurn = t.yawTurn;
            pendingError = bestError;
            pendingTarget = bestTarget;
            pendingDistance = bestDistance;
            pendingWindows = bestWindows;
        }
    }

    /** A tick after the turn: true while it is still on the player and waits for the attack, else the turn is judged. */
    private boolean waits(AimTick t, int[] targets, int attacks) {
        pendingTicks++;
        // A tick without a flying packet did not turn: the camera stayed on the player through it.
        pendingMost += 1L + t.gap;
        double settle = Math.sqrt(t.yawTurn * t.yawTurn + t.pitchTurn * t.pitchTurn);
        double window = LANDING - check.settings().margin;
        boolean onIt = pendingError <= window && (settle <= SETTLE || lands(t, window));
        pendingAttack |= attacked(targets, attacks, pendingTarget);
        if (onIt && !pendingAttack && pendingTicks < MAX_WAIT) {
            return true;
        }
        pending = false;
        // A tick-skipping client (pendingMost above pendingTicks): an attack while on the player is judged only if it
        // surely came within MAX_WAIT ticks, and one with the camera off it not at all, since it may have come in a tick
        // without a flying packet, still on the player.
        boolean sure = !pendingAttack || (onIt ? pendingMost <= MAX_WAIT : pendingMost == pendingTicks);
        if (attackInSnapTick && pendingTicks == 1 && (settle == 0.0D || t.gap > 0)
                && !Protocols.picksWithHeadYaw(t.player.protocol())) {
            // One frame of a low frame rate: the flick, then the frame's click in its first tick.
            sure = false;
        }
        if (!sure) {
            return false;
        }
        check.judged++;
        if (!onIt || !pendingAttack) {
            check.pass();
            return false;
        }
        double weight = FULL_WEIGHT * Math.min(1.0D, (double) CALM_WINDOWS / pendingWindows);
        check.failWeighted(t.player, weight, 1.0D, String.format(
                "turned %.1f deg in one tick onto #%d (%.3f deg off its centre at %.1f blocks), then stayed"
                        + " on it for the attack (%d tick%s, last %.2f deg)", pendingTurn, pendingTarget,
                pendingError, pendingDistance, pendingTicks, pendingTicks == 1 ? "" : "s", settle));
        return false;
    }

    private static boolean attacked(int[] targets, int attacks, int id) {
        for (int i = 0; i < attacks; i++) {
            if (targets[i] == id) {
                return true;
            }
        }
        return false;
    }

    /** True if the look lands within {@code window} degrees of the pending target's centre again. */
    private boolean lands(AimTick t, double window) {
        TrackedPlayer target = t.player.entities().get(pendingTarget);
        if (target == null && Protocols.newerThan18(t.player.protocol())) {
            target = t.player.mobs().get(pendingTarget);
        }
        if (target == null) {
            return false;
        }
        lookAt(t);
        accept(target);
        return bestError <= window;
    }

    private void lookAt(AimTick t) {
        scan = t;
        bestError = Double.POSITIVE_INFINITY;
        bestTarget = -1;
    }

    /** Scans one tracked player or end crystal during {@link #onTick}; no allocation. */
    @Override
    public void accept(TrackedPlayer target) {
        if (!target.spawnedOnClient(scan.player.latency().ackedSequence()) || target.degraded()
                || target.mobType() >= 0 && target.mobType() != MobSizes.ENDER_CRYSTAL) {
            return;
        }
        double closest = bestError;
        Arrays.fill(windows, 0L);
        for (int b = 0; b < target.branchCount(); b++) {
            landing(target, b, scan.before());
            landing(target, b, scan);
        }
        if (bestError < closest) {
            bestWindows = 0;
            for (long w : windows) {
                bestWindows += Long.bitCount(w);
            }
        }
    }

    /** The candidate {@code b} seen from where the player stood after tick {@code eye}. */
    private void landing(TrackedPlayer target, int b, AimTick eye) {
        double dx = target.branchX(b) - eye.x;
        double dz = target.branchZ(b) - eye.z;
        double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance < AimTick.MIN_DISTANCE || distance > AimTick.MAX_DISTANCE) {
            return;
        }
        double towards = Angles.bearing(dx, dz);
        int window = (int) ((towards + 270.0D) / (2.0D * LANDING));
        windows[window >> 6] |= 1L << window;
        double error = Math.abs(Angles.wrap(scan.yaw - towards));
        if (error < bestError) {
            bestError = error;
            bestTarget = target.entityId();
            bestDistance = distance;
        }
    }
}
