package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.util.Angles;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * KillAuraG: silent aim. The look jumps {@value #MIN_JUMP}+ degrees onto the attacked player in one tick, the attack
 * comes in that tick or the next, and within {@value #MAX_HOLD} held ticks the look is back within {@code margin}
 * degrees of where the camera was, or, for a camera that was turning slowly, of where that turn carried on would be. A
 * hand that flicks onto a player and away again lands somewhere else (the closest legit return is 11.6 degrees). An end
 * crystal counts like a player for a 1.9+ client. See {@code docs/checks/killaura.md}.
 *
 * <p>A 1.11+ client picks with the yaw of the tick itself ({@link Protocols#picksWithHeadYaw}) and handles all clicks
 * of a frame in its first tick, so under 20 fps a one-frame flick is attacked in the jump tick, held exactly for the
 * frame's other ticks and turned back by the next: such a jump is not judged.
 */
final class SilentAimCheck {

    static final double MIN_JUMP = 20.0D;
    /** The jump came at least this much closer to the player (yaw). */
    static final double MIN_GAIN = 10.0D;
    /** An end crystal is 2 blocks wide. */
    static final double CRYSTAL_HALF_WIDTH = 1.0D;
    /** Degrees from the jumped look that still hold it. */
    static final double HOLD = 1.0D;
    static final int MAX_HOLD = 2;
    /** Largest turn (degrees per tick, each axis) of the camera before the jump whose path is followed. */
    static final double MAX_PATH_TURN = 10.0D;

    private final SubCheck check;

    /** Attacked in the tick before, or -1; its centre if it is an end crystal, which may be gone by the next tick. */
    private int attacked = -1;
    private boolean crystal;
    private double crystalX;
    private double crystalZ;

    /** The tick of a judged jump that waits for the return, or null. */
    private AimTick jump;
    /** Ticks since it, and the most with those a tick-skipping client may have run between. */
    private int held;
    private long heldMost;
    /** The camera was turning slowly before the jump: the return may follow its path. */
    private boolean path;
    /** 1.11+, attacked in the jump tick, and every held tick so far kept the jumped look exactly. */
    private boolean frameHold;
    private int target;
    private double offBefore;
    private double offAfter;
    private double distance;

    SilentAimCheck(SubCheck check) {
        this.check = check;
    }

    void onTick(AimTick t) {
        int now = t.attackedPlayer >= 0 ? t.attackedPlayer : t.attackedCrystal;
        if (!t.usable) {
            jump = null;
            attacked = -1;
            return;
        }
        if (jump == null && t.turned() && t.before().turned()) {
            boolean late = attacked < 0;
            if (late) {
                attacked = t.gap == 0 ? now : -1;
                crystal = crystal(t.player, attacked);
            }
            if (attacked >= 0 && jumped(t.before())) {
                frameHold = !late && !Protocols.picksWithHeadYaw(t.player.protocol());
            }
        }
        if (jump != null) {
            back(t);
        }
        attacked = now;
        crystal = crystal(t.player, now);
    }

    /** True if {@code id} is an end crystal; its place is remembered then. */
    private boolean crystal(PlayerContext player, int id) {
        TrackedPlayer mob = id < 0 ? null : player.mobs().get(id);
        if (mob == null || mob.mobType() != MobSizes.ENDER_CRYSTAL || mob.branchCount() == 0) {
            return false;
        }
        crystalX = mob.branchX(0);
        crystalZ = mob.branchZ(0);
        return true;
    }

    /** True if the look jumped onto {@link #attacked} in tick {@code j}; the jump is remembered then. */
    private boolean jumped(AimTick j) {
        AimTick from = j.before();
        if (apart(j.yaw, j.pitch, from.yaw, from.pitch) < MIN_JUMP || !check.settings().enabled) {
            return false;
        }
        TrackedPlayer p = crystal ? null : j.player.entities().get(attacked);
        if (!crystal && (p == null || p.degraded() || p.branchCount() == 0)) {
            return false;
        }
        double halfWidth = crystal ? CRYSTAL_HALF_WIDTH : AimTick.crosshairHalfWidth(j.player, p);
        double best = Double.POSITIVE_INFINITY;
        for (int b = crystal ? 1 : p.branchCount(); --b >= 0; ) {
            double dx = (crystal ? crystalX : p.branchX(b)) - j.x;
            double dz = (crystal ? crystalZ : p.branchZ(b)) - j.z;
            double d = Math.sqrt(dx * dx + dz * dz);
            if (d < AimTick.MIN_DISTANCE || d > AimTick.MAX_DISTANCE) {
                continue;
            }
            double towards = Angles.bearing(dx, dz);
            double off = Math.abs(Angles.wrap(j.yaw - towards));
            if (off <= Math.toDegrees(Math.atan2(halfWidth, d)) && off < best) {
                best = off;
                offBefore = Math.abs(Angles.wrap(from.yaw - towards));
                distance = d;
            }
        }
        if (best == Double.POSITIVE_INFINITY || offBefore - best < MIN_GAIN) {
            return false;
        }
        check.judged++;
        jump = j;
        target = attacked;
        offAfter = best;
        held = 0;
        heldMost = 0L;
        // Only a slow turn that the jump left: a hand's fast flick through the target carries on near its own path.
        path = from.turned() && j.gap == 0 && (from.yawTurn != 0.0D || from.pitchTurn != 0.0D)
                && Math.abs(from.yawTurn) <= MAX_PATH_TURN && Math.abs(from.pitchTurn) <= MAX_PATH_TURN
                && offPath(j, 1) >= MIN_JUMP;
        return true;
    }

    /** A tick after the jump: back where the camera was, still held, or gone elsewhere. */
    private void back(AimTick t) {
        AimTick from = jump.before();
        held++;
        heldMost += 1L + t.gap;
        // The path is followed tick by tick: not across ticks that may have been skipped.
        path &= t.gap == 0;
        double still = apart(t.yaw, t.pitch, from.yaw, from.pitch);
        double away = apart(t.yaw, t.pitch, jump.yaw, jump.pitch);
        double moving = path && away >= MIN_JUMP ? offPath(t, held + 1) : Double.POSITIVE_INFINITY;
        double back = Math.min(still, moving);
        if (back <= check.settings().margin) {
            // Not judged: a tick-skipping client may have held it for longer, or one frame of a low frame rate did.
            if (heldMost <= MAX_HOLD + 1 && !(frameHold && heldMost >= 2L)) {
                check.fail(t.player, SubCheck.FULL_WEIGHT_AT, String.format("turned %.1f deg onto #%d (%.1f -> %.1f"
                        + " deg off at %.1f blocks) for the attack, then after %d tick%s back to %.2f deg from where the"
                        + " camera %s", apart(jump.yaw, jump.pitch, from.yaw, from.pitch), target, offBefore, offAfter,
                        distance, held, held == 1 ? "" : "s", back, still <= moving ? "was" : "was turning to"));
            }
            jump = null;
        } else if (heldMost <= MAX_HOLD && away <= HOLD) {
            frameHold &= t.yaw == jump.yaw && t.pitch == jump.pitch;
        } else {
            jump = null;
            check.pass();
        }
    }

    /** How far the look is from the camera's path {@code ticks} ticks after the one before the jump. */
    private double offPath(AimTick t, int ticks) {
        AimTick from = jump.before();
        double yaw = (double) from.yaw + ticks * from.yawTurn;
        double pitch = Math.max(-90.0D, Math.min(90.0D, (double) from.pitch + ticks * from.pitchTurn));
        return Math.max(Math.abs(Angles.wrap(t.yaw - yaw)), Math.abs(t.pitch - pitch));
    }

    /** Largest of the pitch change and the yaw change, degrees. */
    private static double apart(float yawA, float pitchA, float yawB, float pitchB) {
        return Math.max(Math.abs(Angles.wrap((double) yawA - yawB)), Math.abs((double) pitchA - pitchB));
    }
}
