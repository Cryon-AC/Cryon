package com.rajozost.anticheat.core.version;

import com.rajozost.anticheat.core.PlayerContext;

/**
 * What a check hears from the client, told in the client's own ticks. For a client that ends every tick with a packet
 * (1.8, 1.21.2+) everything is passed on at once. For one that leaves out idle ticks ({@link PlayerContext#skipsTicks})
 * it is held back ({@link HeldTicks}) until the packets after it have shown which tick it belongs to: jitter makes
 * packets late, never early.
 *
 * <p>Network thread only, no allocation after the first packet.
 */
public final class TickStream {

    public interface Listener extends TickGrid.Ticks {

        /** {@link TickStream#event} (in the tick {@link TickGrid#open}) or {@link TickStream#note}. */
        void onEvent(PlayerContext player, int kind, long value, int extra, long nanos);

        /** The client had handled transaction {@code sequence} at {@code nanos}, at the earliest. */
        default void onAnswered(PlayerContext player, long sequence, long nanos) {
        }
    }

    private final Listener listener;
    private final TickGrid grid;
    /** Made for the first packet of a client that skips idle ticks. */
    private HeldTicks held;

    public TickStream(Listener listener) {
        this.listener = listener;
        grid = new TickGrid(listener);
    }

    /** The ticks passed on so far. */
    public TickGrid grid() {
        return grid;
    }

    /** Something the client did. */
    public void event(PlayerContext player, int kind, long value, int extra, long nanos) {
        if (player.skipsTicks()) {
            held().event(player, kind, value, extra, nanos);
        } else {
            listener.onEvent(player, kind, value, extra, nanos);
        }
    }

    /** Something the server did, between two of its transactions: told in order with the rest, in no certain tick. */
    public void note(PlayerContext player, int kind, long value, int extra, long nanos) {
        if (player.skipsTicks()) {
            held().note(player, kind, value, extra, nanos);
        } else {
            listener.onEvent(player, kind, value, extra, nanos);
        }
    }

    /** Every transaction answer. */
    public void acked(PlayerContext player, long sequence, long rttNanos, long nanos) {
        if (player.skipsTicks()) {
            held().acked(player, sequence, rttNanos, nanos);
        } else {
            listener.onAnswered(player, sequence, nanos);
        }
    }

    /** Every tick listener call. */
    public void tick(PlayerContext player, long nanos) {
        if (player.skipsTicks()) {
            held().tick(player, nanos);
        } else {
            grid.tick(player, nanos);
        }
    }

    /** Hardly any certain tick is wrong; on a line that jitters, a few in a hundred are. */
    public boolean exact() {
        return held == null || held.steady();
    }

    private HeldTicks held() {
        if (held == null) {
            held = new HeldTicks(listener, grid);
        }
        return held;
    }
}
