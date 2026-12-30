package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.TICK_NANOS;

import com.rajozost.anticheat.core.PlayerContext;

/**
 * Whether the client's game ran while none of its ticks came (BlinkB, {@link HeldOrder}). It answers a transaction at the
 * start of a frame, and that frame runs the ticks that are due. So once it has answered one that reached it
 * {@value #DUE_MS} ms or more after its last tick, that frame's tick comes before anything of a later frame, unless it is
 * held back. One sent after that answer had arrived is answered in a later frame, unless that one had much to do
 * ({@link LagLine#sentToEarlierFrame}). A freeze has one such frame, the last; after one of over 1 s it runs no tick, and
 * the next is due from then on ({@link LagLine#dueSince}).
 *
 * <p>A client that answers on its network thread (not vanilla) would do the same while it stands still. Its answers come in
 * the order of the packets; a game's are overtaken by those to keep-alives, which vanilla answers on the network thread.
 */
final class RunningGame {

    static final int DUE_MS = 100;
    /** Keep-alives that must have overtaken a transaction. */
    static final int OVERTAKES = 3;
    /** Ticks a frame may run beyond the time since an earlier one: the one it was in, and one for the clock. */
    static final int SPARE_TICKS = 2;
    /**
     * A client that skips idle ticks writes none while it stands still, but its position at least every 20th
     * ({@code LocalPlayer.sendPosition}'s reminder): only a silence longer than that is one.
     */
    static final int IDLE_SPAN_MS = 1050;

    private int overtakes;
    /** When the last transaction was sent that a frame before the burst's answered in the silence, or -1. */
    private long answeredSent = -1;
    /** When that burst's ticks began to be due. */
    private long due;

    void onKeepAlive(PlayerContext player) {
        if (overtakes < OVERTAKES
                && player.latency().keepAlives().newestSequence() > player.latency().ackedSequence()) {
            overtakes++;
        }
    }

    /** A burst begins. */
    void onBurst(PlayerContext player, LagLine line) {
        due = line.dueSince(player.protocol());
        answeredSent = overtakes < OVERTAKES ? -1L : line.sentToEarlierFrame(player);
    }

    /** True if the game runs in the current silence. */
    boolean runs(PlayerContext player, LagLine line, long nanos) {
        long wait = (DUE_MS + (player.skipsTicks() ? IDLE_SPAN_MS : 0)) * MS;
        long since = line.dueSince(player.protocol());
        if (overtakes < OVERTAKES || line.lastFlying < 0 || nanos - since < wait) {
            return false;
        }
        long sent = line.sentToEarlierFrame(player);
        return sent >= 0 && sent + Math.max(0L, player.latency().floorNanos(nanos)) - since >= wait;
    }

    /**
     * True if the game ran in the silence before the burst. A client that skips idle ticks (1.9+) may have stood still
     * and then frozen: its burst must have more ticks than were due since that frame.
     */
    boolean ran(PlayerContext player, BlinkStall stall) {
        return answeredSent >= 0 && answeredSent + stall.floor - Math.max(stall.start, due) >= DUE_MS * MS
                && (!player.skipsTicks()
                || stall.ticks > SPARE_TICKS + (stall.end - answeredSent - stall.floor) / TICK_NANOS);
    }
}
