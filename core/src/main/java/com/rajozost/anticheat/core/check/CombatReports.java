package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * Reports the failures of Reach, Hitbox and Misplace so that one cheat alerts in one family: at once, quietly while the
 * family that owns the hit ({@link CombatAttribution}) is catching the cheat under its own name, or after a while, when
 * the owner has had time to be told or to catch it.
 */
final class CombatReports {

    /** Longest a report is held, also when no attack follows (a fight's last hits). */
    static final long HOLD_NANOS = 5_000_000_000L;
    private static final int MAX_HELD = 32;
    /** Magnitude at which a failure gets the full weight of 2. */
    private static final double FULL_WEIGHT_AT = 0.25D;

    /** A failure that is in its buffer but not reported. */
    private static final class Held {
        final SubCheck rule;
        final Violation report;
        final long attack;
        final long nanos;

        Held(SubCheck rule, Violation report, long attack, long nanos) {
            this.rule = rule;
            this.report = report;
            this.attack = attack;
            this.nanos = nanos;
        }
    }

    final CombatAttribution attribution = new CombatAttribution();
    /** Oldest first. */
    private final ArrayDeque<Held> held = new ArrayDeque<>();
    /**
     * The attack of each family's latest reported failure. A report held for an owner that has reported a failure since
     * is held up to twice {@link #HOLD_NANOS}: the owner names the cheat and may be one failure from confirming it.
     */
    private final long[] lastReport = {CombatAttribution.LONG_AGO, CombatAttribution.LONG_AGO, CombatAttribution.LONG_AGO};
    /** Time of the latest client tick; 0 before the first. */
    private long tickNanos;
    /**
     * True during an attack that neither a block-hit point nor reach or miss evidence names: Hitbox owns it by default,
     * but a reach cheat's first ambiguous hits look the same, so their Hitbox and Misplace reports wait for the owner the
     * player's hits have by then.
     */
    boolean undecided;

    /** 1 at the margin, 2 from {@link #FULL_WEIGHT_AT} beyond it. */
    static double weight(double magnitude) {
        return 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT);
    }

    /** Whether the rule fails with this magnitude; it passes here if not. */
    static boolean fails(SubCheck rule, double magnitude) {
        CheckSettings s = rule.settings();
        if (magnitude > s.margin) {
            return s.enabled;
        }
        rule.pass(s);
        return false;
    }

    static String ray(double distance, String format) {
        return distance == Double.POSITIVE_INFINITY ? "misses" : String.format(format, distance);
    }

    static String onMob(PlayerContext player, AttackResult a) {
        if (!a.mob) {
            return "";
        }
        TrackedPlayer mob = player.mobs().get(a.targetId);
        return " on a " + MobSizes.name(mob == null ? -1 : mob.mobType());
    }

    /** A failure of a hit that {@code owner} explains. */
    void fail(PlayerContext player, SubCheck rule, int owner, double weight, double magnitude, String detail) {
        int verdict = attribution.verdict(rule.type, owner);
        int family = CombatAttribution.family(rule.type);
        if (verdict == CombatAttribution.QUIET) {
            rule.failQuietly(rule.settings(), weight);
        } else if (verdict == CombatAttribution.HOLD || undecided && rule.type != CheckType.HITBOX_A
                && (family == CombatAttribution.HITBOX || family == CombatAttribution.MISPLACE)) {
            Violation report = rule.failDeferred(player, weight, magnitude, detail);
            if (held.size() == MAX_HELD) {
                release(held.peek().attack, Long.MIN_VALUE, owner, false); // the oldest goes out now
            }
            held.add(new Held(rule, report, attribution.attacks, tickNanos));
        } else {
            report(player, rule, weight, magnitude, detail);
        }
    }

    /** A failure that is its own family's to report. */
    void report(PlayerContext player, SubCheck rule, double weight, double magnitude, String detail) {
        rule.failWeighted(player, weight, magnitude, detail);
        reported(rule.type, rule.confirmed());
    }

    private void reported(CheckType type, boolean confirmed) {
        int family = CombatAttribution.family(type);
        lastReport[family] = attribution.attacks;
        if (confirmed) {
            attribution.confirmed(family);
        }
    }

    void tickNanos(long nanos) {
        tickNanos = nanos;
    }

    /** Each tick, so that a fight's last hits are reported when no attack follows. */
    void releaseOld() {
        if (!held.isEmpty()) {
            release(attribution.attackOwner(attribution.reachShown()), false);
        }
    }

    void release(int owner, boolean decided) {
        release(attribution.attacks - CombatAttribution.EVIDENCE_ATTACKS, tickNanos - HOLD_NANOS, owner, decided);
    }

    /**
     * Releases held failures, oldest first: those of attacks up to {@code throughAttack} or held up to
     * {@code throughNanos}, and before them, when the owner is {@code decided}, those it leaves to their own name. A
     * released failure the owner now catches stays buffered only; any other is reported. One due by time alone stays
     * held while the owner, which has reported a failure since, is not yet catching (up to twice
     * {@link #HOLD_NANOS}): the owner's next confirmation keeps it quiet, so one cheat still alerts in one family.
     */
    private void release(long throughAttack, long throughNanos, int owner, boolean decided) {
        if (held.isEmpty()) {
            return;
        }
        for (Iterator<Held> oldest = held.iterator(); oldest.hasNext(); ) {
            Held h = oldest.next();
            int verdict = attribution.verdict(h.rule.type, owner);
            if (h.attack > throughAttack && !(decided && verdict == CombatAttribution.REPORT)) {
                if (h.nanos > throughNanos) {
                    return; // this one and the later ones wait
                }
                if (verdict == CombatAttribution.HOLD && lastReport[owner] >= h.attack
                        && h.nanos > throughNanos - HOLD_NANOS) {
                    continue; // the owner is naming this cheat
                }
            }
            oldest.remove();
            if (verdict == CombatAttribution.QUIET) {
                h.rule.drop(h.report);
            } else {
                h.rule.report(h.report);
                reported(h.rule.type, h.report.confirmed);
            }
        }
    }

    int held() {
        return held.size();
    }
}
