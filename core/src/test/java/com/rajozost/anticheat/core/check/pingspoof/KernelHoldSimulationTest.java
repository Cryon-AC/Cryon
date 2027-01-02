package com.rajozost.anticheat.core.check.pingspoof;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.SimSocket;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PingSpoofC and PingSpoofD on simulated lines, with the kernel's data. */
class KernelHoldSimulationTest {

    private static final int[] PINGS = {20, 70, 150, 250};

    private static NetworkSimulation.Config line(long seed, int ping, boolean v17) {
        NetworkSimulation.Config c = new NetworkSimulation.Config();
        c.seed = seed;
        c.v17 = v17;
        c.socket = new SimSocket();
        c.down.baseMs = c.up.baseMs = ping / 2.0;
        c.down.jitterMs = c.up.jitterMs = 20;
        return c;
    }

    /** A slow computer in a fight of 105 s: its frames run two to four ticks each, and it is always behind. */
    private static NetworkSimulation.Config slow(long seed, int ping, boolean v17, int costMs) {
        NetworkSimulation.Config c = line(seed, ping, v17);
        c.down.loss = c.up.loss = 0.03;
        c.fights = new long[][]{{5_000, 110_000}};
        c.tickCostMs = costMs;
        c.tickSendShare = 0.9D;
        c.drawsAfterTicks = true;
        c.fps = 25;
        return c;
    }

    private static long failures(NetworkSimulation.Config c) {
        return run(c).failures(CheckType.PINGSPOOF_D);
    }

    /** Once: the simulated socket keeps its state. */
    private static PingSpoofChecks run(NetworkSimulation.Config c) {
        PlayerContext player = new PlayerContext(new UUID(1, 2), "alfa");
        PingSpoofChecks checks = new PingSpoofChecks(CheckConfig::defaults, v -> { });
        player.addListeners(checks);
        new NetworkSimulation(c, player).run();
        return checks;
    }

    @Test
    void poorLinesAndSlowComputersPass() {
        for (int ping : PINGS) {
            for (boolean v17 : new boolean[]{false, true}) {
                assertEquals(0, failures(line(1, ping, v17)), ping + " ms, 1.7: " + v17);
                NetworkSimulation.Config lossy = line(2, ping, v17);
                lossy.down.loss = lossy.up.loss = 0.04;
                lossy.fps = 25;
                assertEquals(0, failures(lossy), "loss, " + ping + " ms, 1.7: " + v17);
                for (int costMs : new int[]{25, 40, 48}) {
                    assertEquals(0, failures(slow(1, ping, v17, costMs)), costMs + " ms ticks, " + ping + " ms, 1.7: " + v17);
                }
            }
        }
    }

    /**
     * A computer that stops altogether again and again (too little memory, too much to do): its kernel acknowledges, and the
     * first frame after each stop runs the ticks that are due while the network thread still reads what came meanwhile.
     */
    @Test
    void computersThatStopAltogetherPass() {
        for (int ping : new int[]{4, 20, 70, 150}) {
            for (int stopMs : new int[]{200, 400, 600}) {
                for (int everyMs : new int[]{900, 1_300, 2_500}) {
                    NetworkSimulation.Config c = line(4, ping, false);
                    c.down.jitterMs = c.up.jitterMs = ping > 4 ? 5 : 1;
                    c.freezes = new long[(int) (c.durationMs - 5_000) / everyMs][];
                    for (int i = 0; i < c.freezes.length; i++) {
                        long from = 5_000L + i * everyMs + 37L * i % 150;
                        c.freezes[i] = new long[]{from, from + stopMs};
                    }
                    c.freezesReader = true;
                    c.socket.everyMs = 50; // most answers come before a sample: those after the stops are the ones judged
                    assertEquals(0, failures(c), ping + " ms, " + stopMs + " ms every " + everyMs);
                }
            }
        }
    }

    /** 1.7 gathers small packets in its socket for a round trip, which may hide a hold but never makes one. */
    @Test
    void heldTransactionsFail() {
        for (int ping : PINGS) {
            for (boolean v17 : ping > 50 ? new boolean[]{false} : new boolean[]{false, true}) {
                NetworkSimulation.Config c = line(3, ping, v17);
                c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                c.cheatMs = 200;
                assertTrue(failures(c) > 0, ping + " ms, 1.7: " + v17);
            }
        }
    }

    /** Vanilla's clock may run 1 % slow, so TimerB lets it: over a fight it may not hide a hold. */
    @Test
    void aSlowTimerDoesNotHideHolds() {
        for (int ping : PINGS) {
            NetworkSimulation.Config c = line(5, ping, false);
            c.down.jitterMs = c.up.jitterMs = 5;
            c.cheat = NetworkSimulation.Cheat.BACKTRACK_ON_HIT;
            c.cheatMs = 200;
            c.timerSpeed = 0.995D;
            assertTrue(failures(c) > 0, ping + " ms");
        }
    }

    /**
     * Tabbed out, a client's frames can stay in step with the server's ticks for minutes, or with the transactions of a
     * server that writes one every other tick: all of them wait alike, up to a whole frame.
     */
    @Test
    void framesInStepWithTheServerPass() {
        for (int fps : new int[]{5, 10, 20}) {
            for (int serverTickMs : new int[]{50, 100}) {
                for (long seed = 1; seed <= 12; seed++) {
                    NetworkSimulation.Config c = line(seed, 4 + (int) seed * 5, false);
                    c.down.jitterMs = c.up.jitterMs = 1;
                    c.fights = new long[0][];
                    c.fps = fps;
                    c.steadyFrames = true;
                    c.serverTickMs = serverTickMs;
                    String name = fps + " fps, a server tick of " + serverTickMs + " ms, seed " + seed;
                    PingSpoofChecks checks = run(c);
                    assertEquals(0, checks.failures(CheckType.PINGSPOOF_C), name);
                    assertEquals(0, checks.failures(CheckType.PINGSPOOF_D), name);
                }
            }
        }
    }

    /** A proxy or an accelerator acknowledges for the player, and the line behind it stops now and then. */
    @Test
    void linesBehindAnotherMachinePass() {
        for (int behindMs : new int[]{5, 9, 13, 35, 60, 100, 160}) {
            for (long seed = 1; seed <= 3; seed++) {
                NetworkSimulation.Config c = line(seed, behindMs + 10, false);
                c.socket.relayMs = 10;
                c.down.burstsPerSecond = 0.8;
                c.down.burstMaxMs = 900;
                PingSpoofChecks checks = run(c);
                assertEquals(0, checks.failures(CheckType.PINGSPOOF_C), "C, " + behindMs + " ms, seed " + seed);
                assertEquals(0, checks.failures(CheckType.PINGSPOOF_D), "D, " + behindMs + " ms, seed " + seed);
            }
        }
    }

    /** Every answer held from the first tick in the world on: the ping at login shows whose machine acknowledges. */
    @Test
    void answersHeldFromTheLoginOnFail() {
        for (int ping : PINGS) {
            for (int jitter : new int[]{1, 20}) {
                NetworkSimulation.Config c = line(4, ping, false);
                c.down.jitterMs = c.up.jitterMs = jitter;
                c.cheat = NetworkSimulation.Cheat.PINGSPOOF;
                c.cheatMs = 150;
                c.durationMs = 200_000;
                String name = ping + " ms, jitter " + jitter;
                PingSpoofChecks checks = run(c);
                assertTrue(checks.failures(CheckType.PINGSPOOF_F) > 0, "F, " + name);
                // The ping at login is above the kernel's on a line this unsteady: F needs no kernel.
                assertTrue(jitter > 1 || checks.failures(CheckType.PINGSPOOF_C) > 0, "C, " + name);
            }
        }
    }

    /** A router that sends bare acknowledgements past an upload: the ticks wait in it for seconds, the kernel's do not. */
    @Test
    void uploadsThatAcknowledgementsPassPass() {
        for (int ping : new int[]{8, 40, 120}) {
            for (boolean rests : new boolean[]{false, true}) {
                for (long seed = 1; seed <= 3; seed++) {
                    NetworkSimulation.Config c = line(seed, ping, false);
                    c.down.jitterMs = c.up.jitterMs = 5;
                    c.socket.acksPass = true;
                    c.durationMs = 120_000;
                    c.fights = new long[][]{{15_000, 30_000}, {40_000, 60_000}, {70_000, 110_000}};
                    c.up.shareDepthMs = 200;
                    c.up.shareEveryMs = 15_000;
                    c.up.shareOnMs = 6_000;
                    if (rests) {
                        c.protocol = 340;
                        c.stepping = true;
                        c.restsAim = true;
                        c.fightIdleShare = 0.3D;
                    }
                    assertEquals(0, failures(c), ping + " ms, rests: " + rests + ", seed " + seed);
                }
            }
        }
    }
}
