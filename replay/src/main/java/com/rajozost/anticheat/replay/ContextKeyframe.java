package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

/** The keyframe of a connection that Cryon checks: the state is its {@link PlayerContext}'s. */
final class ContextKeyframe extends Keyframe {

    private final PlayerContext ctx;
    /** {@link #writeView} scratch: min x, y, z, max x, y, z. */
    private final double[] viewScratch = new double[6];

    ContextKeyframe(PlayerContext ctx) {
        this.ctx = ctx;
    }

    @Override
    int self() {
        return ctx.selfEntityId();
    }

    @Override
    void write(ConnectionEvents w, long now) {
        writeClient(w, now);
        ctx.self().write(w, now);
        if (ctx.hand().heldSlot() >= 0) {
            w.serverHeldItemChange(now, ctx.hand().heldSlot());
        }
        int self = ctx.selfEntityId();
        if (self != -1) {
            w.serverJoinGame(now, self);
            writeEffects(w, now);
            if (ctx.riding().riding(self)) {
                w.serverAttachEntity(now, self, 0);
            }
        }
        writeKept(w, now);
        writeEntities(w, now);
        if (ctx.camera().cameraEntityId() != -1 && ctx.camera().cameraEntityId() != self) {
            w.serverCamera(now, ctx.camera().cameraEntityId());
        }
        w.serverGameMode(now, ctx.gameMode().applied());
        if (ctx.gameMode().latest() != ctx.gameMode().applied()) {
            w.serverGameMode(now, ctx.gameMode().latest());
        }
    }

    /** What the client is and what it reports. */
    private void writeClient(ConnectionEvents w, long now) {
        if (ctx.serverProtocol() != 47) {
            w.serverVersion(now, ctx.serverProtocol());
        }
        if (ctx.protocol() != 47) {
            w.clientVersion(now, ctx.protocol());
        }
        if (ctx.tickEndReported()) {
            w.clientTickEnd(now);
        }
        if (ctx.tickRate() != null) {
            w.serverTickRate(now, ctx.tickRate().rate(), ctx.tickRate().frozen());
        }
        if (ctx.viaSettingsReported()) {
            w.clientViaSettings(now, ctx.viaSettings());
        }
        if (ctx.keys().inputReported()) {
            w.clientInput(now, InputKeys.STATE | ctx.keys().inputKeys());
        }
        if (ctx.attackCharge().viaSpeed() > 0.0F) {
            w.serverViaAttackSpeed(now, ctx.attackCharge().viaSpeed());
        }
        if (ctx.selfFlagsReported()) {
            w.serverSelfFlags(now, -1);
        }
    }

    /**
     * What the client sees of the others. A modern server sends positions in blocks and tells the client its reach, scale
     * and pose.
     */
    private void writeEntities(ConnectionEvents w, long now) {
        boolean blocks = ctx.modernSelf() != null;
        if (blocks) {
            ctx.modernSelf().write(w, now, ctx.selfEntityId());
        }
        ctx.entities().forEach(p -> {
            p.writeSpawn(w, now, blocks);
            writeView(w, now, p);
            p.writeSize(w, now);
            if (ctx.riding().riding(p.entityId())) {
                w.serverAttachEntity(now, p.entityId(), 0);
            }
        });
        ctx.mobs().forEach(m -> {
            m.writeSpawn(w, now, blocks);
            writeView(w, now, m);
            if (ctx.riding().riding(m.entityId())) {
                w.serverAttachEntity(now, m.entityId(), 0);
            }
        });
        ctx.hangings().writeSpawns(w, now);
        ctx.bodies().write(w, now, ctx.entities());
    }

    /**
     * After an entity's spawn in a keyframe: the box the client may show it in, since the spawn carries only the server
     * position ({@code traceEntityView}).
     */
    private void writeView(ConnectionEvents w, long now, TrackedPlayer p) {
        double[] b = viewScratch;
        p.viewBounds(b);
        w.traceEntityView(now, p.entityId(), b[0], b[1], b[2], b[3], b[4], b[5]);
    }
}
