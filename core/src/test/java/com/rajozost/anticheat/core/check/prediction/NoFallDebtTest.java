package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

/**
 * A 1.8.9 client walks off a pillar and falls to the floor. Legit: nothing fails, nothing is owed. NoFall (on-ground
 * claimed in the fall): GroundSpoofA fails and the landing owes the damage 1.8.9 deals for the real fall, minus what
 * the server dealt at the false claims.
 */
class NoFallDebtTest {

    /** Stone floor (top at y=0), a stone pillar at (0, 0..h-1, 0), optionally slime as the floor. */
    static final class Tower implements PredictionWorld {
        final int height;
        final int floor;
        final int protocol;

        Tower(int height, int floor, int protocol) {
            this.height = height;
            this.floor = floor;
            this.protocol = protocol;
        }

        @Override
        public int protocol() {
            return protocol;
        }

        @Override
        public int state(int x, int y, int z) {
            if (y < 0) {
                return y == -1 ? floor << 4 : 1 << 4;
            }
            return x == 0 && z == 0 && y < height ? 1 << 4 : 0;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }

        @Override
        public int depthStrider() {
            return 0;
        }
    }

    enum Mode { LEGIT, SPOOF_ALL, SPOOF_ONCE, SPOOF_OMITTED }

    static final class Result {
        final List<Violation> violations = new ArrayList<>();
        final List<int[]> debts = new ArrayList<>();
        long owed;
        double fallen;
    }

    static Result run(int height, int floor, Mode mode) {
        return run(height, floor, mode, Protocols.V1_8);
    }

    static Result run(int height, int floor, Mode mode, int protocol) {
        return run(height, floor, mode, protocol, Protocols.V1_8);
    }

    static Result run(int height, int floor, Mode mode, int protocol, int server) {
        Tower w = new Tower(height, floor, protocol);
        Result r = new Result();
        PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, r.violations::add);
        checks.setFallDebt((damage, fallen, jumpBoost) -> {
            r.debts.add(new int[]{damage, jumpBoost});
            r.fallen = fallen;
        });
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.addListeners(checks);
        ctx.addTickListener((p, nanos) -> checks.drain(w));
        if (server != Protocols.V1_8) {
            ctx.serverVersion(0L, server);
        }
        ctx.serverJoinGame(0L, 1);
        if (Protocols.newerThan18(protocol)) {
            ctx.clientVersion(0L, protocol);
        }
        PlayerPhysics client = new PlayerPhysics();
        client.x = 0.5;
        client.y = height;
        client.z = 0.5;
        client.onGround = true;
        client.moveSpeed = 0.1F;
        long nanos = 1_000_000_000L;
        boolean spoofed = false;
        double sentX = 0.5;
        double sentY = height;
        double sentZ = 0.5;
        double lastX = 0.5;
        double lastY = height;
        double lastZ = 0.5;
        boolean lastReported = true;
        for (int i = 0; i < 200; i++) {
            // Stand still for a few ticks, walk off the pillar towards +z, stand still after landing.
            int forward = i >= 5 && client.z < 3.0 ? 1 : 0;
            client.yaw = 0.0F;
            client.airSprinting = false;
            client.sprinting = false;
            client.sneaking = false;
            client.jumpTicks = 0;
            client.tick(w, forward, 0, false, false);
            boolean reported = client.onGround;
            boolean hasPos = true;
            if (!client.onGround && client.motionY < -0.5) {
                if (mode == Mode.SPOOF_ALL || (mode == Mode.SPOOF_ONCE && !spoofed)) {
                    reported = true;
                    spoofed = true;
                } else if (mode == Mode.SPOOF_OMITTED && i % 4 == 0) {
                    // A packet NoFall that hides the claim from GroundSpoof: on-ground in a look-only packet.
                    reported = true;
                    hasPos = false;
                }
            }
            if (hasPos) {
                sentX = client.x;
                sentY = client.y;
                sentZ = client.z;
            }
            if (protocol != Protocols.V1_8) {
                ctx.serverTransaction(nanos - 40_000_000L, 0, (short) (-1 - i), false);
                ctx.clientTransaction(nanos - 30_000_000L, 0, (short) (-1 - i), true);
            }
            // A 1.9+ client sends its look only when it turned, and nothing in an idle tick.
            boolean moved = sentX != lastX || sentY != lastY || sentZ != lastZ || i == 0;
            if (protocol == Protocols.V1_8 || moved || reported != lastReported) {
                ctx.clientFlying(nanos, hasPos && moved || protocol == Protocols.V1_8 && hasPos, sentX, sentY, sentZ,
                        protocol == Protocols.V1_8 || i == 0, 0.0F, 0.0F, reported);
            }
            lastX = sentX;
            lastY = sentY;
            lastZ = sentZ;
            lastReported = reported;
            nanos += 50_000_000L;
        }
        r.owed = checks.owedDamage();
        return r;
    }

    private static long count(Result r, CheckType type) {
        return r.violations.stream().filter(v -> v.check == type).count();
    }

    @Test
    void legitFallOwesNothing() {
        Result r = run(20, 1, Mode.LEGIT);
        assertEquals(0, r.violations.size(), r.violations.toString());
        assertEquals(0, r.owed);
    }

    @Test
    void noFallOwesTheRealFall() {
        Result r = run(20, 1, Mode.SPOOF_ALL);
        assertTrue(count(r, CheckType.GROUNDSPOOF_A) > 5, r.violations.toString());
        assertEquals(0, count(r, CheckType.GROUNDSPOOF_B));
        // 1.8.9 updateFallState does not add the landing tick's own move: 20 blocks count as 18.77, ceil(15.77) = 16.
        // The first claim came after 1.15 blocks, so the server dealt nothing: the landing owes all 16.
        assertEquals(1, r.debts.size());
        assertEquals(16, r.debts.get(0)[0]);
        assertEquals(18.773, r.fallen, 0.001);
    }

    @Test
    void oneClaimPerFallOwesTheRest() {
        Result r = run(20, 1, Mode.SPOOF_ONCE);
        assertEquals(1, count(r, CheckType.GROUNDSPOOF_A), r.violations.toString());
        // One claim confirms: a NoFall that spaces its claims by its falls never reaches a second failure in time.
        assertTrue(r.violations.get(0).confirmed, r.violations.toString());
        assertEquals(1, r.debts.size());
        int owed = r.debts.get(0)[0];
        // The landing dealt ceil(rest - 3) already; together with the debt the player takes the 17 of the real fall.
        assertTrue(owed > 0 && owed < 17, "owed " + owed);
    }

    @Test
    void omittedClaimsAreCaughtAndOwed() {
        Result r = run(20, 1, Mode.SPOOF_OMITTED);
        // The left-out positions claim a move under 0.03 in a fall of 0.5+ per tick: PredictionA; the fall is owed.
        assertTrue(count(r, CheckType.PREDICTION_A) > 0, r.violations.toString());
        assertEquals(1, r.debts.size(), r.violations.toString());
        assertTrue(r.debts.get(0)[0] > 0);
    }

    /** The server deals the fall, so a 1.9+ client owes what a 1.8.9 one does. */
    @Test
    void newerClientsOweTheRealFall() {
        for (int protocol : new int[]{Protocols.V1_9, Protocols.V1_12, Protocols.V1_14, Protocols.V1_18_2,
                Protocols.V1_21, Protocols.V1_21_5}) {
            Result legit = run(20, 1, Mode.LEGIT, protocol);
            assertEquals(0, legit.violations.size(), protocol + " " + legit.violations);
            assertEquals(0, legit.owed, "protocol " + protocol);
            Result spoof = run(20, 1, Mode.SPOOF_ALL, protocol);
            assertTrue(count(spoof, CheckType.GROUNDSPOOF_A) > 5, protocol + " " + spoof.violations);
            assertEquals(1, spoof.debts.size(), "protocol " + protocol);
            assertEquals(16, spoof.debts.get(0)[0], "protocol " + protocol);
        }
    }

    /** From 1.21.5 on the landing's own move counts: all 20 blocks, less three. */
    @Test
    void newerServersCountTheWholeFall() {
        for (int[] v : new int[][] {{Protocols.V1_20_5, 16}, {Protocols.V1_21_4, 16}, {Protocols.V1_21_5, 17},
                {Protocols.V1_21_11, 17}}) {
            Result legit = run(20, 1, Mode.LEGIT, Protocols.V1_21_11, v[0]);
            assertEquals(0, legit.owed, "server " + v[0]);
            Result spoof = run(20, 1, Mode.SPOOF_ALL, Protocols.V1_21_11, v[0]);
            assertEquals(1, spoof.debts.size(), "server " + v[0] + " " + spoof.violations);
            assertEquals(v[1], spoof.debts.get(0)[0], "server " + v[0]);
        }
    }

    @Test
    void slimeTakesNoDamage() {
        Result r = run(20, 165, Mode.SPOOF_ALL);
        assertTrue(count(r, CheckType.GROUNDSPOOF_A) > 5);
        assertEquals(0, r.owed);
    }
}
