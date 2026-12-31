package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Which swings are clicks on a modern server, whose blocks are not read: a dig is over once a tick has no swing, or an
 * attack ({@code Minecraft.continueAttack}).
 */
class ModernDigTest {

    private static final int TARGET = 7;
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "modern");
    private final List<Integer> clicks = new ArrayList<>();
    private long t = 10;

    private void join(int server, int protocol) {
        if (server != Protocols.V1_8) {
            ctx.serverVersion(0, server);
        }
        ctx.clientVersion(0, protocol);
        ctx.serverJoinGame(0, 1);
        ctx.serverGameMode(0, ConnectionEvents.GAME_MODE_SURVIVAL);
        ctx.addTickListener((p, nanos) -> clicks.add(p.clicks().clicksThisTick()));
        tick();
        clicks.clear();
    }

    /** Looks at the block (0, 63, 2) from the origin. */
    private void tick() {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, 0F, 45F + (t % 2) * 0.1F, true);
    }

    private void start() {
        ctx.clientDigging(t++, ConnectionEvents.DIG_START);
        ctx.digTarget(t++, 0, 63, 2, -1, 0, 0);
        ctx.clientSwing(t++);
    }

    private void swings(int ticks) {
        for (int i = 0; i < ticks; i++) {
            ctx.clientSwing(t++);
            tick();
        }
    }

    @Test
    void theSwingsOfADigAreNoClicks() {
        join(Protocols.V1_21_11, Protocols.V1_21_11);
        start();
        tick();
        swings(30);
        assertEquals(31, clicks.size());
        assertEquals(0, clicks.stream().mapToInt(Integer::intValue).sum());
    }

    /** A block that broke at once leaves nothing to abort: the next swings into the air are clicks. */
    @Test
    void aDigWithoutASwingIsOver() {
        join(Protocols.V1_21_11, Protocols.V1_21_11);
        start();
        for (int i = 0; i < 8; i++) {
            tick();
        }
        clicks.clear();
        // Off the block: a held button would not swing there.
        ctx.clientSwing(t++);
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, 180F, 0F, true);
        assertEquals(Arrays.asList(1), clicks);
    }

    @Test
    void anAttackEndsItAndItsSwingIsAClick() {
        join(Protocols.V1_21_11, Protocols.V1_21_11);
        start();
        tick();
        clicks.clear();
        for (int i = 0; i < 2; i++) {
            ctx.clientAttack(t++, TARGET);
            ctx.clientSwing(t++);
            tick();
        }
        assertEquals(Arrays.asList(1, 1), clicks);
    }

    /** 1.15+: a right click an entity takes swings ({@code InteractionResult.shouldSwing}). */
    @Test
    void theSwingOfAnEntityUseIsNoClick() {
        join(Protocols.V1_21_11, Protocols.V1_21_11);
        entityUse();
    }

    @Test
    void theSwingOfAnEntityUseThroughViaVersionIsNoClick() {
        join(Protocols.V1_8, Protocols.V1_21_11);
        entityUse();
    }

    private void entityUse() {
        ctx.clientInteractEntity(t++, TARGET, true, 0F, 1F, 0F);
        ctx.clientInteractEntity(t++, TARGET, false, Float.NaN, Float.NaN, Float.NaN);
        ctx.clientSwing(t++);
        ctx.clientAttack(t++, TARGET);
        ctx.clientSwing(t++);
        tick();
        assertEquals(Arrays.asList(1), clicks);
    }

    /** Back on the block of an ABORT the button goes on without a START: seen from the eye of the player's scale. */
    @Test
    void aResumedDigIsSeenFromTheScaledEye() {
        join(Protocols.V1_21_11, Protocols.V1_21_11);
        ctx.serverEntityAttribute(t++, 1, ConnectionEvents.ATTRIBUTE_SCALE, 0.5);
        ctx.serverTransaction(t++, 0, (short) -1, false);
        ctx.clientTransaction(t++, 0, (short) -1, true);
        tick();
        start();
        tick();
        ctx.clientDigging(t++, ConnectionEvents.DIG_ABORT);
        for (int i = 0; i < 8; i++) {
            tick();
        }
        clicks.clear();
        // From 0.81 above the ground 20 degrees down meet the block two away; from 1.62 they pass over it.
        for (int i = 0; i < 10; i++) {
            ctx.clientSwing(t++);
            ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, 0F, 25F + (i % 2) * 0.1F, true);
        }
        assertEquals(0, clicks.stream().mapToInt(Integer::intValue).sum(), clicks.toString());
    }

    /**
     * The own inventory opens while the button is down: nothing tells of it, and the client keeps the dig. Closed, a
     * click at the same block sends no START; the held button syncs the slot and digs on.
     */
    @Test
    void aDigGoesOnBehindAScreenWithoutAStart() {
        List<Violation> raised = new ArrayList<>();
        ctx.addListeners(new PacketOrderChecks(CheckConfig::defaults, raised::add));
        join(Protocols.V1_21_11, Protocols.V1_21_11);
        start();
        for (int i = 0; i < 40; i++) {
            tick();
        }
        clicks.clear();
        ctx.clientSwing(t++);
        ctx.clientHeldItemChange(t++, 3);
        ctx.clientSwing(t++);
        tick();
        swings(10);
        assertEquals(1, clicks.get(0));
        assertEquals(1, clicks.stream().mapToInt(Integer::intValue).sum(), clicks.toString());
        assertEquals(new ArrayList<>(), raised);
    }

    /** An attack ends the dig with an ABORT, so without one there was none left: two swings a tick are two clicks. */
    @Test
    void behindAnAttackNoDigGoesOn() {
        join(Protocols.V1_21_11, Protocols.V1_21_11);
        start();
        for (int i = 0; i < 8; i++) {
            tick();
        }
        ctx.clientAttack(t++, TARGET);
        ctx.clientSwing(t++);
        tick();
        clicks.clear();
        ctx.clientSwing(t++);
        ctx.clientSwing(t++);
        tick();
        assertEquals(Arrays.asList(2), clicks);
    }
}
