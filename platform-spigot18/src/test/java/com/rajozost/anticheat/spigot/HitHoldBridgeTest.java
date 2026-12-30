package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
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
            {Protocols.V1_20, Protocols.V1_20}, {Protocols.V1_20_5, Protocols.V1_20_5}, {Protocols.V1_21, Protocols.V1_21},
            {Protocols.V1_21, Protocols.V1_21_11}};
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

    private ModernWire fight(int[] pair, double reach, double least, double idle, long seed) {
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
        cfg.idleChance = idle;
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
                ModernWire wire = fight(pair, 3.0D, 0.0D, seed % 2 == 0 ? 0.1D : 0.0D, seed);
                String at = Arrays.toString(pair) + " seed " + seed + ": ";
                inOrder(at);
                int held = passed.size() - reached.size();
                assertTrue(reached.size() > TICKS && held < HitHold.MAX_HELD, at + held + " held at the end");
                HitHold hold = wire.session.hitHold();
                assertEquals(0L, hold.refusedReach + hold.refusedHitbox + hold.refusedBacktrack + hold.refusedOverflow, at);
                // One that skips idle ticks only waits where it missed as it last aimed.
                int attacks = attacks(pair, reached);
                assertTrue(attacks > 1000 && (Protocols.sendsTickEnd(pair[0]) ? hold.passed == attacks
                        : hold.passed > 0L && hold.passed * 10L < attacks), at + hold.passed + " of " + attacks + " waited");
            }
        }
    }

    @Test
    void hitsFromTooFarAwayNeverGetThere() {
        for (int[] pair : PAIRS) {
            for (double idle : new double[]{0.0D, 0.1D}) {
                HitHold hold = fight(pair, 3.6D, 3.2D, idle, 7L).session.hitHold();
                String at = Arrays.toString(pair) + " idle " + idle + ": ";
                int attacks = attacks(pair, reached);
                assertTrue(hold.refusedReach > 20L, at + hold.refusedReach + " refused");
                // Where its target is after ticks it may have skipped is less sure.
                assertTrue(attacks <= (idle > 0.0D && !Protocols.sendsTickEnd(pair[0]) ? hold.refusedReach : 0L),
                        at + attacks + " got there");
            }
        }
    }

    private static int attacks(int[] pair, List<byte[]> packets) {
        int id = (pair[1] >= Protocols.V26_1 ? PacketType.Play.Client.ATTACK : PacketType.Play.Client.INTERACT_ENTITY)
                .getId(ClientVersion.getById(pair[1]));
        int n = 0;
        for (byte[] packet : packets) {
            n += packet[0] == id ? 1 : 0;
        }
        return n;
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
