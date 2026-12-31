package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * How far the client's eye may be from its last reported position: a move too small to send, a tick without a packet, a
 * piston. The facts are of the client's release; the defaults are 1.8's.
 */
public final class EyeSlack {

    private double omittedRadius = SelfState.OMITTED_POSITION_RADIUS;
    private boolean skipsTicks;
    /** The attack may belong to a tick without a flying packet ({@link #setSpan}, {@link #setHiddenTick}). */
    private boolean idleTicks;
    private double push;

    void setVersion(int protocol, boolean tickEnd) {
        omittedRadius = Protocols.movementThreshold(protocol);
        skipsTicks = Protocols.skipsTicks(protocol, tickEnd);
        idleTicks = skipsTicks;
    }

    /**
     * {@code oneTick}: the span between the last two flying packets was certainly one client tick, so its attacks were
     * made in the tick the last one ended: with that packet's rotation, from exactly where the one before left the
     * client. False (the default) for a client that skips idle ticks ({@link Protocols#skipsTicks}) while that is not
     * known: an attack may then belong to a tick without a flying packet, which was aimed with the previous rotation.
     */
    public void setSpan(boolean oneTick) {
        idleTicks = skipsTicks && !oneTick;
    }

    /**
     * After {@link #setSpan}, until the next one: a teleport answer in this span may have hidden the tick after it
     * ({@code PlayerContext.answersHideTicks}), which was aimed with that answer's rotation.
     */
    public void setHiddenTick() {
        idleTicks = true;
    }

    boolean idleTicks() {
        return idleTicks;
    }

    /**
     * For the next evaluations: the client may show itself or the target this much off, as a piston moves both after the
     * tick has sent its position. 0: no piston.
     */
    public void setPush(double push) {
        this.push = push;
    }

    /**
     * Whether the eye is exactly the reported position: for a client that sends no packet for an idle tick ({@link
     * Protocols#skipsTicks}, {@link #setHiddenTick}) only on a span of one tick ({@link #setSpan}), as the eye may
     * otherwise have moved by less than the omission threshold since.
     */
    public boolean exact(boolean positionExact) {
        return positionExact && !idleTicks;
    }

    /** 0 for an exact position, else the movement threshold; and what a piston may have moved it by ({@link #setPush}). */
    public double of(boolean positionExact) {
        return (exact(positionExact) ? 0.0D : omittedRadius) + push;
    }

    /** How far a client that skips idle ticks may stand off its last sent position. */
    double unseen() {
        return skipsTicks ? omittedRadius : 0.0D;
    }
}
