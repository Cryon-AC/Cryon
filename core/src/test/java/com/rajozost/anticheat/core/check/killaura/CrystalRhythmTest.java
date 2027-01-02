package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TriggerBotA on end crystals: a 1.21.11 client that places crystals on a block in front of it and breaks each. Client and
 * server tick every 50 ms with their own phase; the server spawns a crystal in the tick after the placing click
 * arrives, between two transactions, and destroys it in the tick after the hit arrives.
 */
class CrystalRhythmTest {

    private static final double TICK = 50D;
    private static final double MS = 1_000_000D;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
    private final Random random = new Random(7);

    /** When the player clicks after placing, in ms after the placing click (NaN: only once it saw the crystal). */
    private interface Hand {
        double hit(double placed, double shown);
    }

    private long at(double ms) {
        return (long) ((ms + 1000D) * MS);
    }

    /** Runs {@code crystals} cycles of {@code hand}; {@code oneWay} ms each way. Returns the longest run. */
    private int fight(int crystals, double oneWay, Hand hand) {
        ctx.clientVersion(at(0), Protocols.V1_21_11);
        ctx.clientTickEnd(at(0));
        ctx.serverJoinGame(at(0), 1);
        ctx.serverPlayerPosLook(at(0), 0.5, 64, 0.5, -90F, 0F, 0);
        ctx.clientFlying(at(1), true, 0.5, 64, 0.5, true, -90F, 0F, false);
        ctx.addListeners(checks);

        double serverPhase = random.nextDouble() * TICK;
        short tx = -1;
        // Clicks wait for the next client tick, packets for the next server tick or the client's next frame.
        double nextPlace = 500D;
        double nextHit = Double.POSITIVE_INFINITY;
        double shown = Double.NaN;
        double placed = Double.NaN;
        double placeArrives = Double.POSITIVE_INFINITY;
        double hitArrives = Double.POSITIVE_INFINITY;
        List<double[]> toClient = new ArrayList<>();
        int id = 100;
        int alive = -1;
        boolean clientHas = false;
        int done = 0;
        int longest = 0;
        double server = serverPhase;
        for (int t = 1; done < crystals && t < crystals * 60 + 100; t++) {
            double clientTick = t * TICK;
            // The server's ticks up to this client tick.
            for (; server < clientTick; server += TICK) {
                boolean spawn = placeArrives <= server && alive < 0;
                boolean destroy = hitArrives <= server && alive >= 0;
                short before = tx--;
                ctx.serverTransaction(at(server), 0, before, false);
                toClient.add(new double[]{server + oneWay, before, 0});
                if (placeArrives <= server) {
                    placeArrives = Double.POSITIVE_INFINITY;
                }
                if (spawn) {
                    alive = ++id;
                    ctx.serverSpawnObject(at(server), alive, ConnectionEvents.OBJECT_ENDER_CRYSTAL, 3 * 32, 64 * 32, 16,
                            0, 0, 0);
                    toClient.add(new double[]{server + oneWay, 0, 1});
                } else if (destroy) {
                    ctx.serverDestroyEntities(at(server), new int[]{alive});
                    alive = -1;
                    hitArrives = Double.POSITIVE_INFINITY;
                }
                short after = tx--;
                ctx.serverTransaction(at(server), 0, after, false);
                toClient.add(new double[]{server + oneWay, after, 0});
            }
            // What arrived is processed before the tick, the answers with it.
            while (!toClient.isEmpty() && toClient.get(0)[0] <= clientTick) {
                double[] p = toClient.remove(0);
                if (p[2] == 0) {
                    ctx.clientTransaction(at(clientTick), 0, (short) p[1], true);
                } else {
                    clientHas = true;
                    shown = p[0];
                    double h = hand.hit(placed, shown);
                    if (Double.isNaN(nextHit) || nextHit == Double.POSITIVE_INFINITY) {
                        nextHit = h;
                    }
                }
            }
            if (nextHit <= clientTick) {
                if (clientHas) {
                    ctx.clientAttack(at(clientTick), id);
                    ctx.clientSwing(at(clientTick));
                    clientHas = false;
                    hitArrives = clientTick + oneWay;
                    nextHit = Double.POSITIVE_INFINITY;
                    nextPlace = clientTick + 2 * oneWay + 60D + random.nextDouble() * 50D;
                    done++;
                } else {
                    // Too early: it swings at the air above the block and clicks again.
                    ctx.clientSwing(at(clientTick));
                    nextHit = clientTick + 120D;
                }
            } else if (nextPlace <= clientTick) {
                placed = nextPlace;
                placeArrives = clientTick + oneWay;
                nextPlace = Double.POSITIVE_INFINITY;
                nextHit = hand.hit(placed, Double.NaN);
                if (Double.isNaN(nextHit)) {
                    nextHit = Double.POSITIVE_INFINITY;
                }
            }
            ctx.clientFlying(at(clientTick) + 1, true, 0.5 + (t & 1) * 0.1, 64, 0.5, false, -90F, 0F, true);
            longest = Math.max(longest, checks.crystalStreak());
        }
        assertEquals(crystals, done);
        return longest;
    }

    @Test
    void auraHittingAtTheSpawnIsFlagged() {
        fight(100, 30D, (placed, shown) -> shown);
        assertTrue(checks.failures(CheckType.TRIGGERBOT_A) >= 3, "failures " + checks.failures(CheckType.TRIGGERBOT_A));
        assertTrue(raised.stream().anyMatch(v -> v.check == CheckType.TRIGGERBOT_A && v.confirmed), raised.toString());
    }

    @Test
    void auraWithAFixedDelayIsFlagged() {
        fight(100, 45D, (placed, shown) -> shown + 100D);
        assertTrue(checks.failures(CheckType.TRIGGERBOT_A) >= 3, "failures " + checks.failures(CheckType.TRIGGERBOT_A));
    }

    /**
     * Clicks in the rhythm of its own placing, spread by 8 ms (the steadiest hands), at rhythms of 60 to 200 ms.
     */
    @Test
    void steadiestRhythmPasses() {
        int longest = fight(20000, 30D, (placed, shown) -> Double.isNaN(shown) ? placed + rhythm(placed)
                + 8D * random.nextGaussian() : Double.NaN);
        assertTrue(checks.crystalsJudged() > 5000, "judged " + checks.crystalsJudged());
        assertTrue(longest < CrystalRhythmCheck.STREAK, "longest " + longest);
        assertEquals(0L, checks.failures(CheckType.TRIGGERBOT_A));
    }

    /** Another rhythm every 60 s: 60 to 200 ms after the placing click. */
    private static double rhythm(double placed) {
        return 60D + (long) (placed / 60_000D) % 29 * 5D;
    }

    /** Waits to see the crystal: 180 ms, spread 25 ms. */
    @Test
    void reactingHandPasses() {
        int longest = fight(3000, 30D, (placed, shown) -> shown + Math.max(120D, 180D + 25D * random.nextGaussian()));
        assertEquals(0L, checks.failures(CheckType.TRIGGERBOT_A));
        assertTrue(longest < CrystalRhythmCheck.STREAK / 2, "longest " + longest);
    }
}
