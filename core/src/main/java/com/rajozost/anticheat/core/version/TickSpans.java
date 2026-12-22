package com.rajozost.anticheat.core.version;

import com.rajozost.anticheat.core.PlayerContext;

/**
 * Whether the span a flying packet closes is proven to hold one client tick. A 1.8 or 1.7 client ends every tick with
 * a flying packet, and so does a 1.21.2+ client whose tick end ViaVersion 5.13+ turns into one; a client that skips
 * idle ticks ({@link Protocols#skipsTicks}) may have run ticks without one. Its span is one tick only when the timing
 * leaves no room for a skipped tick ({@link PlayerContext#skippedBeforeTick} 0). The same rule KillAuraB and KillAuraI
 * use.
 *
 * <p>One instance per check; {@link #next} once per tick listener call, in the tick listener. Network thread only.
 */
public final class TickSpans {

    private boolean idle;

    /** For the flying packet being handled: true if its span is proven one tick. */
    public boolean next(PlayerContext player) {
        idle = player.skipsTicks() && player.tickStatusOnly();
        return player.skippedBeforeTick() == 0;
    }

    /**
     * The flying packet {@link #next} was last called for changed nothing, from a client that skips idle ticks: a
     * 1.21.2+ client that begins or stops to touch a wall ({@code PlayerContext} drops ViaVersion's idle packets).
     */
    public boolean idle() {
        return idle;
    }
}
