package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackResult;

/**
 * BacktrackE: a hit that connects only on a view of the target the client held back. One held view alone is what a TCP
 * stall shows (#132), so a failure reports nothing until several together reach the threshold.
 */
final class HeldViewRule {

    /**
     * One hold is judged again only this long after its last failure, and only while it lasts: a stalled line that
     * trickles gives one failure, a view held through a fight one after the other.
     */
    private static final long REPEAT_NANOS = 400_000_000L;
    /**
     * The first failure of a hold has this share of its weight: a lost segment now and then is a line's, whatever its
     * length (measured: docs/checks/backtrack-fakelag.md). It gets the rest back when the player turns out to hold
     * answers more often than a line loses segments ({@link AttackResult#heldOften}) within {@link #WITHHELD_NANOS}.
     */
    private static final double STALL_WEIGHT = 0.2D;
    private static final long WITHHELD_NANOS = 60_000_000_000L;
    /** {@link AttackResult#heldNanos} leaves out one tick. */
    private static final long TICK_NANOS = 50_000_000L;

    private final SubCheck rule;
    /** Of the last failure: the acknowledged sequence, {@link AttackResult#heldSerial} and its time. */
    private long lastAcked = Long.MIN_VALUE;
    private long lastSerial = -1L;
    private long lastNanos;
    /** Weight kept back from failures since {@link #withheldNanos} was last more than {@link #WITHHELD_NANOS} ago. */
    private double withheld;
    private long withheldNanos;

    HeldViewRule(SubCheck rule) {
        this.rule = rule;
    }

    /** {@code held}: blocks beyond reach on the positions within the window, 0 when the view was not held back. */
    void judge(PlayerContext player, AttackResult a, double held) {
        CheckSettings s = rule.settings();
        if (!s.enabled) {
            return;
        }
        if (!(held > s.margin)) {
            // A client that holds answers more often than a line does shows nothing by the hits in between.
            if (!a.heldOften) {
                rule.pass(s);
            }
            return;
        }
        if (uploadFull(player, a)) {
            return;
        }
        double share = share(a);
        if (share == 0.0D) {
            return;
        }
        double full = CombatReports.weight(held);
        double weight = share * full;
        if (a.arrivalNanos - withheldNanos > WITHHELD_NANOS) {
            withheld = 0.0D;
        }
        if (a.heldOften) {
            weight += withheld;
            withheld = 0.0D;
        } else if (weight < full) {
            withheld += full - weight;
            withheldNanos = a.arrivalNanos;
        }
        if (rule.buffer() + weight < s.threshold) {
            rule.failQuietly(s, weight);
        } else {
            rule.failWeighted(player, weight, held, detail(a) + CombatReports.onMob(player, a));
        }
    }

    /**
     * The client's ticks come as late as its answers, one after the other: its upload is full. The hit is refused all the
     * same ({@link HitValidator}), or a client could buy itself a held view by leaving out a few ticks.
     */
    private static boolean uploadFull(PlayerContext player, AttackResult a) {
        long behind = a.heldNanos + TICK_NANOS;
        long late = player.socket().ticksLateNanos();
        return late >= behind - a.windowNanos && late <= behind + TICK_NANOS;
    }

    /**
     * Share of a failure's weight, 0 for one that tells nothing new: the client has answered nothing since the last
     * failure, or the same stall or hold was judged less than {@link #REPEAT_NANOS} ago. One downlink TCP stall gives a
     * hit per click on a view exactly as late as a hold's; lost segments come one at a time ({@link #STALL_WEIGHT}), a
     * Backtrack holds in hit after hit or again and again. The hit itself is still refused ({@link HitValidator}).
     */
    private double share(AttackResult a) {
        boolean sameHold = a.heldSerial == lastSerial;
        if (a.ackedSequenceAtArrival == lastAcked
                || sameHold && (!a.answersHeld || a.arrivalNanos - lastNanos < REPEAT_NANOS)) {
            return 0.0D;
        }
        lastAcked = a.ackedSequenceAtArrival;
        lastSerial = a.heldSerial;
        lastNanos = a.arrivalNanos;
        return sameHold || a.heldOften ? 1.0D : STALL_WEIGHT;
    }

    private static String detail(AttackResult a) {
        String on = CombatReports.ray(a.freshRayDistance, "ray %.3f");
        double window = a.windowNanos / 1e6;
        double floor = a.floorNanos / 1e6;
        if (a.status == AttackResult.Status.HELD) {
            return String.format("hit with its answers held %.0fms over the %.0fms floor (window +%.0fms, %s not "
                            + "answered): %s on the target's positions within the window",
                    a.heldNanos / 1e6, floor, window, a.mob ? "a mob's spawn or a teleport" : "a spawn or a teleport", on);
        }
        return a.answersHeld ? String.format("hit where the target was %.0fms+ ago: view held %.0fms over the %.0fms "
                        + "floor (window +%.0fms), ray %.3f on the held view, %s on its positions within the window",
                window + floor, a.heldNanos / 1e6, floor, window, a.minRayDistance, on)
                : String.format("hit on a view held beyond the window (+%.0fms over the %.0fms floor), answered just "
                        + "before it: ray %.3f on that view, %s on the target's positions within the window",
                window, floor, a.minRayDistance, on);
    }
}
