package com.rajozost.anticheat.core.check.fastbreak;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.movement.Worn;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * FastBreakA on a modern server with the eyes in and out of water: {@code Entity.updateFluidOnEyes} at the start of a
 * tick, {@code Player.getDestroySpeed} in the next one.
 */
class WetDigTest {

    private static final long TICK = 50_000_000L;
    private static final int SELF = 1;
    private static final int BOTH = ConnectionEvents.DIG_DROPS | ConnectionEvents.DIG_DROPS_BY_HAND;
    private static final int[] RELEASES = {Protocols.V1_20, Protocols.V1_20_3, Protocols.V1_20_5, Protocols.V1_21,
        Protocols.V1_21_2, Protocols.V1_21_11, Protocols.V26_3, Protocols.V26_4};
    /** Water from the floor at 64 up to here. */
    private static final int TOP = 66;
    private static final BlockTable TABLE;
    private static final int STONE;
    private static final int WATER;

    static {
        BlockTable.Builder b = new BlockTable.Builder();
        double[] cube = {0, 0, 0, 1, 1, 1};
        STONE = b.add(cube, cube, 0.6F, 1.0F, 1.0F, 0, 0);
        WATER = b.add(new double[0], new double[0], 0.6F, 1.0F, 1.0F, 8, BlockTable.REPLACEABLE);
        TABLE = b.build();
    }

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final PredictionChecks prediction = new PredictionChecks(CheckConfig::defaults, v -> { });
    private final FastBreakChecks checks = new FastBreakChecks(CheckConfig::defaults, v -> { });
    private final Pool world = new Pool();
    private long nanos;
    private short ping;
    private int protocol;
    private int idle;
    private double y = 64.0D;
    private double sent = 64.0D;
    private boolean wet;
    private float slower = 0.2F;
    private int at;

    private final class Pool implements PredictionWorld {
        int worn;

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public int state(int x, int y, int z) {
            return y < 64 ? STONE : y < TOP ? WATER : 0;
        }

        @Override
        public BlockTable table() {
            return TABLE;
        }

        @Override
        public int protocol() {
            return protocol;
        }

        @Override
        public int worn() {
            return worn;
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
    }

    private WetDigTest client(int protocol) {
        this.protocol = protocol;
        ctx.serverVersion(0L, Math.max(protocol, Protocols.V1_20_5));
        ctx.clientVersion(0L, protocol);
        ctx.serverJoinGame(0L, SELF);
        ctx.serverGameMode(0L, ConnectionEvents.GAME_MODE_SURVIVAL);
        ctx.addListeners(prediction);
        checks.setEyes(prediction.eyes(), prediction::ticksReceived);
        ctx.addListeners(checks);
        wait(40);
        return this;
    }

    private void wait(int ticks) {
        for (int i = 0; i < ticks; i++) {
            endTick(y);
        }
    }

    /** The rest of the client's tick after its dig: its eyes, then its move to {@code to}. */
    private void endTick(double to) {
        double eyes = y + (double) 1.62F - (protocol < Protocols.V1_20_5 ? (double) 0.11111111F : 0.0D);
        wet = eyes < TOP - 1 + (double) (8 / 9.0F);
        y = to;
        if (y != sent || ++idle >= 20 || Protocols.sendsTickEnd(protocol)) {
            idle = 0;
            sent = y;
            ctx.clientFlying(nanos, true, 8.5D, y, 0.5D, true, 0, 90, true);
        }
        nanos += TICK;
        prediction.drain(world, nanos);
    }

    private void answer() {
        ctx.serverTransaction(nanos, 0, --ping, false);
        ctx.clientTransaction(nanos, 0, ping, true);
    }

    private void submergedMiningSpeed(double speed) {
        answer();
        ctx.serverEntityAttribute(nanos, SELF, ConnectionEvents.ATTRIBUTE_SUBMERGED_MINING_SPEED, speed);
        answer();
        slower = (float) speed;
    }

    /** One block; {@code cheats}: as if its eyes were dry; {@code early}: ticks too few. Returns the ticks it took. */
    private int dig(float tool, float hardness, boolean cheats, int early, Random moves) {
        wait(6);
        at++;
        ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
        target(tool, hardness);
        ctx.clientSwing(nanos);
        float progress = 0.0F;
        for (int ticks = 1;; ticks++) {
            float speed = tool;
            if (wet && !cheats) {
                speed = protocol < Protocols.V1_21 ? speed / 5.0F : speed * slower;
            }
            progress += speed / hardness / 30;
            if (progress + early * speed / hardness / 30 >= 1.0F) {
                ctx.clientDigging(nanos, ConnectionEvents.DIG_FINISH);
                target(tool, hardness);
                ctx.clientSwing(nanos);
                endTick(y);
                return ticks;
            }
            ctx.clientSwing(nanos);
            endTick(moves != null && moves.nextInt(8) == 0 ? 64.0D + moves.nextInt(5) * 0.5D : y);
        }
    }

    private void target(float tool, float hardness) {
        ctx.digSpeed(nanos, 7, tool, hardness, BOTH);
        ctx.digTarget(nanos, at, 64, 0, -1, 0, 0);
    }

    @Test
    void everyDigOfAClientPasses() {
        for (int release : RELEASES) {
            WetDigTest t = new WetDigTest().client(release);
            Random random = new Random(release);
            for (int i = 0; i < 400; i++) {
                if (release >= Protocols.V1_21 && random.nextInt(4) == 0) {
                    t.submergedMiningSpeed(random.nextInt(6) * 0.3D + 0.05D);
                }
                t.dig(1 + random.nextInt(9), 0.2F + random.nextInt(40) * 0.05F, false, 0, i < 200 ? random : null);
            }
            t.wait(100);
            assertEquals(400, t.checks.judged());
            assertEquals(0, t.checks.failures(), release + " max x" + t.checks.maxSpeed());
        }
    }

    /** Of a client that does not tell each tick, one more than it said may have run. */
    @Test
    void aTickShortUnderWaterFails() {
        for (int release : RELEASES) {
            WetDigTest t = new WetDigTest().client(release);
            for (int i = 0; i < 10; i++) {
                assertEquals(50, t.dig(5.0F, 5.0F / 3.0F * 0.999F, false, 0, null));
            }
            t.wait(100);
            assertEquals(0, t.checks.failures(), release + " max x" + t.checks.maxSpeed());
            for (int i = 0; i < 10; i++) {
                int early = Protocols.sendsTickEnd(release) ? 1 : 2;
                assertEquals(50 - early, t.dig(5.0F, 5.0F / 3.0F * 0.999F, false, early, null));
            }
            t.wait(100);
            assertEquals(10, t.checks.failures(), release + "");
        }
    }

    @Test
    void diggingInWaterAsOnLandFails() {
        for (int release : RELEASES) {
            WetDigTest t = new WetDigTest().client(release);
            for (int i = 0; i < 10; i++) {
                t.dig(5.0F, 5.0F / 3.0F * 0.999F, true, 0, null);
            }
            t.wait(100);
            assertEquals(10, t.checks.failures(), release + "");
            assertEquals(5.0D, t.checks.maxSpeed(), 0.5D);
        }
    }

    /** Up to 1.20.6 the client reads it off its helmet, from 1.21 on the server's attribute has it. */
    @Test
    void aquaAffinity() {
        for (int release : RELEASES) {
            WetDigTest t = new WetDigTest().client(release);
            if (release < Protocols.V1_21) {
                t.world.worn = Worn.AQUA_AFFINITY;
            } else {
                t.submergedMiningSpeed(1.0D);
            }
            for (int i = 0; i < 10; i++) {
                t.dig(5.0F, 5.0F / 3.0F * 0.999F, true, 0, null);
            }
            t.wait(100);
            assertEquals(0, t.checks.failures(), release + "");
            t.world.worn = 0;
            t.wait(80);
            t.answer();
            t.answer();
            t.wait(80);
            for (int i = 0; release < Protocols.V1_21 && i < 10; i++) {
                t.dig(5.0F, 5.0F / 3.0F * 0.999F, true, 0, null);
            }
            t.wait(100);
            assertTrue(release >= Protocols.V1_21 || t.checks.failures() == 10, release + "");
        }
    }
}
