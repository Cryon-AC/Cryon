package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.TICK_NANOS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.latency.SocketAcks;
import com.rajozost.anticheat.core.util.RecentTimes;
import com.rajozost.anticheat.core.util.Stamps;

/**
 * BlinkG (Blink In): the client's machine has the oldest unanswered own transaction, because its kernel acknowledged it
 * ({@link SocketAcks}), and since then the game has run more ticks than one frame can without answering it. The game
 * handles what it received at the start of every frame. A network that holds the server's packets holds them before the
 * client's machine, which then acknowledges nothing.
 *
 * <p>A tick the server reads now may have been sent before the transaction came: a bare acknowledgement can overtake what
 * waits in the client's uplink. {@link #late} is the most the newest tick can have waited there, and that time does not
 * count. Needs a direct connection: a relay acknowledges for the client.
 *
 * <p>Time without a tick does not count either, but the ticks themselves do, also those that come at once: the client's
 * packets keep their order, so those written before it had the transaction are at most the ones that were due by then
 * ({@link #ticksWithout}), and one frame runs the rest. No allocation.
 */
final class UnreadPackets {

    /** Ten ticks, the most one frame runs ({@code net.minecraft.util.Timer}); the answer is this late as well. */
    static final int MIN_HELD_MS = 500;
    /** Above this floor the uplink has a queue that never empties, and nobody knows how long: not judged. */
    static final int MAX_FLOOR_MS = 400;
    /** Of a longer silence only this much counts: behind a relay an outage of both ways ends with all its ticks at once. */
    private static final long SILENCE_NANOS = 250 * MS;
    /** The most ticks one frame runs, and the one a freeze broke off, which ends before the client reads anything. */
    private static final int FRAME_TICKS = 10 + 1;
    private static final long UNKNOWN = Long.MAX_VALUE / 4;
    /** Ticks remembered: a power of two, three seconds of them. */
    private static final int TICKS = 64;
    /** Two holds within 12 s confirm. */
    private static final double WEIGHT = 1.5D;

    private final SubCheck check;
    private final LagLine line;
    private final BlinkSeries series;
    /** The oldest unanswered transaction when the client's machine was first known to have it (or -1), and when. */
    private long received = -1L;
    private long receivedNanos;
    /** The last transaction it failed on. */
    private long flagged = -1L;
    /** The most the newest tick can have waited on its way. */
    private long late = UNKNOWN;
    /** The time since {@link #receivedNanos} that does not count because no tick came. */
    private long silent;
    /** The last ticks, and how late each can have been ({@link #late}). */
    private final RecentTimes ticks = new RecentTimes(TICKS);
    private final long[] lates = new long[TICKS];
    /** When it last failed. */
    private long failed = Stamps.NEVER;

    UnreadPackets(SubCheck check, LagLine line, BlinkSeries series) {
        this.check = check;
        this.line = line;
        this.series = series;
    }

    /** {@code nanos}: when the sample of the player's socket reached this thread. */
    void onSample(PlayerContext player, long nanos) {
        SocketAcks socket = player.socket();
        LatencyTracker latency = player.latency();
        long oldest = latency.oldestPendingSequence();
        if (oldest < 0 || oldest == received || !socket.direct() || socket.receivedNanos(oldest) == Stamps.NEVER) {
            return;
        }
        long floor = latency.floorNanos(nanos);
        if (socket.direct() && floor >= 0 && floor <= MAX_FLOOR_MS * MS
                || socket.allAcknowledged() && LagLine.judged(floor)) {
            received = oldest;
            receivedNanos = nanos;
            silent = 0L;
        }
    }

    /** A flying packet, before {@link LagLine#onTick}. */
    void onTick(PlayerContext player, long nanos, long floor) {
        LatencyTracker latency = player.latency();
        // At most a tick less late than the one before it for every tick's time it came sooner, and it was sent after
        // the last answer: no later than that transaction's round trip and the time since allow. An upload may have filled
        // the line since the login, so the fastest answer of the whole connection counts.
        long since = line.lastFlying < 0 ? 0L : nanos - line.lastFlying;
        long fastest = Math.min(floor, player.socket().fastestNanos());
        late = floor < 0 ? UNKNOWN
                : Math.max(0L, Math.min(late + since - TICK_NANOS, nanos - latency.answeredNanos(nanos) - fastest));
        lates[ticks.add(nanos)] = late;
        long margin = Math.round(check.settings().margin * MS);
        long oldest = latency.oldestPendingSequence();
        if (oldest < 0 || oldest == flagged || floor < 0) {
            return;
        }
        if (oldest == received) {
            silent += Math.max(0L, since - SILENCE_NANOS);
            long held = nanos - receivedNanos - Math.max(late, silent);
            if (held > MIN_HELD_MS * MS + margin) {
                fail(player, nanos, floor, receivedNanos);
                return;
            }
        }
        long had = floor <= MAX_FLOOR_MS * MS && player.socket().direct()
                ? player.socket().receivedNanos(oldest) : Stamps.NEVER;
        if (had != Stamps.NEVER && (failed == Stamps.NEVER || had - failed > 0)
                && ticksWithout(had) > FRAME_TICKS + chunkTicks(player, oldest) + margin / TICK_NANOS) {
            fail(player, nanos, floor, had);
        }
    }

    /**
     * How many of the ticks read since the client's machine had a transaction, at {@code had}, the client must have run
     * after it: all but those that were due between the last tick before that, as late as it can have been, and then.
     */
    private long ticksWithout(long had) {
        for (int k = 1; k <= ticks.size(); k++) {
            long read = ticks.get(k);
            if (read - had <= 0) {
                return k - 1 - (had - read + lates[ticks.slot(k)]) / TICK_NANOS - 1;
            }
        }
        return 0L;
    }

    /** Every tick of chunks from the second before may keep the client's network thread busy for as long. */
    private static int chunkTicks(PlayerContext player, long oldest) {
        return oldest - player.lastChunkSeq() > PlayerContext.CHUNK_PAUSE ? 0 : player.chunkTicks();
    }

    private void fail(PlayerContext player, long nanos, long floor, long had) {
        LatencyTracker latency = player.latency();
        flagged = latency.oldestPendingSequence();
        failed = nanos;
        long age = latency.oldestPendingAgeNanos(nanos);
        series.fail(player, check, WEIGHT, age, String.format(
                "a transaction unanswered for %.0fms (floor %.0fms) although the client's machine had acknowledged"
                        + " it %.0fms earlier, while its ticks kept coming", age / 1e6, floor / 1e6, (nanos - had) / 1e6));
    }

    /** True while the transaction the check failed on is still unanswered. */
    boolean holding(PlayerContext player) {
        long oldest = player.latency().oldestPendingSequence();
        return oldest >= 0 && oldest == flagged;
    }
}
