package com.rajozost.anticheat.core.check.interact;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.BlockPick;

/**
 * The network thread's part of {@link BlockClickChecks}: takes every click and dig of a tick with the state of its
 * arrival, and hands them to the main thread once the tick's rotation is known. A ring; a click that finds it full is
 * not judged.
 */
final class BlockClicks {

    /** Clicks that wait for a drain. A power of two. */
    static final int SLOTS = 32;

    private final BlockClick[] clicks = new BlockClick[SLOTS];
    private volatile long written;
    private volatile long read;

    private final BlockPick pick = new BlockPick();
    /** Of the tick so far, behind {@link #written}. */
    private int pending;
    private int digSide = BlockClick.ANY_SIDE;
    private long digNanos;
    private final long[] acked = new long[BlockClick.PER_TICK];
    private final long[] nanos = new long[BlockClick.PER_TICK];
    private long lastAcked = -1L;
    /** {@link #lastAcked}, for the main thread. */
    private volatile long told = Long.MAX_VALUE;
    private volatile int formula;

    BlockClicks() {
        for (int i = 0; i < SLOTS; i++) {
            clicks[i] = new BlockClick();
        }
    }

    /** The {@link com.rajozost.anticheat.geometry.LookVector} formula of the release. */
    int lookFormula() {
        return formula;
    }

    // ---- network thread --------------------------------------------------------------------------------------------

    void click(PlayerContext player, int x, int y, int z, int side, float cursorX, float cursorY, float cursorZ,
               long nanos) {
        BlockClick c = add(player, x, y, z, nanos);
        if (c != null) {
            c.point(side, cursorX, cursorY, cursorZ);
        }
    }

    /** The side and the time of the dig whose block follows ({@link #dig}). */
    void digSide(int kind, int side) {
        if (kind == ConnectionEvents.RAW_DIG) {
            digSide = side;
        }
    }

    void digAt(long nanos) {
        digNanos = nanos;
    }

    void dig(PlayerContext player, int x, int y, int z) {
        BlockClick c = add(player, x, y, z, digNanos);
        if (c != null) {
            c.dig = true;
            c.side = digSide >= 0 && digSide <= 5 ? digSide : BlockClick.ANY_SIDE;
        }
        digSide = BlockClick.ANY_SIDE;
    }

    private BlockClick add(PlayerContext player, int x, int y, int z, long nanos) {
        if (pending == BlockClick.PER_TICK || written + pending - read >= SLOTS) {
            return null;
        }
        acked[pending] = player.latency().ackedSequence();
        // Its own digs and clicks of the tick come after the pick.
        this.nanos[pending] = nanos - 1L;
        BlockClick c = clicks[(int) (written + pending++) & SLOTS - 1];
        c.arrived(player, pick, x, y, z);
        return c;
    }

    /** The end of the tick: its clicks can be judged. */
    void tick(PlayerContext player) {
        int n = pending;
        pending = 0;
        long before = lastAcked;
        lastAcked = player.latency().ackedSequence();
        if (n > 0) {
            publish(player, n, before);
        }
        // After them: who reads it finds them waiting.
        told = lastAcked;
    }

    private void publish(PlayerContext player, int n, long before) {
        formula = pick.lookFormula();
        for (int i = 0; i < n; i++) {
            BlockClick c = clicks[(int) (written + i) & SLOTS - 1];
            c.lastAcked = before;
            if (!c.tickEnded(player, pick)) {
                continue;
            }
            c.picks = player.skipsTicks() ? i + 1 : 1;
            System.arraycopy(acked, 0, c.acked, 0, c.picks);
            System.arraycopy(nanos, 0, c.nanos, 0, c.picks);
            c.player = player.uuid();
            c.name = player.name();
            c.ping = player.latency().medianRttNanos();
        }
        written += n;
    }

    // ---- main thread -----------------------------------------------------------------------------------------------

    /** The oldest that waits, or null; {@link #done} frees it. */
    BlockClick next() {
        return read == written ? null : clicks[(int) read & SLOTS - 1];
    }

    /** {@link BlockClickChecks#answeredBefore}. */
    long answeredBefore() {
        long last = told;
        BlockClick waits = next();
        return waits == null ? last : Math.min(last, waits.lastAcked);
    }

    void done() {
        read++;
    }
}
