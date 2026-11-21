package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

/**
 * KillAuraG: silent aim. The rotation of one tick jumps {@value #MIN_JUMP} degrees or more onto the attacked player
 * (from a look {@value #MIN_GAIN}+ degrees further off it), an attack comes in that tick or the next, and the next
 * tick's rotation is back within {@code margin} degrees of where it was before the jump. A silent aura sends the
 * target's rotation only for the attack and leaves the camera where the player keeps it; a hand that flicks onto a
 * player and away again lands somewhere else. Legit hit-flicks turn away from the target, not onto it (that is
 * KnockbackDisplace).
 *
 * <p>Judged per such jump onto the attacked player, 1-6 blocks away horizontally, with the jumped yaw inside the
 * player's hitbox seen from the eye (half-width 0.4 incl. the 0.1 border). Not judged across a server rotation, while
 * riding, spectating or with the camera on another entity. Measured on all traces (2026-11-19): the closest legit
 * return after such a jump is 11.6 degrees (delta002 hit-flick); default margin 2. O(1) per tick plus one target
 * lookup per judged jump; no allocation unless it reports.
 */
final class SilentAimCheck {

    static final double MIN_JUMP = 20.0D;
    static final double MIN_GAIN = 10.0D;
    static final double MIN_DISTANCE = 1.0D;
    static final double MAX_DISTANCE = 6.0D;
    static final double HALF_WIDTH = 0.4D;

    private final SubCheck check = new SubCheck(CheckType.KILLAURA_G);

    // The last two usable ticks: rotation, eye position (x/z) and the target attacked in them (-1: none).
    private int have;
    private float yaw0;
    private float pitch0;
    private float yaw1;
    private float pitch1;
    private double x1;
    private double z1;
    private int target1 = -1;
    private long judged;

    void onTick(PlayerContext player, CheckConfig cfg, int attackTarget, boolean unknown, boolean forced,
                ViolationSink sink) {
        boolean usable = player.self().hasLook() && player.self().hasPosition() && !unknown && !forced
                && !player.selfPossiblyRiding();
        float yaw = player.self().yaw();
        float pitch = player.self().pitch();
        if (!usable) {
            have = 0;
            return;
        }
        if (have >= 2) {
            int target = target1 >= 0 ? target1 : attackTarget;
            if (target >= 0) {
                judge(player, cfg, target, yaw, pitch, sink);
            }
        }
        yaw0 = yaw1;
        pitch0 = pitch1;
        yaw1 = yaw;
        pitch1 = pitch;
        x1 = player.self().x();
        z1 = player.self().z();
        target1 = attackTarget;
        if (have < 2) {
            have++;
        }
    }

    /** Tick 1 jumped from tick 0; {@code yaw/pitch} is the tick after. */
    private void judge(PlayerContext player, CheckConfig cfg, int target, float yaw, float pitch, ViolationSink sink) {
        double jump = distance(yaw1, pitch1, yaw0, pitch0);
        if (jump < MIN_JUMP) {
            return;
        }
        CheckSettings s = cfg.get(CheckType.KILLAURA_G);
        if (!s.enabled) {
            return;
        }
        TrackedPlayer t = player.entities().get(target);
        if (t == null || t.degraded() || t.branchCount() == 0) {
            return;
        }
        double best = Double.POSITIVE_INFINITY;
        double before = 0.0D;
        double dist = 0.0D;
        for (int b = 0; b < t.branchCount(); b++) {
            double dx = t.branchX(b) - x1;
            double dz = t.branchZ(b) - z1;
            double d = Math.sqrt(dx * dx + dz * dz);
            if (d < MIN_DISTANCE || d > MAX_DISTANCE) {
                continue;
            }
            double towards = Math.toDegrees(Math.atan2(dz, dx)) - 90.0D;
            double e1 = Math.abs(Math.IEEEremainder(yaw1 - towards, 360.0D));
            if (e1 <= Math.toDegrees(Math.atan2(HALF_WIDTH, d)) && e1 < best) {
                best = e1;
                before = Math.abs(Math.IEEEremainder(yaw0 - towards, 360.0D));
                dist = d;
            }
        }
        if (best == Double.POSITIVE_INFINITY || before - best < MIN_GAIN) {
            return;
        }
        judged++;
        double back = distance(yaw, pitch, yaw0, pitch0);
        if (back <= s.margin) {
            check.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, String.format("turned %.1f deg onto #%d (%.1f -> %.1f"
                    + " deg off at %.1f blocks) for the attack, then back to %.2f deg from where it was", jump, target,
                    before, best, dist, back));
        } else {
            check.pass(s);
        }
    }

    /** Largest of the pitch change and the yaw change (wrapped), degrees. */
    static double distance(float yawA, float pitchA, float yawB, float pitchB) {
        double dYaw = Math.abs(Math.IEEEremainder((double) yawA - (double) yawB, 360.0D));
        return Math.max(dYaw, Math.abs((double) pitchA - (double) pitchB));
    }

    SubCheck check() {
        return check;
    }

    long judged() {
        return judged;
    }
}
