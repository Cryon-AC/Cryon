package com.rajozost.anticheat.core.check.knockbackdelay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.TickGaps;

/**
 * KnockbackDelayD: ticks slowed right after the knockback and caught up later, inside TimerA's balance. A tick's offset
 * is its arrival minus 50 ms times its number; a window's lateness is how far the {@value #TICKS} ticks after an answer
 * fall behind the last one before it, late beyond {@value #LATE_MS} ms. The reference is the same window after the
 * connection's other answers in the same fight, so frame drops in fights count on both sides. O(1) per packet, O(
 * {@value #TICKS}) per window, no allocation.
 *
 * <p>A client that skips idle ticks ({@link PlayerContext#skipsTicks}): a late tick may have followed skipped ones, so a
 * window counts only when each tick after its first is proven by its own move to come one tick after the one before, and
 * the lateness is measured from that first one.
 */
final class LateTicks {

    static final int TICKS = 10;
    static final long LATE_MS = 20L;
    /** A gap this long voids a window. */
    static final long GAP_MS = 500L;
    /** References start only this many ticks after a knockback at most: in the fight, at the fight's frame rate. */
    static final int COMBAT_TICKS = 60;
    /** Reference windows needed before a knockback is judged. */
    static final double MIN_REFERENCES = 100.0D;
    private static final long MS = 1_000_000L;
    private static final int RING = 32;
    private static final byte NONE = 0;
    private static final byte REFERENCE = 1;
    private static final byte KNOCKBACK = 2;

    private final KnockbackShare share;
    private long tick;
    // By tick modulo RING: its offset, whether it is proven to follow the one before by one tick, the window that began
    // with it, and the player's respawns then.
    private final long[] offsets = new long[RING];
    private final boolean[] proven = new boolean[RING];
    private final byte[] windows = new byte[RING];
    private final int[] respawns = new int[RING];
    private final TickGaps gaps = new TickGaps();
    private long gapAnswers = -1;
    private int gapRespawns;
    /** Last tick the player may have been dead at (the death screen stops or slows the ticks). */
    private long deadTick = -1;
    private long lastKnockback = -1;
    private long judged;

    LateTicks(KnockbackShare share) {
        this.share = share;
    }

    private static int slot(long tick) {
        return (int) (tick & RING - 1);
    }

    void onTick(PlayerContext player, long nanos) {
        tick++;
        offsets[slot(tick)] = nanos - tick * KnockbackDelayChecks.TICK_NANOS;
        proven[slot(tick)] = !player.skipsTicks() || movedOneTick(player);
        if (player.possiblyDead(player.latency().ackedSequence())) {
            deadTick = tick;
        }
        int due = slot(tick - TICKS);
        byte window = windows[due];
        windows[due] = NONE;
        // A death or respawn in the window stops the ticks for a reason of the server's.
        if (window != NONE && deadTick < tick - TICKS && respawns[due] == player.respawns()) {
            finish(player, tick - TICKS, window == KNOCKBACK, nanos);
        }
    }

    /** True if this tick's move alone proves that it came one tick after the last flying packet. */
    private boolean movedOneTick(PlayerContext player) {
        boolean reset = player.teleportAnswers() != gapAnswers || player.respawns() != gapRespawns;
        gapAnswers = player.teleportAnswers();
        gapRespawns = player.respawns();
        gaps.onTick(true, player.protocol(), player.self(), 0, reset);
        return player.spans().movedEveryTick() || gaps.exactFall() || gaps.adjacent();
    }

    /** An answer: a window starts at the last tick before it. */
    void onAnswer(PlayerContext player, boolean knockback) {
        if (tick == 0) {
            return;
        }
        int slot = slot(tick);
        if (knockback) {
            // References whose window would hold this knockback's ticks are void, and none start until it is over.
            for (long t = Math.max(0L, tick - TICKS); t <= tick; t++) {
                windows[slot(t)] = windows[slot(t)] == REFERENCE ? NONE : windows[slot(t)];
            }
            lastKnockback = tick;
        } else if (windows[slot] != NONE || lastKnockback < 0 || tick <= lastKnockback + TICKS
                || tick > lastKnockback + COMBAT_TICKS) {
            return;
        }
        windows[slot] = knockback ? KNOCKBACK : REFERENCE;
        respawns[slot] = player.respawns();
    }

    private void finish(PlayerContext player, long base, boolean knockback, long nanos) {
        long first = base;
        if (player.skipsTicks()) {
            first = base + 1;
            for (long t = first + 1; t <= tick; t++) {
                if (!proven[slot(t)]) {
                    return;
                }
            }
        }
        long origin = offsets[slot(first)];
        if (player.latency().serverPausedNanos(origin + base * KnockbackDelayChecks.TICK_NANOS, nanos) > 0L) {
            // The server stood still (GC, a slow tick): it read the ticks late, not the client.
            return;
        }
        long last = origin;
        long late = Long.MIN_VALUE;
        for (long t = first + 1; t <= tick; t++) {
            long offset = offsets[slot(t)];
            if (offset - last + KnockbackDelayChecks.TICK_NANOS > GAP_MS * MS) {
                return;
            }
            late = Math.max(late, offset - origin);
            last = offset;
        }
        boolean isLate = late > LATE_MS * MS;
        if (!knockback) {
            share.addReference(isLate);
        } else if (share.references() >= MIN_REFERENCES) {
            judged++;
            share.judge(player, isLate, late, "ticks %.0fms behind their schedule after the knockback", "this late");
        }
    }

    long judged() {
        return judged;
    }
}
