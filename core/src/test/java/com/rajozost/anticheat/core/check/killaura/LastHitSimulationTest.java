package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.killaura.LastHitSim.Attacker;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** KillAuraL in {@link LastHitSim}: no legitimate player ever fails, whatever its release, ping or aim; an aura does. */
class LastHitSimulationTest {

    /** 1.9, 1.11, 1.12.2, 1.13.2, 1.14.4, 1.16.5, 1.20.1, 1.21.1, 1.21.4, 1.21.11. */
    private static final int[] RELEASES = {Protocols.V1_9, Protocols.V1_11, 340, 404, 498, 754, Protocols.V1_20,
            Protocols.V1_21, Protocols.V1_21_4, Protocols.V1_21_11};

    private static LastHitSim sim(int protocol, Attacker who, double rtt, double jitter, long seed) {
        LastHitSim s = new LastHitSim();
        s.protocol = protocol;
        s.attacker = who;
        s.rttMs = rtt;
        s.jitterMs = jitter;
        s.seed = seed;
        return s;
    }

    private static void legit(int protocol, double[] rtts, int seeds) {
        long copyHits = 0;
        long clicks = 0;
        for (Attacker who : new Attacker[]{Attacker.LEGIT, Attacker.LEGIT_AT_CLONE}) {
            for (double rtt : rtts) {
                for (double jitter : new double[]{0, 30}) {
                    for (long seed = 1; seed <= seeds; seed++) {
                        LastHitSim s = sim(protocol, who, rtt, jitter, seed * 31 + protocol).run();
                        assertEquals(0, s.proven(), () -> who + " " + s.describe() + " " + s.raised);
                        assertEquals(0, s.lostHits, () -> who + " lost a hit " + s.describe());
                        copyHits += s.cloneAttacks;
                        clicks += s.clicks;
                    }
                }
            }
        }
        System.out.printf("KillAuraL sim legit %s: %d clicks, %d on the copy, 0 failures%n", Protocols.name(protocol),
                clicks, copyHits);
        // A player who aims at the copy can hit it when it sticks out: open, never a failure, and the guard gets the hit.
        assertTrue(copyHits > 0, "some legit hit must land on the copy");
    }

    private static void aura(int protocol, double range) {
        int runs = 0;
        int rises = 0;
        for (double rtt : new double[]{20, 100, 250}) {
            for (boolean rotates : new boolean[]{true, false}) {
                for (double speed : new double[]{0.0, 0.2}) {
                    LastHitSim s = sim(protocol, Attacker.AURA, rtt, 10, 1);
                    s.auraRotates = rotates;
                    s.auraRange = range;
                    s.attackerSpeed = speed;
                    boolean newer = Protocols.newerThan18(protocol);
                    // A weak guard lives about a second. Idle ticks a 1.9+ client does not report leave more hits
                    // open: more guards.
                    s.waitTicks = 60;
                    s.behindTicks = newer ? 40 : 20;
                    s.ticks = newer ? 2000 : 800;
                    s.run();
                    assertTrue(s.checks.violations() > 0, () -> "aura not confirmed: " + s.describe());
                    runs++;
                    rises += s.risesToConfirm;
                }
            }
        }
        System.out.printf("KillAuraL sim aura %s, range %.1f: %d of %d confirmed, on average at guard death %.1f%n",
                Protocols.name(protocol), range, runs, runs, (double) rises / runs);
    }

    @Test
    void legitPlayersNeverFail() {
        legit(Protocols.V1_8, new double[]{0, 50, 100, 200, 300}, 3);
    }

    @Test
    void legitPlayersOfEveryReleaseNeverFail() {
        for (int protocol : RELEASES) {
            legit(protocol, new double[]{0, 100, 300}, 2);
        }
    }

    @Test
    void aurasThatTakeTheWeakestAreConfirmed() {
        for (double range : new double[]{3.0, 3.4, 4.2}) {
            aura(Protocols.V1_8, range);
        }
    }

    @Test
    void aurasOfEveryReleaseAreConfirmed() {
        for (int protocol : RELEASES) {
            aura(protocol, 3.0);
        }
    }
}
