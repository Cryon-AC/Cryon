package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.BURST_NANOS;
import static com.rajozost.anticheat.core.check.lag.LagLine.TICK_NANOS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.util.Stamps;

/** The last long stall of a client's flying packets and the burst that ended it. One per player, reused. */
final class BlinkStall {

    /** The most ticks a frame runs. */
    private static final int FRAME_TICKS = 10;
    /** The line just before a silence. */
    private static final long BEFORE_NANOS = 500_000_000L;

    /** The last flying packet before the stall, and the first after it. */
    long start;
    long end;
    /** Flying packets of the burst. */
    int ticks;
    /** Answers in the burst to transactions sent during the stall. */
    int answers;
    /** Of them, those that sit where a client that handled the transaction on time puts them. */
    int onTime;
    long floor;
    boolean floorKnown;
    /** What a lost packet costs ({@link LagLine#resendMost}): the floor, or the player's part of it behind a proxy. */
    long resend;
    /** That is known and at most {@value LagLine#MAX_FLOOR_MS} ms. */
    boolean resendLow;
    /** When the last answered packet that proved the silence was sent (see BlinkB), or -1. */
    long proofSent;
    /**
     * It was answered before the burst (BlinkH): that says more than an acknowledgement, which may pass the client's
     * packets, and is BlinkB's.
     */
    boolean answered;
    /** The burst's ticks in runs without an answer between them: how many runs, the one being read, and the longest. */
    private int runs;
    private int run;
    private int longestRun;
    /** The first tick of the second run, how many came after that run, and whether they were more than due since. */
    private long caughtUp;
    private int later;
    private boolean tooMany;
    /** The last own transaction answered when the burst began, and at its last tick. */
    private long answeredBefore;
    private long answeredAtTick;
    /**
     * When the oldest transaction still owed an answer was sent, at the first tick after an answer in the burst; MAX_VALUE
     * if there was none.
     */
    private long owedSent;
    /** Since when the client's machine is known to have it, or {@link Stamps#NEVER}. */
    long owedReceived;
    /** The last transaction answered at that tick, and whether a tick after a later answer owed one as well. */
    private long owedAfter;
    private boolean owedAgain;
    /** How long the server itself stood still in the stall: the client's ticks waited unread on the server. */
    long paused;

    /** {@code provenAt}: when the first answer came that proved the silence, or -1. {@code line} has read {@code floor}. */
    void begin(LagLine line, LatencyTracker latency, long end, long floor, long proofSent, long provenAt) {
        this.start = line.lastFlying;
        this.end = end;
        this.floor = Math.max(0L, floor);
        this.floorKnown = floor >= 0;
        this.resend = Math.max(0L, line.resendMost);
        this.resendLow = line.judged();
        this.proofSent = proofSent;
        answered = provenAt >= 0 && end - provenAt > BURST_NANOS;
        answeredBefore = latency.ackedSequence();
        answeredAtTick = answeredBefore;
        runs = 1;
        run = 1;
        longestRun = 1;
        later = 0;
        tooMany = false;
        owedSent = Long.MAX_VALUE;
        owedReceived = Stamps.NEVER;
        owedAgain = false;
        ticks = 1;
        answers = 0;
        onTime = 0;
    }

    /** Another tick of the burst. */
    void tick(PlayerContext player, long nanos) {
        LatencyTracker latency = player.latency();
        ticks++;
        long acked = latency.ackedSequence();
        if (acked > answeredAtTick) {
            runs++;
            run = 0;
            caughtUp = runs == 2 ? nanos : caughtUp;
        }
        later += runs > 2 ? 1 : 0;
        tooMany |= later > RunningGame.SPARE_TICKS + (nanos - caughtUp) / TICK_NANOS;
        answeredAtTick = acked;
        longestRun = Math.max(longestRun, ++run);
        if (owedSent == Long.MAX_VALUE && acked > answeredBefore) {
            owedSent = nanos - latency.oldestPendingAgeNanos(nanos);
            owedReceived = oldestReceived(player);
            owedAfter = acked;
        } else if (owedReceived != Stamps.NEVER && !owedAgain && acked > owedAfter) {
            long received = oldestReceived(player);
            owedAgain = received != Stamps.NEVER && received - end < 0L;
        }
    }

    /** Since when the client's machine is known to have the oldest transaction it owes an answer to. */
    private static long oldestReceived(PlayerContext player) {
        LatencyTracker latency = player.latency();
        return latency.ackedSequence() < latency.sentSequence()
                ? player.socket().receivedNanos(latency.oldestPendingSequence()) : Stamps.NEVER;
    }

    /**
     * True if the client went on ticking in the burst, after its first answers, while it owed one to a transaction that it
     * had since the silence: a frame answers everything the client has before it ticks. Here by the proof.
     */
    boolean owed() {
        return owedSent < proofSent;
    }

    /**
     * The same by what the client's machine acknowledged. An acknowledgement may pass the client's own packets on a full
     * uplink, so only what was sent a round trip before the burst counts: as the fastest answers just before the silence
     * and since the burst took, or longer.
     *
     * <p>A computer that stops altogether (a garbage collection, too much to do) still acknowledges, and the first frame after
     * it may begin while the game's network thread has read only some of what came. The next frame owes nothing any more, so
     * one that ticks in between only once proves nothing.
     */
    boolean owedByMachine(LagLine line) {
        if (!owedAgain) {
            return false;
        }
        long roundTrip = Math.max(line.lowestRtt(start - BEFORE_NANOS, start), line.lowestRtt(end, Long.MAX_VALUE));
        return owedReceived != Stamps.NEVER && owedReceived < end - Math.max(floor, roundTrip);
    }

    /**
     * True if a game that stood still in the middle of a tick brings such a burst: the rest of that frame's ticks, the
     * answers to all that came meanwhile, and the ticks of the next frame. On a slow computer those take a tick's time or
     * more, and the frames after it bring what was due since.
     */
    boolean ofFreeze() {
        return !tooMany && longestRun <= FRAME_TICKS;
    }

    long length() {
        return end - start;
    }

    /** The part of the silence that can be the client's. */
    long own() {
        return length() - paused;
    }

    /** True if the burst brought at least this share of the ticks the stall lasted. */
    boolean brought(double share) {
        return ticks >= share * (length() / TICK_NANOS);
    }

    boolean handledOnTime() {
        return answers > 0 && onTime >= BlinkStalls.ON_TIME * answers;
    }

    String pausedNote() {
        return paused > 0 ? String.format(", server paused %.0fms of it", paused / 1e6) : "";
    }
}
