package com.rajozost.anticheat.core.check.refill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.sim.ArmourSimulation;
import com.rajozost.anticheat.core.sim.ArmourSimulation.Config;
import com.rajozost.anticheat.core.sim.ArmourSimulation.Way;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.function.Consumer;

/** RefillF against a client that reads its mouse once a tick: pieces changed by clicks, shift-clicks and the drop key. */
class ArmourShiftTest {

    private static final int PLAYERS = 12;

    private int flags;
    private int confirmed;

    private void play(int protocol, int seed, Consumer<Config> tweak) {
        Config c = new Config();
        c.seed = seed;
        c.jitter = seed % 3 * 5D;
        c.oneWay = 5D + seed % 4 * 30D;
        tweak.accept(c);
        flags = 0;
        confirmed = 0;
        PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
        ArmourSimulation sim = new ArmourSimulation(c, player);
        player.addListeners(new ArmourClickChecks(CheckConfig::defaults, v -> {
            flags++;
            confirmed = v.confirmed && confirmed == 0 ? sim.changed : confirmed;
        }));
        player.clientVersion(0, protocol);
        sim.run();
    }

    /** The client shows no packet for an idle tick from 1.9 on. */
    @Test
    void piecesChangedAtOnceAreCaught() {
        for (Way way : new Way[] {Way.CLICKS, Way.SHIFT, Way.DROP}) {
            for (int seed = 1; seed <= PLAYERS; seed++) {
                boolean old = seed % 3 != 0;
                play(old ? 47 : 754, seed, c -> {
                    c.way = way;
                    c.module = true;
                    c.idlePackets = old;
                    c.visits = 60;
                });
                assertTrue(confirmed > 0 && confirmed <= 30, way + ", player " + seed + ": " + confirmed);
            }
        }
    }

    /** A whole set put on at once, with no worn piece to take off. */
    @Test
    void aSetPutOnAtOnceIsCaught() {
        for (int seed = 1; seed <= PLAYERS; seed++) {
            play(47, seed, c -> {
                c.way = Way.PUT_ON;
                c.module = true;
                c.pieceMinMs = 0;
                c.pieceMaxMs = 0;
            });
            assertTrue(confirmed > 0, "player " + seed);
        }
    }

    /** Quick hands at 12 frames a second with frames that hang, and with a clicker held down all the way. */
    @Test
    void handsPass() {
        for (Way way : Way.values()) {
            for (double cps : new double[] {0D, 12D, 25D, 200D}) {
                for (int seed = 1; seed <= PLAYERS; seed++) {
                    boolean slow = seed % 2 == 0;
                    play(47, seed, c -> {
                        c.way = way;
                        c.cps = cps;
                        c.bitsPerSecond = slow ? 10D : 16D;
                        c.fps = slow ? 12D : 144D;
                        c.hangs = 2D;
                    });
                    assertEquals(0, flags, way + ", " + cps + " clicks a second, player " + seed);
                }
            }
        }
    }
}
