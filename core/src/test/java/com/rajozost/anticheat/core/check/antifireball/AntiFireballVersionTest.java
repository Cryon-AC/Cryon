package com.rajozost.anticheat.core.check.antifireball;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.AutomationSimulation;
import com.rajozost.anticheat.core.tracking.Fireballs;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AntiFireball on 1.9+ clients: each release's flight, its ticks without a packet, and what it still cannot pick. */
class AntiFireballVersionTest {

    private static final int V26_4 = 778;
    private static final long MS = 1_000_000L;
    /** Fireball feet that centre it on the eye (64 + 1.62). */
    private static final int EYE_Y = (int) (65.12D * 32.0D);

    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final AntiFireballChecks checks = new AntiFireballChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;
    private double x = 0.05D;
    private boolean looked;
    private short nextTransaction = -1;

    private void join(int protocol) {
        player.clientVersion(0, protocol);
        if (Protocols.sendsTickEnd(protocol)) {
            player.clientTickEnd(0);
        }
        player.addTickListener(checks);
        player.serverJoinGame(0, 1);
        player.serverGameMode(0, 0);
        exchange();
        for (int i = 0; i < 25; i++) {
            tick();
        }
    }

    private void exchange() {
        player.serverTransaction(t, 0, nextTransaction, false);
        player.clientTransaction(t, 0, nextTransaction--, true);
    }

    /**
     * Steps from side to side, so every tick has a packet, and looks only when it turned (1.17+: another is a use's). The
     * server's transaction of the tick is answered in it.
     */
    private void tick() {
        exchange();
        x = -x;
        player.clientFlying(t, true, 0.5D + x, 64.0D, 0.5D, !looked, 0.0F, 0.0F, true);
        looked = true;
        t += 50 * MS;
    }

    /** Ticks without a flying packet; the server's transactions are still answered. */
    private void still(int ticks) {
        for (int i = 0; i < ticks; i++) {
            exchange();
            t += 50 * MS;
        }
    }

    private void spawn(int id, int type, double z, int speedZ) {
        player.serverSpawnObject(t, id, type, 16, EYE_Y, (int) (z * 32.0D), 0, 0, speedZ);
        exchange();
    }

    private void hit(int id) {
        player.clientAttack(t, id);
        player.clientSwing(t);
        tick();
    }

    @ParameterizedTest
    @ValueSource(ints = {Protocols.V1_9, Protocols.V1_12, Protocols.V1_16_2, Protocols.V1_20_5, Protocols.V1_21,
            Protocols.V1_21_2, Protocols.V1_21_9, Protocols.V1_21_11, V26_4})
    void reachAndTheUnpickableOnesAsOn18(int protocol) {
        join(protocol);
        spawn(10, Fireballs.LARGE, 4.9D, -800);
        hit(10);
        assertEquals(1, checks.judged());
        assertEquals(0, checks.failures(CheckType.ANTIFIREBALL_A));
        // 5.0 is the limit (0.5 + 3.0 + 1.5) and no tick has moved it yet.
        spawn(11, Fireballs.LARGE, 5.5D, -800);
        hit(11);
        spawn(12, Fireballs.LARGE, 8.0D, -800);
        hit(12);
        assertEquals(2, checks.failures(CheckType.ANTIFIREBALL_A));
        assertTrue(raised.get(1).confirmed, raised.toString());
        spawn(13, Fireballs.SMALL, 3.0D, -800);
        hit(13);
        assertEquals(1, checks.failures(CheckType.ANTIFIREBALL_B));
    }

    @Test
    void theStartingSpeedOf121BringsItIntoReachEarlier() {
        // From 5.5: 0.1, 0.19 and 0.2755 in three ticks on 1.21, 0, 0.095 and 0.18525 before.
        join(Protocols.V1_21);
        spawn(10, Fireballs.LARGE, 5.5D, -800);
        tick();
        tick();
        tick();
        hit(10);
        assertEquals(1, checks.judged());
        assertEquals(0, checks.failures(CheckType.ANTIFIREBALL_A));
    }

    @Test
    void aSecondWithoutPacketsCoversWhereItCanHaveFlown() {
        join(Protocols.V1_12);
        spawn(10, Fireballs.LARGE, 9.0D, -800);
        tick();
        // Ten ticks standing still: 4.95 closer by then.
        still(10);
        hit(10);
        assertEquals(1, checks.judged());
        assertEquals(0, checks.failures(CheckType.ANTIFIREBALL_A));
        spawn(11, Fireballs.LARGE, 20.0D, -800);
        tick();
        still(5);
        hit(11);
        assertEquals(1, checks.failures(CheckType.ANTIFIREBALL_A), "five ticks do not bring it that far");
    }

    /** Players and modules against 5 minutes of fireballs, per flight and with ticks left out. */
    @ParameterizedTest
    @ValueSource(ints = {Protocols.V1_12, Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_4, Protocols.V1_21_11,
            V26_4})
    void byHandNothingAndAModuleIsConfirmed(int protocol) {
        for (AutomationSimulation.Module module : new AutomationSimulation.Module[]{AutomationSimulation.Module.NONE,
                AutomationSimulation.Module.ANTIFIREBALL, AutomationSimulation.Module.ANTIFIREBALL_NO_ROTATE}) {
            for (boolean tickEnd : new boolean[]{true, false}) {
                AutomationSimulation.Config c = new AutomationSimulation.Config();
                c.seed = 11;
                c.protocol = protocol;
                c.tickEnd = tickEnd;
                c.mouseShare = 0.85D;
                c.pingMs = 120;
                c.jitterMs = 30;
                c.durationMs = 300_000;
                c.activity = AutomationSimulation.Activity.FIREBALLS;
                c.module = module;
                List<Violation> found = new ArrayList<>();
                PlayerContext viewer = new PlayerContext(UUID.randomUUID(), "t");
                AntiFireballChecks judge = new AntiFireballChecks(CheckConfig::defaults, found::add);
                viewer.addTickListener(judge);
                new AutomationSimulation(c, viewer).run();
                assertTrue(judge.judged() > 30, protocol + " " + module + ": " + judge.judged());
                if (module == AutomationSimulation.Module.NONE) {
                    assertTrue(found.isEmpty(), protocol + ": " + found);
                } else {
                    assertTrue(found.stream().anyMatch(v -> v.confirmed), protocol + " " + module);
                }
            }
        }
    }
}
