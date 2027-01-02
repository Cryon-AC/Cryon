package com.rajozost.anticheat.core.latency;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.util.MinWindow;
import com.rajozost.anticheat.core.util.RecentTimes;
import com.rajozost.anticheat.core.util.Stamps;

/**
 * Which own transactions the player's machine has received, and since when that is known: its TCP stack acknowledges a
 * segment as it arrives, whatever the game does with it ({@link ConnectionEvents#socketSample}). A line that holds packets
 * holds them before that, so an answer that comes long after the acknowledgement was held behind it: in the game, or on
 * the way back, where TCP keeps every later packet behind it too.
 *
 * <p>A tick tells the two apart ({@link #unreadNanos}): a client handles everything it has received at the start of each
 * frame, before the frame's ticks. If it ran a tick that was due ({@link TickDue}) well after its machine had the
 * transaction and answers only then, the client itself held it back. No line can do that, a lost packet or a full queue
 * delay the acknowledgement or the tick's arrival, not when the tick was due.
 *
 * <p>All of it is about the machine at the other end of the connection. That is not the player's behind a gaming
 * accelerator, some mobile networks or any other machine on the way that ends TCP ({@link #relayed}): it acknowledges for
 * the player, and the kernel sees nothing of what is lost or waits behind it.
 *
 * <p>Knows nothing without samples (older traces, not Linux, a proxy in front): every question is then answered with
 * "not known". One per connection, on its network thread. No allocation.
 */
public final class SocketAcks {

    /** Samples remembered: a power of two, over half a second of the densest sampling. */
    private static final int REMEMBERED = 32;
    /** Own transactions on their way at a time: a power of two, over 6 s of the most that are written. */
    private static final int PENDING = 256;
    /** The longest the server's kernel waits before it acknowledges on its own (Linux). */
    private static final long DELAYED_ACK_NANOS = 40_000_000L;
    /** The game's fastest answer may be this far above an acknowledgement that a sample happened to see at once. */
    private static final long AT_ONCE_NANOS = 2_000_000L;
    /** Samples of a loaded server may come this far apart while an answer is late. */
    private static final long SPARSE_NANOS = 50_000_000L;
    private static final long RECENT_NANOS = 10_000_000_000L;
    /** Until the samples of a new connection have shown how soon its other end acknowledges. */
    private static final long NEW_NANOS = 5_000_000_000L;

    /** When the samples that proved more than the one before were read, ... */
    private final RecentTimes reads = new RecentTimes(REMEMBERED);
    /** ... the last transaction each covers and until when all was acknowledged, and when the sample before it was read. */
    private final long[] sequences = new long[REMEMBERED];
    private final long[] written = new long[REMEMBERED];
    private final long[] before = new long[REMEMBERED];
    /** When the last sample was read that tells what is acknowledged. */
    private long told = Stamps.NEVER;
    private long received;
    private long receivedWritten = Stamps.NEVER;
    private int peer = ConnectionEvents.PEER_UNKNOWN;
    private long readNanos = Stamps.NEVER;
    private long inOrderSince = Long.MAX_VALUE;
    private long rttNanos = -1L;
    private boolean allAcknowledged;
    /** When a sample last showed nothing unacknowledged, or could not tell. */
    private long emptied = Stamps.NEVER;
    /** The last bound that was read. */
    private long roundTrip = -1L;
    /**
     * The least of the kernel's bounds, how soon a transaction was seen acknowledged, and the game's fastest answer. All of
     * the whole connection: its other end never becomes another machine, and holding packets back lowers none of them.
     */
    private long leastBound = Long.MAX_VALUE;
    private long soonest = Long.MAX_VALUE;
    private long game = Long.MAX_VALUE;
    /** The least of the kernel's bounds of the last seconds: a line that stands still raises them for a moment. */
    private final MinWindow recentRtt = new MinWindow(RECENT_NANOS);
    private long firstRead = Stamps.NEVER;
    private final TickDue ticks = new TickDue();
    /** Per sequence (modulo {@link #PENDING}): itself if it waited in the server's own socket. */
    private final long[] waited = new long[PENDING];
    private boolean legacy;

    /** See {@link ConnectionEvents#socketSample}. */
    public void onSample(LatencyTracker latency, long readNanos, int peer, long writtenNanos, long inOrderSince,
                         int rttMicros, int queuedBytes) {
        this.peer = peer;
        this.readNanos = readNanos;
        if (firstRead == Stamps.NEVER) {
            firstRead = readNanos;
        }
        this.inOrderSince = inOrderSince;
        rttNanos = rttMicros < 0 ? -1L : rttMicros * 1_000L;
        allAcknowledged = queuedBytes == 0;
        if (queuedBytes <= 0) {
            emptied = readNanos;
        }
        if (rttMicros >= 0) {
            roundTrip = rttNanos;
            leastBound = Math.min(leastBound, rttNanos);
            recentRtt.add(readNanos, rttNanos);
        }
        long floor = latency.floorNanos(readNanos);
        if (floor >= 0L) {
            game = Math.min(game, floor);
        }
        if (peer != ConnectionEvents.PEER_PLAYER || writtenNanos == Stamps.NEVER) {
            return;
        }
        soonest = Math.min(soonest, readNanos - writtenNanos);
        long covered = latency.sequenceSentBy(writtenNanos);
        if (covered > received && covered > latency.ackedSequence()) {
            received = covered;
            receivedWritten = writtenNanos;
            int slot = reads.add(readNanos);
            sequences[slot] = covered;
            written[slot] = writtenNanos;
            before[slot] = told;
        }
        told = readNanos;
    }

    /**
     * An answer that the client's network thread gives at once arrived: to a keep-alive, or before the client had a world
     * (the ping at login, the server list's). A client that holds its answers in the world held none of the latter.
     */
    public void onNetworkAnswer(long roundTrip) {
        game = Math.min(game, roundTrip);
    }

    /**
     * True if the machine that acknowledges is nearer than the game, so it is another one: a machine answers what it has
     * received no faster than it acknowledges it. False while either round trip is not known.
     */
    public boolean relayed() {
        return behindNanos() > 0L;
    }

    /** The game's fastest answer since the login, or MAX_VALUE. */
    public long fastestNanos() {
        return game;
    }

    /** The machine that acknowledges was shown to be the player's: the game once answered as soon as the kernel. */
    public boolean direct() {
        return !relayed() && kernel() != Long.MAX_VALUE && game != Long.MAX_VALUE && readNanos - firstRead >= NEW_NANOS;
    }

    /** No less than the kernel's fastest round trip, or MAX_VALUE. A 1.7 client's answers wait in its socket: never at once. */
    private long kernel() {
        return legacy || soonest == Long.MAX_VALUE ? leastBound : Math.min(leastBound, soonest + AT_ONCE_NANOS);
    }

    /**
     * The earliest time at which the player's machine is known to have received own transaction {@code sequence}, or
     * {@link Stamps#NEVER}. It had it earlier, by the acknowledgement's way back and up to one sample. O(samples since).
     */
    public long receivedNanos(long sequence) {
        long at = Stamps.NEVER;
        for (int k = 1; k <= reads.size() && sequences[reads.slot(k)] >= sequence; k++) {
            at = reads.get(k);
        }
        return at;
    }

    /**
     * The newest own transaction whose acknowledgement may have come before {@code nanos}: a later one had not come when a
     * sample was read at that time, after it or up to {@link #SPARSE_NANOS} before it. {@link Long#MAX_VALUE} if none was.
     * An acknowledgement waits in a full upload as the client's packets do, and there is none for what was lost on the way
     * down. O(samples since).
     */
    public long acknowledgedBy(long nanos) {
        if (!ofPlayer() || told == Stamps.NEVER || told - nanos < -SPARSE_NANOS) {
            return Long.MAX_VALUE;
        }
        long newest = received;
        for (int k = 1; k <= reads.size(); k++) {
            int slot = reads.slot(k);
            newest = sequences[slot];
            if (before[slot] == Stamps.NEVER || before[slot] - nanos < 0L) {
                break;
            }
        }
        return newest;
    }

    /**
     * True if a sample read after {@code until} still showed nothing acknowledged that the server wrote after {@code since},
     * though something was on its way: the line was dead. No client does that, its kernel acknowledges what the game holds.
     */
    public boolean silent(long since, long until) {
        if (!ofPlayer() || told == Stamps.NEVER || emptied != Stamps.NEVER && emptied - since >= 0L) {
            return false;
        }
        long unproven = told;
        int k = 1;
        for (; k <= reads.size() && written[reads.slot(k)] - since >= 0L; k++) {
            unproven = before[reads.slot(k)];
        }
        return k <= REMEMBERED && unproven != Stamps.NEVER && unproven - until >= 0L;
    }

    /** When the newest own transaction was written that the player's machine is known to have, or {@link Stamps#NEVER}. */
    public long newestReceived() {
        return receivedWritten;
    }

    /** Own transaction {@code sequence} waits in the server's own socket, longer than the one before it. */
    public void onWaits(long sequence) {
        waited[(int) (sequence & PENDING - 1)] = sequence;
    }

    /**
     * True if own transaction {@code sequence} left the server well after it was written, and after the one before it: the
     * server's kernel sends the rest of a tick only when the first of it is acknowledged.
     */
    public boolean waitedOnServer(long sequence) {
        return sequence > 0L && waited[(int) (sequence & PENDING - 1)] == sequence;
    }

    /** An answer to an own transaction arrived. */
    public void onAnswer(long nanos, long roundTrip) {
        ticks.onAnswer(nanos, roundTrip);
    }

    /** A tick's flying packet arrived: see {@link TickDue#onTick}. */
    public void onTick(long nanos, boolean next, boolean legacy) {
        this.legacy = legacy;
        ticks.onTick(nanos, next, legacy);
    }

    /**
     * For own transaction {@code sequence}, just answered: how long the player's machine had had it when the last tick
     * before the answer was due. Above {@link #marginNanos} the client ran that tick without it. {@link Stamps#NEVER} if
     * not known, or if the computer may have stood still until that tick ({@link TickDue#caughtUp}).
     */
    public long unreadNanos(long sequence) {
        long had = seesHolds() && !ticks.caughtUp() ? receivedNanos(sequence) : Stamps.NEVER;
        return had == Stamps.NEVER ? Stamps.NEVER : ticks.dueNanos() - had;
    }

    /**
     * How late the client's ticks come by its own clock at {@code nanos}, one after the other ({@link
     * TickDue#steadyLateNanos}), 0 if not known or not as late as a full upload keeps them waiting, as long as the
     * answers. Known without samples, but a client may leave out ticks to look late.
     */
    public long ticksLateNanos(long nanos) {
        return ticks.steadyLateNanos(nanos);
    }

    /** {@link TickDue#emptiedNanos}. */
    public long emptiedNanos() {
        return ticks.emptiedNanos();
    }

    /**
     * How far {@link #unreadNanos} may be too long, but for an overloaded computer ({@link TickDue#marginNanos}). A 1.7
     * client writes with TCP_NODELAY off (1.8.9 turns it on): its socket keeps a tick's packets until the ones before
     * them are acknowledged, a round trip and the server's delay.
     */
    public long marginNanos() {
        return ticks.marginNanos() + (legacy ? roundTrip + DELAYED_ACK_NANOS : 0L);
    }

    /** The way from the machine that acknowledges to the game, which {@link #unreadNanos} has too; 0 if they are one. */
    public long behindNanos() {
        return game == Long.MAX_VALUE ? 0L : Math.max(0L, game - kernel());
    }

    /** True while an answer that the client holds back would be seen. */
    public boolean seesHolds() {
        return ofPlayer() && ticks.dueNanos() != Stamps.NEVER && (!legacy || roundTrip >= 0L);
    }

    /**
     * True if the client's packets are known to have come in the order it wrote them from {@code from} to {@code to}: none
     * of them waited behind a lost one. False also when another connection of the server lost one meanwhile, or when no
     * sample was read since {@code to}.
     */
    public boolean inOrder(long from, long to) {
        return inOrderSince != Long.MAX_VALUE && inOrderSince - from <= 0L && readNanos - to >= 0L;
    }

    /** True if a segment of a client is known to have waited behind a lost one after {@code from} (see {@link #inOrder}). */
    public boolean lostSince(long from) {
        return ofPlayer() && inOrderSince != Long.MAX_VALUE && inOrderSince - from > 0L;
    }

    /** The samples are about the player's own machine. */
    public boolean ofPlayer() {
        return peer == ConnectionEvents.PEER_PLAYER;
    }

    /** When the last sample was read, nothing the server had written was left unacknowledged. */
    public boolean allAcknowledged() {
        return allAcknowledged;
    }

    /** When the last sample was read, or {@link Stamps#NEVER}. */
    public long readNanos() {
        return readNanos;
    }

    /** The upper bound of the kernel's round trip to the other end, or -1 if the last sample had none. */
    public long rttNanos() {
        return rttNanos;
    }

    /** The lowest upper bound of the kernel's round trip to the player's machine in the last 10 s, 0 if not known. */
    public long recentRttNanos(long nanos) {
        return ofPlayer() ? recentRtt.min(nanos) : 0L;
    }
}
