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
 * Ticks in which the server may have set the rotation (S08, respawn) or the camera was on another entity are not
 * judged. Every other evaluated attack on a player passes and removes {@code decay}.
 */
public final class KnockbackDisplaceChecks implements AttackListener, PlayerContext.TickListener {

    /** The net turn over the two ticks may be at most this share of the smaller flick. */
    static final double RETURN_SHARE = 0.5D;
    /** Degrees of flick beyond {@code margin} at which a failure gets the full weight of 2. */
    static final double FULL_WEIGHT_DEGREES = 45.0D;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    // Yaws of the last two tick-ending flying packets, and whether the server may have set them.
    private boolean hasLast;
    private boolean hasBefore;
    private float lastYaw;
    private float beforeYaw;
    private boolean forcedLast;

    // Attacks of the current tick.
    private boolean pending;
    private float attackYaw;
    private boolean flickedMissed;
    private int target;

    private double buffer;
    private int violations;
    private long failures;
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
        if (pending && hasBefore && !forced && !forcedLast && attackYaw == lastYaw) {
            judge(player, yaw);
        }
        pending = false;
        hasBefore = hasLast;
        beforeYaw = lastYaw;
        hasLast = player.self().hasLook();
        lastYaw = yaw;
        forcedLast = forced;
    }

    private void judge(PlayerContext player, float yaw) {
        CheckSettings s = config.get().get(CheckType.KNOCKBACK_DISPLACE_A);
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
        if (!s.enabled) {
            return;
        }
        if (!returned || !flickedMissed || flick < s.margin) {
            buffer = Math.max(0.0D, buffer - s.decay);
            return;
        }
        failures++;
        double weight = 1.0D + Math.min(1.0D, (flick - s.margin) / FULL_WEIGHT_DEGREES);
        buffer = Math.min(2.0D * s.threshold, buffer + weight);
        boolean confirmed = buffer >= s.threshold;
        if (confirmed) {
            violations++;
        }
        sink.onViolation(new Violation(CheckType.KNOCKBACK_DISPLACE_A, player.uuid(), player.name(), (int) failures,
                confirmed, buffer, flick, String.format(
                        "hit %d with the yaw turned %.1f deg away and %.1f deg back (net %.1f), only for the hit",
                        target, out, back, net),
                player.latency().medianRttNanos()));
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
        return type == CheckType.KNOCKBACK_DISPLACE_A;
    }

    public double buffer() {
        return buffer;
    }

    public int violations() {
        return violations;
    }

    public long failures() {
        return failures;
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
