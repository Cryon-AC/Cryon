package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.rajozost.anticheat.core.sim.VanillaCombatSimulation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which hits of a client on a modern server the server gets, and that it gets everything else in its order. */
class HitHoldBridgeTest {

    /** Client and server. */
    private static final int[][] PAIRS = {{Protocols.V1_21_2, Protocols.V1_21_2}, {Protocols.V1_21_11, Protocols.V1_21_11},
            {Protocols.V1_21_11, Protocols.V1_21_2}, {Protocols.V26_1, Protocols.V26_1},
            {Protocols.V1_20_5, Protocols.V1_20_5}};
    private static final int TICKS = 3000;

    private final List<byte[]> passed = new ArrayList<>();
    private final List<byte[]> reached = new ArrayList<>();

    private ModernWire record(int[] pair) {
        passed.clear();
        reached.clear();
        ModernWire wire = new ModernWire(pair[0], pair[1], 1, violation -> { });
        wire.record(passed, reached);
        return wire;
    }

    private ModernWire fight(int[] pair, double reach, double least, long seed) {
        VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
        cfg.protocol = pair[0];
        cfg.serverProtocol = pair[1];
        cfg.tickEnd = Protocols.sendsTickEnd(pair[0]);
        cfg.seed = seed;
        cfg.baseLatencyMs = 40;
        cfg.jitterMs = 10;
        cfg.ticks = TICKS;
        cfg.reach = reach;
        cfg.minHitDistance = least;
        ModernWire wire = record(pair);
        ModernEncoder encoder = new ModernEncoder(wire, pair[0], seed, false);
        new VanillaCombatSimulation(cfg).run(encoder.events());
        encoder.finish();
        return wire;
    }

    private void inOrder(String at) {
        for (int i = 0; i < reached.size(); i++) {
            assertArrayEquals(passed.get(i), reached.get(i), at + "packet " + i);
        }
    }

    @Test
    void honestHitsAllGetThereInOrder() {
        for (int[] pair : PAIRS) {
            for (long seed = 1; seed <= 4; seed++) {
                ModernWire wire = fight(pair, 3.0D, 0.0D, seed);
                String at = Arrays.toString(pair) + " seed " + seed + ": ";
                inOrder(at);
                int held = passed.size() - reached.size();
                assertTrue(reached.size() > TICKS && held < HitHold.MAX_HELD, at + held + " held at the end");
                HitHold hold = wire.session.hitHold();
                assertEquals(0L, hold.refusedReach + hold.refusedHitbox + hold.refusedBacktrack + hold.refusedOverflow, at);
                assertEquals(Protocols.sendsTickEnd(pair[0]), hold.passed > 100L, at + hold.passed);
            }
        }
    }

    @Test
    void hitsFromTooFarAwayNeverGetThere() {
        for (int[] pair : PAIRS) {
            if (Protocols.sendsTickEnd(pair[0])) {
                HitHold hold = fight(pair, 3.6D, 3.2D, 7L).session.hitHold();
                assertTrue(hold.refusedReach > 20L && hold.passed * 5L < hold.refusedReach,
                        Arrays.toString(pair) + ": " + hold.refusedReach + " refused, " + hold.passed + " passed");
            }
        }
    }

    /** A client that leaves the world in the middle of a tick: what waits goes before its word on that. */
    @Test
    void nothingIsLostWhenTheClientIsConfiguredAgain() {
        ModernWire wire = record(PAIRS[1]);
        long now = System.nanoTime();
        wire.receive(PacketType.Play.Client.CLIENT_TICK_END, now, b -> { });
        wire.receive(PacketType.Play.Client.INTERACT_ENTITY, now, b -> b.writeByte(42).writeByte(1).writeBoolean(false));
        wire.receive(PacketType.Play.Client.ANIMATION, now, b -> b.writeByte(0));
        assertEquals(passed.size() - 2, reached.size());
        // The wire has no CheckService, which SessionRegistry asks to forget the player.
        assertThrows(NullPointerException.class,
                () -> wire.receive(PacketType.Play.Client.CONFIGURATION_ACK, now, b -> { }));
        assertEquals(passed.size(), reached.size());
        inOrder("");
    }
}
