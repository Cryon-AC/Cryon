package com.rajozost.anticheat.core.punish;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Whether one of our own setbacks (to the safe position, or a Blink setback) is still on its way: from the main
 * thread's teleport until the client has processed its {@code S08} (answered it, or moved on past the transaction
 * after it). PredictionA holds its setback target from the first failure since the last teleport answer, so while
 * such a setback is on its way that target comes from ticks the client sent before it got there. Sent after it, the
 * client would first land on the setback (often on the ground) and then be put back where it was cheating; and as
 * 1.8.9 keeps {@code onGround} across an {@code S08}, it may even jump from there at once (#78).
 *
 * <p>Threads: {@link #sent} and {@link #inFlight} on the main thread; {@link #written} and {@link #processed} on the
 * connection's network thread. {@link #written} must run after the teleport's {@code S08} was written and before any
 * later one, which holds when the main thread queues it on the connection's event loop right after the teleport (the
 * server queues the {@code S08} there first). Setbacks are written in the order they are sent, so only the newest
 * matters: once it is processed, every earlier one is.
 */
public final class SetbackFlight {

    private final AtomicLong sent = new AtomicLong();
    /** The serial of the newest setback the client has processed (network thread writes). */
    private volatile long processedSerial;
    // Network thread only: the newest setback written, and how many teleports the client must have processed for it.
    private long writtenSerial;
    private long writtenIndex;

    /** Main thread: one of our setbacks was just teleported; its serial, for {@link #written}. */
    public long sent() {
        return sent.incrementAndGet();
    }

    /**
     * Network thread: setback {@code serial} is the {@code index}-th teleport written to the client (counting every
     * {@code S08} of the connection, from 1); the client has processed {@code processedNow} so far.
     */
    public void written(long serial, long index, long processedNow) {
        writtenSerial = serial;
        writtenIndex = index;
        processed(processedNow);
    }

    /** Network thread: the client has processed {@code count} teleports in all (answered or passed). */
    public void processed(long count) {
        long serial = writtenSerial;
        if (serial != 0L && processedSerial != serial && count >= writtenIndex) {
            processedSerial = serial;
        }
    }

    /** Main thread: a setback was sent that the client has not processed yet (also: not yet known as written). */
    public boolean inFlight() {
        return sent.get() != processedSerial;
    }
}
