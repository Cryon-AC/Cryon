package com.rajozost.anticheat.core.version;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The position-and-look packet a 1.17-1.20.6 client sends before every use-item packet
 * ({@code MultiPlayerGameMode.useItem}), and ViaVersion's before a 1.21+ one, are not ticks.
 */
class UseRotationsTest {

    private static final long TICK = 50_000_000L;
    private static final int V1_16_5 = 754;
    private static final int V1_17_1 = 756;
    private static final int V1_20_4 = 765;
    private static final int V1_21_1 = 767;
    private static final int V1_21_11 = 774;

    /** Records the events the filter passes on ('U' use rotation, 'F' flying) and hands every event to the player. */
    private static ConnectionEvents log(PlayerContext ctx, StringBuilder kinds) {
        return (ConnectionEvents) Proxy.newProxyInstance(ConnectionEvents.class.getClassLoader(),
                new Class<?>[]{ConnectionEvents.class}, (proxy, method, args) -> {
                    if (method.getName().equals("clientUseRotation")) {
                        kinds.append('U');
                    } else if (method.getName().equals("clientFlying")) {
                        kinds.append('F');
                    }
                    return method.invoke(ctx, args);
                });
    }

    private static PlayerContext player(int protocol) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.clientVersion(0, protocol);
        ctx.serverJoinGame(1, 1);
        ctx.clientFlying(1, true, 0.5D, 64.0D, 0.5D, true, 10F, 5F, true);
        return ctx;
    }

    @Test
    void heldOnlyWhereTheVersionWritesOne() {
        PlayerContext ctx = player(V1_17_1);
        // Within 0.03 of the last sent position (a move below the threshold), onGround as sent.
        assertTrue(UseRotations.candidate(V1_17_1, ctx.self(), 0.52D, 64.0D, 0.51D, true));
        assertFalse(UseRotations.candidate(V1_17_1, ctx.self(), 0.54D, 64.0D, 0.5D, true));
        assertFalse(UseRotations.candidate(V1_17_1, ctx.self(), 0.5D, 64.0D, 0.5D, false));
        // 1.18.2+: the threshold is 0.0002.
        assertTrue(UseRotations.candidate(V1_20_4, ctx.self(), 0.5001D, 64.0D, 0.5D, true));
        assertFalse(UseRotations.candidate(V1_20_4, ctx.self(), 0.501D, 64.0D, 0.5D, true));
        // 1.16.5 sends none; 1.21+ only at the exact last position (ViaVersion's stored one).
        assertFalse(UseRotations.candidate(V1_16_5, ctx.self(), 0.5D, 64.0D, 0.5D, true));
        assertFalse(UseRotations.candidate(V1_21_1, ctx.self(), 0.5001D, 64.0D, 0.5D, true));
        assertTrue(UseRotations.candidate(V1_21_1, ctx.self(), 0.5D, 64.0D, 0.5D, true));
        assertFalse(UseRotations.candidate(Protocols.V1_8, ctx.self(), 0.5D, 64.0D, 0.5D, true));
    }

    /** It mounts a horse, keeps its place when the server puts it there, and uses its sword before its next tick. */
    @Test
    void aRidersUseIsWhereItAnsweredTheTeleport() {
        PlayerContext ctx = player(V1_21_11);
        StringBuilder kinds = new StringBuilder();
        ConnectionEvents log = log(ctx, kinds);
        UseRotations uses = new UseRotations();
        assertFalse(uses.offer(ctx, 0, 2, 0.3D, 64.0D, 0.5D, 40F, 5F, true, log), "on foot it is a tick");
        ctx.serverAttachEntity(3, 1, 7);
        ctx.serverPlayerPosLook(3, 0.7D, 64.0D, 0.5D, 40F, 0F, 0);
        ctx.serverTransaction(4, 0, (short) -1, false);
        ctx.clientFlying(5, true, 0.7D, 64.0D, 0.5D, false, 0F, 0F, false);
        ctx.clientTransaction(6, 0, (short) -1, true);
        assertTrue(uses.offer(ctx, 0, 7, 0.5D, 64.0D, 0.5D, 79F, -13F, false, log));
        uses.take(log);
        assertTrue(uses.offer(ctx, 0, 8, 0.5D, 64.0D, 0.5D, 79F, -13F, false, log));
        uses.flush(ctx.self(), log);
        assertEquals("UF", kinds.toString(), "only a use that follows makes it one");
    }

    @Test
    void aUseItemPacketTakesEveryHeldOne() {
        PlayerContext ctx = player(V1_20_4);
        StringBuilder kinds = new StringBuilder();
        ConnectionEvents log = log(ctx, kinds);
        UseRotations uses = new UseRotations();
        // Sword with ViaVersion's shield blocking: the main hand's use is cancelled, the off hand's (shield) passes.
        assertTrue(uses.offer(ctx, 0, 2, 0.5D, 64.0D, 0.5D, 40F, 5F, true, log));
        assertTrue(uses.offer(ctx, 0, 3, 0.5D, 64.0D, 0.5D, 40F, 5F, true, log));
        uses.take(log);
        assertEquals("UU", kinds.toString());
        assertEquals(10F, ctx.self().yaw(), "a use rotation is not the rotation last sent");
    }

    @Test
    void aUseWhereTheServerPutTheClientBackIsNoTick() {
        for (boolean used : new boolean[]{true, false}) {
            PlayerContext ctx = player(V1_20_4);
            StringBuilder kinds = new StringBuilder();
            ConnectionEvents log = log(ctx, kinds);
            UseRotations uses = new UseRotations();
            // It dug the block below, fell into the hole, and got the block back: up again to where it dug.
            ctx.clientDigging(2, ConnectionEvents.DIG_START);
            ctx.digTarget(2, 0, 63, 0, 1, 0, 0);
            ctx.clientFlying(3, true, 0.5D, 63.9D, 0.5D, false, 0F, 0F, false);
            assertFalse(uses.offer(ctx, 0, 4, 0.5D, 64.2D, 0.5D, 40F, 5F, false, log));
            assertTrue(uses.offer(ctx, 0, 4, 0.5D, 64.0D, 0.5D, 40F, 5F, false, log));
            if (used) {
                uses.take(log);
            } else {
                uses.flush(ctx.self(), log);
            }
            assertEquals(used ? "U" : "F", kinds.toString());
        }
    }

    @Test
    void aReleasedPacketIsMovementAlsoWithTheRotationLastSent() {
        PlayerContext ctx = player(V1_20_4);
        StringBuilder kinds = new StringBuilder();
        ConnectionEvents log = log(ctx, kinds);
        UseRotations uses = new UseRotations();
        assertTrue(uses.offer(ctx, 0, 2, 0.5D, 64.0D, 0.5D, 10F, 5F, true, log));
        uses.release(log);
        assertEquals("F", kinds.toString());
        assertEquals(0, uses.held());
    }

    @Test
    void aHeldPacketWithoutAUseIsJudgedByItsRotation() {
        PlayerContext ctx = player(V1_20_4);
        StringBuilder kinds = new StringBuilder();
        ConnectionEvents log = log(ctx, kinds);
        UseRotations uses = new UseRotations();
        // A cancelled use with the rotation last sent: never a tick (a tick's position-and-look has turned).
        assertTrue(uses.offer(ctx, 0, 2, 0.5D, 64.0D, 0.5D, 10F, 5F, true, log));
        uses.flush(ctx.self(), log);
        assertEquals("U", kinds.toString());
        // Turned: maybe the client's 20-tick position refresh, which turned: passed on as a flying packet.
        assertTrue(uses.offer(ctx, 0, 3, 0.5D, 64.0D, 0.5D, 20F, 5F, true, log));
        uses.flush(ctx.self(), log);
        assertEquals("UF", kinds.toString());
        // Not a candidate: the held ones go first, then the caller passes it on.
        assertTrue(uses.offer(ctx, 0, 4, 0.5D, 64.0D, 0.5D, 30F, 5F, true, log));
        assertFalse(uses.offer(ctx, 0, 5, 1.0D, 64.0D, 0.5D, 30F, 5F, true, log));
        assertEquals("UFF", kinds.toString());
        assertEquals(0, uses.held());
    }

    @Test
    void theFirstTickAfterATeleportIsNoUseRotation() {
        for (int protocol : new int[]{V1_17_1, V1_20_4, V1_21_1}) {
            PlayerContext ctx = player(protocol);
            StringBuilder kinds = new StringBuilder();
            ConnectionEvents log = log(ctx, kinds);
            UseRotations uses = new UseRotations();
            ctx.serverPlayerPosLook(2, 100.5D, 64.0D, 0.5D, 90F, 0F, 0);
            assertFalse(uses.offer(ctx, ctx.pendingTeleports(), 3, 100.5D, 64.0D, 0.5D, 90F, 0F, false,
                    log));
            ctx.clientFlying(3, true, 100.5D, 64.0D, 0.5D, true, 90F, 0F, false);
            assertEquals(0, ctx.pendingTeleports());
            // The tick after the answer: the client still compares with what its last tick sent, so it sends both. Up to
            // 1.20.6 it is no candidate at all here: a use's packet carries the last tick's onGround.
            if (!uses.offer(ctx, ctx.pendingTeleports(), 4, 100.5D, 64.0D, 0.5D, 90F, 0F, false, log)) {
                log.clientFlying(4, true, 100.5D, 64.0D, 0.5D, true, 90F, 0F, false);
            }
            uses.flush(ctx.self(), log);
            assertEquals("F", kinds.toString(), "protocol " + protocol);
            // From there on the same packet is a use rotation again.
            assertTrue(uses.offer(ctx, ctx.pendingTeleports(), 5, 100.5D, 64.0D, 0.5D, 90F, 0F, false,
                    log));
            uses.flush(ctx.self(), log);
            assertEquals("FU", kinds.toString(), "protocol " + protocol);
        }
    }

    /**
     * A right click while a teleport is under way (rubber banding while eating): its packet is no tick either, and the
     * answer still answers, also in the air, where the two are equal.
     */
    @Test
    void aUseDuringATeleportIsNoTickAndHidesNoAnswer() {
        for (int protocol : new int[]{V1_17_1, V1_20_4, V1_21_1}) {
            PlayerContext ctx = player(protocol);
            StringBuilder kinds = new StringBuilder();
            ConnectionEvents log = log(ctx, kinds);
            UseRotations uses = new UseRotations();
            ctx.serverPlayerPosLook(2, 3.5D, 70.0D, 0.5D, 10F, 5F, 0);
            // The use comes before the teleport reached the client.
            assertTrue(uses.offer(ctx, 1, 3, 0.5D, 64.0D, 0.5D, 10F, 5F, true, log));
            uses.take(log);
            assertEquals("U", kinds.toString());
            assertEquals(0, ctx.teleportAnswers());
            // The answer, and a use in the first tick after it: where the teleport put the client, not on ground.
            float yaw = 10F;
            if (!uses.offer(ctx, 1, 4, 3.5D, 70.0D, 0.5D, yaw, 5F, false, log)) {
                uses.flush(ctx.self(), log);
                log.clientFlying(4, true, 3.5D, 70.0D, 0.5D, true, yaw, 5F, false);
            }
            assertEquals(1, ctx.teleportAnswers());
            // The client keeps the ground it reported last (here true) until its next tick.
            assertTrue(uses.offer(ctx, 0, 5, 3.5D, 70.0D, 0.5D, yaw, 5F, true, log));
            uses.take(log);
            assertEquals("UFU", kinds.toString());
        }
    }

    /**
     * The first tick after a teleport's answer stands still, not on ground, in the answer's look: the same packet as the
     * answer and as a use's. Without a use it is the tick that reports the new position; taken for a use, the ticks
     * after it (without a position) counted as near the place before the teleport.
     */
    @Test
    void theTickAfterATeleportAnswerIsNoUse() {
        for (int protocol : new int[]{V1_17_1, V1_20_4, V1_21_1}) {
            PlayerContext ctx = player(protocol);
            StringBuilder kinds = new StringBuilder();
            ConnectionEvents log = log(ctx, kinds);
            UseRotations uses = new UseRotations();
            ctx.serverPlayerPosLook(2, 3.5D, 70.0D, 0.5D, 20F, 5F, 0);
            log.clientFlying(4, true, 3.5D, 70.0D, 0.5D, true, 20F, 5F, false);
            assertEquals(1, ctx.teleportAnswers());
            if (uses.offer(ctx, 0, 5, 3.5D, 70.0D, 0.5D, 20F, 5F, false, log)) {
                uses.flush(ctx.self(), log);
            } else {
                log.clientFlying(5, true, 3.5D, 70.0D, 0.5D, true, 20F, 5F, false);
            }
            assertEquals("FF", kinds.toString(), "protocol " + protocol);
            log.clientFlying(6, false, 0, 0, 0, false, 0F, 0F, true);
            assertEquals(3.5D, ctx.self().baseX(), "protocol " + protocol);
        }
    }

    @Test
    void anAnswerEqualToTheUseAfterItGoesOn() {
        PlayerContext ctx = player(V1_20_4);
        ctx.clientFlying(2, true, 0.5D, 66.0D, 0.5D, false, 0F, 0F, false);
        ctx.serverPlayerPosLook(3, 0.5D, 66.0D, 0.5D, 10F, 5F, 0);
        StringBuilder kinds = new StringBuilder();
        ConnectionEvents log = log(ctx, kinds);
        UseRotations uses = new UseRotations();
        assertTrue(uses.offer(ctx, 1, 4, 0.5D, 66.0D, 0.5D, 10F, 5F, false, log));
        assertTrue(uses.offer(ctx, 1, 5, 0.5D, 66.0D, 0.5D, 10F, 5F, false, log));
        uses.take(log);
        assertEquals("FU", kinds.toString());
        assertEquals(1, ctx.teleportAnswers());
    }

    /**
     * A 1.20.4 client walking (a flying packet every tick) and turning while it right-clicks the air every 4th tick
     * (held use key, {@code rightClickDelay} 4): 5 extra position-and-look packets a second. Through the filter
     * TimerA/B/C pass; as flying packets (before) they are extra ticks.
     */
    @Test
    void useClicksAreNoExtraTicks() {
        assertEquals(0L, walkWithUses(V1_20_4, true));
        assertEquals(0L, walkWithUses(V1_17_1, true));
        assertTrue(walkWithUses(V1_20_4, false) > 0L);
    }

    private static long walkWithUses(int protocol, boolean filter) {
        PlayerContext ctx = player(protocol);
        TimerChecks timer = new TimerChecks(CheckConfig::defaults, v -> { });
        ctx.addTickListener(timer);
        UseRotations uses = new UseRotations();
        short tx = -1;
        double x = 0.5D;
        for (int t = 1; t <= 1200; t++) {
            long now = t * TICK;
            ctx.serverTransaction(now - TICK / 2, 0, tx, false);
            ctx.clientTransaction(now - TICK / 2 + 1_000_000L, 0, tx, true);
            tx--;
            float yaw = t * 0.5F;
            if (t % 4 == 0) {
                // The use comes before the tick's movement: the position at the end of the last tick.
                if (filter) {
                    assertTrue(uses.offer(ctx, ctx.pendingTeleports(), now - 2_000_000L, x, 64.0D,
                            0.5D, yaw, 0F, true, ctx));
                    uses.take(ctx);
                } else {
                    ctx.clientFlying(now - 2_000_000L, true, x, 64.0D, 0.5D, true, yaw, 0F, true);
                }
                ctx.clientBlockPlace(now - 1_900_000L, ConnectionEvents.PLACE_FACE_USE_ITEM);
            }
            x += 0.2D;
            ctx.clientFlying(now, true, x, 64.0D, 0.5D, true, yaw, 0F, true);
        }
        return timer.failures(CheckType.TIMER_A) + timer.failures(CheckType.TIMER_B);
    }
}
