package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.CombatEvidence;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

/**
 * AimI: the crosshair sits on the same spot of the target on every hit while the target moves around the player. For
 * each attack the horizontal angle between the yaw and the attacked player's centre (the aim error) and the direction
 * to that player are kept for the last {@value #WINDOW} hits. When the direction spread over the window (standard
 * deviation) is at least {@value #MIN_DIRECTION_SPREAD} degrees, the error spread must exceed {@value #LIMIT} degree:
 * an aura computes its yaw towards a fixed point of the target, so the error barely moves wherever the target goes; a
 * hand chasing a moving target hits all over the hitbox. Measured 2026-12-07: legit at least 1.45 degrees, auras that
 * aim at the centre 0.02-0.4. A hit with an unknown look or position, a server rotation, while riding, or a target
 * out of {@value #MIN_DISTANCE}-{@value #MAX_DISTANCE} blocks or not tracked exactly is skipped. {@code margin}
 * lowers the limit by that many degrees. No allocation after construction.
 */
final class AimSpreadCheck {

    static final int WINDOW = 20;
    static final double MIN_DIRECTION_SPREAD = 10.0D;
    /** Largest error spread (degrees) that fails; legit 1.45 at least. */
    static final double LIMIT = 1.0D;
    static final double MIN_DISTANCE = 1.0D;
    static final double MAX_DISTANCE = 6.0D;

    private final SubCheck check = new SubCheck(CheckType.AIM_I);
    private final double[] directions = new double[WINDOW];
    private final double[] errors = new double[WINDOW];
    private int count;
    private int next;
    private long judged;

    /** Called once per tick-ending flying with the first player attacked in the tick, or -1. */
    void onTick(PlayerContext player, CheckSettings s, int targetId, boolean unknown, boolean forced,
                ViolationSink sink) {
        if (targetId < 0 || !s.enabled) {
            return;
        }
        SelfState self = player.self();
        if (!self.hasLook() || !self.hasPosition() || unknown || forced || player.selfPossiblyRiding()) {
            return;
        }
        TrackedPlayer t = player.entities().get(targetId);
        if (t == null || t.branchCount() == 0 || t.degraded()) {
            return;
        }
        double dx = t.branchX(0) - self.x();
        double dz = t.branchZ(0) - self.z();
        double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance < MIN_DISTANCE || distance > MAX_DISTANCE) {
            return;
        }
        double direction = Math.toDegrees(Math.atan2(dz, dx)) - 90.0D;
        directions[next] = direction;
        errors[next] = Math.IEEEremainder((double) self.yaw() - direction, 360.0D);
        next = (next + 1) % WINDOW;
        if (count < WINDOW) {
            count++;
        }
        if (count < WINDOW) {
            return;
        }
        double directionSpread = spread(directions);
        if (directionSpread < MIN_DIRECTION_SPREAD) {
            return;
        }
        judged++;
        double errorSpread = spread(errors);
        player.evidence().offer(CombatEvidence.Signal.AIM_SPREAD, errorSpread);
        if (errorSpread <= LIMIT - s.margin) {
            check.fail(player, s, sink, 1.0D, String.format(
                    "aim error on the last %d hits spread %.3f deg while the direction to the target spread %.1f deg",
                    WINDOW, errorSpread, directionSpread));
            count = 0;
        } else {
            check.pass(s);
        }
    }

    /** Standard deviation of angles, unwrapped around the oldest one. */
    private double spread(double[] angles) {
        double base = angles[next];
        double sum = 0.0D;
        double sumSq = 0.0D;
        for (int i = 0; i < WINDOW; i++) {
            double a = Math.IEEEremainder(angles[i] - base, 360.0D);
            sum += a;
            sumSq += a * a;
        }
        double mean = sum / WINDOW;
        return Math.sqrt(Math.max(0.0D, sumSq / WINDOW - mean * mean));
    }

    SubCheck check() {
        return check;
    }

    /** Windows of {@value #WINDOW} hits with a direction spread of {@value #MIN_DIRECTION_SPREAD}+ degrees judged. */
    long judged() {
        return judged;
    }
}
