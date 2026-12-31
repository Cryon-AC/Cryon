package com.rajozost.anticheat.core.check.packetorder;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.sim.SwapSimulation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A fall made up in one tick for a mace's smash (docs/checks/packetorder.md), and the same fights without it. */
class MaceKillTest {

    private static final int[] TICK_ENDS = {Protocols.V1_21_2, Protocols.V1_21_5, Protocols.V1_21_11, Protocols.V26_4};
    private static final int[] NO_TICK_ENDS = {Protocols.V1_20_5, Protocols.V1_21};
    private static final int NEVER = Integer.MAX_VALUE;

    private final List<String> raised = new ArrayList<>();

    /** Five minutes; returns the hit with the mace that confirmed {@code check}, or {@link #NEVER}. */
    /** Behind the first seconds of a game, in which TimerA does not judge a 1.14+ client. */
    private static final double WARM = 11_000D;

    private int fight(CheckType check, int protocol, long seed, Consumer<SwapSimulation.Config> tweak) {
        SwapSimulation.Config c = new SwapSimulation.Config();
        c.seed = seed;
        c.ticks = 6000;
        c.protocol = protocol;
        c.fps = new double[]{30D, 60D, 144D, 240D}[(int) (seed % 4)];
        c.jitter = seed % 3 * 2D;
        tweak.accept(c);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        SwapSimulation sim = new SwapSimulation(c, ctx);
        int[] hit = {NEVER};
        ViolationSink sink = v -> {
            raised.add(protocol + ", seed " + seed + ": " + v.check.id() + " " + v.detail);
            if (v.confirmed && v.check == check) {
                hit[0] = Math.min(hit[0], sim.weaponHits);
            }
        };
        ctx.addListeners(new PacketOrderChecks(CheckConfig::defaults, sink));
        ctx.addListeners(new TimerChecks(CheckConfig::defaults, sink));
        sim.run();
        assertTrue(sim.weaponHits > 100, "only " + sim.weaponHits + " hits");
        return hit[0];
    }

    private int latest(CheckType check, int[] protocols, Consumer<SwapSimulation.Config> tweak) {
        int latest = 0;
        for (int protocol : protocols) {
            for (int seed = 0; seed < 4; seed++) {
                latest = Math.max(latest, fight(check, protocol, seed, tweak));
            }
        }
        return latest;
    }

    /** With and without the status packets that let the server take a long move, standing and strafing. */
    @Test
    void caughtOnItsFirstHit() {
        for (int packets : new int[]{0, 5}) {
            for (boolean still : new boolean[]{false, true}) {
                assertEquals(1, latest(CheckType.PACKETORDER_F, TICK_ENDS, c -> {
                    c.fakeFall = packets;
                    c.still = still;
                }));
            }
        }
    }

    /** Tick ends of its own make every packet a tick, and those are ahead of real time. */
    @Test
    void tickEndsOfItsOwnRunAheadOfTime() {
        assertEquals(1, latest(CheckType.TIMER_A, TICK_ENDS, c -> {
            c.firstAttack = WARM;
            c.fakeFall = 5;
            c.fakeTickEnds = true;
        }));
        assertEquals(3, latest(CheckType.TIMER_A, TICK_ENDS, c -> {
            c.firstAttack = WARM;
            c.fakeFall = 0;
            c.fakeTickEnds = true;
        }));
    }

    /** Before 1.21.2 the client does not send its tick ends; one that stands still leaves ticks out. */
    @Test
    void olderClientsRunAheadOfTime() {
        assertEquals(2, latest(CheckType.TIMER_A, NO_TICK_ENDS, c -> {
            c.firstAttack = WARM;
            c.fakeFall = 5;
        }));
        int still = latest(CheckType.TIMER_A, NO_TICK_ENDS, c -> {
            c.firstAttack = WARM;
            c.fakeFall = 5;
            c.still = true;
        });
        assertTrue(still <= 7, "hit " + still);
    }

    @Test
    void theSameFightsWithoutItPass() {
        for (int[] protocols : new int[][]{TICK_ENDS, NO_TICK_ENDS}) {
            for (boolean still : new boolean[]{false, true}) {
                latest(CheckType.PACKETORDER_F, protocols, c -> c.still = still);
            }
        }
        assertEquals("[]", raised.toString());
    }
}
