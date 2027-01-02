package com.rajozost.anticheat.core.check.fastbreak;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.autotool.AutoToolChecks;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * FastBreakA and AutoToolA on a modern server: a client digs as {@code MultiPlayerGameMode} does, each tick's damage by
 * {@code Player.getDestroySpeed} with the attributes and effects it has by then, and the server says what its items do to
 * its blocks ({@link ConnectionEvents#digSpeed}).
 */
class ModernServerDigTest {

    private static final long TICK = 50_000_000L;
    private static final int SELF = 1;
    private static final int HASTE = 3;
    private static final int FATIGUE = 4;
    private static final int CONDUIT = 29;
    private static final int BOTH = ConnectionEvents.DIG_DROPS | ConnectionEvents.DIG_DROPS_BY_HAND;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final FastBreakChecks checks = new FastBreakChecks(CheckConfig::defaults, v -> { });
    private final AutoToolChecks tools = new AutoToolChecks(CheckConfig::defaults, v -> { });
    private long nanos;
    private boolean skipping;
    private int idle;
    private boolean toldGround = true;
    private int x;
    private short ping;

    // The client's own state, as Player.getDestroySpeed reads it.
    private float efficiency;
    private float breakSpeed = 1.0F;
    private int haste;
    private int fatigue;
    private boolean ground = true;

    private void client(int protocol) {
        client(protocol, protocol);
    }

    private void client(int protocol, int server) {
        ctx.serverVersion(0L, server);
        ctx.clientVersion(0L, protocol);
        ctx.serverJoinGame(0L, SELF);
        ctx.addListeners(checks);
        ctx.addListeners(tools);
        skipping = Protocols.skipsTicks(protocol, Protocols.sendsTickEnd(protocol));
        for (int i = 0; i < 40; i++) {
            nanos += TICK;
            ctx.clientFlying(nanos, true, i * 0.2D, 64, 0, false, 0, 0, true);
        }
    }

    /** {@code LocalPlayer.sendPosition}: a change of the ground is told at once. */
    private void endTick() {
        if (!skipping || ++idle >= 20 || ground != toldGround) {
            idle = 0;
            toldGround = ground;
            ctx.clientFlying(nanos, true, 8.0D, 64, 0, false, 0, 0, ground);
        }
        nanos += TICK;
    }

    /** What the server wrote reaches the client, and its answer the server. */
    private void answer() {
        ctx.serverTransaction(nanos, 0, --ping, false);
        ctx.clientTransaction(nanos, 0, ping, true);
    }

    private void attribute(int attribute, double value) {
        answer();
        ctx.serverEntityAttribute(nanos, SELF, attribute, value);
        if (attribute == ConnectionEvents.ATTRIBUTE_MINING_EFFICIENCY) {
            efficiency = (float) value;
        } else {
            breakSpeed = (float) value;
        }
        answer();
    }

    private void effect(int id, int level) {
        answer();
        if (level == 0) {
            ctx.serverRemoveEntityEffect(nanos, SELF, id);
        } else {
            ctx.serverEntityEffect(nanos, SELF, id, level - 1);
        }
        answer();
    }

    private float progress(float tool, float hardness, boolean drops) {
        float f = tool;
        if (f > 1.0F) {
            f += efficiency;
        }
        if (haste > 0) {
            f *= 1.0F + haste * 0.2F;
        }
        if (fatigue > 0) {
            f *= ctx.protocol() >= Protocols.V26_3 ? (float) Math.pow(0.3D, fatigue)
                    : fatigue == 1 ? 0.3F : fatigue == 2 ? 0.09F : fatigue == 3 ? 0.0027F : 8.1E-4F;
        }
        f *= breakSpeed;
        if (!ground) {
            f /= 5.0F;
        }
        return f / hardness / (drops ? 30 : 100);
    }

    /** One block; {@code early} ticks of damage too few. Returns the ticks it took. */
    private int dig(int block, float tool, float hardness, int flags, int early) {
        x++;
        for (int d = 0; d < 6; d++) {
            endTick();
        }
        boolean drops = (flags & ConnectionEvents.DIG_DROPS) != 0;
        ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
        ctx.digSpeed(nanos, block, tool, hardness, flags);
        ctx.digTarget(nanos, x, 64, 0, -1, 0, 0);
        ctx.clientSwing(nanos);
        int needed = 0;
        for (float sum = 0.0F; sum < 1.0F; needed++) {
            sum += progress(tool, hardness, drops);
        }
        for (int i = 1; i <= needed - early; i++) {
            if (i == needed - early) {
                ctx.clientDigging(nanos, ConnectionEvents.DIG_FINISH);
                ctx.digSpeed(nanos, block, tool, hardness, flags);
                ctx.digTarget(nanos, x, 64, 0, -1, 0, 0);
            }
            ctx.clientSwing(nanos);
            endTick();
        }
        return needed;
    }

    private void everyDigPasses(int protocol) {
        client(protocol);
        Random random = new Random(protocol);
        float[] speeds = {1.0F, 1.5F, 2.0F, 4.0F, 8.0F, 9.0F, 12.0F, 15.0F};
        for (int i = 0; i < 2_000; i++) {
            attribute(ConnectionEvents.ATTRIBUTE_MINING_EFFICIENCY, random.nextBoolean() ? 0.0D
                    : (1 + random.nextInt(5)) * (1 + random.nextInt(5)) + 1);
            attribute(ConnectionEvents.ATTRIBUTE_BLOCK_BREAK_SPEED,
                    random.nextInt(4) > 0 ? 1.0D : random.nextDouble() * 2.0D);
            int h = random.nextInt(3);
            int c = random.nextInt(3);
            effect(HASTE, h);
            effect(CONDUIT, c);
            haste = Math.max(h, c);
            fatigue = random.nextInt(8) > 0 ? 0 : 1 + random.nextInt(2);
            effect(FATIGUE, fatigue);
            ground = random.nextInt(4) > 0;
            float tool = speeds[random.nextInt(speeds.length)];
            float hardness = 0.2F + random.nextInt(60) * 0.05F;
            int flags = random.nextInt(3) == 0 ? 0 : random.nextBoolean() ? BOTH : ConnectionEvents.DIG_DROPS;
            if (breakSpeed > 0.0F && 1.0F / progress(tool, hardness, flags != 0) < 400.0F) {
                dig(100 + i, tool, hardness, flags, 0);
            }
        }
        assertTrue(checks.judged() > 1_000, "judged " + checks.judged());
        assertEquals(0, checks.failures(), "max x" + checks.maxSpeed());
    }

    @Test
    void aClientOfItsTickEnd() {
        everyDigPasses(Protocols.V1_21_11);
    }

    @Test
    void aClientThatSkipsIdleTicks() {
        everyDigPasses(Protocols.V1_21);
    }

    /** An elder guardian's Mining Fatigue III slows it ten times less from 26.3 on. */
    @Test
    void miningFatigueOfALaterRelease() {
        client(Protocols.V26_3);
        effect(FATIGUE, 3);
        fatigue = 3;
        assertEquals(25, dig(7, 9.0F, 0.2F, BOTH, 0));
        assertEquals(1, checks.judged());
        assertEquals(0, checks.failures(), "max x" + checks.maxSpeed());
    }

    /** Haste I, to which a server goes back when Haste II is over: up to 1.15.2 the client keeps the stronger. */
    @Test
    void aWeakerHasteThanItHas() {
        client(Protocols.V1_15, Protocols.V1_21);
        effect(HASTE, 2);
        effect(HASTE, 1);
        haste = 2;
        dig(7, 8.0F, 50.0F, ConnectionEvents.DIG_DROPS, 0);
        assertEquals(1, checks.judged());
        assertEquals(0, checks.failures(), "max x" + checks.maxSpeed());
        effect(HASTE, 0);
        effect(HASTE, 1);
        dig(7, 8.0F, 50.0F, ConnectionEvents.DIG_DROPS, 0);
        assertEquals(1, checks.failures());
    }

    @Test
    void oneTickShortFails() {
        client(Protocols.V1_21_11);
        attribute(ConnectionEvents.ATTRIBUTE_MINING_EFFICIENCY, 26.0D);
        for (int i = 0; i < 20; i++) {
            // Obsidian, diamond pickaxe with Efficiency V: 45 ticks.
            assertEquals(45, dig(7, 8.0F, 50.0F, ConnectionEvents.DIG_DROPS, 1));
        }
        assertEquals(20, checks.failures());
        assertTrue(checks.violations(CheckType.FASTBREAK_A) > 0);
    }

    /** It reads Efficiency off its item, and so does what the server is asked: the attribute does not count again. */
    @Test
    void aClientWithoutTheAttributeOfEfficiency() {
        client(Protocols.V1_20_5, Protocols.V1_21);
        ctx.serverEntityAttribute(nanos, SELF, ConnectionEvents.ATTRIBUTE_MINING_EFFICIENCY, 26.0D);
        answer();
        assertEquals(45, dig(7, 34.0F, 50.0F, ConnectionEvents.DIG_DROPS, 0));
        assertEquals(1, checks.judged());
        assertEquals(0, checks.failures());
        dig(7, 34.0F, 50.0F, ConnectionEvents.DIG_DROPS, 10); // with it counted twice 26 ticks would do
        assertEquals(1, checks.failures());
    }

    /** The START, ABORT or FINISH of the client's dig at {@code at}, as the server hears it; stone of 10 ticks. */
    private void stone(int action, int at, float hardness) {
        ctx.clientDigging(nanos, action);
        if (action != ConnectionEvents.DIG_ABORT) {
            ctx.digSpeed(nanos, hardness == 0.0F ? 9 : 7, 5.0F, hardness, BOTH);
            ctx.digTarget(nanos, at, 64, 0, -1, 0, 0);
        }
    }

    private void digging(int ticks) {
        for (int i = 0; i < ticks; i++) {
            ctx.clientSwing(nanos);
            endTick();
        }
    }

    /**
     * Two teleports in one tick to where it stands: the answers say that it is off the ground, whatever it stands on. It
     * digs on as on the ground.
     */
    @Test
    void teleportsInPlaceInTheMiddleOfADig() {
        client(Protocols.V1_21_11);
        for (int i = 1; i <= 5; i++) {
            for (int d = 0; d < 6; d++) {
                endTick();
            }
            stone(ConnectionEvents.DIG_START, i, TEN_TICKS);
            ctx.clientSwing(nanos);
            digging(4);
            for (int id = 2 * i; id < 2 * i + 2; id++) {
                ctx.serverTeleport(nanos, id, 8.0D, 64.0D, 0.0D, 0.0D, 0.0D, 0.0D, 0.0F, 0.0F, 0);
                ctx.clientTeleportConfirm(nanos, id);
                ctx.clientFlying(nanos, true, 8.0D, 64.0D, 0.0D, true, 0.0F, 0.0F, false);
            }
            digging(5);
            stone(ConnectionEvents.DIG_FINISH, i, TEN_TICKS);
            digging(1);
        }
        assertEquals(5, checks.judged());
        assertEquals(0, checks.failures(), "max x" + checks.maxSpeed());
    }

    private static final float TEN_TICKS = 5.0F / 30.0F * 10.0F * 0.999F;

    /** A flower that breaks at once in the middle of a dig leaves the dig as it is ({@code startDestroyBlock}). */
    @Test
    void aFlowerInTheMiddleOfADig() {
        client(Protocols.V1_21_11);
        for (int i = 0; i < 20; i++) {
            digging(6);
            stone(ConnectionEvents.DIG_START, 1, TEN_TICKS);
            ctx.clientSwing(nanos);
            digging(6);
            stone(ConnectionEvents.DIG_ABORT, 1, TEN_TICKS);
            stone(ConnectionEvents.DIG_START, 2, 0.0F);
            digging(1);
            stone(ConnectionEvents.DIG_ABORT, 1, TEN_TICKS);
            stone(ConnectionEvents.DIG_START, 3, 0.0F);
            digging(1);
            digging(i < 10 ? 3 : 2); // the second half says it is broken a tick early
            stone(ConnectionEvents.DIG_FINISH, 1, TEN_TICKS);
            digging(1);
            if (i == 9) {
                assertEquals(0, checks.failures());
                assertEquals(10, checks.judged());
            }
        }
        assertEquals(20, checks.judged());
        assertEquals(10, checks.failures());
    }

    /**
     * Its button came up, then it clicked a flower and came back to the block with the button down: it digs on from
     * nothing without a new START, and another flower on the way changes nothing.
     */
    @Test
    void aFlowerClickedAfterADig() {
        client(Protocols.V1_20_3, Protocols.V1_20_5);
        for (int i = 0; i < 20; i++) {
            digging(6);
            stone(ConnectionEvents.DIG_START, 1, TEN_TICKS);
            ctx.clientSwing(nanos);
            digging(4);
            stone(ConnectionEvents.DIG_ABORT, 1, TEN_TICKS);
            endTick();
            ctx.clientFlying(nanos, true, 8.0D, 64, 0.1D * (i & 1), false, 0, 0, ground);
            stone(ConnectionEvents.DIG_START, 2, 0.0F);
            digging(1 + 4);
            stone(ConnectionEvents.DIG_START, 3, 0.0F);
            digging(1);
            digging(i < 10 ? 5 : 4); // the second half says it is broken a tick early
            stone(ConnectionEvents.DIG_FINISH, 1, TEN_TICKS);
            digging(1);
            if (i == 9) {
                assertEquals(0, checks.failures(), "max x" + checks.maxSpeed());
                assertEquals(10, checks.judged());
            }
        }
        assertEquals(20, checks.judged());
        assertEquals(10, checks.failures());
    }

    /** With the button held a block that comes to the place of a broken one is dug without a new START. */
    @Test
    void aCobblestoneGenerator() {
        client(Protocols.V1_21_11);
        digging(6);
        stone(ConnectionEvents.DIG_START, 1, TEN_TICKS);
        ctx.clientSwing(nanos);
        digging(9);
        stone(ConnectionEvents.DIG_FINISH, 1, TEN_TICKS);
        digging(1);
        for (int i = 0; i < 20; i++) {
            digging(5 + 9);
            stone(ConnectionEvents.DIG_FINISH, 1, TEN_TICKS);
            digging(1);
        }
        assertEquals(0, checks.failures(), "max x" + checks.maxSpeed());
        assertEquals(21, checks.judged());
        for (int i = 0; i < 20; i++) {
            digging(5);
            stone(ConnectionEvents.DIG_FINISH, 1, TEN_TICKS);
            digging(1);
        }
        assertEquals(20, checks.failures());
    }

    /** What the client has changes while it digs: also in ticks no packet told of, which had what it had then. */
    @ParameterizedTest
    @ValueSource(ints = {Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_11})
    void whatChangesInTheMiddleOfADig(int protocol) {
        client(protocol);
        Random random = new Random(protocol);
        for (int i = 0; i < 1_000; i++) {
            for (int d = 0; d < 6; d++) {
                endTick();
            }
            ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
            ctx.digSpeed(nanos, 7, 8.0F, 5.0F, ConnectionEvents.DIG_DROPS);
            ctx.digTarget(nanos, ++x, 64, 0, -1, 0, 0);
            ctx.clientSwing(nanos);
            for (float sum = 0.0F; sum < 1.0F;) {
                change(random);
                sum += progress(8.0F, 5.0F, true);
                if (sum >= 1.0F) {
                    ctx.clientDigging(nanos, ConnectionEvents.DIG_FINISH);
                    ctx.digSpeed(nanos, 7, 8.0F, 5.0F, ConnectionEvents.DIG_DROPS);
                    ctx.digTarget(nanos, x, 64, 0, -1, 0, 0);
                }
                ctx.clientSwing(nanos);
                endTick();
            }
        }
        assertEquals(1_000, checks.judged());
        assertEquals(0, checks.failures(), "max x" + checks.maxSpeed());
    }

    private void change(Random random) {
        switch (random.nextInt(20)) {
            case 0:
                attribute(ConnectionEvents.ATTRIBUTE_BLOCK_BREAK_SPEED, 0.25D + random.nextInt(4) * 0.25D);
                break;
            case 1:
                if (ctx.protocol() >= Protocols.V1_21) { // before, the item has it
                    attribute(ConnectionEvents.ATTRIBUTE_MINING_EFFICIENCY, random.nextInt(3) * 13.0D);
                }
                break;
            case 2:
                haste = random.nextInt(3);
                effect(HASTE, haste);
                break;
            case 3:
                fatigue = random.nextInt(2);
                effect(FATIGUE, fatigue);
                break;
            default:
        }
    }

    /** The client still has the last item's Efficiency until the server's word on the new one reaches it. */
    @Test
    void theAttributeCountsAsTheClientHasIt() {
        client(Protocols.V1_21_11);
        attribute(ConnectionEvents.ATTRIBUTE_MINING_EFFICIENCY, 26.0D);
        ctx.serverEntityAttribute(nanos, SELF, ConnectionEvents.ATTRIBUTE_MINING_EFFICIENCY, 0.0D);
        dig(7, 8.0F, 5.0F, ConnectionEvents.DIG_DROPS, 0); // not answered yet: still 26
        assertEquals(0, checks.failures());
        answer();
        efficiency = 26.0F; // a client that goes on with it
        dig(7, 8.0F, 5.0F, ConnectionEvents.DIG_DROPS, 0);
        assertEquals(1, checks.failures());
    }

    @Test
    void theSwitchToATool() {
        client(Protocols.V1_21_11);
        for (int i = 0; i < 16; i++) {
            for (int d = 0; d < 8; d++) {
                endTick();
            }
            ctx.clientHeldItemChange(nanos, i % 2 + 1);
            dig0(8.0F, ConnectionEvents.DIG_DROPS);
        }
        assertTrue(tools.failures() >= 4, "failures " + tools.failures());
        long before = tools.failures();
        for (int i = 0; i < 6; i++) {
            ctx.clientHeldItemChange(nanos, i % 2 + 1);
            dig0(1.0F, BOTH); // no tool for this block
        }
        assertEquals(before, tools.failures());
    }

    private void dig0(float tool, int flags) {
        ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
        ctx.digSpeed(nanos, 7, tool, 1.5F, flags);
        ctx.digTarget(nanos, ++x, 64, 0, -1, 0, 0);
        ctx.clientSwing(nanos);
        endTick();
        ctx.clientDigging(nanos, ConnectionEvents.DIG_ABORT);
        endTick();
    }
}
