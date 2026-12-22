package com.rajozost.anticheat.core.version;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.tracking.SkippedTicks;

/**
 * Whether the span a flying packet closes is proven to hold one client tick. A 1.8 or 1.7 client ends every tick with
 * a flying packet, and so does a 1.21.2+ client whose tick end ViaVersion 5.13+ turns into one; a client that skips
 * idle ticks ({@link Protocols#skipsTicks}) may have run ticks without one. Its span is one tick only when the timing
 * leaves no room for a skipped tick ({@link PlayerContext#skippedBeforeTick} 0) and no idle filler of the translator
 * lies in it or right before it (the filler comes on its own 50 ms clock, so the packets on either side of it may lie
 * in several ticks). The same rule KillAuraB and KillAuraI use. A client named one that skips ticks after the join (its
 * ViaVersion is on a proxy) has no proven span until a second of packets bounds them.
 *
 * <p>One instance per check; {@link #next} once per tick listener call, in the tick listener. Network thread only.
 */
public final class TickSpans {

    private boolean afterIdle;
    private boolean idle;
    /** Spans still unproven after the client turned out to skip ticks. */
    private int unproven;

    /** For the flying packet being handled: true if its span is proven one tick. */
    public boolean next(PlayerContext player) {
        if (!player.skipsTicks()) {
            afterIdle = false;
            idle = false;
            unproven = SkippedTicks.WINDOW;
            return true;
        }
        idle = player.tickStatusOnly();
        boolean one = !idle && !afterIdle && player.skippedBeforeTick() == 0;
        afterIdle = idle;
        if (unproven > 0) {
            unproven--;
            return false;
        }
        return one;
    }

    /**
     * The flying packet {@link #next} was last called for is the translator's idle filler (a status-only packet with an
     * unchanged onGround from a client that skips idle ticks), not a tick of the client.
     */
    public boolean idle() {
        return idle;
    }
}
