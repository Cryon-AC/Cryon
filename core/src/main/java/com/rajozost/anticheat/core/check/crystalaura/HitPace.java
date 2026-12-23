package com.rajozost.anticheat.core.check.crystalaura;

import com.rajozost.anticheat.core.version.TickGrid;

import java.util.Arrays;

/**
 * Does the player hit the next crystal exactly as many ticks after the last one, whenever there is one to hit?
 *
 * <p>Many modules have a pace of their own on top of what they see: at least so many ticks from one hit to the next. When
 * the next crystal is there by then and under the crosshair, the hit comes in exactly that tick. A pace a hand could have
 * too, but not to the tick: over {@value #SHORTEST} ticks and more (350 ms) a trained drummer is off by 12 ms (one
 * standard deviation), and hits are no beat. Hands that are off by 12 ms on a beat that never drifts meet the same tick at
 * most 0.89 of the time in {@code CrystalSimulation}, others less than 0.8. {@value #MODULE} against {@value #HAND}: a
 * module is known after about 150 hits that were due, and one in another tick takes 14 of them back.
 *
 * <p>Whether a tick is judged does not depend on what the player does in it: a crystal has to be under the crosshair, on
 * the looks before and after, and the client has to have had it for {@value #WAITED} ticks. (Who clicks all the time hits
 * it in the tick it comes, and with the use button held it comes at a steady pace.) A hit sooner than the pace always
 * counts against it.
 * O(crystals) in the one tick that is due, no allocation.
 */
final class HitPace {

    /** Ticks from hit to hit that are judged. Faster ones follow what the player sees ({@link SightTest}). */
    static final int SHORTEST = 7;
    private static final int LONGEST = 24;
    /** The crystal has to be there this many ticks before: who clicks all the time would have hit it by then. */
    private static final int WAITED = 2;
    private static final double HAND = 0.85D;
    private static final double MODULE = 0.98D;
    private static final double SAME = Math.log(MODULE / HAND);
    private static final double OTHER = Math.log((1D - MODULE) / (1D - HAND));
    private static final int CRYSTALS = 8;

    // Crystals the player has not hit yet: the block below (sent -1: free) and the transaction before their spawn.
    private final long[] key = new long[CRYSTALS];
    private final long[] sent = new long[CRYSTALS];
    private int next;

    /** The last hit, in the tick that is over now or before it; the crystal of the running tick's hit, seen for certain. */
    private long last;
    private long hitAt;
    private long hitKey;
    private long hitSent;
    private long closed;
    /** Ticks from one hit to the next that are being tested, and the last ones, 0: too few or too many. */
    private int pace;
    private int interval;
    private int met;
    private int judged;

    HitPace() {
        Arrays.fill(sent, -1L);
    }

    /** The server writes a crystal on {@code k}, after transaction {@code seq}. */
    void appeared(long k, long seq) {
        key[next] = k;
        sent[next] = seq;
        next = (next + 1) % CRYSTALS;
    }

    void gone(long k) {
        for (int i = 0; i < CRYSTALS; i++) {
            if (key[i] == k) {
                sent[i] = -1L;
            }
        }
    }

    /** The player hits the crystal on {@code k} in the open tick. */
    void hit(TickGrid grid, long k) {
        if (hitAt != grid.open()) {
            hitAt = grid.open();
            hitSent = Long.MAX_VALUE;
        }
        for (int i = 0; i < CRYSTALS; i++) {
            if (sent[i] >= 0L && key[i] == k) {
                hitSent = sent[i];
                hitKey = k;
            }
        }
        gone(k);
    }

    /** The tick {@code grid} just closed. Returns the logarithm it gave, 0 for none. */
    double tick(TickGrid grid, TickClicks.Look look) {
        long now = closed = grid.last();
        boolean hit = hitAt == now;
        int since = (int) Math.min(now - last, Integer.MAX_VALUE);
        double value = 0D;
        if (last != 0L && pace != 0 && (since == pace || hit && since < pace) && certain(grid, last, now)) {
            if (since < pace) {
                value = OTHER;
            } else if (hit && grid.answered(now - WAITED) > hitSent && look.surely(hitKey) || due(grid, now, look)) {
                value = hit ? SAME : OTHER;
            }
        }
        if (value != 0D) {
            judged++;
            met += value > 0D ? 1 : 0;
        }
        if (hit) {
            interval = last != 0L && since >= SHORTEST && since <= LONGEST ? since : 0;
            last = now;
            pace = pace == 0 ? interval : pace;
        }
        return value;
    }

    private boolean due(TickGrid grid, long now, TickClicks.Look look) {
        for (int i = 0; i < CRYSTALS; i++) {
            if (sent[i] >= 0L && grid.answered(now - WAITED) > sent[i] && look.surely(key[i])) {
                return true;
            }
        }
        return false;
    }

    private static boolean certain(TickGrid grid, long from, long to) {
        for (long t = from; t <= to; t++) {
            if (!grid.single(t)) {
                return false;
            }
        }
        return true;
    }

    /** Nothing speaks for this pace any more: from here on, the one just seen. */
    void restart() {
        pace = last == closed ? interval : 0;
        met = 0;
        judged = 0;
    }

    int pace() {
        return pace;
    }

    int met() {
        return met;
    }

    int judged() {
        return judged;
    }
}
