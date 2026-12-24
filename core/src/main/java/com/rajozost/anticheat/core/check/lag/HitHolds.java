package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.SECOND;
import static com.rajozost.anticheat.core.check.lag.LagLine.SMOOTH_GAP_MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.TICK_NANOS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.util.RecentTimes;
import com.rajozost.anticheat.core.util.Stamps;

import java.util.Arrays;

/**
 * BacktrackC: short inbound holds from one hit to the next. A Backtrack that only holds for a short delay right after its
 * own hit, and lets go when it hits again, shows as one batch of transactions written at most
 * {@value #FLUSH_AFTER_ATTACK_MS} ms after an attack and answered {@value #FLUSH_EXCESS_MS}+ ms above the floor, at most
 * {@value #FLUSH_RELEASE_MS} ms after a tick with an attack, with ticks smooth. A bad connection spikes at random: its
 * holds rarely start after a hit and end on one. The {@value #FLUSH_HOLDS}th in {@value #FLUSH_WINDOW_SECONDS} s fails
 * when they are {@value #FLUSH_SHARE} or more of all held batches in that time. O(capacity), no allocation.
 */
final class HitHolds {

    static final int FLUSH_EXCESS_MS = 40;
    static final int FLUSH_AFTER_ATTACK_MS = 100;
    static final int FLUSH_RELEASE_MS = 10;
    /** The hold must exceed the longest tick gap since the batch was sent, minus one tick, by this much (hitches). */
    static final int FLUSH_SMOOTH_MS = 20;
    /** Answers to transactions sent this close together are one batch (the server writes them in the same tick). */
    static final long FLUSH_BATCH_NANOS = 10_000_000L;
    static final int FLUSH_HOLDS = 3;
    static final int FLUSH_WINDOW_SECONDS = 30;
    static final double FLUSH_SHARE = 0.25D;
    private static final double FLUSH_WEIGHT = 1.5D;

    private final SubCheck check;
    private final LagLine line;
    private final HeldHits heldHits;
    private boolean tickAttacked;
    /** When the batch being read was sent. */
    private long batch = Stamps.NEVER;
    private final RecentTimes holds = new RecentTimes(16);
    /** Held batches of each of the last seconds. */
    private final int[] heldPerSecond = new int[FLUSH_WINDOW_SECONDS];
    private final long[] heldSecond = new long[FLUSH_WINDOW_SECONDS];

    HitHolds(SubCheck check, LagLine line, HeldHits heldHits) {
        this.check = check;
        this.line = line;
        this.heldHits = heldHits;
        Arrays.fill(heldSecond, Stamps.NEVER);
    }

    /** Before {@link LagLine#onTick}. */
    void onTick() {
        tickAttacked = line.lastFlying >= 0 && line.lastAttack != Stamps.NEVER && line.lastAttack - line.lastFlying > 0;
    }

    /** Reads the first answer of each batch of transactions. */
    void onAnswer(PlayerContext player, long nanos, long rtt, long floor) {
        long sent = nanos - rtt;
        if (batch != Stamps.NEVER && Math.abs(sent - batch) <= FLUSH_BATCH_NANOS) {
            return;
        }
        batch = sent;
        long excess = rtt - floor;
        if (excess <= FLUSH_EXCESS_MS * MS + Math.round(check.settings().margin * MS)) {
            return;
        }
        int held = addHeldBatch(Math.floorDiv(nanos, SECOND));
        long attack = line.attacks.atOrBefore(sent);
        if (attack == Stamps.NEVER || sent - attack > FLUSH_AFTER_ATTACK_MS * MS
                || !tickAttacked || nanos - line.lastFlying > FLUSH_RELEASE_MS * MS) {
            return;
        }
        long gap = line.maxGapSince(sent, nanos, player.skipsTicks());
        if (gap < 0 || gap > SMOOTH_GAP_MS * MS || excess <= gap - TICK_NANOS + FLUSH_SMOOTH_MS * MS
                || holds.size() > 0 && nanos - holds.get(1) < TICK_NANOS) {
            return; // the last: another batch of the same flush
        }
        holds.add(nanos);
        int recent = holds.within(nanos, FLUSH_WINDOW_SECONDS * SECOND);
        check.judged++;
        if (recent >= FLUSH_HOLDS && recent >= FLUSH_SHARE * held) {
            // Holds are short (the cheat's delay), so a flat weight: the second failure within ~25 s is confirmed.
            check.failWeighted(player, FLUSH_WEIGHT, excess / 1e6, String.format(
                    "incoming packets held %.0fms above the %.0fms floor from %.0fms after a hit until the next hit;"
                            + " %d such holds in %ds, %d held batches in all", excess / 1e6, floor / 1e6,
                    (sent - attack) / 1e6, recent, FLUSH_WINDOW_SECONDS, held) + heldHits.note());
        }
    }

    /** Returns how many the window has. */
    private int addHeldBatch(long second) {
        int slot = (int) Math.floorMod(second, (long) FLUSH_WINDOW_SECONDS);
        if (heldSecond[slot] != second) {
            heldSecond[slot] = second;
            heldPerSecond[slot] = 0;
        }
        heldPerSecond[slot]++;
        int held = 0;
        for (int k = 0; k < FLUSH_WINDOW_SECONDS; k++) {
            held += heldSecond[k] != Stamps.NEVER && second - heldSecond[k] < FLUSH_WINDOW_SECONDS ? heldPerSecond[k] : 0;
        }
        return held;
    }
}
