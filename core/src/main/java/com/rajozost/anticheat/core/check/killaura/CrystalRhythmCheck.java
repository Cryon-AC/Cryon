package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

/**
 * KillAuraI on end crystals (1.9+ clients): the last {@link #STREAK} crystals the player broke were all hit the same
 * number of client ticks after each one appeared, and no click came too early. A crystal aura attacks when the spawn
 * arrives, or a fixed delay later.
 *
 * <p>The tick a crystal can first be clicked in is exact: packets are processed between ticks and answered there, so
 * it is the first tick whose answers include a transaction written after the spawn, if no earlier tick had answered the
 * one written before it. A crystal whose first tick is not certain (the answers fell in different ticks, a tick without a
 * flying packet in between) is left out.
 *
 * <p>A hand has two ways to break a crystal. It waits for it: reaction times spread over several ticks. Or it clicks in
 * the rhythm of its own placing: both clicks are cut to ticks, so two clicks a multiple of 50 ms apart, off by 8 ms
 * (one standard deviation, the steadiest hands), are the same number of ticks apart 0.87 of the time (one minus the mean
 * error over 50 ms), at any other rhythm less. The rest comes late, or early: a click on nothing or on the block below.
 * Either ends the streak, so {@value #STREAK} in a row come once in 4,000 runs of such a hand, and {@value #FAIL_EVERY}
 * more are needed for each further failure (three confirm). Simulated: 20,000 crystals at 29 rhythms, the longest run 37
 * ({@code CrystalRhythmTest}).
 *
 * <p>O(delay) per crystal, at most {@link #RING}; no allocation unless it reports.
 */
final class CrystalRhythmCheck {

    /** Crystals in a row hit after the same number of ticks. */
    static final int STREAK = 60;
    /** Further crystals between two failures. */
    static final int FAIL_EVERY = 10;
    /** A click on nothing or on a block at most this many ticks before a crystal's hit was meant for it. */
    static final int EARLY_TICKS = 5;
    /** Ticks a crystal's age is followed; an older one was waiting there. */
    static final int RING = 32;
    private static final int SEEN = 16;

    /** The last transaction answered at the end of each of the last {@link #RING} ticks. */
    private final long[] answered = new long[RING];
    /** The span that ended with that tick was certainly one tick. */
    private final boolean[] single = new boolean[RING];
    private long tick;
    private long firstTick = 1L;
    private long lastEarlyClick = Long.MIN_VALUE / 2;
    /** The last crystals hit: the hits after the first come before their explosion is back. */
    private final int[] seen = new int[SEEN];
    private int seenNext;
    private int delay = -1;
    private int streak;
    private long judged;

    CrystalRhythmCheck() {
        java.util.Arrays.fill(seen, -1);
    }

    /** {@code targets[0..attacks)}: the entity ids attacked in this tick, {@code oneTick}: its span is one tick. */
    void onTick(PlayerContext player, CheckSettings s, int[] targets, int attacks, boolean oneTick, boolean unknown,
                SubCheck check, ViolationSink sink) {
        long now = ++tick;
        int slot = (int) (now & (RING - 1));
        long acked = player.latency().ackedSequence();
        answered[slot] = acked;
        single[slot] = oneTick;
        if (player.clicks().clicksThisTick() > player.clicks().attacksThisTick()
                || player.digs().ticksSinceDig() == 0) {
            lastEarlyClick = now;
        }
        if (unknown) {
            firstTick = now + 1L;
            return;
        }
        for (int i = 0; i < attacks; i++) {
            TrackedPlayer crystal = player.mobs().get(targets[i]);
            if (crystal != null && crystal.mobType() == MobSizes.ENDER_CRYSTAL && first(targets[i])) {
                hit(player, s, crystal.spawnSequence(), acked, check, sink);
            }
        }
    }

    private boolean first(int id) {
        for (int i = 0; i < SEEN; i++) {
            if (seen[i] == id) {
                return false;
            }
        }
        seen[seenNext] = id;
        seenNext = (seenNext + 1) % SEEN;
        return true;
    }

    private void hit(PlayerContext player, CheckSettings s, long spawnSeq, long acked, SubCheck check,
                     ViolationSink sink) {
        long now = tick;
        if (now - lastEarlyClick <= EARLY_TICKS) {
            end(s, check);
            return;
        }
        if (acked <= spawnSeq) {
            return;
        }
        long oldest = Math.max(firstTick, now - RING + 1L);
        long shown = now;
        boolean exact = single[(int) (shown & (RING - 1))];
        while (shown > oldest && answered[(int) ((shown - 1L) & (RING - 1))] > spawnSeq) {
            shown--;
            exact &= single[(int) (shown & (RING - 1))];
        }
        if (shown == oldest) {
            // It stood there for longer than the ring, or since before the first tick.
            end(s, check);
            return;
        }
        if (!exact || answered[(int) ((shown - 1L) & (RING - 1))] == spawnSeq) {
            return;
        }
        judged++;
        int after = (int) (now - shown);
        if (after != delay) {
            end(s, check);
            delay = after;
        }
        streak++;
        if (s.enabled && streak >= STREAK && (streak - STREAK) % FAIL_EVERY == 0) {
            check.fail(player, s, sink, 1.0D, String.format("hit %d end crystals in a row exactly %d tick%s after each"
                    + " appeared, without one click too early", streak, delay, delay == 1 ? "" : "s"));
        }
    }

    private void end(CheckSettings s, SubCheck check) {
        if (streak > 0 && s.enabled) {
            check.pass(s);
        }
        streak = 0;
        delay = -1;
    }

    /** Crystals whose first tick was certain. */
    long judged() {
        return judged;
    }

    int streak() {
        return streak;
    }
}
