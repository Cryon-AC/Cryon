package com.rajozost.anticheat.core.check.knockbackdisplace;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.geometry.Intersections;

import java.util.function.Supplier;

/**
 * KnockbackDisplaceA: the yaw the server knocks the target back with was turned away for just the hit. See
 * {@code docs/checks/knockback-displace.md}.
 *
 * <h2>Model</h2>
 * {@code EntityHuman.attack} pushes the target along the attacker's yaw for every knockback level (sprinting counts as
 * one): {@code -sin(yaw) * level * 0.5, 0.1, cos(yaw) * level * 0.5}. The server uses the yaw of the last flying packet
 * before the {@code C02}. The 1.8.9 client aims with that same yaw ({@code rotationYawHead}, client reference T6), and
 * clients with a mouse delay fix with the one sent at the end of the attack's tick. Knockback Displace (Slinky: Right,
 * Left, Random, Strafe; Angle 45-180) sends a yaw turned by the angle just before the hit and returns to the real one
 * in the next packet, so the hit still aims where the player looks while the knockback goes sideways.
 *
 * <p>An attack <b>fails</b> when all of these hold:
 * <ul>
 *   <li>the yaw at the attack is a flick: it turned at least {@code margin} degrees from the yaw one tick before, and
 *       at least as far back in the attack's tick;</li>
 *   <li>the flick returned: the net turn over the two ticks is at most {@value #RETURN_SHARE} of the smaller one;</li>
 *   <li>the ray along the flicked yaw misses the target while another legitimate ray (the yaw after the attack) hits
 *       it. A vanilla client aims along the flicked yaw, so it cannot have hit with it.</li>
 * </ul>
 * <h2>KnockbackDisplaceB: a held flick</h2>
 * Vape HitFlick turns the yaw 2-3 ticks before the hit (with a sprint reset in between), holds it and returns in the
 * hit's tick. The yaw before the flick is then the first one further back that is more than
 * {@value #HOLD_TOLERANCE} deg from the hit's yaw, at most {@value #MAX_HOLD_TICKS} ticks back. The same three
 * conditions apply; a flick held for 2+ ticks fails KnockbackDisplaceB, one held for 1 tick KnockbackDisplaceA.
 *
 * <p>Ticks in which the server may have set the rotation (S08, respawn) or the camera was on another entity are not
 * judged. Every other evaluated attack on a player passes and removes {@code decay}.
 */
public final class KnockbackDisplaceChecks implements AttackListener, PlayerContext.TickListener {

    /** The net turn from before the flick to after the hit may be at most this share of the smaller flick. */
    static final double RETURN_SHARE = 0.75D;
    /** Degrees of flick beyond {@code margin} at which a failure gets the full weight of 2. */
    static final double FULL_WEIGHT_DEGREES = 45.0D;
    /** KnockbackDisplaceB: ticks before the hit that still count as holding the turned yaw. */
    static final double HOLD_TOLERANCE = 20.0D;
    /**
     * KnockbackDisplaceB: longest hold of the turned yaw before the hit, in ticks. Vape holds 2-5; a legit hitflick
     * (looking away, then snapping onto the target and clicking in one tick) held it 6-8.
     */
    static final int MAX_HOLD_TICKS = 5;
    private static final int HISTORY = MAX_HOLD_TICKS + 1;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    // Yaws of the last tick-ending flying packets (newest at historyNext - 1), and whether the server may have set
    // them or the client had no look yet.
    private final float[] yaws = new float[HISTORY];
    private final boolean[] usable = new boolean[HISTORY];
    private int historyNext;
    private int historyCount;

    // Attacks of the current tick.
    private boolean pending;
    private float attackYaw;
    private boolean flickedMissed;
    private int target;

    private final double[] buffers = new double[2];
    private final int[] violations = new int[2];
    private final long[] failures = new long[2];
    private long judged;
    private double maxFlick;
    private double maxMissedFlick;

    public KnockbackDisplaceChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        if (attack.status != AttackResult.Status.OK || attack.spectatorPossible
                || attack.minRayDistance == Intersections.MISS) {
            // Not a hit along any legitimate ray: HitboxA's to judge.
            return;
        }
        if (!pending) {
            pending = true;
            attackYaw = player.self().yaw();
            flickedMissed = true;
            target = attack.targetId;
        }
        // The server knocks back every target of the tick with the same yaw: one hit along it is enough to pass.
        flickedMissed &= attack.vanillaRayDistance == Intersections.MISS;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean forced = player.rotationForcedThisTick() || player.cameraAwayThisTick();
        float yaw = player.self().yaw();
        if (pending && !forced && historyCount >= 2 && usable[slot(1)] && attackYaw == yaws[slot(1)]) {
            judge(player, yaw);
        }
        pending = false;
        yaws[historyNext] = yaw;
        usable[historyNext] = !forced && player.self().hasLook();
        historyNext = (historyNext + 1) % HISTORY;
        historyCount = Math.min(HISTORY, historyCount + 1);
    }

    /** Index of the yaw {@code back} ticks ago (1 = the tick before the current one). */
    private int slot(int back) {
        return (historyNext - back + HISTORY) % HISTORY;
    }

    private void judge(PlayerContext player, float yaw) {
        // The turned yaw may have been held for some ticks before the hit (Vape HitFlick): the yaw before the flick is
        // the first one further back that is not near the yaw of the hit.
        int hold = 1;
        while (hold < historyCount && usable[slot(hold + 1)]
                && Math.abs(wrap(yaws[slot(hold + 1)] - attackYaw)) <= HOLD_TOLERANCE) {
            hold++;
        }
        if (hold >= historyCount || !usable[slot(hold + 1)] || hold > MAX_HOLD_TICKS) {
            // No held flick: judge the tick before as KnockbackDisplaceA does (a turn of at most HOLD_TOLERANCE).
            hold = 1;
            if (!usable[slot(2)]) {
                return;
            }
        }
        float beforeYaw = yaws[slot(hold + 1)];
        double out = wrap(attackYaw - beforeYaw);
        double back = wrap(yaw - attackYaw);
        // Away and back again: a small net turn (180 deg each way wraps to the same sign).
        double flick = Math.min(Math.abs(out), Math.abs(back));
        double net = Math.abs(wrap(yaw - beforeYaw));
        boolean returned = net <= RETURN_SHARE * flick;
        judged++;
        if (returned) {
            maxFlick = Math.max(maxFlick, flick);
            if (flickedMissed) {
                maxMissedFlick = Math.max(maxMissedFlick, flick);
            }
        }
        CheckType failed = hold == 1 ? CheckType.KNOCKBACK_DISPLACE_A : CheckType.KNOCKBACK_DISPLACE_B;
        for (CheckType type : new CheckType[]{CheckType.KNOCKBACK_DISPLACE_A, CheckType.KNOCKBACK_DISPLACE_B}) {
            CheckSettings s = config.get().get(type);
            int i = index(type);
            if (!s.enabled) {
                continue;
            }
            if (type != failed || !returned || !flickedMissed || flick < s.margin) {
                buffers[i] = Math.max(0.0D, buffers[i] - s.decay);
                continue;
            }
            failures[i]++;
            double weight = 1.0D + Math.min(1.0D, (flick - s.margin) / FULL_WEIGHT_DEGREES);
            buffers[i] = Math.min(2.0D * s.threshold, buffers[i] + weight);
            boolean confirmed = buffers[i] >= s.threshold;
            if (confirmed) {
                violations[i]++;
            }
            sink.onViolation(new Violation(type, player.uuid(), player.name(), (int) failures[i], confirmed,
                    buffers[i], flick, String.format("hit %d with the yaw turned %.1f deg away%s and %.1f deg back "
                                    + "(net %.1f), only for the hit", target, out,
                            hold == 1 ? "" : " for " + hold + " ticks", back, net),
                    player.latency().medianRttNanos()));
        }
    }

    private static int index(CheckType type) {
        if (type == CheckType.KNOCKBACK_DISPLACE_A) {
            return 0;
        }
        if (type == CheckType.KNOCKBACK_DISPLACE_B) {
            return 1;
        }
        throw new IllegalArgumentException(type.id() + " is not a knockback displace check");
    }

    /** Wraps an angle difference into [-180, 180). */
    static double wrap(double degrees) {
        double d = degrees % 360.0D;
        if (d >= 180.0D) {
            d -= 360.0D;
        } else if (d < -180.0D) {
            d += 360.0D;
        }
        return d;
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.KNOCKBACK_DISPLACE_A || type == CheckType.KNOCKBACK_DISPLACE_B;
    }

    /** KnockbackDisplaceA. */
    public double buffer() {
        return buffers[0];
    }

    /** KnockbackDisplaceA. */
    public int violations() {
        return violations[0];
    }

    /** KnockbackDisplaceA. */
    public long failures() {
        return failures[0];
    }

    public double buffer(CheckType type) {
        return buffers[index(type)];
    }

    public int violations(CheckType type) {
        return violations[index(type)];
    }

    public long failures(CheckType type) {
        return failures[index(type)];
    }

    /** Ticks with a hit whose flick could be judged. */
    public long judged() {
        return judged;
    }

    /** Largest returned flick seen on a judged hit, failed or not (degrees). */
    public double maxFlick() {
        return maxFlick;
    }

    /** Largest returned flick on a judged hit whose flicked yaw missed the target (degrees). */
    public double maxMissedFlick() {
        return maxMissedFlick;
    }
}
