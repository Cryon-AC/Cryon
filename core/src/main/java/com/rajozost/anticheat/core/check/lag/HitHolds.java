package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.SMOOTH_GAP_MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.TICK_NANOS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;

import java.util.Arrays;

/** BacktrackC: short inbound holds from one hit to the next. */
final class HitHolds {

    /**
     * BacktrackC: a hit-triggered hold. A Backtrack that only holds for a short delay right after its own hit (target
     * in range) shows as one batch of transactions answered {@value #FLUSH_EXCESS_MS}+ ms above the floor that was
     * sent at most {@value #FLUSH_AFTER_ATTACK_MS} ms after an attack, whose first answer arrives at most
     * {@value #FLUSH_RELEASE_MS} ms after a tick with an attack (the cheat flushes when it hits again), with ticks
     * smooth. A bad connection spikes at random: its holds rarely start after a hit and end on one.
     */
    static final int FLUSH_EXCESS_MS = 40;
    static final int FLUSH_AFTER_ATTACK_MS = 100;
    static final int FLUSH_RELEASE_MS = 10;
    /** The hold must exceed the longest tick gap since the batch was sent, minus one tick, by this much (hitches). */
    static final int FLUSH_SMOOTH_MS = 20;
    /** Answers to transactions sent this close together are one batch (the server writes them in the same tick). */
    static final long FLUSH_BATCH_NANOS = 10_000_000L;
    /**
     * BacktrackC fails at the {@value #FLUSH_HOLDS}th hit-triggered hold within {@value #FLUSH_WINDOW_SECONDS} s ...
     */
    static final int FLUSH_HOLDS = 3;
    static final int FLUSH_WINDOW_SECONDS = 30;
    /**
     * ... when they are at least this share of all held batches in that time (a bad connection holds many at random).
     */
    static final double FLUSH_SHARE = 0.25D;
    private static final double FLUSH_WEIGHT = 1.5D;
    private static final int FLUSH_CAPACITY = 16;

    private final LagRule rule;
    private final LagLine line;
    private final HeldHits heldHits;
    private boolean tickAttacked;
    /** When the batch being read was sent. */
    private long batch = Long.MIN_VALUE;
    // Hit-triggered holds, and held batches per second.
    private final long[] times = new long[FLUSH_CAPACITY];
    private int next;
    private int count;
    private final int[] heldPerSecond = new int[FLUSH_WINDOW_SECONDS];
    private final long[] heldSecond = new long[FLUSH_WINDOW_SECONDS];

    HitHolds(LagRule rule, LagLine line, HeldHits heldHits) {
        this.rule = rule;
        this.line = line;
        this.heldHits = heldHits;
        Arrays.fill(heldSecond, Long.MIN_VALUE);
    }

    /** Before {@link LagLine#onTick}. */
    void onTick() {
        tickAttacked = line.lastFlying >= 0 && line.lastAttack != Long.MIN_VALUE
                && line.lastAttack - line.lastFlying > 0;
    }

    /**
     * Reads the first answer of each batch of transactions. A held batch that was sent right after an
     * attack and released right after the next attack tick, with smooth ticks, is a hit-triggered hold; the
     * {@value #FLUSH_HOLDS}th in {@value #FLUSH_WINDOW_SECONDS} s fails when they are {@value #FLUSH_SHARE} or more of
     * all held batches in that time. O(capacity), no allocation.
     */
    void onAnswer(PlayerContext player, long nanos, long rtt, long floor) {
        long sent = nanos - rtt;
        if (batch != Long.MIN_VALUE && Math.abs(sent - batch) <= FLUSH_BATCH_NANOS) {
            return;
        }
        batch = sent;
        CheckSettings s = rule.settings();
        long excess = rtt - floor;
        if (excess <= FLUSH_EXCESS_MS * MS + Math.round(s.margin * MS)) {
            return;
        }
        long second = Math.floorDiv(nanos, 1_000_000_000L);
        addHeldBatch(second);
        long attack = line.attackAtOrBefore(sent);
        if (attack == Long.MIN_VALUE || sent - attack > FLUSH_AFTER_ATTACK_MS * MS
                || !tickAttacked || nanos - line.lastFlying > FLUSH_RELEASE_MS * MS) {
            return;
        }
        long gap = line.maxGapSince(sent, nanos, player.skipsTicks());
        if (gap < 0 || gap > SMOOTH_GAP_MS * MS || excess <= gap - TICK_NANOS + FLUSH_SMOOTH_MS * MS) {
            return;
        }
        if (count > 0 && nanos - times[Math.floorMod(next - 1, FLUSH_CAPACITY)] < TICK_NANOS) {
            return; // another batch of the same flush
        }
        times[next] = nanos;
        next = (next + 1) % FLUSH_CAPACITY;
        count = Math.min(FLUSH_CAPACITY, count + 1);
        int recent = recentHolds(nanos);
        int held = heldBatches(second);
        rule.seen++;
        if (!s.enabled || recent < FLUSH_HOLDS || recent < FLUSH_SHARE * held) {
            return;
        }
        // Holds are short (the cheat's delay), so a flat weight: the second failure within ~25 s is confirmed.
        rule.fail(player, s, FLUSH_WEIGHT, excess / 1e6, String.format(
                "incoming packets held %.0fms above the %.0fms floor from %.0fms after a hit until the next hit;"
                        + " %d such holds in %ds, %d held batches in all", excess / 1e6, floor / 1e6,
                (sent - attack) / 1e6, recent, FLUSH_WINDOW_SECONDS, held) + heldHits.note());
    }

    private void addHeldBatch(long second) {
        int slot = (int) Math.floorMod(second, (long) FLUSH_WINDOW_SECONDS);
        if (heldSecond[slot] != second) {
            heldSecond[slot] = second;
            heldPerSecond[slot] = 0;
        }
        heldPerSecond[slot]++;
    }

    private int recentHolds(long nanos) {
        int recent = 0;
        for (int k = 0; k < count; k++) {
            if (nanos - times[k] <= FLUSH_WINDOW_SECONDS * 1_000_000_000L) {
                recent++;
            }
        }
        return recent;
    }

    private int heldBatches(long second) {
        int held = 0;
        for (int k = 0; k < FLUSH_WINDOW_SECONDS; k++) {
            if (heldSecond[k] != Long.MIN_VALUE && second - heldSecond[k] < FLUSH_WINDOW_SECONDS) {
                held += heldPerSecond[k];
            }
        }
        return held;
    }
}
