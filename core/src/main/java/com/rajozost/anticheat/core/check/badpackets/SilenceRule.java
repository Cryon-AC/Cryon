package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.latency.TickRate;
import com.rajozost.anticheat.core.version.Protocols;

/** BadPacketsY: a client that answers transactions, so runs, and sends no flying packet. */
final class SilenceRule {

    /**
     * Proven time without a flying packet that fails, and again for each such stretch after it. One frame without a tick
     * gives at most {@link #GAP_MS}; legit traces at most 282 ms.
     */
    private static final long LIMIT_MS = 600;
    /** For a client that skips idle ticks: it still sends a position every 20 ticks. */
    private static final long IDLE_LIMIT_MS = 2500;
    /** Answers further apart may be one long frame each, which runs few ticks or none. */
    private static final long GAP_MS = 500;
    private static final long MS = 1_000_000L;

    private final PacketRule rule;
    /** A tick-ending flying packet came since the last teleport, in the chunk of the one before. */
    private boolean armed;
    /** The client's release as known at its last flying packet: a proxy names it up to 2 s after the join. */
    private int protocol;
    private long from = Long.MIN_VALUE;
    private long last;
    private int failed;
    private int respawns;
    private int lastChunkX = Integer.MIN_VALUE;
    private int lastChunkZ = Integer.MIN_VALUE;

    SilenceRule(PacketRule rule) {
        this.rule = rule;
    }

    /** A teleport was answered: the chunk at the new place may not be there yet. */
    void onTeleport() {
        armed = false;
    }

    /**
     * An answer after the last flying packet arrived at {@code from}, this one answers a transaction written
     * {@code proven} later. The client wrote both from frames at least that far apart (TickBaseA's proof), whatever the
     * network did, and the answers between them show the frames kept running. Each tick of them sends a flying packet.
     */
    void onAnswer(PlayerContext player, long sentNanos, long nanos) {
        if (!armed) {
            return;
        }
        if (player.protocol() != protocol) {
            // Armed by packets read as a 1.8 client's, maybe ViaVersion's for ticks in which a 1.21.4+ client still
            // loads its world and sends nothing (Protocols.worldLoadTicks); now they are dropped.
            armed = false;
            return;
        }
        if (player.tickRate() != null && player.tickRate().longest() > TickRate.NORMAL_NANOS) {
            // A modern server's /tick may have slowed the client's ticks: until its next movement packet.
            armed = false;
            return;
        }
        if (from == Long.MIN_VALUE || nanos - last > GAP_MS * MS) {
            from = nanos;
            last = nanos;
            failed = 0;
            return;
        }
        last = nanos;
        long proven = sentNanos - from;
        long limit = (player.skipsTicks() ? IDLE_LIMIT_MS : LIMIT_MS) * MS;
        if (proven < limit * (failed + 1)) {
            return;
        }
        if (player.respawns() != respawns || player.possiblyDead(player.latency().ackedSequence())
                || player.selfPossiblyRiding() || player.camera().cameraMayBeAway()) {
            armed = false;
            return;
        }
        failed++;
        rule.fail(player, String.format("answered transactions for %.1f s without a movement packet", proven / 1e9));
    }

    /** A flying packet of the client's own tick (ViaVersion's filler never gets here). */
    void onTick(PlayerContext player) {
        rule.pass();
        from = Long.MIN_VALUE;
        respawns = player.respawns();
        // 1.14+ clients stop ticking in a chunk they do not have: not judged right after entering one.
        int chunkX = (int) Math.floor(player.self().x()) >> 4;
        int chunkZ = (int) Math.floor(player.self().z()) >> 4;
        armed = chunkX == lastChunkX && chunkZ == lastChunkZ;
        lastChunkX = chunkX;
        lastChunkZ = chunkZ;
        protocol = player.protocol();
    }
}
