package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.latency.CalmJitter;
import com.rajozost.anticheat.core.latency.HoldRate;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.latency.ProxyLeg;
import com.rajozost.anticheat.core.latency.SocketAcks;
import com.rajozost.anticheat.core.latency.UplinkClock;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.util.Stamps;

/**
 * How far one client's transaction answers are behind its line, and what a client that answers within its window
 * ({@link FreshWindow}) would have shown: at each attack ({@link #date}) and at each tick ({@link #freshSeqAtTick}).
 */
final class HeldAnswers {

    private static final long TICK_NANOS = 50_000_000L;
    /** An upload that keeps no answer beyond the window for this long is over. */
    private static final long SAME_UPLOAD_NANOS = 1_000_000_000L;
    /** A client moves an entity to where it was told in three ticks. */
    private static final long SHOWN_NANOS = 3L * TICK_NANOS;

    private final LatencyTracker latency;
    private final ProxyLeg leg;
    private final SocketAcks socket;
    private final CalmJitter calmJitter = new CalmJitter();
    private final UplinkClock uplink;
    /** The attack that just arrived and the latest flying packet, dated by {@link #uplink}. */
    private long arrivalDated;
    private long tickDated;
    /** Ticks on which an answer began to be held beyond the window ({@code AttackResult.heldSerial}). */
    private long heldSerial;
    private boolean heldTick;
    /** Whether pauses come more often in fights than while calm ({@code AttackResult.heldOften}). */
    private final HoldRate holdRate = new HoldRate();
    private boolean pausedTick;
    /** The last tick on which a full upload, by the kernel's word too if it has one, kept an answer waiting that long. */
    private long uploadNanos = Stamps.NEVER;
    /** The kernel's word showed it. Else a client may hold all it sends, one pause after the other. */
    private boolean uploadShown;
    /** The last tick that came as late as an answer it kept waiting beyond the window. */
    private long asLateNanos = Stamps.NEVER;

    HeldAnswers(LatencyTracker latency, ProxyLeg leg, SocketAcks socket) {
        this.latency = latency;
        this.leg = leg;
        this.socket = socket;
        uplink = new UplinkClock(latency, socket);
    }

    /** An attack arrived. {@code everyTick}: a flying packet ends every tick; only such a client keeps the tick clock. */
    void onArrival(long nanos, boolean everyTick) {
        long dated = uplink.onPacketInTick(nanos);
        arrivalDated = everyTick ? dated : nanos;
        if (!everyTick) {
            onSkippingClient(nanos);
        }
    }

    /** An own transaction was answered with this round trip. {@code everyTick}: as in {@link #onArrival}. */
    void onAnswer(long rttNanos, long nanos, boolean everyTick) {
        if (!everyTick && calmJitter.calm(nanos)) {
            // Standing still it sends nothing else: a hold shows when its answers come.
            onWait(nanos, rttNanos, true);
        }
        calmJitter.onAnswer(rttNanos, nanos);
        date(rttNanos, nanos);
    }

    /** A keep-alive was answered with this round trip; -1: with an id that was not sent. */
    void onKeepAlive(long rttNanos, long nanos) {
        date(rttNanos < 0L ? 0L : rttNanos, nanos);
    }

    private void date(long rttNanos, long nanos) {
        long floor = latency.floorNanos(nanos);
        uplink.onAnswer(nanos, nanos - rttNanos, floor, leg.mostNanos(floor));
    }

    /** A flying packet ended a client tick. */
    void onTick(long nanos) {
        tickDated = uplink.onTick(nanos);
    }

    /** The client hit something it was sent: this second is a fighting one. */
    void onFight(long nanos) {
        calmJitter.onAttack(nanos);
    }

    private long window(long nanos, long floor) {
        return FreshWindow.nanos(latency, calmJitter, nanos, floor, leg.mostNanos(floor));
    }

    /** {@link CalmJitter#allowanceNanos}. */
    long calmAllowanceNanos(long nanos, long floor) {
        return calmJitter.allowanceNanos(nanos, floor);
    }

    long heldSerial() {
        return heldSerial;
    }

    boolean heldOften() {
        return holdRate.oftenerThanLine();
    }

    /**
     * The newest own transaction a client that answers within its window had answered by the tick whose flying packet
     * just arrived ({@link #onTick}): at least the acknowledged one.
     */
    long freshSeqAtTick(long nanos) {
        long acked = latency.ackedSequence();
        long fresh = acked;
        long floor = latency.floorNanos(nanos);
        boolean calm = calmJitter.calm(nanos);
        boolean paused = false;
        boolean sameUpload = false;
        // Most ticks end here: nothing has waited longer than the smallest window.
        if (floor >= 0 && latency.oldestPendingAgeNanos(nanos) > floor + FreshWindow.freshToleranceNanos) {
            long window = window(nanos, floor);
            long dated = dated(tickDated, nanos, floor, window);
            long due = latency.sequenceSentBy(dated - floor - window);
            fresh = Math.max(acked, reached(due, dated, window));
            // A bad line's window forgets its calm in a long fight and falls back to the unknown one: its calm pauses
            // count from there on, not only those beyond the window it had then.
            paused = due > acked || calm && window > FreshWindow.unknownWindowNanos
                    && latency.sequenceSentBy(dated - floor - FreshWindow.unknownWindowNanos) > acked;
            sameUpload = Stamps.within(uploadNanos, nanos, SAME_UPLOAD_NANOS)
                    && (uploadShown || !Stamps.within(socket.emptiedNanos(), nanos, nanos - uploadNanos));
            if (paused && ticksAsLate(nanos, latency.oldestPendingAgeNanos(dated) - floor, window)) {
                asLateNanos = nanos;
                // Bare acknowledgements that came in time tell of a hold, unless another machine sent them.
                long had = socket.acknowledgedBy(dated - FreshWindow.sinceAcknowledged(window));
                boolean shown = Math.min(due, had) <= acked;
                if (shown || had == Long.MAX_VALUE || socket.relayed()) {
                    uploadNanos = nanos;
                    uploadShown = shown;
                }
            }
        }
        onHold(nanos, calm, fresh > acked, paused, sameUpload);
        return fresh;
    }

    /**
     * A flying packet or an attack of a client that skips idle ticks. No clock tells how many ticks it ran, so nothing
     * is dated, but its holds are counted all the same.
     */
    void onSkippingClient(long nanos) {
        onWait(nanos, latency.oldestPendingAgeNanos(nanos), calmJitter.calm(nanos));
    }

    /** {@link #freshSeqAtTick} without the tick: an answer has waited {@code waited} so far. */
    private void onWait(long nanos, long waited, boolean calm) {
        long floor = latency.floorNanos(nanos);
        boolean held = false;
        boolean paused = false;
        if (floor >= 0 && waited > floor + FreshWindow.freshToleranceNanos) {
            long window = window(nanos, floor);
            held = waited >= floor + window;
            paused = held || calm && window > FreshWindow.unknownWindowNanos
                    && waited >= floor + FreshWindow.unknownWindowNanos;
        }
        onHold(nanos, calm, held, paused, false);
    }

    /**
     * {@code sameUpload}: the line is as full as a moment ago. Its answers cross the window again and again for seconds,
     * which is one pause of the line and not one after the other.
     */
    private void onHold(long nanos, boolean calm, boolean held, boolean paused, boolean sameUpload) {
        if (held && !heldTick) {
            heldSerial++;
        }
        holdRate.onTick(nanos, calm, paused && !pausedTick && !sameUpload);
        pausedTick = paused;
        heldTick = held;
    }

    /**
     * {@code due}, but no newer than what the client's machine had for {@code window} at {@code nanos}, as far as its
     * kernel's acknowledgements tell ({@link SocketAcks#acknowledgedBy}): what the line has not brought yet, or brought as
     * late as it takes the client's own packets back, the client did not hold. Not once the holds come more often in fights
     * than while calm ({@link HoldRate#doubtful}): a switch on the line does that, too.
     */
    private long reached(long due, long nanos, long window) {
        return holdRate.doubtful() ? due : acknowledged(due, nanos, window);
    }

    private long acknowledged(long due, long nanos, long window) {
        return Math.min(due, socket.acknowledgedBy(nanos - FreshWindow.sinceAcknowledged(window)));
    }

    /**
     * The client's ticks come as late as its answers, which are {@code behind}: its upload is full, or it leaves out ticks
     * to look like it.
     */
    private boolean uploadFull(long nanos, long behind, long window) {
        return ticksAsLate(nanos, behind, window) && !holdRate.doubtful();
    }

    private boolean ticksAsLate(long nanos, long behind, long window) {
        long late = socket.ticksLateNanos(nanos);
        // The last one was answered up to a tick ago, and a tick waits for its frame (14 a second: 70 ms) as well.
        return late > 0L && late >= behind - window && late <= behind + 3L * TICK_NANOS;
    }

    /**
     * When a packet of the uplink clock's date {@code dated} is judged: at its arrival when the client held an answer
     * beyond {@code window} even then, as nothing in the burst shows that it was sent early (a client that holds its
     * answers and leaves out ticks would earn the credit). An answer that its machine had nothing for was not held: the
     * line lost packets both ways.
     */
    private long dated(long dated, long arrival, long floor, long window) {
        if (dated >= arrival || latency.oldestPendingAgeNanos(dated) <= floor + window) {
            return dated;
        }
        return reached(latency.sequenceSentBy(dated - floor - window), dated, window) > latency.ackedSequence()
                ? arrival : dated;
    }

    /**
     * Records in {@code a} how far the client's view was held back when the attack arrived, dated by the uplink clock (a
     * hit that waited in an uplink stall was aimed with the view it had when sent), and where a client with the
     * connection's floor round trip would have shown {@code target} ({@code AttackResult.freshRayDistance}; null: not
     * tracked). Returns the date the attack is judged at.
     */
    long date(PendingAttack a, TrackedPlayer target) {
        a.unknownView();
        long floor = latency.floorNanos(a.nanos);
        a.floor = floor;
        if (floor < 0) {
            return a.nanos;
        }
        long window = window(a.nanos, floor);
        long dated = dated(Math.min(a.nanos, arrivalDated), a.nanos, floor, window);
        long behind = latency.oldestPendingAgeNanos(dated) - floor;
        a.held = Math.max(0L, behind - TICK_NANOS);
        a.uploadFull = uploadFull(a.nanos, behind, window);
        long cutoff = dated - floor - window;
        a.freshSeq = reached(latency.sequenceSentBy(cutoff), dated, window);
        if (target == null || target.degraded()) {
            return dated;
        }
        a.window = window;
        if (a.freshSeq <= a.acked) {
            // Answered just before it: the view it shows is the one of the ticks before, and so is the line.
            a.uploadFull |= asLateNanos != Stamps.NEVER && a.nanos - asLateNanos <= SHOWN_NANOS && !holdRate.doubtful();
        } else {
            long oldSeq = latency.sequenceSentBy(cutoff - FreshWindow.interpolationNanos);
            a.freshCount = target.freshView(a.freshSeq, oldSeq, oldSeq <= a.acked, a.fresh,
                    PendingAttack.MAX_FRESH_POINTS);
        }
        return dated;
    }
}
