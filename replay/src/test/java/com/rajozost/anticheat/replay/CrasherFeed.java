package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;
import com.rajozost.anticheat.core.self.GameModeTracker;

/**
 * Feeds a trace's client packets to {@link CrasherChecks} the way InboundBridge does: every packet to CrasherA, window
 * clicks to CrasherB, flying numbers to CrasherD. Traces carry no plugin messages or signs (CrasherC). Put it second
 * in a tee, after the context.
 */
class CrasherFeed extends NoOpConnectionEvents {

    private final PlayerContext ctx;
    private final CrasherChecks crasher;

    CrasherFeed(PlayerContext ctx, CrasherChecks crasher) {
        this.ctx = ctx;
        this.crasher = crasher;
    }

    @Override
    public void clientFlying(long nanos, boolean hasPos, double x, double y, double z, boolean hasLook, float yaw,
                             float pitch, boolean onGround) {
        crasher.onPacket(ctx, nanos);
        crasher.onFlying(ctx, hasPos, x, y, z, hasLook, yaw, pitch);
    }

    @Override
    public void clientAttack(long nanos, int entityId) {
        crasher.onPacket(ctx, nanos);
    }

    @Override
    public void clientSwing(long nanos) {
        crasher.onPacket(ctx, nanos);
    }

    @Override
    public void clientDigging(long nanos, int action) {
        crasher.onPacket(ctx, nanos);
    }

    @Override
    public void clientBlockPlace(long nanos, int face) {
        crasher.onPacket(ctx, nanos);
    }

    @Override
    public void clientEntityAction(long nanos, int action) {
        crasher.onPacket(ctx, nanos);
    }

    @Override
    public void clientTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        crasher.onPacket(ctx, nanos);
    }

    @Override
    public void clientKeepAlive(long nanos, long id) {
        crasher.onPacket(ctx, nanos);
    }

    @Override
    public void clientHeldItemChange(long nanos, int slot) {
        crasher.onPacket(ctx, nanos);
    }

    @Override
    public void clientWindowClick(long nanos, int windowId, int slot, int button, int mode) {
        crasher.onPacket(ctx, nanos);
        crasher.onWindowClick(ctx, slot, button, mode, ctx.gameMode().possibly(GameModeTracker.CREATIVE));
    }

    @Override
    public void clientCloseWindow(long nanos, int windowId) {
        crasher.onPacket(ctx, nanos);
    }

    @Override
    public void clientStatus(long nanos, int action) {
        crasher.onPacket(ctx, nanos);
    }
}
