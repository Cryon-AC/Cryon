package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.HumanClicks;
import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.core.sim.TrapServer;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.function.IntPredicate;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** TriggerBotC over ten-minute sessions of fitted hands and clicks, with a client that hits what the trap shows it. */
class TriggerTrapTest {

    private static final int SESSIONS = 16;
    private static final double[][] LINES = {{40, 10}, {80, 20}, {150, 40}, {220, 60}};
    private static final double[] FPS = {30, 60, 144, 240};

    /** One session, and what it showed. */
    private static final class Session {
        final TriggerTrapChecks trap;
        final TrapServer server;

        Session(int seed, Consumer<KillAuraSimulation.Profile> tweak, Consumer<TrapServer> client) {
            Random random = new Random(seed * 7919L + 3);
            KillAuraSimulation.Profile p = new KillAuraSimulation.Profile();
            p.human(HumanHand.CORPUS[seed % HumanHand.CORPUS.length],
                    HumanClicks.CORPUS[random.nextInt(HumanClicks.CORPUS.length)]);
            double[] line = LINES[random.nextInt(LINES.length)];
            p.pingMs = line[0];
            p.jitterMs = line[1];
            p.fps = FPS[random.nextInt(FPS.length)];
            p.fightMinMs = 2_000;
            p.fightMaxMs = 12_000;
            p.durationMs = 600_000;
            tweak.accept(p);
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
            KillAuraChecks others = new KillAuraChecks(CheckConfig::defaults, v -> { });
            ctx.addListeners(others);
            trap = new TriggerTrapChecks(CheckConfig::defaults, v -> { }, others);
            ctx.addListeners(trap);
            server = new TrapServer(ctx, trap, seed * 131L + 9);
            client.accept(server);
            new KillAuraSimulation(p, 5_000 + seed).run(server.events());
        }

        boolean confirmed() {
            return trap.violations(CheckType.TRIGGERBOT_C) > 0;
        }
    }

    private static Session[] sessions(Consumer<KillAuraSimulation.Profile> tweak, Consumer<TrapServer> client) {
        return IntStream.range(0, SESSIONS).parallel().mapToObj(seed -> new Session(seed, tweak, client))
                .toArray(Session[]::new);
    }

    private static long count(Session[] sessions, Function<Session, Boolean> what) {
        return IntStream.range(0, sessions.length).filter(i -> what.apply(sessions[i])).count();
    }

    private static void triggerbot(KillAuraSimulation.Profile p) {
        p.aura(KillAuraSimulation.Aura.TRIGGER);
    }

    /** The hand hits a trap now and then, as it clicks at nothing: no more often than one stands there. */
    @Test
    void handsPass() {
        Session[] hands = sessions(p -> { }, c -> { });
        assertEquals(0, count(hands, s -> s.trap.failures(CheckType.TRIGGERBOT_C) > 0));
        assertEquals(SESSIONS, count(hands, s -> s.trap.shown() > 0), "each was shown one");
        assertTrue(count(hands, s -> s.server.bites() > 0) > 0, "some hit one");
    }

    @Test
    void triggerbotsFail() {
        long caught = count(sessions(TriggerTrapTest::triggerbot, c -> c.triggerbot(0, 0)), Session::confirmed);
        assertTrue(caught >= SESSIONS - 1, caught + " of " + SESSIONS);
    }

    /** A random wait of up to 150 ms before each click, which no rule about reaction times sees through. */
    @Test
    void triggerbotsWithARandomDelayFail() {
        long caught = count(sessions(TriggerTrapTest::triggerbot, c -> c.triggerbot(0, 3)), Session::confirmed);
        assertTrue(caught >= SESSIONS - 1, caught + " of " + SESSIONS);
    }

    /** A 1.21 client on a modern server, which hits when its weapon is charged. */
    @Test
    void modernClientsAreJudged() {
        Consumer<KillAuraSimulation.Profile> modern = p -> {
            p.protocol = Protocols.V1_21;
            p.server = Protocols.V1_21;
        };
        long caught = count(sessions(modern.andThen(TriggerTrapTest::triggerbot), c -> c.triggerbot(0, 1)),
                Session::confirmed);
        assertTrue(caught >= SESSIONS * 3 / 4, caught + " of " + SESSIONS);
        assertEquals(0, count(sessions(modern, c -> { }), s -> s.trap.failures(CheckType.TRIGGERBOT_C) > 0));
    }

    /** It goes before the player can walk into it. */
    @Test
    void itNeverStandsInTheWay() {
        int touches = 0;
        for (Session s : sessions(p -> { }, c -> { })) {
            touches += s.server.touches();
        }
        assertEquals(0, touches);
    }

    /** Flying with rockets, it would be in it before a slow line lets it hear that it is gone. */
    @Test
    void nobodyFastIsShownOne() {
        assertTrue(chanceAt(0.28D) > 0D);
        assertEquals(0D, chanceAt(1.6D));
    }

    /** What the lot is worth to a player that moves so many blocks in every tick, and does nothing else. */
    private static double chanceAt(double speed) {
        PlayerContext player = new PlayerContext(new UUID(0, 1), "t");
        KillAuraChecks others = new KillAuraChecks(CheckConfig::defaults, v -> { });
        TriggerTrapChecks trap = new TriggerTrapChecks(CheckConfig::defaults, v -> { }, others);
        player.addListeners(others);
        player.addListeners(trap);
        for (int i = 0; i < 40; i++) {
            long nanos = 1_000_000_000L + i * 50_000_000L;
            player.serverTransaction(nanos, 0, (short) (-1 - i), false);
            player.clientTransaction(nanos + 1L, 0, (short) (-1 - i), true);
            player.clientFlying(nanos + 2L, true, speed * i, 64D, 0.5D, true, -90F, 0F, true);
        }
        return trap.chance();
    }

    /** Knocked back, a player may fly into one: none is shown until it has been moved, and the one that is out goes. */
    @Test
    void nobodyKnockedIsShownOne() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        KillAuraChecks others = new KillAuraChecks(CheckConfig::defaults, v -> { });
        TriggerTrapChecks trap = new TriggerTrapChecks(CheckConfig::defaults, v -> { }, others);
        ctx.addListeners(others);
        ctx.addListeners(trap);
        ctx.serverJoinGame(1, 1);
        short id = -1;
        for (int i = 1; i <= 90; i++) {
            long now = i * 50_000_000L;
            if (i == 59) {
                assertTrue(trap.chance() > 0D, "quiet");
                ctx.serverDecoy(now, ConnectionEvents.DECOY_UNSEEN, 900, -1, 0);
            } else if (i == 60) {
                assertFalse(trap.inTheWay(ctx), "it stands there");
                ctx.serverEntityVelocity(now, 1, 3200, 3200, 0);
                assertTrue(trap.inTheWay(ctx), "the blow is on its way");
                ctx.serverDecoy(now, ConnectionEvents.DECOY_GONE, 900, -1, 0);
            }
            ctx.serverTransaction(now, 0, id, false);
            if (i > 4) {
                // Four ticks there and back.
                ctx.clientTransaction(now, 0, (short) (id + 4), true);
            }
            ctx.clientFlying(now, true, 0.5D, 64D, 0.5D, true, 0.01F * i, 0.01F * i, true);
            id--;
            assertFalse(i >= 60 && i < 64 && trap.chance() > 0D, "tick " + i);
        }
        assertTrue(trap.chance() > 0D, "quiet again");
    }

    /**
     * Whatever a hand does, its clicks fall on a trap no more often than the lots say: over 40 million ticks of a hand that
     * clicks at every moment the lots can be drawn for, the evidence reaches x at most once in e^x clicks.
     */
    @Test
    void lotsHoldWhateverTheHandDoes() {
        Random random = new Random(5);
        // Eight million clicks: about eight first reports if the bound were reached, and a second one after a tenth of them.
        assertTrue(reports(random, tick -> tick % 5 == 0, false) <= 9, "one click at a time");
        // A second click on the one the first hit is no second lot won.
        assertTrue(reports(random, tick -> random.nextInt(3) == 0, false) <= 15, "two or three clicks on one trap");
        // Where the client may give a hint of it, the clicks of the last tick are left out, and the others stay as rare.
        assertTrue(reports(random, tick -> tick % 5 == 0, true) <= 9, "one click at a time, with a hint");
    }

    /** From 1.9 on the attack indicator comes up at what is shown: a hand that answers it within 200 ms is no program. */
    @Test
    void aQuickAnswerToTheIndicatorPasses() {
        TrapDraws draws = new TrapDraws();
        Random random = new Random(11);
        int shownAt = -100;
        for (int tick = 1; tick <= 1_000_000; tick++) {
            draws.lot(tick, 1D / 20D);
            if (tick - shownAt > 10 && random.nextDouble() < 1D / 20D) {
                shownAt = tick;
            }
            draws.tick(tick);
            if (tick - shownAt == TrapDraws.AGES - 1) {
                assertEquals(0, draws.click(TrapDraws.AGES - 1, false, true));
            }
        }
        assertEquals(0D, draws.evidence());
    }

    private static int reports(Random random, IntPredicate clicks, boolean visible) {
        TrapDraws draws = new TrapDraws();
        int reports = 0;
        int shownAt = -1;
        for (int tick = 1; tick <= 40_000_000; tick++) {
            double chance = tick % 50 < 25 ? 1D / 15D : 1D / 40D;
            draws.lot(tick, chance);
            if (random.nextDouble() < chance) {
                shownAt = tick;
            }
            draws.tick(tick);
            if (clicks.test(tick)) {
                int age = tick - shownAt;
                reports += draws.click(age < TrapDraws.AGES ? age : -1, false, visible) > 0 ? 1 : 0;
            }
        }
        return reports;
    }
}
