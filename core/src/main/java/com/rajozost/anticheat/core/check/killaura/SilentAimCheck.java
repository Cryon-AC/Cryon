package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * KillAuraG: silent aim. The rotation of one tick jumps {@value #MIN_JUMP} degrees or more onto the attacked player
 * (from a look {@value #MIN_GAIN}+ degrees further off it), an attack comes in that tick or the next, and the rotation
 * comes back within {@code margin} degrees of where the camera was before the jump: the next tick, or after up to
 * {@value #MAX_HOLD} more ticks held within {@value #HOLD} degree of the jumped rotation. "Where the camera was" is the
 * rotation before the jump, or, when the camera turned at most {@value #MAX_PATH_TURN} degrees in the tick before the
 * jump and the jump left that path by {@value #MIN_JUMP}+ degrees, where that turn carried on would be (the return
 * then also {@value #MIN_JUMP}+ degrees from the jumped rotation). A silent aura sends the target's rotation only for the attack and
 * leaves the camera where the player keeps it (or keeps turning it); a hand that flicks onto a player and away again
 * lands somewhere else. Legit hit-flicks turn away from the target, not onto it (that is KnockbackDisplace).
 *
 * <p>Judged per such jump onto the attacked player, 1-6 blocks away horizontally, with the jumped yaw inside the
 * player's hitbox seen from the eye (half-width 0.4 incl. the 0.1 border). Not judged across a server rotation, while
 * riding, spectating or with the camera on another entity. Not seen: a jump made mostly in pitch (the gain is measured
 * in yaw). Measured on all traces (2026-12-20): the closest legit return after such a jump is 11.6 degrees (delta002
 * hit-flick); default margin 5 (2 until the 2026-12-20 review). O(1) per tick plus one target lookup per judged jump; no allocation unless it reports.
 *
 * <p>For a 1.9+ client an end crystal counts like a player, its box being 2 blocks wide: a crystal aura shows the server
 * a look at the crystal only for the tick of its hit.
 *
 * <p>A 1.11+ client picks with the yaw of the tick itself ({@link Protocols#picksWithHeadYaw}) and handles all clicks
 * of a frame in its first tick, so at a frame rate under 20 a one-frame flick onto the player is attacked in the jump
 * tick, held without any turn for the frame's other ticks, and turned back by the next frame. A jump attacked in its
 * own tick and held exactly (or across skipped ticks) before the return is not judged for such a client; 1.8.9 picks
 * with the yaw of the tick before, so its click in the jump tick misses.
 */
final class SilentAimCheck {

    static final double MIN_JUMP = 20.0D;
    static final double MIN_GAIN = 10.0D;
    static final double MIN_DISTANCE = 1.0D;
    static final double MAX_DISTANCE = 6.0D;
    static final double HALF_WIDTH = 0.4D;
    /** An end crystal is 2 blocks wide. */
    static final double CRYSTAL_HALF_WIDTH = 1.0D;
    /** Degrees from the jumped rotation that still hold it. */
    static final double HOLD = 1.0D;
    /** Ticks the jumped rotation may be held before it must come back. */
    static final int MAX_HOLD = 2;
    /** Largest turn (degrees per tick, each axis) of the camera before the jump whose path is followed. */
    static final double MAX_PATH_TURN = 10.0D;

    private final SubCheck check = new SubCheck(CheckType.KILLAURA_G);

    // The last three usable ticks: rotation (m = the one before 0), eye position (x/z) of tick 1, the target attacked
    // in tick 1 (-1: none).
    private int have;
    private float yawM;
    private float pitchM;
    private float yaw0;
    private float pitch0;
    private float yaw1;
    private float pitch1;
    private double x1;
    private double z1;
    private int target1 = -1;
    /** Centre of {@link #target1} if it is an end crystal: it may be gone by the next tick. */
    private double crystalX;
    private double crystalZ;
    private boolean crystal1;
    /** {@link PlayerContext#tickGap} of tick 1: the most ticks beyond one between ticks 0 and 1. */
    private int gap1;

    // A judged jump waiting for the return: ticks since the jump (0: none), its rotations and the camera's turn.
    private int held;
    /** The most ticks since the jump: {@link #held} plus those a tick-skipping client may have run between. */
    private long heldMost;
    private float jumpYaw0;
    private float jumpPitch0;
    private float jumpYaw1;
    private float jumpPitch1;
    private boolean path;
    private double turnYaw;
    private double turnPitch;
    private int jumpTarget;
    /** 1.11+, attacked in the jump tick, and every held tick so far kept the jumped rotation exactly. */
    private boolean frameHold;
    private double jumpSize;
    private double jumpBefore;
    private double jumpBest;
    private double jumpDistance;

    private long judged;

    /**
     * {@code gap}: the most ticks beyond one since the last call ({@link PlayerContext#tickGap}). A tick without a
     * flying packet did not turn, so the jump is still one tick's turn and a skipped tick after it held the jumped
     * rotation; an attack counts for the tick after the jump only if that span is one tick, the camera's path only
     * over spans of one tick, and a return only within {@value #MAX_HOLD} held ticks for sure.
     */
    void onTick(PlayerContext player, CheckConfig cfg, int attackTarget, boolean unknown, boolean forced, int gap,
                ViolationSink sink) {
        boolean usable = player.self().hasLook() && player.self().hasPosition() && !unknown && !forced
                && !player.selfPossiblyRiding();
        float yaw = player.self().yaw();
        float pitch = player.self().pitch();
        if (!usable) {
            have = 0;
            held = 0;
            return;
        }
        if (held > 0) {
            back(player, cfg.get(CheckType.KILLAURA_G), yaw, pitch, gap, sink);
        } else if (have >= 2) {
            int target = target1 >= 0 ? target1 : gap == 0 ? attackTarget : -1;
            if (target1 < 0) {
                crystal1 = crystal(player, target);
            }
            if (target >= 0 && jump(player, cfg, target)) {
                frameHold = target1 >= 0 && !Protocols.picksWithHeadYaw(player.protocol());
                back(player, cfg.get(CheckType.KILLAURA_G), yaw, pitch, gap, sink);
            }
        }
        yawM = yaw0;
        pitchM = pitch0;
        yaw0 = yaw1;
        pitch0 = pitch1;
        yaw1 = yaw;
        pitch1 = pitch;
        x1 = player.self().x();
        z1 = player.self().z();
        target1 = attackTarget;
        crystal1 = crystal(player, attackTarget);
        gap1 = gap;
        if (have < 3) {
            have++;
        }
    }

    /** True if tick 1 jumped from tick 0 onto {@code target} (then held = 0 and the jump is remembered). */
    private boolean jump(PlayerContext player, CheckConfig cfg, int target) {
        double jump = distance(yaw1, pitch1, yaw0, pitch0);
        if (jump < MIN_JUMP) {
            return false;
        }
        CheckSettings s = cfg.get(CheckType.KILLAURA_G);
        if (!s.enabled) {
            return false;
        }
        TrackedPlayer t = crystal1 ? null : player.entities().get(target);
        if (!crystal1 && (t == null || t.degraded() || t.branchCount() == 0)) {
            return false;
        }
        double halfWidth = crystal1 ? CRYSTAL_HALF_WIDTH : KillAuraChecks.crosshairHalfWidth(player, t, HALF_WIDTH);
        double best = Double.POSITIVE_INFINITY;
        double before = 0.0D;
        double dist = 0.0D;
        for (int b = crystal1 ? 1 : t.branchCount(); --b >= 0; ) {
            double dx = (crystal1 ? crystalX : t.branchX(b)) - x1;
            double dz = (crystal1 ? crystalZ : t.branchZ(b)) - z1;
            double d = Math.sqrt(dx * dx + dz * dz);
            if (d < MIN_DISTANCE || d > MAX_DISTANCE) {
                continue;
            }
            double towards = Math.toDegrees(Math.atan2(dz, dx)) - 90.0D;
            double e1 = Math.abs(Math.IEEEremainder(yaw1 - towards, 360.0D));
            if (e1 <= Math.toDegrees(Math.atan2(halfWidth, d)) && e1 < best) {
                best = e1;
                before = Math.abs(Math.IEEEremainder(yaw0 - towards, 360.0D));
                dist = d;
            }
        }
        if (best == Double.POSITIVE_INFINITY || before - best < MIN_GAIN) {
            return false;
        }
        judged++;
        jumpYaw0 = yaw0;
        jumpPitch0 = pitch0;
        jumpYaw1 = yaw1;
        jumpPitch1 = pitch1;
        turnYaw = Math.IEEEremainder((double) yaw0 - (double) yawM, 360.0D);
        turnPitch = (double) pitch0 - (double) pitchM;
        // The camera's own path only counts for a slow turn the jump left: a hand's fast flick through the target
        // carries on near its own extrapolation.
        path = have >= 3 && gap1 == 0 && (turnYaw != 0.0D || turnPitch != 0.0D) && Math.abs(turnYaw) <= MAX_PATH_TURN
                && Math.abs(turnPitch) <= MAX_PATH_TURN && pathDistance(yaw1, pitch1, 1) >= MIN_JUMP;
        jumpTarget = target;
        jumpSize = jump;
        jumpBefore = before;
        jumpBest = best;
        jumpDistance = dist;
        held = 0;
        heldMost = 0L;
        return true;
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

    /** The tick after the jump (or after a held tick): back where the camera was, still held, or gone elsewhere. */
    private void back(PlayerContext player, CheckSettings s, float yaw, float pitch, int gap, ViolationSink sink) {
        held++;
        heldMost += 1L + gap;
        if (gap > 0) {
            // The path is followed tick by tick: not across ticks that may have been skipped.
            path = false;
        }
        double still = distance(yaw, pitch, jumpYaw0, jumpPitch0);
        double away = distance(yaw, pitch, jumpYaw1, jumpPitch1);
        double moving = path && away >= MIN_JUMP ? pathDistance(yaw, pitch, held + 1) : Double.POSITIVE_INFINITY;
        double back = Math.min(still, moving);
        if (back <= s.margin && (heldMost > MAX_HOLD + 1 || frameHold && heldMost >= 2L)) {
            // A tick-skipping client may have held the jumped rotation longer than the rule allows, or one frame of a
            // low frame rate held it: not judged.
            held = 0;
            return;
        }
        if (back <= s.margin) {
            int ticks = held;
            held = 0;
            check.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, String.format("turned %.1f deg onto #%d (%.1f -> %.1f"
                    + " deg off at %.1f blocks) for the attack, then after %d tick%s back to %.2f deg from where the "
                    + "camera %s", jumpSize, jumpTarget, jumpBefore, jumpBest, jumpDistance, ticks, ticks == 1 ? "" : "s",
                    back, still <= moving ? "was" : "was turning to"));
            return;
        }
        if (heldMost <= MAX_HOLD && away <= HOLD) {
            frameHold &= yaw == jumpYaw1 && pitch == jumpPitch1;
            return;
        }
        held = 0;
        check.pass(s);
    }

    /** Distance of a rotation from the camera's path {@code ticks} ticks after the rotation before the jump. */
    private double pathDistance(float yaw, float pitch, int ticks) {
        double pathYaw = (double) jumpYaw0 + ticks * turnYaw;
        double pathPitch = Math.max(-90.0D, Math.min(90.0D, (double) jumpPitch0 + ticks * turnPitch));
        double dYaw = Math.abs(Math.IEEEremainder((double) yaw - pathYaw, 360.0D));
        return Math.max(dYaw, Math.abs((double) pitch - pathPitch));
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
