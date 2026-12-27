package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.TICK_NANOS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.latency.SocketAcks;
import com.rajozost.anticheat.core.util.MinWindow;
import com.rajozost.anticheat.core.util.Stamps;

/**
 * BlinkG (Blink In): the client's machine has the oldest unanswered own transaction, because its kernel acknowledged it
 * ({@link SocketAcks}), and since then the game has run more ticks than one frame can without answering it. The game
 * handles what it received at the start of every frame. A network that holds the server's packets holds them before the
 * client's machine, which then acknowledges nothing.
 *
 * <p>A tick the server reads now may have been sent before the transaction came: a bare acknowledgement can overtake what
 * waits in the client's uplink. {@link #late} is the most the newest tick can have waited there, and that time does not
 * count. Needs a direct connection: a relay acknowledges for the client. O(1) per packet, no allocation.
 */
final class UnreadPackets {

    /** Ten ticks, the most one frame runs ({@code net.minecraft.util.Timer}); the answer is this late as well. */
    static final int MIN_HELD_MS = 500;
    /** Above this floor the uplink has a queue that never empties, and nobody knows how long: not judged. */
    static final int MAX_FLOOR_MS = 400;
    /** The game's fastest round trip is at most a frame at 50 fps above the kernel's, or a relay acknowledged. */
    static final int RELAY_MS = 20;
    /** Of a longer silence only this much counts: behind a relay an outage of both ways ends with all its ticks at once. */
    private static final long SILENCE_NANOS = 250 * MS;
    /** Both fastest round trips are from this long ({@link LatencyTracker#floorNanos}). */
    private static final long FLOOR_NANOS = 30 * LagLine.SECOND;
    /** Two holds within 12 s confirm. */
    private static final double WEIGHT = 1.5D;

    private final SubCheck check;
    private final LagLine line;
    private final BlinkSeries series;
    /** The kernel's round trips to the client's machine. */
    private final MinWindow kernel = new MinWindow(FLOOR_NANOS);
    /** The oldest unanswered transaction when the client's machine was first known to have it (or -1), and when. */
    private long received = -1L;
    private long receivedNanos;
    /** The last transaction it failed on. */
    private long flagged = -1L;
    private long late;
    /** The time since {@link #receivedNanos} that does not count because no tick came. */
    private long silent;

    UnreadPackets(SubCheck check, LagLine line, BlinkSeries series) {
        this.check = check;
        this.line = line;
        this.series = series;
    }

    /** {@code nanos}: when the sample of the player's socket reached this thread. */
    void onSample(PlayerContext player, long nanos) {
        SocketAcks socket = player.socket();
        long roundTrip = socket.rttNanos();
        if (roundTrip >= 0) {
            kernel.add(nanos, roundTrip);
        }
        LatencyTracker latency = player.latency();
        long oldest = latency.oldestPendingSequence();
        if (oldest < 0 || oldest == received || socket.receivedNanos(oldest) == Stamps.NEVER) {
            return;
        }
        long floor = latency.floorNanos(nanos);
        boolean near = roundTrip >= 0 && floor >= 0 && floor <= MAX_FLOOR_MS * MS
                && floor - kernel.min(nanos) <= RELAY_MS * MS;
        if (near || socket.allAcknowledged() && LagLine.judged(floor)) {
            received = oldest;
            receivedNanos = nanos;
            silent = 0L;
        }
    }

    /** A flying packet, before {@link LagLine#onTick}. */
    void onTick(PlayerContext player, long nanos, long floor) {
        LatencyTracker latency = player.latency();
        // At most a tick less late than the one before it for every tick's time it came sooner, and it was sent after
        // the last answer: no later than that transaction's round trip and the time since allow.
        long since = line.lastFlying < 0 ? 0L : nanos - line.lastFlying;
        late = Math.max(0L, Math.min(late + since - TICK_NANOS, nanos - latency.answeredNanos(nanos) - floor));
        if (received < 0 || received != latency.oldestPendingSequence() || floor < 0) {
            return;
        }
        silent += Math.max(0L, since - SILENCE_NANOS);
        long held = nanos - receivedNanos - Math.max(late, silent);
        long age = latency.oldestPendingAgeNanos(nanos);
        if (held > MIN_HELD_MS * MS + Math.round(check.settings().margin * MS) && received != flagged) {
            flagged = received;
            series.fail(player, check, WEIGHT, age, String.format(
                    "a transaction unanswered for %.0fms (floor %.0fms) although the client's machine had acknowledged"
                            + " it %.0fms earlier, while its ticks kept coming", age / 1e6, floor / 1e6,
                    (nanos - receivedNanos) / 1e6));
        }
    }

    /** True while the transaction the check failed on is still unanswered. */
    boolean holding(PlayerContext player) {
        long oldest = player.latency().oldestPendingSequence();
        return oldest >= 0 && oldest == flagged;
    }
}
