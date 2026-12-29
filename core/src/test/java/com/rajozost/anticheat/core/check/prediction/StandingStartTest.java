package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PredictionA for a player who stands still and then steps or hops a little, on 1.8.9 and 1.9+: the client leaves out positions that
 * hardly moved, so the start is only known to within a slack. A hop's height alone tells it ({@code OpenHeight}), and
 * a step may be no longer than what the hidden moves can have left as motion. A player who really jumps on the spot
 * passes, also under a ceiling, and one who taps a key.
 */
class StandingStartTest {

    private static final long MS = 1_000_000L;
    private static final int EVERY = 30;
    private static final int TICKS = 900;
    /** {protocol, 1: the translator ends every tick}. */
    private static final int[][] CLIENTS = {{Protocols.V1_7_6, 0}, {Protocols.V1_8, 0}, {Protocols.V1_9, 0}, {340, 0},
            {757, 0}, {Protocols.V1_18_2, 0}, {Protocols.V1_21, 0}, {774, 0}, {774, 1}, {778, 1}};
    private static final double[][] HOPS = {
            {0.0625D, 0.0D}, {0.11D, 0.1100013579D, 0.0000013579D}, {0.031D, 0.0005D}, {0.2D, 0.1D},
            {0.02D, 0.01D}, {0.0005D, 0.0002D}, {-0.031D}};
    private static final double JUMP = (double) 0.42F;
    private static final double GRAVITY = 0.08D;
    private static final double DRAG = (double) 0.98F;

    /** Stone up to y=0, optionally a ceiling at y=2 or another height, or a wall from z=1. */
    private static final class World implements PredictionWorld {
        boolean wall;
        boolean ceiling;
        int ceilingY = 2;

        @Override
        public int state(int x, int y, int z) {
            return y < 0 || wall && z >= 1 || ceiling && y == ceilingY ? 1 << 4 : 0;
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

    /** Sends what the client's release sends for a position, 50 ms and a transaction answer per tick. */
    private static final class Client {
        final PlayerContext ctx = new PlayerContext(new UUID(0L, 1L), "p");
        final PredictionChecks prediction;
        final double thresholdSq;
        final boolean skips;
        final Random random = new Random(1L);
        final boolean look;
        long nanos = 1_000 * MS;
        short transaction = -1;
        float yaw;
        double z = 0.5D;
        double sentZ = 0.5D;
        double sentY = Double.NaN;
        boolean sentGround = true;
        int reminder;

        Client(int protocol, boolean tickEnd, boolean look, World world) {
            ViolationSink sink = v -> { };
            this.look = look;
            prediction = new PredictionChecks(CheckConfig::defaults, sink);
            ctx.addListeners(prediction);
            ctx.addTickListener((p, n) -> prediction.drain(world));
            ctx.clientVersion(nanos, protocol);
            if (tickEnd) {
                ctx.clientTickEnd(nanos);
            }
            ctx.serverJoinGame(nanos, 1);
            ctx.serverGameMode(nanos, ConnectionEvents.GAME_MODE_SURVIVAL);
            thresholdSq = Protocols.movementThresholdSquared(protocol);
            skips = Protocols.skipsTicks(protocol, tickEnd);
        }

        void startTick() {
            nanos += 50 * MS;
            ctx.serverTransaction(nanos - 40 * MS, 0, transaction, false);
            ctx.clientTransaction(nanos, 0, transaction, true);
            transaction = transaction == Short.MIN_VALUE ? -1 : (short) (transaction - 1);
            if (look) {
                yaw += (float) (random.nextGaussian() * 3.0D);
            }
            reminder++;
        }

        void extra(double y) {
            nanos += 1000L;
            ctx.clientFlying(nanos, true, 0.5D, y, 0.5D, false, yaw, 0.0F, false);
            sentY = y;
            sentGround = false;
            reminder = 0;
        }

        /** The tick's own packet; {@code force}: the cheat sends the position whatever it moved. */
        void endTick(double y, boolean onGround, boolean force) {
            nanos += 1000L;
            double dy = y - sentY;
            double dz = z - sentZ;
            boolean first = Double.isNaN(sentY);
            boolean moved = first || force || dy * dy + dz * dz > thresholdSq || reminder >= 20;
            if (moved || look || onGround != sentGround || !skips) {
                ctx.clientFlying(nanos, moved, 0.5D, y, z, look || first, yaw, 0.0F, onGround);
            }
            if (moved) {
                sentY = y;
                sentZ = z;
                reminder = 0;
            }
            sentGround = onGround;
        }
    }

    private static Client hops(int[] client, double[] hop, boolean look, boolean extra) {
        Client c = new Client(client[0], client[1] == 1, look, new World());
        for (int i = 0; i < TICKS; i++) {
            c.startTick();
            int left = (EVERY - i % EVERY) % EVERY;
            boolean at = i > EVERY && left == 0;
            double y = 0.0D;
            if (extra && at) {
                for (double offset : hop) {
                    c.extra(offset);
                }
            } else if (!extra && i > EVERY && left > 0 && left <= hop.length) {
                y = hop[hop.length - left];
            }
            boolean hopping = !extra && i > EVERY && left > 0 && left <= hop.length;
            c.endTick(y, !hopping, hopping);
        }
        return c;
    }

    @Test
    void hopsOfAStandingPlayerFailOnEveryRelease() {
        for (int[] client : CLIENTS) {
            for (double[] hop : HOPS) {
                for (int k = 0; k < 4; k++) {
                    PredictionChecks p = hops(client, hop, (k & 1) != 0, (k & 2) != 0).prediction;
                    String what = Protocols.name(client[0]) + (client[1] == 1 ? " tick end" : "") + ", hop " + hop[0]
                            + ((k & 1) != 0 ? ", turning" : ", still") + ((k & 2) != 0 ? ", extra packets" : "");
                    // The first hops may come before the engine knows where the client stands.
                    assertTrue(p.failures() >= (TICKS / EVERY - 2) * 9 / 10, what + ": " + p.failures());
                }
            }
        }
    }

    /** A teleport on its way changes nothing for the client: hops are judged until it answers. */
    @Test
    void hopsWithATeleportOnItsWayFail() {
        Client c = new Client(Protocols.V1_8, false, true, new World());
        int failed = 0;
        for (int i = 0; i < TICKS; i++) {
            c.startTick();
            if (i == EVERY) {
                c.ctx.serverPlayerPosLook(c.nanos, 100.5D, 0.0D, 0.5D, 0.0F, 0.0F, 0);
            }
            boolean hopping = i > EVERY && i % EVERY == EVERY - 1;
            c.endTick(hopping ? 0.0625D : 0.0D, !hopping, hopping);
        }
        failed += c.prediction.failures();
        assertTrue(failed >= (TICKS / EVERY - 2) * 9 / 10, "" + failed);
    }

    /** 1.8.9: a player who stands for 11 ticks and then is {@code step} farther. */
    private static long steps(double step) {
        Client c = new Client(Protocols.V1_8, false, true, new World());
        for (int i = 0; i < TICKS; i++) {
            c.startTick();
            if (i > EVERY && i % 12 == 0) {
                c.z += step;
            }
            c.endTick(0.0D, true, false);
        }
        return c.prediction.failures();
    }

    @Test
    void stepsAfterStandingFail() {
        int steps = (TICKS - EVERY) / 12;
        for (double step : new double[] {0.2D, 0.25D, 0.4D, 1.0D}) {
            assertTrue(steps(step) >= steps * 9 / 10, step + ": " + steps(step) + " of " + steps);
        }
    }

    /** 1.8.9: the walk key tapped for one tick, looking south, every 12 ticks. */
    @Test
    void aTappedKeyPasses() {
        Client c = new Client(Protocols.V1_8, false, false, new World());
        double motion = 0.0D;
        for (int i = 0; i < TICKS; i++) {
            c.startTick();
            if (Math.abs(motion) < 0.005D) {
                motion = 0.0D;
            }
            if (i > EVERY && i % 12 == 0) {
                motion += (double) (0.98F * 0.1F);
            }
            c.z += motion;
            motion *= (double) (0.6F * 0.91F);
            c.endTick(0.0D, true, false);
        }
        assertTrue(c.prediction.judged() > TICKS / 24, "judged " + c.prediction.judged());
        assertEquals(0, c.prediction.failures());
    }

    /** Jumps on the spot (also under a 2-block ceiling). */
    @Test
    void jumpsOnTheSpotPassOnEveryRelease() {
        for (int[] client : CLIENTS) {
            double zeroed = Protocols.newerThan18(client[0]) ? 0.003D : 0.005D;
            for (int k = 0; k < 4; k++) {
                World world = new World();
                world.ceiling = (k & 2) != 0;
                Client c = new Client(client[0], client[1] == 1, (k & 1) != 0, world);
                double y = 0.0D;
                double motion = 0.0D;
                boolean ground = true;
                for (int i = 0; i < TICKS; i++) {
                    c.startTick();
                    if (Math.abs(motion) < zeroed) {
                        motion = 0.0D;
                    }
                    if (ground && i > EVERY && i % EVERY == 0) {
                        motion = (double) 0.42F;
                    }
                    double move = motion;
                    if (world.ceiling && y + move > 0.2D - 1.0E-9D) {
                        move = 2.0D - (y + (double) 1.8F);
                    }
                    if (y + move < 0.0D) {
                        move = -y;
                    }
                    boolean blocked = move != motion;
                    ground = blocked && motion < 0.0D;
                    y = blocked && motion < 0.0D ? 0.0D : y + move;
                    motion = ((blocked ? 0.0D : motion) - GRAVITY) * DRAG;
                    c.endTick(y, ground, false);
                }
                String what = Protocols.name(client[0]) + (client[1] == 1 ? " tick end" : "")
                        + ((k & 1) != 0 ? ", turning" : ", still") + (world.ceiling ? ", ceiling" : "");
                assertTrue(c.prediction.judged() > TICKS / EVERY, what + " judged " + c.prediction.judged());
                assertEquals(0, c.prediction.failures(), what);
            }
        }
    }

    /**
     * Knocked up faster than a jump, into a ceiling farther above than a jump reaches (physics oracle, ice with every
     * server event, seed 202).
     */
    @Test
    void knockedUpIntoACeilingPasses() {
        for (int[] client : CLIENTS) {
            for (int height = 7; height <= 16; height++) {
                World world = new World();
                world.ceiling = true;
                world.ceilingY = height;
                Client c = new Client(client[0], client[1] == 1, false, world);
                double top = height - (double) 1.8F;
                double y = 0.0D;
                double motion = 0.0D;
                for (int i = 0; i < 400; i++) {
                    if (i % 100 == 50) {
                        knockUp(c, 12_800);
                    }
                    c.startTick();
                    if (i % 100 == 50) {
                        motion = 1.6D;
                    }
                    motion = Math.abs(motion) < (Protocols.newerThan18(client[0]) ? 0.003D : 0.005D) ? 0.0D : motion;
                    double move = Math.max(-y, Math.min(motion, top - y));
                    boolean blocked = move != motion;
                    boolean ground = blocked && motion < 0.0D;
                    y = ground ? 0.0D : y + move;
                    motion = ((blocked ? 0.0D : motion) - GRAVITY) * DRAG;
                    c.endTick(y, ground, false);
                }
                String what = Protocols.name(client[0]) + (client[1] == 1 ? " tick end" : "") + ", ceiling " + height;
                assertTrue(c.prediction.judged() > 60, what + " judged " + c.prediction.judged());
                assertEquals(0, c.prediction.failures(), what);
            }
        }
    }

    private static void knockUp(Client c, int y) {
        c.ctx.serverEntityVelocity(c.nanos + MS, 1, 0, y, 0);
    }

    /** A real jump from standing, whose top the client then never leaves: in the open and against a wall. */
    @Test
    void aJumpHasToComeDownOnEveryRelease() {
        for (int[] client : CLIENTS) {
            boolean told = !Protocols.skipsTicks(client[0], client[1] == 1);
            for (int k = 0; k < 8; k++) {
                World world = new World();
                world.wall = (k & 1) != 0;
                boolean look = (k & 2) != 0;
                Client c = new Client(client[0], client[1] == 1, look, world);
                c.z = world.wall ? 0.7D - 1.0E-8D : 0.5D;
                double y = 0.0D;
                double motion = JUMP;
                for (int i = 0; i < 60 + 200; i++) {
                    c.startTick();
                    if (i >= 60 && motion > 0.0D) {
                        y += motion;
                        motion = (motion - GRAVITY) * DRAG;
                    }
                    c.endTick(y, i < 60 || (k & 4) != 0 && motion <= 0.0D, false);
                }
                String what = Protocols.name(client[0]) + (client[1] == 1 ? " tick end" : "")
                        + (world.wall ? ", wall" : ", open") + (look ? ", turning" : ", still")
                        + ((k & 4) != 0 ? ", on ground" : "");
                // A client whose ticks nobody tells is only heard once a second when it stands still.
                long violations = c.prediction.violations();
                assertTrue(violations >= (look || told ? 80 : 3), what + ": " + violations);
            }
        }
    }
}
