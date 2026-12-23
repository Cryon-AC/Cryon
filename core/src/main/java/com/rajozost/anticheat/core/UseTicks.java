package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.UseRotations;

/**
 * The flying packets a 1.17+ client sends for an item use ({@link ConnectionEvents#clientUseRotation}), which end no
 * tick but may stand for one.
 */
public final class UseTicks {

    /** {@link PlayerContext#clientUseRotation} packets that may have been the only flying packet of their tick. */
    private long useTicks;
    private long stillUseRotations;
    /** {@link #useTicks} counted since the previous tick-ending flying packet. */
    private boolean useTickThisTick;
    /** The last use rotation differs from the last flying packet's, and no flying packet came since. */
    private boolean useLook;
    private float useLookYaw;
    private float useLookPitch;

    /** A use with this rotation; true if it may be the only flying packet of its tick, for the first such one of it. */
    boolean onUse(SelfState self, int protocol, float yaw, float pitch) {
        if (!Protocols.useCarriesRotation(protocol) || yaw != self.yaw() || pitch != self.pitch()) {
            return false;
        }
        stillUseRotations++;
        if (useTickThisTick) {
            return false;
        }
        // ViaVersion's (1.21+) with the rotation last sent: the tick may move nothing, and then ViaVersion sends no
        // other flying packet for it (a turn would have sent one). Entities may have advanced a tick here. Once per
        // tick (a click's main and off hand each get one). A 1.17-1.20.6 client's own never stands for its tick.
        useTickThisTick = true;
        useTicks++;
        return true;
    }

    /** The look of a use, before {@link #onUse}: the tick it belongs to may turn out to have none of its own. */
    void aimed(SelfState self, float yaw, float pitch) {
        useLook = yaw != self.yaw() || pitch != self.pitch();
        useLookYaw = yaw;
        useLookPitch = pitch;
    }

    /** A flying packet arrived. */
    void onFlying(SelfState self, boolean hasLook) {
        if (useLook) {
            useLook = false;
            if (!hasLook) {
                // The use turned, but this tick did not: the turn was the tick before, whose position-and-look packet
                // came right before the use's equal one and was taken for a use's too (UseRotations).
                self.turned(useLookYaw, useLookPitch);
            }
        }
    }

    boolean inThisTick() {
        return useTickThisTick;
    }

    /** After the tick listeners. */
    void nextTick() {
        useTickThisTick = false;
    }

    /**
     * How many {@link PlayerContext#clientUseRotation} packets so far may have been the only flying packet of their
     * tick (sent with the rotation last sent), so a check that counts ticks gives one back for each.
     */
    public long useTicks() {
        return useTicks;
    }

    /**
     * {@link PlayerContext#clientUseRotation} packets so far with the rotation last sent, each counted
     * ({@link #useTicks} counts one per span between tick-ending flying packets): at least as many as the ticks they
     * stood for, also when such ticks follow each other (right clicks in consecutive ticks), so a check that must never
     * count too few ticks adds these.
     */
    public long stillUseRotations() {
        return stillUseRotations;
    }
}
