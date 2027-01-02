package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.rajozost.anticheat.core.check.HitValidator;

/**
 * One connection's held packets: an attack and every packet after it, up to the flying packet that ends the attack's
 * client tick. Only then is the attack's look known (1.8.9 sends the tick's rotation after its clicks), so only then
 * can {@link HitValidator} tell whether it connects. The packets then go to the server in their original order, without
 * the attacks that do not connect. Network thread only; a fixed array, no allocation beyond the packet copies.
 */
final class HitHold {

    /** No legitimate tick sends this many packets after an attack before its flying packet. */
    static final int MAX_HELD = 64;
    /** At most this many attacks of one held span are judged (PlayerContext keeps 16 per tick); more are dropped. */
    static final int MAX_ATTACKS = 16;
    /** {@link #serials} entry of a packet that is not an attack. */
    private static final long NOT_ATTACK = -1L;

    private final Object[] buffers = new Object[MAX_HELD];
    private final long[] serials = new long[MAX_HELD];
    private int count;
    private long lastAttackSerial = -1;

    // Written on the network thread only; read by /ac info.
    volatile long passed;
    /** Attacks that never waited here ({@link HitHoldBridge}), on top of {@link #passed}. */
    volatile long passedAtOnce;
    volatile long refusedReach;
    volatile long refusedHitbox;
    volatile long refusedBacktrack;
    /** Those of them that were aimed at a world over a second old ({@link HitValidator#STALLED}). */
    volatile long refusedStalled;
    volatile long refusedOverflow;
    // Written on the main thread only (WallService); read by /ac info.
    volatile long refusedWall;
    volatile long refusedAim;

    /** The handler whose packets these are: what it lets go comes in behind it. */
    private String handler = PacketEvents.DECODER_NAME;

    void through(String handler) {
        this.handler = handler;
    }

    boolean holding() {
        return count > 0;
    }

    boolean full() {
        return count == MAX_HELD;
    }

    long lastAttackSerial() {
        return lastAttackSerial;
    }

    /** Holds a copy of a packet ({@code serial} = the attack's number, or -1 for any other packet). */
    void add(Object buffer, long serial) {
        buffers[count] = buffer;
        serials[count] = serial;
        count++;
        if (serial >= 0) {
            lastAttackSerial = serial;
        }
    }

    /** Whether packets wait here, and not only the numbers of attacks that went on ({@link #judge}). */
    boolean holdsPackets() {
        for (int i = 0; i < count; i++) {
            if (buffers[i] != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Watch-only mode, where attacks are not held but only noted (a null buffer): the verdicts of those noted, as
     * {@link #release} would have acted on them. Returns how many it would have dropped.
     */
    int judge(HitValidator validator, boolean closed) {
        int refused = 0;
        for (int i = 0; i < count; i++) {
            refused += refuses(validator, serials[i], i + 1, closed) ? 1 : 0;
        }
        count = 0;
        return refused;
    }

    /**
     * Sends every held packet on to the server in order, through the handlers after PacketEvents' decoder (so no
     * listener sees them twice), except attacks {@code validator} refuses. An attack without a verdict passes, unless
     * {@code closed} (the hold overflowed: its flying packet never came in time) or it lies beyond
     * {@link #MAX_ATTACKS} of the span.
     */
    void release(Object channel, HitValidator validator, boolean closed) {
        boolean open = ChannelHelper.isOpen(channel);
        int seenAttacks = 0;
        for (int i = 0; i < count; i++) {
            Object buffer = buffers[i];
            buffers[i] = null;
            if (buffer == null) {
                continue; // noted in watch-only mode, which was turned off in the middle of this tick: it went on already
            }
            long serial = serials[i];
            if (!open || serial != NOT_ATTACK && refuses(validator, serial, ++seenAttacks, closed)) {
                ByteBufHelper.release(buffer);
            } else {
                ChannelHelper.fireChannelReadInContext(channel, handler, buffer);
            }
        }
        count = 0;
    }

    /** The verdict of the {@code nth} attack of the span, counted: true if it never reaches the server. */
    private boolean refuses(HitValidator validator, long serial, int nth, boolean closed) {
        int verdict = validator == null ? HitValidator.UNKNOWN : validator.verdictFor(serial);
        if (nth > MAX_ATTACKS || (closed && verdict == HitValidator.UNKNOWN)) {
            refusedOverflow++;
        } else if (verdict == HitValidator.REACH) {
            refusedReach++;
        } else if (verdict == HitValidator.HITBOX) {
            refusedHitbox++;
        } else if (verdict == HitValidator.BACKTRACK || verdict == HitValidator.STALLED) {
            refusedBacktrack++;
            refusedStalled += verdict == HitValidator.STALLED ? 1 : 0;
        } else {
            passed++;
            return false;
        }
        return true;
    }

    /** Main thread: a hit refused as the server applied it, through a wall ({@code aim}: along the look, WallC). */
    void countWall(boolean aim) {
        if (aim) {
            refusedAim++;
        } else {
            refusedWall++;
        }
    }
}
