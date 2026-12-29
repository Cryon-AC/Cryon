package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.latency.LatencyTracker;

/**
 * The client's clicks in windows, for whoever writes items of its own into the client's inventory. A client moves the items
 * of a click itself, and the server only writes what it finds different. So nothing may be written before the server has
 * carried out the click; and an item that was on its way while the client clicked can stay on the screen in a slot that
 * has another one. Network thread.
 */
final class WindowClicks {

    /** Server ticks after which a click has been carried out; one that lags puts it off by 3. */
    static final int TICKS = 10;

    private final OwnPackets packets;
    private final LatencyTracker latency;
    private boolean pending;
    private int at;
    /** The newest transaction before our last item: the client has the item once it answered a later one. */
    private long before = Long.MIN_VALUE;
    private boolean crossed;

    WindowClicks(Session session) {
        this.packets = session.packets;
        this.latency = session.context().latency();
    }

    void clicked() {
        pending = true;
        at = packets.tick();
        crossed |= latency.ackedSequence() <= before;
    }

    /** One of our own items was just written; a transaction follows. */
    void wrote() {
        before = latency.sentSequence();
    }

    /** The server has carried out every click we know of. */
    boolean done() {
        pending &= packets.tick() - at < TICKS;
        return !pending;
    }

    /** Once, when they are done: a click and an item of ours crossed, and only the server knows what is in the slots. */
    boolean crossed() {
        if (!crossed || !done()) {
            return false;
        }
        crossed = false;
        return true;
    }
}
