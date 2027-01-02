package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BoxList;
import com.rajozost.anticheat.core.movement.ModernBlocks;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.version.Protocols;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A 1.9+ client on a 1.8 server walks into a boat that the server no longer has there. The world of these tests has no
 * boat at any time, as the server's has none when it judges the tick.
 */
class ShownBoatsTest {

    private static final int[] CLIENTS = {Protocols.V1_9, Protocols.V1_12, Protocols.V1_16_2, Protocols.V1_21,
        Protocols.V1_21_5, Protocols.V1_21_11};
    private static final int BOAT = 9;
    private static final double HALF = 0.6875D;
    private static final double HEIGHT = 0.5625D;
    /** It lies on a slab: too high to step onto. */
    private static final double LIES = 0.5D;
    /** Ticks from what the server writes to the client's answer. */
    private static final int LAG = 6;
    private static final double START = 0.5D;
    private static final double FAR = 1.0E6D;
    /** Some stops look like another key: each is tried at boats this many steps apart. */
    private static final int PLACES = 8;
    private static final double STEP = 3.0D / 32.0D;

    private static final class Client {
        private final List<String> failures = new ArrayList<>();
        private final PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
            if (v.check == CheckType.PREDICTION_A) {
                failures.add(v.detail);
            }
        });
        private final PlayerContext ctx = new PlayerContext(new UUID(0, 1), "t");
        private final PlayerPhysics p = new PlayerPhysics();
        private final BoxList solids = new BoxList();
        private final BlockStates with;
        /** What the client shows, and where that is on its way to. */
        private double boatZ = FAR;
        private double toZ;
        private int steps;
        private long nanos = 1_000_000_000L;
        private short sent = -1;
        private short answered = -1;
        private int tick;

        Client(int protocol) {
            ClientHasteTest.World world = new ClientHasteTest.World();
            ctx.clientVersion(0L, protocol);
            ctx.addListeners(checks);
            ctx.addTickListener((pc, n) -> checks.drain(world));
            ctx.serverJoinGame(0L, 1);
            p.x = START;
            p.z = START;
            p.onGround = true;
            BlockStates blocks = new ModernBlocks().of(world, protocol, 0);
            with = (BlockStates) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {BlockStates.class},
                    (self, method, arguments) -> method.getName().equals("solids") ? solids
                            : method.invoke(blocks, arguments));
        }

        /** {@code ticks} of a client that walks on towards larger z, or stands; {@code rise}: a cheat's motion up. */
        void run(int ticks, boolean walks, double rise) {
            for (int i = 0; i < ticks; i++, tick++) {
                ctx.serverTransaction(nanos, 0, sent--, false);
                if (tick >= LAG) {
                    ctx.clientTransaction(nanos + 1L, 0, answered--, true);
                }
                if (steps > 0) {
                    boatZ += (toZ - boatZ) / steps--;
                }
                solids.clear();
                solids.add(START - HALF, LIES, boatZ - HALF, START + HALF, LIES + HEIGHT, boatZ + HALF);
                if (rise > 0.0D) {
                    p.motionY = rise;
                }
                p.yaw = tick % 2;
                p.tick(with, walks ? 1 : 0, 0, false, false);
                nanos += 50_000_000L;
                ctx.clientFlying(nanos, true, p.x, p.y, p.z, true, p.yaw, 0.0F, p.onGround);
            }
        }

        /** The server's boat is at {@code z}, and the client has it there. */
        void boat(double z) {
            ctx.serverSpawnObject(nanos, BOAT, 1, (int) (START * 32.0D), (int) (LIES * 32.0D), (int) (z * 32.0D), 0,
                    0, 0);
            boatZ = z;
        }
    }

    private static void removed(Client c, double z, String client) {
        c.boat(z);
        c.run(40, true, 0.0D);
        assertEquals(z - HALF - 0.3D, c.p.z, 1.0E-6D, client);
        c.ctx.serverDestroyEntities(c.nanos, new int[] {BOAT});
        c.run(LAG, true, 0.0D);
        c.boatZ = FAR;
        c.run(20, true, 0.0D);
    }

    @Test
    void oneJustRemovedStillStopsTheClient() {
        for (int protocol : CLIENTS) {
            for (int k = 0; k < PLACES; k++) {
                Client t = new Client(protocol);
                removed(t, 3.0D + k * STEP, protocol + "");
                assertTrue(t.failures.isEmpty(), protocol + " " + k + ": " + String.join("\n", t.failures));
            }
        }
    }

    @Test
    void whoStaysInTheAirAfterwardsIsCaught() {
        for (int protocol : CLIENTS) {
            Client t = new Client(protocol);
            removed(t, 3.0D, protocol + "");
            assertCaught(t, protocol, protocol + "");
        }
    }

    /** As often as one that never saw a boat. */
    private static void assertCaught(Client t, int protocol, String client) {
        Client alone = new Client(protocol);
        alone.run(40, true, 0.0D);
        alone.run(20, true, 0.1D);
        t.run(20, true, 0.1D);
        assertTrue(t.failures.size() >= 3, client + " " + t.failures.size());
        assertEquals(alone.failures.size(), t.failures.size(), client);
    }

    /** It rode the boat to {@code z}; the server has it behind the client, where nothing stands in the way. */
    private static void gotOff(Client c, double z, boolean placedAtOnce) {
        c.boat(-6.0D);
        c.run(10, false, 0.0D);
        c.ctx.serverAttachEntity(c.nanos, 1, BOAT);
        c.run(LAG + 20, false, 0.0D);
        c.boatZ = z;
        c.ctx.serverAttachEntity(c.nanos, 1, -1);
        if (placedAtOnce) {
            c.ctx.serverEntityRelativeMove(c.nanos, BOAT, 0, 0, 0, true);
        }
        c.run(LAG, false, 0.0D);
        if (!placedAtOnce) {
            c.run(20, true, 0.0D);
            c.ctx.serverEntityRelativeMove(c.nanos, BOAT, 0, 0, 0, true);
            c.run(LAG, true, 0.0D);
        }
        c.toZ = -6.0D;
        c.steps = 10;
        c.run(20, true, 0.0D);
    }

    @Test
    void oneTheClientSteeredIsWhereItLeftIt() {
        for (int protocol : CLIENTS) {
            for (int k = 0; k < 2 * PLACES; k++) {
                boolean placedAtOnce = k >= PLACES;
                Client t = new Client(protocol);
                gotOff(t, (placedAtOnce ? 1.6D : 2.5D) + k % PLACES * STEP, placedAtOnce);
                String client = protocol + " " + k + ": ";
                assertTrue(t.failures.isEmpty(), client + String.join("\n", t.failures));
                assertCaught(t, protocol, client);
            }
        }
    }
}
