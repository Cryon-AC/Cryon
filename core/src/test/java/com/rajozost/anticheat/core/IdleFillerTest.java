package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.version.ViaSettings;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ViaVersion's idle filler (a status-only packet for each tick a 1.9+ client skipped, on the translator's own clock,
 * between any two of the client's packets) is no packet of the client: it ends no tick and takes nothing of one with it.
 */
class IdleFillerTest {

    private static final long MS = 1_000_000L;
    private static final int TARGET = 7;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final List<Integer> clicks = new ArrayList<>();
    private final List<AttackResult> attacks = new ArrayList<>();
    private long now = 1_000 * MS;
    private float yaw;

    private void join(int protocol) {
        ctx.clientVersion(now, protocol);
        ctx.serverJoinGame(now, 1);
        ctx.addTickListener((player, nanos) -> clicks.add(player.clicks().clicksThisTick()));
        ctx.addAttackListener((player, attack) -> attacks.add(attack));
        for (int i = 0; i < 40; i++) {
            tick(true);
        }
        clicks.clear();
    }

    private void tick(boolean ground) {
        now += 50 * MS;
        ctx.clientFlying(now, true, 0.5D, 64.0D, 0.5D, true, yaw += 1.0F, 0.0F, ground);
    }

    private void status(boolean ground) {
        now += MS;
        ctx.clientFlying(now, false, 0.0D, 0.0D, 0.0D, false, 0.0F, 0.0F, ground);
    }

    @Test
    void endsNoTick() {
        for (int protocol : new int[]{107, 340, 404, 763, 767}) {
            IdleFillerTest test = new IdleFillerTest();
            test.join(protocol);
            long packets = test.ctx.clientPackets();
            test.ctx.clientSwing(test.now);
            test.status(true);
            test.ctx.clientSwing(test.now);
            test.status(true);
            assertEquals(0, test.clicks.size());
            assertEquals(packets + 2, test.ctx.clientPackets(), "it comes between no two packets");
            test.tick(true);
            assertEquals(packets + 3, test.ctx.clientPackets(), "a flying packet is one packet");
            assertEquals(1, test.clicks.size());
            assertEquals(2, test.clicks.get(0), "both swings are the next flying packet's");
        }
    }

    /** An attack and its swing on either side of it belong together, and to the client's next own packet. */
    @Test
    void attackStaysWithTheClientsNextPacket() {
        join(340);
        ctx.serverSpawnPlayer(now, TARGET, 80, 64 * 32, 16);
        short id = -1;
        ctx.serverTransaction(now, 0, id, false);
        ctx.clientTransaction(now, 0, id, true);
        tick(true);
        ctx.clientAttack(now, TARGET);
        status(true);
        assertTrue(attacks.isEmpty());
        ctx.clientSwing(now);
        status(true);
        assertTrue(attacks.isEmpty());
        tick(true);
        assertEquals(1, attacks.size());
        assertTrue(attacks.get(0).swung);
        assertEquals(0L, ctx.clicks().attacksWithoutSwing());
    }

    @Test
    void changedGroundIsTheClientsOwnTick() {
        join(340);
        status(false);
        status(false);
        status(true);
        assertEquals(2, clicks.size());
        assertTrue(ctx.self().onGround());
    }

    /** ViaVersion keeps the last tick's ground over a teleport answer; its older builds took the answer's false. */
    @Test
    void afterATeleportAnswer() {
        join(340);
        ctx.serverPlayerPosLook(now, 5.5D, 64.0D, 0.5D, 0.0F, 0.0F, 0);
        now += 20 * MS;
        ctx.clientFlying(now, true, 5.5D, 64.0D, 0.5D, true, 0.0F, 0.0F, false);
        int ticks = clicks.size();
        assertFalse(ctx.self().onGround());
        status(true);
        status(false);
        assertEquals(ticks, clicks.size());
    }

    /** Where the server ticks idle players itself no filler comes, and a 1.8 client sends one in every idle tick. */
    @Test
    void theClientsOwnStatusPacketIsATick() {
        ctx.clientViaSettings(now, ViaSettings.DEFAULTS | ViaSettings.NMS_PLAYER_TICKING);
        join(768);
        status(true);
        assertEquals(1, clicks.size());
        IdleFillerTest old = new IdleFillerTest();
        old.join(47);
        old.status(true);
        assertEquals(1, old.clicks.size());
    }
}
