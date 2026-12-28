package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.blocks.PlayerBlocks;
import com.rajozost.anticheat.core.blocks.WorldBlocks;
import org.bukkit.Location;
import org.bukkit.entity.Player;

/**
 * One 1.8 client's blocks ({@link PlayerBlocks}) from tick to tick: taken over before its checks read them, forgotten when
 * none will read that far back.
 */
final class OwnBlocks {

    /** Drains with reads after which no tick of then is read again (Phase, Wall and Interact wait for their marks). */
    private static final int KEEP = 10;
    /** Drains without a read: nothing reads them. */
    private static final int IDLE = 40;

    final PlayerBlocks blocks = new PlayerBlocks(null);
    /** The checks read them ({@code client-blocks}); otherwise {@link BlocksShadow} only compares them. */
    final boolean used;
    private final long[] acked = new long[KEEP];
    private final long[] nanos = new long[KEEP];
    private int drains;
    /** The first tick read since the last drain. */
    private long readAcked;
    private long readNanos = Long.MAX_VALUE;
    private int idle;
    private final Location here = new Location(null, 0, 0, 0);
    /** Of the world the player is in, in this tick; null where it cannot be copied. */
    private WorldBlocks copy;

    OwnBlocks(boolean used) {
        this.used = used;
    }

    /** Main thread, before the copies are harvested: what was sent, for them. False if that may not be all. */
    boolean take() {
        return blocks.take(copy);
    }

    /** Main thread, after that and before the drains. */
    void prepare(WorldCopies copies, Player online) {
        copy = copies.of(online.getWorld());
        if (copy != null) {
            Location l = online.getLocation(here);
            copy.near(l.getBlockX(), l.getBlockY(), l.getBlockZ());
        }
    }

    /** Any lane, before what reads them: the client had answered {@code answered} at {@code now}. */
    void drain(long answered, long now) {
        if (copy == null) {
            return;
        }
        blocks.drain(copy);
        if (readNanos == Long.MAX_VALUE) {
            // Its ticks may only be waiting: a server that catches up drains many times in the time of one.
            if (++idle < IDLE) {
                return;
            }
            read(answered, now);
        }
        idle = 0;
        int i = drains % KEEP;
        if (drains++ >= KEEP) {
            blocks.settle(acked[i], nanos[i]);
        }
        acked[i] = readAcked;
        nanos[i] = readNanos;
        readNanos = Long.MAX_VALUE;
    }

    /** Main thread, after the drains: sends the blocks the server's answers to clicks leave out. */
    void answer(OwnPackets packets, long now) {
        if (used && copy != null) {
            blocks.answer(now, packets);
        }
    }

    /** Whether the last {@link #drain} had all there is to know for this client tick. */
    boolean noted(long answered, long tickNanos) {
        return copy == null || blocks.noted(answered, tickNanos);
    }

    /** The next reads are for this client tick. */
    void read(long answered, long tickNanos) {
        if (tickNanos != Long.MIN_VALUE && tickNanos < readNanos) {
            readNanos = tickNanos;
            readAcked = answered;
        }
    }
}
