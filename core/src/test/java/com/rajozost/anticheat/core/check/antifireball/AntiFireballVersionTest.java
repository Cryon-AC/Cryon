package com.rajozost.anticheat.core.check.antifireball;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.AutomationSimulation;
import com.rajozost.anticheat.core.tracking.Fireballs;
import com.rajozost.anticheat.core.version.LowPrecisionVelocity;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Proxy;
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

    @ParameterizedTest
    @ValueSource(ints = {Protocols.V1_21_4, Protocols.V1_21_9})
    void itFliesWithTheSpeedItsReleaseReads(int protocol) {
        join(protocol);
        player.serverSpawnObject(t, 10, Fireballs.LARGE, 16, 2048, 16, 8000, 3080, 0);
        exchange();
        tick();
        player.fireballs().beforePick(Long.MAX_VALUE, 0, 0.0D);
        double x = protocol == Protocols.V1_21_4 ? 1.0D : LowPrecisionVelocity.component(1.0D, 1.0D);
        double y = protocol == Protocols.V1_21_4 ? 0.385D : LowPrecisionVelocity.component(0.385D, 1.0D);
        double grown = (1.0D + 0.1D / Math.sqrt(x * x + y * y)) * (double) 0.95F;
        assertEquals(65.0D + y * grown, player.fireballs().get(10).branchBox(0, new Aabb()).maxY, 1.0E-12);
    }

    @ParameterizedTest
    @ValueSource(ints = {Protocols.V1_20_5, Protocols.V1_21_11, V26_4})
    void aModernServersFireballsAreJudged(int protocol) {
        player.serverVersion(0, protocol);
        join(protocol);
        player.serverSpawnFireball(t, 10, Fireballs.LARGE, 0.5D, 65.12D, 9.0D, 0.0D, 0.0D, -0.1D);
        exchange();
        hit(10);
        assertEquals(1, checks.failures(CheckType.ANTIFIREBALL_A));
        player.serverSpawnFireball(t, 11, Fireballs.LARGE, 0.5D, 65.12D, 9.0D, 0.0D, 0.0D, -0.1D);
        player.serverEntityDelta(t, 11, 0, 0, -5 * 4096, false);
        exchange();
        hit(11);
        assertEquals(2, checks.judged());
        assertEquals(1, checks.failures(CheckType.ANTIFIREBALL_A));
        player.serverSpawnFireball(t, 12, Fireballs.WITHER_SKULL, 0.5D, 65.12D, 3.0D, 0.0D, 0.0D, -0.1D);
        exchange();
        hit(12);
        assertEquals(1, checks.failures(CheckType.ANTIFIREBALL_B));
    }

    /** What a 1.8 server's fireballs are in a modern server's packets: the same places and motions. */
    private static ConnectionEvents modern(PlayerContext viewer) {
        return (ConnectionEvents) Proxy.newProxyInstance(PlayerContext.class.getClassLoader(),
                new Class<?>[]{ConnectionEvents.class}, (proxy, method, a) -> {
                    switch (method.getName()) {
                        case "clientVersion":
                            viewer.serverVersion((long) a[0], Protocols.V1_21);
                            break;
                        case "serverSpawnObject":
                            viewer.serverSpawnFireball((long) a[0], (int) a[1], (int) a[2], (int) a[3] / 32.0D,
                                    (int) a[4] / 32.0D, (int) a[5] / 32.0D, (int) a[6] / 8000.0D, (int) a[7] / 8000.0D,
                                    (int) a[8] / 8000.0D);
                            return null;
                        case "serverEntityRelativeMove":
                            viewer.serverEntityDelta((long) a[0], (int) a[1], (int) a[2] * 128, (int) a[3] * 128,
                                    (int) a[4] * 128, (boolean) a[5]);
                            return null;
                        case "serverEntityTeleport":
                            viewer.serverEntityPosition((long) a[0], (int) a[1], (int) a[2] / 32.0D, (int) a[3] / 32.0D,
                                    (int) a[4] / 32.0D, true, (boolean) a[5]);
                            return null;
                        case "serverEntityVelocity":
                            viewer.serverFireballMotion((long) a[0], (int) a[1], false, (int) a[2] / 8000.0D,
                                    (int) a[3] / 8000.0D, (int) a[4] / 8000.0D);
                            return null;
                        default:
                            break;
                    }
                    return method.invoke(viewer, a);
                });
    }

    @ParameterizedTest
    @ValueSource(ints = {Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_11, V26_4})
    void aModernServersFireballsInFiveMinutes(int protocol) {
        for (AutomationSimulation.Module module : MODULES) {
            fiveMinutes(protocol, true, module, true);
        }
    }

    /** Players and modules against 5 minutes of fireballs, per flight and with ticks left out. */
    @ParameterizedTest
    @ValueSource(ints = {Protocols.V1_12, Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_4, Protocols.V1_21_11,
            V26_4})
    void byHandNothingAndAModuleIsConfirmed(int protocol) {
        for (AutomationSimulation.Module module : MODULES) {
            fiveMinutes(protocol, true, module, false);
            fiveMinutes(protocol, false, module, false);
        }
    }

    private static final AutomationSimulation.Module[] MODULES = {AutomationSimulation.Module.NONE,
            AutomationSimulation.Module.ANTIFIREBALL, AutomationSimulation.Module.ANTIFIREBALL_NO_ROTATE};

    private static void fiveMinutes(int protocol, boolean tickEnd, AutomationSimulation.Module module, boolean modern) {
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
        new AutomationSimulation(c, modern ? modern(viewer) : viewer).run();
        assertTrue(judge.judged() > 30, protocol + " " + module + ": " + judge.judged());
        if (module == AutomationSimulation.Module.NONE) {
            assertTrue(found.isEmpty(), protocol + ": " + found);
        } else {
            assertTrue(found.stream().anyMatch(v -> v.confirmed), protocol + " " + module);
        }
    }
}
