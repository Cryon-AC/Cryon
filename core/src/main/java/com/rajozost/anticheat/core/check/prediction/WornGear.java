package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.movement.OwnTraits;
import com.rajozost.anticheat.core.movement.Worn;

/**
 * What a modern client's player wears ({@link Worn}): the server's armor now. The client changes its own at once, and
 * gets a change of the server's with the packets of its tick, so what changed is not known for a while after either.
 * Main thread.
 */
final class WornGear {

    private int last;
    /** What changed in the last ticks, one bit each. */
    private int changed;
    /** The tick of the last change, and the transaction after which the client has it. */
    private long changedAt;
    private long changedSeq;

    /** Into {@code own}, for the tick numbered {@code tick} of a client that had answered {@code acked}. */
    void load(OwnTraits own, int protocol, int worn, long tick, long acked, LatencyTracker latency) {
        if (tick - changedAt >= TickReader.STRIDER_SETTLE || acked > changedSeq) {
            changed = 0;
        }
        if (worn != last) {
            changed |= worn ^ last;
            changedAt = tick;
            changedSeq = latency == null ? Long.MAX_VALUE : latency.sentSequence() + 1;
            last = worn;
        }
        own.wears(protocol, worn, changed);
    }

    /** The level on the server's boots in the last tick. */
    int depthStrider() {
        return Worn.depthStrider(last);
    }
}
