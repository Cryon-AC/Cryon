package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;

/**
 * What a viewer's client does before the server's world shows it ({@link SightService}): it takes a block away when its dig
 * ends and flies off when a push arrives, each a trip before the server knows. Written on the network thread.
 */
final class ViewerActs implements PlayerContext.PacketFieldListener, PlayerContext.MotionListener,
        PlayerContext.TransactionListener {

    /** No block. */
    static final long NONE = OpaqueBlocks.place(-1 << 25, 0, 0);
    /** The sideways speed a hit gives: {@link ViewerSight} allows for it. */
    static final double PUSH = 0.5D;
    /** And upwards: a jump's. */
    private static final double JUMP = 0.42D;
    /** A client that does not answer counts as pushed no longer than this. */
    private static final long MOST_NANOS = 1_000_000_000L;
    /** From the answer until its next moves are in the server's world. */
    private static final long SETTLE_NANOS = 150_000_000L;

    private volatile long dug = NONE;
    private volatile int dugX;
    private volatile int dugY;
    private volatile int dugZ;
    private volatile long pushedUntil;
    private volatile boolean pushed;
    /** The transaction before the last push not answered yet, or -1. */
    private long pushedAfter = -1L;

    /** From the START on: most opaque blocks take longer than the trip. It stays until the client lets go or digs another. */
    @Override
    public void onRawFields(PlayerContext player, int kind, int a, int b, int c, int d, int e, long nanos) {
        if (kind != ConnectionEvents.RAW_DIG) {
            return;
        }
        if (a == ConnectionEvents.DIG_START) {
            dugX = b;
            dugY = c;
            dugZ = d;
            dug = OpaqueBlocks.place(b, c, d);
        } else if (a == ConnectionEvents.DIG_ABORT) {
            dug = NONE;
        }
    }

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        push(player, x, y, z);
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
        push(player, x, y, z);
    }

    private void push(PlayerContext player, double x, double y, double z) {
        if (Math.abs(x) > PUSH || Math.abs(z) > PUSH || y > JUMP) {
            pushedAfter = player.latency().sentSequence();
            pushedUntil = System.nanoTime() + MOST_NANOS;
            pushed = true;
        }
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        if (pushedAfter >= 0L && sequence > pushedAfter) {
            pushedAfter = -1L;
            pushedUntil = System.nanoTime() + SETTLE_NANOS;
        }
    }

    /** Pushed harder than {@link ViewerSight} allows for, and its moves may not show it yet. Main thread. */
    boolean pushed() {
        if (pushed && System.nanoTime() - pushedUntil > 0L) {
            pushed = false;
        }
        return pushed;
    }

    /** The {@link OpaqueBlocks#place} of the block it digs, or {@link #NONE}: also if an eye there cannot reach it. */
    long dug(double x, double y, double z) {
        long block = dug;
        double dx = dugX + 0.5D - x;
        double dy = dugY + 0.5D - y;
        double dz = dugZ + 0.5D - z;
        return block != NONE && dx * dx + dy * dy + dz * dz < 64.0D ? block : NONE;
    }
}
