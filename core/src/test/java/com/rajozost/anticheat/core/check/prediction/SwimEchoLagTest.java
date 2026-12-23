package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.PhysicsPlayer;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.version.Protocols;

import org.junit.jupiter.api.Test;

/**
 * The server sends a 1.13+ client's sprint and swim back to it (one flag byte), and under lag that answers an older
 * state: it stops a swim, or starts one, right before a tick, in which the client's keys may turn the sprint back. The
 * client then sends no sprint packet, as its sprint is what it last sent. PredictionA explains every tick, GroundSpoofB
 * every on-ground; a client that swims up faster than its look steers it is still caught.
 */
class SwimEchoLagTest {

    private static final int SPRINTS = 8;
    private static final int SWIMS = 16;
    private static final int DEPTH = 5;

    /** A pool without an end: water from 0 to {@link #DEPTH}, stone below it. */
    private static final class Pool implements PredictionWorld {
        @Override
        public int state(int x, int y, int z) {
            return y < 0 ? 1 << 4 : y < DEPTH ? 9 << 4 : 0;
        }

        @Override
        public int protocol() {
            return Protocols.V1_21_11;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
    }

    private static final class Sim {
        private final Pool pool = new Pool();
        private final List<String> failures = new ArrayList<>();
        private final PredictionChecks prediction = new PredictionChecks(CheckConfig::defaults,
                v -> failures.add(v.check.id() + " " + v.detail));
        private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        private final PhysicsPlayer client = new PhysicsPlayer();
        /** What is on its way to the client: when it is there, and the flags or (from {@code 1 << 8}) the transaction. */
        private final ArrayDeque<int[]> wire = new ArrayDeque<>();
        private final Random net;
        private final int delay;
        private final int jitter;
        private int lastArrival;
        private int serverFlags;
        private boolean told;
        private boolean lifts;
        /** Ticks in which the client's keys turned back what the server's flags had just changed. */
        private int silent;

        Sim(int delay, int jitter, long seed) {
            this.delay = delay;
            this.jitter = jitter;
            net = new Random(seed * 31 + 7);
            ctx.clientVersion(0L, Protocols.V1_21_11);
            ctx.addTickListener(prediction);
            ctx.addMotionListener(prediction);
            ctx.addItemUseListener(prediction);
            ctx.addHealthListener(prediction);
            ctx.addFlagListener(prediction);
            ctx.addTickListener((p, nanos) -> prediction.drain(pool));
            ctx.serverSelfFlags(0L, -1);
            ctx.serverJoinGame(0L, 1);
            client.body.x = 0.5D;
            client.body.y = 2.0D;
            client.body.z = 0.5D;
        }

        private void send(int tick, int what) {
            lastArrival = Math.max(lastArrival, tick + delay + (jitter > 0 ? net.nextInt(jitter + 1) : 0));
            wire.addLast(new int[] {lastArrival, what});
        }

        void run(int ticks, long seed) {
            Random r = new Random(seed);
            long nanos = 1_000_000_000L;
            int keys = PhysicsPlayer.FORWARD | PhysicsPlayer.SPRINT;
            float yaw = 0.0F;
            float pitch = 0.0F;
            boolean sent = false;
            for (int i = 0; i < ticks; i++) {
                if (told) {
                    told = false;
                    ctx.serverSelfFlags(nanos, serverFlags);
                    send(i, serverFlags);
                }
                short id = (short) -(i % 30_000 + 1);
                ctx.serverTransaction(nanos, 0, id, false);
                send(i, id & 0xFFFF | 1 << 16);
                boolean before = client.sprinting();
                while (!wire.isEmpty() && wire.peekFirst()[0] <= i) {
                    int what = wire.removeFirst()[1];
                    if ((what & 1 << 16) != 0) {
                        ctx.clientTransaction(nanos, 0, (short) what, true);
                    } else {
                        client.flags(what);
                    }
                }
                boolean changed = client.sprinting() != before;
                if (r.nextInt(8) == 0) {
                    keys ^= new int[] {PhysicsPlayer.FORWARD, PhysicsPlayer.SPRINT, PhysicsPlayer.SPRINT,
                        PhysicsPlayer.JUMP, PhysicsPlayer.LEFT}[r.nextInt(5)];
                }
                yaw += (r.nextFloat() - 0.5F) * 20.0F;
                pitch = Math.max(-60.0F, Math.min(60.0F, pitch + (r.nextFloat() - 0.5F) * 30.0F));
                double y = client.body.y;
                client.tick(pool, keys, yaw, pitch);
                if (lifts && client.body.inWater && i % 40 < 20) {
                    client.body.y = Math.max(client.body.y, y) + 0.05D;
                }
                if (client.sprinting() != sent) {
                    sent = client.sprinting();
                    ctx.clientEntityAction(nanos, sent ? ConnectionEvents.ACTION_START_SPRINTING
                            : ConnectionEvents.ACTION_STOP_SPRINTING);
                    serverFlags(serverFlags & ~SPRINTS | (sent ? SPRINTS : 0));
                } else if (changed) {
                    silent++;
                }
                ctx.clientFlying(nanos, true, client.body.x, client.body.y, client.body.z, true, yaw, pitch,
                        client.body.onGround);
                // Entity.updateSwimming on the server, where the player now is.
                boolean wet = client.body.y < DEPTH;
                boolean under = client.body.y + client.height() * 0.85D < DEPTH;
                boolean swims = (serverFlags & SPRINTS) != 0 && ((serverFlags & SWIMS) != 0 ? wet : under);
                serverFlags(serverFlags & ~SWIMS | (swims ? SWIMS : 0));
                nanos += 50_000_000L;
            }
        }

        private void serverFlags(int flags) {
            told |= flags != serverFlags;
            serverFlags = flags;
        }
    }

    @Test
    void swimsThatCrossTheServersAnswersPass() {
        int silent = 0;
        for (int delay = 0; delay <= 6; delay++) {
            for (int jitter = 0; jitter <= 2; jitter++) {
                Sim t = new Sim(delay, jitter, delay + 1);
                t.run(1200, delay * 10 + jitter);
                String what = "delay " + delay + " jitter " + jitter;
                assertEquals(0, t.failures.size(), what + ": " + t.failures);
                assertTrue(t.prediction.judged() > 900, what + " judged " + t.prediction.judged());
                silent += t.silent;
            }
        }
        assertTrue(silent > 100, "silent changes " + silent);
    }

    @Test
    void swimmingUpFasterIsCaught() {
        Sim t = new Sim(3, 1, 1);
        t.lifts = true;
        t.run(400, 5);
        long flags = t.failures.stream().filter(f -> f.startsWith(CheckType.PREDICTION_A.id())).count();
        assertTrue(flags > 20, "PredictionA " + flags);
    }
}
