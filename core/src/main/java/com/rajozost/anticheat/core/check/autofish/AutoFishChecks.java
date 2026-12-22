package com.rajozost.anticheat.core.check.autofish;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * AutoFishA: the rod is reeled in within a tick of the client hearing the bite. See {@code docs/checks/autofish.md}.
 *
 * <p>A 1.8 bite ({@code EntityFishHook.onUpdate}) plays {@code random.splash} at the hook and then stays catchable
 * for 10-30 server ticks; the platform reports that splash for the player's own hook
 * ({@link ConnectionEvents#serverFishBite}). The client plays the sound when it handles the packet in a frame and
 * answers the transaction written after it in the same frame. Its mouse is read in {@code runTick}, which sends the
 * {@code C08} use packet before the tick's flying packet. So the client ticks counted from that answer to the
 * {@code C08} are the reaction: 0 when it reeled in the next tick it ran, 1 the tick after. A human reacts to a sound
 * in 150 ms or more (auditory reaction time, plus the sound output's latency); within 1 tick (at most 100 ms) is a
 * bot reading the sound packet or the hook's motion.
 *
 * <p>A reel-in fails when it came at most {@value #FAST_TICKS} tick after the answer and the tick that carried it
 * arrived at most {@value #FAST_MS} ms after the answer (a client that stalled right after the bite runs several
 * ticks at once). Each failure adds 1, a slower reel-in removes {@code decay} (1 by default), so the third fast one
 * in a row is confirmed. A reel-in before the answer (the player clicked before hearing it), a slot change, another
 * held item in use and a bite left alone for {@value #BITE_WINDOW_TICKS} ticks are not judged. O(1) per event, no
 * allocation unless it reports.
 *
 * <p>AutoFishB, the bait: the platform writes, only to this client, a bite no human can perceive at the settled hook:
 * {@code random.splash} at volume 0 (the 1.8.9 {@code SoundManager} skips a sound whose volume is zero) and a hook
 * velocity of (0, -1/8000, 0) (the smallest the {@code S12} encodes; a resting hook moves less than that is visible).
 * An AutoFish that keys on the splash packet or on the hook's motion reels in. A reel-in at most
 * {@value #BAIT_WINDOW_TICKS} client ticks after the client answered the transaction written after the bait fails
 * (+1); a bait left alone that long passes ({@code decay}). A real bite before the reel-in, a slot change, another
 * item in use and a reel-in before the bait was heard void the bait. Baits are only sent while no real bite is
 * pending ({@link #baitAllowed()}).
 *
 * <p>1.9+ clients (the bite, the hook and the use packet are the same to them) send no flying packet in an idle tick, and
 * a fishing player mostly stands still, so ticks cannot be counted: they are judged by time as the use packet arrives.
 * The reaction took at most the time from writing the bite to that arrival less the fastest recent round trip (each way
 * took at least its share of it), and it fails up to {@value #FAST_MS} ms; the windows above are their ticks' length.
 */
public final class AutoFishChecks implements PlayerContext.FishListener, PlayerContext.TransactionListener,
        PlayerContext.TickListener, PlayerContext.ItemUseListener, PlayerContext.FlagListener {

    /** Fastest reaction (client ticks after hearing the bite) that fails. */
    static final int FAST_TICKS = 1;
    /** And the tick with the reel-in arrived at most this long after the answer to the bite's transaction. */
    static final int FAST_MS = 110;
    /** A bite is catchable for at most 30 server ticks; later clicks are casts, not reactions. */
    static final int BITE_WINDOW_TICKS = 40;
    private static final long MS = 1_000_000L;
    private static final long TICK_NANOS = 50L * MS;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    /** AutoFishB: a reel-in this many client ticks after the bait was heard, at most, took the bait. */
    public static final int BAIT_WINDOW_TICKS = 10;

    private final SubCheck check = new SubCheck(CheckType.AUTOFISH_A);
    private final SubCheck baitCheck = new SubCheck(CheckType.AUTOFISH_B);

    /** Transaction written before the last bite the client has not answered past yet, or -1. */
    private long biteSeq = -1;
    /** Client ticks since the client handled the bite, or -1 when no bite is heard and waiting. */
    private int ticksSinceHeard = -1;
    private long heardNanos;
    /** Reaction of a reel-in in this tick, judged when the tick ends; -1 for none. */
    private int reelTicks = -1;
    /** 1.9+: when the bite was written. */
    private long biteNanos;
    /** 1.9+: when the bait was written and when its answer arrived. */
    private long baitNanos;
    private long baitHeardNanos;
    private long judged;

    /** Transaction written before the bait the client has not answered past yet, or -1. */
    private long baitSeq = -1;
    /** Client ticks since the client handled the bait, or -1. */
    private int baitTicks = -1;
    /** Reaction of a reel-in on the bait in this tick, judged when the tick ends; -1 for none. */
    private int baitReelTicks = -1;
    private long baits;
    private long baitsJudged;
    /** Who asked for the pending bait (a staff probe), told its result once; null for the check's own baits. */
    private IntConsumer baitReport;
    /** False for a pending test bait a human can perceive: reported only. */
    private boolean baitCounts = true;

    /** A forced bait's result when it was not taken: left alone for the whole window. */
    public static final int BAIT_LEFT_ALONE = -1;
    /** A forced bait's result when it said nothing (real bite, slot change, other item, reel-in before it arrived). */
    public static final int BAIT_VOIDED = -2;

    public AutoFishChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onFishBite(PlayerContext player, long nanos) {
        biteSeq = player.latency().sentSequence();
        biteNanos = nanos;
        ticksSinceHeard = -1;
        // A real bite: a reel-in may answer it, so the bait says nothing.
        endBait();
    }

    /**
     * AutoFishB: true when no real bite and no bait is pending, so a bait now cannot be confused with a bite. Call
     * on the player's event loop, right before writing the bait.
     */
    public boolean baitAllowed() {
        return biteSeq < 0 && ticksSinceHeard < 0 && baitSeq < 0 && baitTicks < 0 && baitReelTicks < 0;
    }

    /**
     * AutoFishB: the platform wrote the bait to this client (event loop), and writes a transaction right after it.
     */
    public void baitSent(PlayerContext player) {
        baitSent(player, null);
    }

    /**
     * As {@link #baitSent(PlayerContext)}, for a bait a staff member forced: {@code report} gets the result once, on
     * this event loop, whether or not AutoFishB is enabled: the reaction in client ticks (taken), {@link
     * #BAIT_LEFT_ALONE} or {@link #BAIT_VOIDED}.
     */
    public void baitSent(PlayerContext player, IntConsumer report) {
        baitSent(player, report, true);
    }

    /**
     * As above; {@code judged} false for a test bait a human can see or hear ({@code /ac probe} variants): its result
     * is only reported, never counted.
     */
    public void baitSent(PlayerContext player, IntConsumer report, boolean judged) {
        baitSeq = player.latency().sentSequence();
        baitTicks = -1;
        baitReport = report;
        baitCounts = judged;
        baits++;
    }

    /** Ends the pending bait; one not taken in this tick said nothing. */
    private void endBait() {
        if ((baitSeq >= 0 || baitTicks >= 0) && baitReelTicks < 0) {
            report(BAIT_VOIDED);
        }
        baitSeq = -1;
        baitTicks = -1;
    }

    private void report(int result) {
        IntConsumer r = baitReport;
        baitReport = null;
        if (r != null) {
            r.accept(result);
        }
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        if (biteSeq >= 0 && sequence > biteSeq) {
            biteSeq = -1;
            ticksSinceHeard = 0;
            heardNanos = nanos;
        }
        if (baitSeq >= 0 && sequence > baitSeq) {
            baitSeq = -1;
            baitTicks = 0;
            // That transaction was written right after the bait.
            baitNanos = nanos - rttNanos;
            baitHeardNanos = nanos;
        }
        if (Protocols.newerThan18(player.protocol())) {
            expire(player, nanos);
        }
    }

    /** 1.9+: the bite's and the bait's windows by time. */
    private void expire(PlayerContext player, long nanos) {
        if (ticksSinceHeard >= 0 && nanos - heardNanos > BITE_WINDOW_TICKS * TICK_NANOS) {
            ticksSinceHeard = -1;
        }
        if (baitTicks >= 0 && nanos - baitHeardNanos > BAIT_WINDOW_TICKS * TICK_NANOS) {
            baitTicks = -1;
            judgeBait(player, -1);
        }
    }

    /**
     * 1.9+: the longest the reaction can have taken to a packet written at {@code written} and heard before the answer
     * that arrived at {@code heard}, for a use packet that arrives at {@code nanos}; -1 without a round trip to measure by.
     */
    private static long longestReaction(PlayerContext player, long written, long heard, long nanos) {
        long fastest = player.latency().minRecentRttNanos();
        return fastest < 0 ? -1 : Math.max(nanos - written - fastest, nanos - heard);
    }

    @Override
    public void onTransactionAnomaly(PlayerContext player, int skipped, short actionId, long nanos) {
    }

    @Override
    public void onItemUse(PlayerContext player, int kind, long nanos) {
        if (!Protocols.newerThan18(player.protocol())) {
            onItemUse(player, kind);
            return;
        }
        expire(player, nanos);
        boolean rod = kind == ConnectionEvents.USE_NONE || kind == ConnectionEvents.USE_UNKNOWN;
        if (ticksSinceHeard >= 0 && rod) {
            long reaction = longestReaction(player, biteNanos, heardNanos, nanos);
            if (reaction >= 0) {
                judge(player, -1, reaction <= FAST_MS * MS, reaction);
            }
        }
        if (baitTicks >= 0 && rod) {
            long reaction = longestReaction(player, baitNanos, baitHeardNanos, nanos);
            if (reaction >= 0 && reaction <= BAIT_WINDOW_TICKS * TICK_NANOS) {
                baitTicks = -1;
                judgeBait(player, (int) (reaction / TICK_NANOS));
            }
        }
        biteSeq = -1;
        ticksSinceHeard = -1;
        endBait();
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        if (ticksSinceHeard >= 0 && (kind == ConnectionEvents.USE_NONE || kind == ConnectionEvents.USE_UNKNOWN)) {
            reelTicks = ticksSinceHeard;
        }
        if (baitTicks >= 0 && (kind == ConnectionEvents.USE_NONE || kind == ConnectionEvents.USE_UNKNOWN)) {
            baitReelTicks = baitTicks;
        }
        // Any use ends the bite: a rod reels in (or the click came before the bite was heard), another item is no rod.
        biteSeq = -1;
        ticksSinceHeard = -1;
        endBait();
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.HELD_ITEM) {
            // Another slot: the server kills the hook (EntityFishHook checks the angler's held rod every tick).
            biteSeq = -1;
            ticksSinceHeard = -1;
            reelTicks = -1;
            if (baitReelTicks >= 0) {
                baitReelTicks = -1;
                report(BAIT_VOIDED);
            }
            endBait();
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (Protocols.newerThan18(player.protocol())) {
            expire(player, nanos);
            return;
        }
        if (reelTicks >= 0) {
            long elapsed = nanos - heardNanos;
            judge(player, reelTicks, reelTicks <= FAST_TICKS && elapsed <= FAST_MS * MS, elapsed);
            reelTicks = -1;
        }
        if (ticksSinceHeard >= 0 && ++ticksSinceHeard > BITE_WINDOW_TICKS) {
            ticksSinceHeard = -1;
        }
        if (baitReelTicks >= 0) {
            judgeBait(player, baitReelTicks);
            baitReelTicks = -1;
        }
        if (baitTicks >= 0 && ++baitTicks > BAIT_WINDOW_TICKS) {
            baitTicks = -1;
            judgeBait(player, -1);
        }
    }

    /** {@code ticks}: the reel-in's reaction to the bait, or -1 when the bait was left alone. */
    private void judgeBait(PlayerContext player, int ticks) {
        report(ticks);
        CheckSettings s = config.get().get(CheckType.AUTOFISH_B);
        if (!s.enabled || !baitCounts) {
            return;
        }
        baitsJudged++;
        if (ticks >= 0) {
            baitCheck.fail(player, s, sink, 0.0D, String.format("reeled in %d tick%s after a silent bite only it"
                    + " was sent, %d of %d baits taken", ticks, ticks == 1 ? "" : "s", baitCheck.failures() + 1,
                    baitsJudged));
        } else {
            baitCheck.pass(s);
        }
    }

    /** {@code ticks}: the client ticks counted, or -1 for a client judged by time. */
    private void judge(PlayerContext player, int ticks, boolean fast, long elapsedNanos) {
        CheckSettings s = config.get().get(CheckType.AUTOFISH_A);
        if (!s.enabled) {
            return;
        }
        judged++;
        if (fast) {
            check.fail(player, s, sink, 0.0D, ticks < 0
                    ? String.format("reeled in at most %.0f ms after hearing the bite", elapsedNanos / 1e6)
                    : String.format("reeled in %d tick%s (%.0f ms) after hearing the bite", ticks,
                            ticks == 1 ? "" : "s", elapsedNanos / 1e6));
        } else {
            check.pass(s);
        }
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.AUTOFISH_A || type == CheckType.AUTOFISH_B;
    }

    /** AutoFishB: baits written to this client. */
    public long baits() {
        return baits;
    }

    /** AutoFishB: baits judged (taken or left alone; not voided). */
    public long baitsJudged() {
        return baitsJudged;
    }

    public long baitFailures() {
        return baitCheck.failures();
    }

    public int baitViolations() {
        return baitCheck.violations();
    }

    public double baitBuffer() {
        return baitCheck.buffer();
    }

    /** Reel-ins after a heard bite that were judged. */
    public long judged() {
        return judged;
    }

    public long failures() {
        return check.failures();
    }

    public int violations() {
        return check.violations();
    }

    public double buffer() {
        return check.buffer();
    }
}
