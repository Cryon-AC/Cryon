package com.rajozost.anticheat.core.check.knockbackdisplace;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.util.Angles;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * KnockbackDisplaceC: the look turned away for the hit and back in its tick by angles that are no whole number of the
 * player's own mouse steps ({@link MouseSteps}). Not thread-safe; no allocation until it fails.
 */
final class AddedAngle {

    /** The net turn from before the flick to after the hit may be at most this share of the smaller flick. */
    static final double RETURN_SHARE = 0.75D;
    /** Degrees of flick beyond {@code margin} at which a failure gets the full weight of 2. */
    static final double FULL_WEIGHT_DEGREES = 45.0D;
    /** Degrees from the yaw of the hit that still hold it. */
    static final double HOLD_TOLERANCE = 20.0D;
    /** Longest hold of the turned yaw before the hit, in ticks. */
    static final int MAX_HOLD = 10;
    /**
     * Ticks with small turns, the last ones before the flick, that must have been whole steps: a smoothed camera, a
     * zoom, an aim assist and a sensitivity just changed are off the learnt step there too.
     */
    static final int MIN_PROVEN = 8;

    private final SubCheck check;
    private final MouseSteps mouse;
    /** {@link MouseSteps#proven} at the end of each of the last ticks, by {@link #tick}. */
    private final int[] proven = new int[16];
    private int tick;

    AddedAngle(SubCheck check, MouseSteps mouse) {
        this.check = check;
        this.mouse = mouse;
    }

    /** {@code hit}: the newest tick had a hit; {@code flickedMissed}: none of its hits would have met along the yaw before. */
    void onTick(PlayerContext player, LookTrail trail, boolean hit, boolean flickedMissed) {
        proven[++tick & 15] = mouse.proven();
        if (!hit || !trail.own(0) || !trail.own(1)) {
            return;
        }
        // Up to 1.10 the client aims with the yaw of the tick before, the one the server knocks back with; from 1.11
        // with the yaw sent after the attack, when that one is the attack's tick (proven one tick).
        boolean headYaw = Protocols.picksWithHeadYaw(player.protocol());
        if (!headYaw && !player.spans().oneTick()) {
            return;
        }
        int hold = hold(trail);
        CheckSettings s = check.settings();
        if (!s.enabled || !trail.own(hold + 1)) {
            return;
        }
        check.judged++;
        double out = Angles.wrap(trail.yaw(1) - trail.yaw(hold + 1));
        double back = Angles.wrap(trail.yaw(0) - trail.yaw(1));
        double flick = Math.min(Math.abs(out), Math.abs(back));
        double net = Math.abs(Angles.wrap(trail.yaw(0) - trail.yaw(hold + 1)));
        // The flicked ray missing ties the angle to the knockback: the client cannot have aimed along it.
        if (flick < s.margin || net > RETURN_SHARE * flick || headYaw && !flickedMissed || !mouse.known()
                || proven[tick - hold - 1 & 15] < MIN_PROVEN || !mouse.addedAngle(player, trail, hold)) {
            check.pass();
            return;
        }
        check.failWeighted(player, 1.0D + Math.min(1.0D, (flick - s.margin) / FULL_WEIGHT_DEGREES), flick,
                String.format("hit with the yaw turned %.1f deg away%s and %.1f deg back (net %.1f), only for the hit, not"
                        + " whole mouse steps of %.5f deg", out, hold == 1 ? "" : " for " + hold + " ticks", back, net,
                        mouse.step()));
    }

    /** Packets that held the yaw of the hit before it; 1 when that was longer than a flick, or since who knows when. */
    private static int hold(LookTrail trail) {
        int hold = 1;
        int ticks = 1;
        while (ticks <= MAX_HOLD && trail.own(hold + 1)
                && Math.abs(Angles.wrap(trail.yaw(hold + 1) - trail.yaw(1))) <= HOLD_TOLERANCE) {
            // A client that leaves out idle ticks may have held it in ticks it did not send.
            ticks += trail.span(hold);
            hold++;
        }
        return ticks > MAX_HOLD || !trail.own(hold + 1) ? 1 : hold;
    }
}
