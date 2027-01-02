package com.rajozost.anticheat.core.check.knockbackdelay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.latency.TickRate;
import com.rajozost.anticheat.core.util.Chance;
import com.rajozost.anticheat.core.util.RecentFlags;
import com.rajozost.anticheat.core.version.TickGaps;

/**
 * KnockbackDelayD: ticks slowed right after the knockback and caught up later, inside TimerA's balance. A tick's offset
 * is its arrival minus 50 ms times its number; a window's lateness is how far the {@value #TICKS} ticks after an answer
 * fall behind the last one before it, late beyond {@value #LATE_MS} ms. The reference is the same window after the
 * connection's other answers in the same fight, so frame drops in fights count on both sides. O(1) per packet, O(
 * {@value #TICKS}) per window, no allocation.
 *
 * <p>A frame rate that drops for ten seconds of a combo is in none of those references. It makes the ticks right before a
 * knockback late as often as those right after it, a timer only the latter. So of the knockbacks with one of the two late
 * clearly more must have the later one ({@link Sides}).
 *
 * <p>A PC that freezes, or a line that stops, at any moment: a knockback often comes in the frozen frame, a reference
 * rarely begins in it, and a fight has only a few of them. So windows in which the client fell silent are counted apart
 * ({@link #stood}), by how long they are ({@link #span}), and with what so few freezes leave unknown. Under 10 fps every
 * frame is such a silence, so these too must come mostly after the knockbacks and not before them.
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
    /** So long without a tick or an answer: the client stood still, or its line did. A slow timer's goes on answering. */
    static final long SILENT_MS = 110L;
    /** References start only this many ticks after a knockback at most: in the fight, at the fight's frame rate. */
    static final int COMBAT_TICKS = 60;
    /** Reference windows needed before a knockback is judged. */
    static final double MIN_REFERENCES = 100.0D;
    /** The ticks before a knockback: at least so many, from this many after the one before it (a timer is slow until then). */
    static final int MIN_BEFORE = 5;
    static final int SLOWED = 6;
    /** log10 of how likely chance may be to put that many of the late ticks after the knockbacks and not before them. */
    static final double MOSTLY_AFTER = -3.0D;
    private static final long VOID = Long.MAX_VALUE;
    private static final long MS = 1_000_000L;
    private static final int RING = 32;
    private static final byte NONE = 0;
    private static final byte REFERENCE = 1;
    private static final byte KNOCKBACK = 2;

    private final KnockbackShare share;
    private final KnockbackShare stood;
    private long tick;
    // By tick modulo RING: its offset, whether it is proven to follow the one before by one tick, the window that began
    // with it, and the player's respawns then.
    private final long[] offsets = new long[RING];
    private final boolean[] proven = new boolean[RING];
    private final byte[] windows = new byte[RING];
    private final int[] respawns = new int[RING];
    /** An answer came between the tick and the next one. */
    private final boolean[] answered = new boolean[RING];
    /** Between the tick and the next one, neither a tick nor an answer came for {@value #SILENT_MS} ms. */
    private final boolean[] silent = new boolean[RING];
    private long lastPacket = -1;
    /**
     * Of a knockback after the tick: how many ticks before it were measured, how late they were ({@link #VOID}: not known),
     * and whether the client fell silent in them.
     */
    private final int[] beforeTicks = new int[RING];
    private final long[] beforeLate = new long[RING];
    private final boolean[] beforeSilent = new boolean[RING];
    private final Sides lateSides = new Sides();
    private final Sides silentSides = new Sides();
    private final TickGaps gaps = new TickGaps();
    private long gapAnswers = -1;
    private int gapRespawns;
    /** Last tick the player may have been dead at (the death screen stops or slows the ticks), or ran at another rate. */
    private long offTick = -1;
    private long lastKnockback = -1;
    private long judged;

    /** {@code stood}: the windows late because the client fell silent in them. */
    LateTicks(KnockbackShare share, KnockbackShare stood) {
        this.share = share;
        this.stood = stood;
    }

    private static int slot(long tick) {
        return (int) (tick & RING - 1);
    }

    void onTick(PlayerContext player, long nanos) {
        packet(nanos);
        tick++;
        silent[slot(tick)] = false;
        offsets[slot(tick)] = nanos - tick * KnockbackDelayChecks.TICK_NANOS;
        answered[slot(tick)] = false;
        proven[slot(tick)] = !player.skipsTicks() || movedOneTick(player);
        if (player.possiblyDead(player.latency().ackedSequence()) || !TickRate.normal(player.tickRate())) {
            offTick = tick;
        }
        int due = slot(tick - TICKS);
        byte window = windows[due];
        windows[due] = NONE;
        // A death, a respawn or /tick rate in the window stops or slows the ticks for a reason of the server's.
        if (window != NONE && offTick < tick - TICKS && respawns[due] == player.respawns()) {
            finish(player, tick - TICKS, window == KNOCKBACK, nanos);
        }
    }

    private void packet(long nanos) {
        silent[slot(tick)] |= lastPacket >= 0L && nanos - lastPacket > SILENT_MS * MS;
        lastPacket = nanos;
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
    void onAnswer(PlayerContext player, boolean knockback, long nanos) {
        packet(nanos);
        if (tick == 0) {
            return;
        }
        int slot = slot(tick);
        answered[slot] = true;
        if (knockback && windows[slot] != KNOCKBACK) {
            measureBefore(player);
        }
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

    /**
     * The ticks up to the knockback that comes now, from the last one before an answer as every window. Skipped ticks can
     * only make them look later, which speaks for the player.
     */
    private void measureBefore(PlayerContext player) {
        long from = Math.max(tick - TICKS, lastKnockback + SLOWED);
        while (tick - from >= MIN_BEFORE && !answered[slot(from)]) {
            from++;
        }
        boolean enough = lastKnockback >= 0L && tick - from >= MIN_BEFORE;
        beforeTicks[slot(tick)] = (int) (tick - from);
        beforeLate[slot(tick)] = enough ? lateness(player, from, tick, false) : VOID;
        beforeSilent[slot(tick)] = enough && silent(from, tick);
    }

    /**
     * How far the ticks after {@code base} up to {@code end} fell behind it, or {@link #VOID}: a gap too long, or
     * ({@code surely}) ticks that may have followed skipped ones.
     */
    private long lateness(PlayerContext player, long base, long end, boolean surely) {
        long first = player.skipsTicks() ? base + 1 : base;
        long origin = offsets[slot(first)];
        long last = origin;
        long late = Long.MIN_VALUE;
        for (long t = first + 1; t <= end; t++) {
            long offset = offsets[slot(t)];
            if (surely && !proven[slot(t)] || offset - last + KnockbackDelayChecks.TICK_NANOS > GAP_MS * MS) {
                return VOID;
            }
            late = Math.max(late, offset - origin);
            last = offset;
        }
        return late;
    }

    private void finish(PlayerContext player, long base, boolean knockback, long nanos) {
        long late = lateness(player, base, tick, true);
        // The server stood still (GC, a slow tick): it read the ticks late, not the client.
        if (late == VOID || player.latency().serverPausedNanos(arrival(base), nanos) > 0L) {
            return;
        }
        boolean isLate = late > LATE_MS * MS;
        boolean isSilent = silent(base, tick);
        if (!knockback) {
            stood.addReference(isLate && isSilent, span(player, base));
            if (!isSilent) {
                share.addReference(isLate);
            }
            return;
        }
        boolean judgeStood = stood.references() >= MIN_REFERENCES;
        boolean judgeLate = !isSilent && share.references() >= MIN_REFERENCES;
        compare(player, base, judgeStood, judgeLate);
        if (judgeStood) {
            stood.judge(player, isLate && isSilent, silentSides.mostlyAfter(), late,
                    "nothing came after the knockback, its ticks %.0fms behind", "like that");
        }
        if (judgeLate) {
            judged++;
            share.judge(player, isLate, lateSides.mostlyAfter(), late,
                    "ticks %.0fms behind their schedule after the knockback", "this late");
        }
    }

    /** True if the client fell silent between two ticks from {@code base} to {@code end}. */
    private boolean silent(long base, long end) {
        for (long t = base; t < end; t++) {
            if (silent[slot(t)]) {
                return true;
            }
        }
        return false;
    }

    /**
     * How many moments a reference stands for: the 50 ms steps between its first two ticks, one at least. A knockback comes
     * in a frozen frame as often as that is long, but only one tick begins a window there. Skipped ticks are no freeze.
     */
    private double span(PlayerContext player, long base) {
        double steps = (double) (arrival(base + 1) - arrival(base)) / KnockbackDelayChecks.TICK_NANOS;
        return player.skipsTicks() ? 1.0D : Math.max(1.0D, steps);
    }

    private long arrival(long tick) {
        return offsets[slot(tick)] + tick * KnockbackDelayChecks.TICK_NANOS;
    }

    /** As many ticks after the knockback as were measured before it. */
    private void compare(PlayerContext player, long base, boolean judgeStood, boolean judgeLate) {
        int slot = slot(base);
        long before = beforeLate[slot];
        if (before == VOID) {
            return;
        }
        long end = base + beforeTicks[slot];
        boolean wasLate = before > LATE_MS * MS;
        boolean isLate = lateness(player, base, end, true) > LATE_MS * MS;
        if (judgeStood) {
            silentSides.add(wasLate && beforeSilent[slot], isLate && silent(base, end));
        }
        if (judgeLate && !beforeSilent[slot]) {
            lateSides.add(wasLate, isLate);
        }
    }

    /** The last knockbacks with ticks on both sides of them: how many had it only before, and how many only after. */
    private static final class Sides {
        private final RecentFlags onlyBefore = new RecentFlags(KnockbackDelayChecks.LONG_WINDOW);
        private final RecentFlags onlyAfter = new RecentFlags(KnockbackDelayChecks.LONG_WINDOW);

        void add(boolean before, boolean after) {
            onlyBefore.add(before && !after);
            onlyAfter.add(after && !before);
        }

        /** True if chance, a coin each, puts that many after the knockbacks at most once in 10^-{@link #MOSTLY_AFTER}. */
        boolean mostlyAfter() {
            int after = onlyAfter.count();
            return Chance.log10Binomial(after + onlyBefore.count(), after, 0.5D) <= MOSTLY_AFTER;
        }
    }

    long judged() {
        return judged;
    }
}
