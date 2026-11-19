package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

import java.util.function.Consumer;

/**
 * KillAuraF: a snap onto a player. In one tick the yaw turns by at least {@value #MIN_TURN} degrees and ends within
 * {@value #LANDING} degrees of the horizontal direction to a player's centre, the next tick turns by at most
 * {@value #SETTLE} degree, and the player attacks in one of the two ticks. An aura that rotates computes its yaw with
 * {@code atan2} towards the target's position and sends it in one tick; a mouse flick of 15+ degrees is spread over
 * several ticks (it speeds up and slows down) and ends degrees off the centre.
 *
 * <p>Ideas only (no code copied): the "snap" and "aim lock" heuristics of several anticheats (Vulcan, Karhu, Grim's
 * aim processor) judge large rotations by how exactly they end on the target.
 *
 * <p>Judged per turn of {@value #MIN_TURN}+ degrees with a player {@value #MIN_DISTANCE}-{@value #MAX_DISTANCE} blocks
 * away horizontally: a pass, or one failure. The landing is measured from both eye positions of the tick (before and
 * after its move) to every candidate position of every tracked player, and the closest counts. Not judged: ticks with a
 * server-set rotation, spans that are not judged (spectator, camera on another entity), unknown look or position, and
 * while riding. {@code margin} narrows the landing window by that many degrees.
 */
final class SnapCheck implements Consumer<TrackedPlayer> {

    /** Smallest yaw turn in one tick that is judged, in degrees. */
    static final double MIN_TURN = 15.0D;
    /** Largest rotation in the tick after the turn, in degrees (yaw and pitch combined). */
    static final double SETTLE = 1.0D;
    /** Largest horizontal angle between the yaw after the turn and a player's centre, in degrees. */
    static final double LANDING = 0.15D;
    static final double MIN_DISTANCE = 1.0D;
    static final double MAX_DISTANCE = 6.0D;

    private final SubCheck check = new SubCheck(CheckType.KILLAURA_F);

    private boolean havePrev;
    private float prevYaw;
    private float prevPitch;
    private double prevX;
    private double prevZ;

    // A turn waiting for the next tick.
    private boolean pending;
    private boolean pendingAttack;
    private double pendingTurn;
    private double pendingError;
    private int pendingTarget;
    private double pendingDistance;

    // Scratch for accept(): the yaw after the turn and the two eye positions; the closest landing found.
    private double scanYaw;
    private double eyeX0;
    private double eyeZ0;
    private double eyeX1;
    private double eyeZ1;
    private long scanAcked;
    private double bestError;
    private int bestTarget;
    private double bestDistance;

    private long judged;

    void onTick(PlayerContext player, CheckConfig cfg, boolean attacked, boolean unknown, boolean forced,
                ViolationSink sink) {
        boolean usable = player.self().hasLook() && player.self().hasPosition() && !unknown && !forced
                && !player.selfPossiblyRiding();
        float yaw = player.self().yaw();
        float pitch = player.self().pitch();
        double x = player.self().x();
        double z = player.self().z();
        if (!usable || !havePrev) {
            pending = false;
            remember(usable, yaw, pitch, x, z);
            return;
        }
        double dYaw = Math.IEEEremainder((double) yaw - (double) prevYaw, 360.0D);
        double dPitch = (double) pitch - (double) prevPitch;
        CheckSettings s = cfg.get(CheckType.KILLAURA_F);
        if (pending) {
            pending = false;
            judged++;
            if (s.enabled) {
                double settle = Math.sqrt(dYaw * dYaw + dPitch * dPitch);
                if (settle <= SETTLE && (pendingAttack || attacked) && pendingError <= LANDING - s.margin) {
                    check.fail(player, s, sink, 1.0D, String.format(
                            "turned %.1f deg in one tick onto #%d (%.3f deg off its centre at %.1f blocks), then %.2f"
                                    + " deg", pendingTurn, pendingTarget, pendingError, pendingDistance, settle));
                } else {
                    check.pass(s);
                }
            }
        }
        if (Math.abs(dYaw) >= MIN_TURN) {
            scanYaw = yaw;
            eyeX0 = prevX;
            eyeZ0 = prevZ;
            eyeX1 = x;
            eyeZ1 = z;
            scanAcked = player.latency().ackedSequence();
            bestError = Double.POSITIVE_INFINITY;
            bestTarget = -1;
            player.entities().forEach(this);
            if (bestTarget >= 0) {
                pending = true;
                pendingAttack = attacked;
                pendingTurn = dYaw;
                pendingError = bestError;
                pendingTarget = bestTarget;
                pendingDistance = bestDistance;
            }
        }
        remember(true, yaw, pitch, x, z);
    }

    private void remember(boolean known, float yaw, float pitch, double x, double z) {
        havePrev = known;
        prevYaw = yaw;
        prevPitch = pitch;
        prevX = x;
        prevZ = z;
    }

    /** Scans one tracked player during {@link #onTick}; no allocation. */
    @Override
    public void accept(TrackedPlayer target) {
        if (!target.spawnedOnClient(scanAcked) || target.degraded()) {
            return;
        }
        for (int b = 0; b < target.branchCount(); b++) {
            landing(target, target.branchX(b), target.branchZ(b), eyeX0, eyeZ0);
            landing(target, target.branchX(b), target.branchZ(b), eyeX1, eyeZ1);
        }
    }

    private void landing(TrackedPlayer target, double tx, double tz, double ex, double ez) {
        double dx = tx - ex;
        double dz = tz - ez;
        double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance < MIN_DISTANCE || distance > MAX_DISTANCE) {
            return;
        }
        // The yaw a player at (ex, ez) looks along to face (tx, tz): Minecraft's yaw is atan2(dz, dx) - 90 degrees.
        double towards = Math.toDegrees(Math.atan2(dz, dx)) - 90.0D;
        double error = Math.abs(Math.IEEEremainder(scanYaw - towards, 360.0D));
        if (error < bestError) {
            bestError = error;
            bestTarget = target.entityId();
            bestDistance = distance;
        }
    }

    SubCheck check() {
        return check;
    }

    /** Turns of {@value #MIN_TURN}+ degrees judged (with a player in range). */
    long judged() {
        return judged;
    }
}
