package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;

/** BacktrackB: the server's packets held back for a large share of the time while fighting. */
final class HeldShare {

    /** BacktrackB judges only after this much time out of combat (its own definition: no hit or knockback in 10 s). */
    static final int SHARE_MIN_CALM_SECONDS = 20;
    /**
     * BacktrackB adds up the inbound holds of {@value #SHARE_MIN_HOLD_MS} ms or more (excess above the floor, smooth
     * ticks, as BacktrackA) that began in the last {@value #SHARE_WINDOW_SECONDS} s. It fails when they add up to
     * {@value #SHARE_HELD_MS} ms (+ {@code margin}) in at least {@value #SHARE_MIN_HOLDS} holds. A real downlink loses
     * a segment now and then and recovers within a few round trips; the worst legit trace (delta002 on bad wifi) held
     * 1036 ms in 10 s. Slinky Blink In, Backtrack and Knockback Delay hold for their delay again and again.
     */
    static final int SHARE_WINDOW_SECONDS = 10;
    static final int SHARE_MIN_HOLD_MS = 150;
    static final int SHARE_HELD_MS = 1250;
    static final int SHARE_MIN_HOLDS = 3;
    /**
     * BacktrackB only judges a hold while the player fights: an own attack or knockback ({@code S12}) at most this
     * long before the hold began, or during it. Out of combat a held downlink gains nothing, and a bad wifi or a
     * congested downlink looks the same as Blink In (Charli 2026-11-17: ~300 ms held every second for 4 s, walking
     * alone, 1.9 s in 10 s; alfa the same day: 0.8-4.8 s held while standing).
     */
    static final long SHARE_COMBAT_NANOS = SHARE_WINDOW_SECONDS * 1_000_000_000L;
    /**
     * BacktrackB also needs the held share in combat to be {@value #SHARE_RATIO} times the player's own share out of
     * combat (held time of 150 ms+ holds per second, both decaying with the BacktrackA baseline's tau). Bad wifi holds
     * as much while walking as while fighting (Charli 2026-11-17: 1.9 s per 10 s walking alone); a Backtrack holds when
     * a target is near. The prior ({@value #SHARE_PRIOR_HELD_MS} ms held in {@value #SHARE_PRIOR_SECONDS} s) keeps a
     * short calm without holds from making every combat hold suspicious, and lets a player who fights from the first
     * second be judged against a share of 2%.
     */
    static final double SHARE_RATIO = 3.0D;
    static final int SHARE_PRIOR_HELD_MS = 200;
    static final int SHARE_PRIOR_SECONDS = 10;
    private static final int SHARE_CAPACITY = 64;

    private final LagRule rule;
    private final LagLine line;
    private final HeldHits heldHits;
    // The player's own baseline (decayed): seconds out of combat and how many of them were held.
    private double calmSeconds;
    private double calmHeldSeconds;
    // Start and excess of the recent inbound holds of SHARE_MIN_HOLD_MS or more, newest at next - 1.
    private final long[] starts = new long[SHARE_CAPACITY];
    private final long[] excesses = new long[SHARE_CAPACITY];
    private int next;
    private int count;

    HeldShare(LagRule rule, LagLine line, HeldHits heldHits) {
        this.rule = rule;
        this.line = line;
        this.heldHits = heldHits;
    }

    void decay(double keep) {
        calmSeconds *= keep;
        calmHeldSeconds *= keep;
    }

    void addTime(long nanos, double seconds) {
        if (line.lastCombat == Long.MIN_VALUE || line.lastCombat < nanos - SHARE_COMBAT_NANOS) {
            calmSeconds += seconds;
        }
    }

    /**
     * An inbound hold with smooth ticks has ended; fails if the recent long ones add up to a large share of the time.
     */
    void onHold(PlayerContext player, long start, long excess, long floor) {
        if (excess < SHARE_MIN_HOLD_MS * MS) {
            return;
        }
        if (line.lastCombat == Long.MIN_VALUE || line.lastCombat < start - SHARE_COMBAT_NANOS) {
            calmHeldSeconds += excess / 1e9;
            return;
        }
        starts[next] = start;
        excesses[next] = excess;
        next = (next + 1) % SHARE_CAPACITY;
        count = Math.min(SHARE_CAPACITY, count + 1);
        long held = 0;
        int holds = 0;
        for (int k = 0; k < count; k++) {
            if (start - starts[k] <= SHARE_WINDOW_SECONDS * 1_000_000_000L) {
                held += excesses[k];
                holds++;
            }
        }
        CheckSettings s = rule.settings();
        if (holds < SHARE_MIN_HOLDS || held < SHARE_HELD_MS * MS + Math.round(s.margin * MS)) {
            return;
        }
        // Too little time out of combat to know the connection: not judged. Holds of one length are no proof here:
        // Wi-Fi power save holds for whole beacon intervals (~102 ms), so bad wifi clusters too (simulated duels
        // on bad wifi and power save failed with 5 equal holds).
        double calmShare = (calmHeldSeconds + SHARE_PRIOR_HELD_MS / 1000.0D) / (calmSeconds + SHARE_PRIOR_SECONDS);
        if (calmSeconds < SHARE_MIN_CALM_SECONDS || held / 1e9 < SHARE_RATIO * calmShare * SHARE_WINDOW_SECONDS) {
            return;
        }
        rule.seen++;
        if (!s.enabled) {
            return;
        }
        rule.fail(player, s, HoldRate.weight(excess), held / 1e6,
                String.format("incoming packets held %.0fms of the last %ds in %d holds (this one %.0fms) above the "
                                + "%.0fms floor with smooth ticks", held / 1e6, SHARE_WINDOW_SECONDS, holds,
                        excess / 1e6, floor / 1e6) + heldHits.note());
    }
}
