package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.punish.SetbackFlight;
import com.rajozost.anticheat.core.punish.SetbackGovernor;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayDeque;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** A Phase client at a 1-block wall on a slow line, with the 1.8.8 server's own movement check and our setbacks. */
class SlowLineWallTest {

    private static final int SEEDS = 60;
    private static final double HALF = 0.3D;

    private static final class Event implements Comparable<Event> {
        final double at;
        final long order;
        final Runnable run;

        Event(double at, long order, Runnable run) {
            this.at = at;
            this.order = order;
            this.run = run;
        }

        @Override
        public int compareTo(Event o) {
            return at != o.at ? Double.compare(at, o.at) : Long.compare(order, o.order);
        }
    }

    static final class Sim {
        final Random r;
        final PriorityQueue<Event> events = new PriorityQueue<>();
        long order;
        double now;
        double lastUp;
        double lastDown;
        int oneWay = 1500;
        int jitter = 100;
        double loss = 0.02D;
        /** The server's main thread stops now and then (0.5 % of its ticks) for up to this many ms. */
        int freeze;

        final ClientHasteTest.World world = new ClientHasteTest.World() {
            @Override
            public int state(int x, int y, int z) {
                return y < 0 || x == 3 && y < 3 ? 1 << 4 : 0;
            }

            @Override
            public int serverState(int x, int y, int z) {
                return state(x, y, z);
            }

            @Override
            public boolean serverAt(double[] out) {
                out[0] = sx;
                out[1] = sy;
                out[2] = sz;
                return true;
            }
        };
        static final CheckConfig CONFIG = CheckConfig.defaults();
        boolean asked;
        int flags;
        final PredictionChecks checks = new PredictionChecks(() -> CONFIG, v -> {
            if (v.check == CheckType.PREDICTION_A) {
                asked = true;
                flags++;
            }
        });
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        final PlayerPhysics client = new PlayerPhysics();
        // The server.
        double sx = 0.5D;
        double sy;
        double sz = 0.5D;
        boolean ground = true;
        boolean moves = true;
        double farthest;
        final ArrayDeque<double[]> inbox = new ArrayDeque<>();
        short id = -1;
        // Our setbacks.
        final SetbackFlight flight = new SetbackFlight();
        final SetbackGovernor governor = new SetbackGovernor();
        double safeX = 0.5D;
        double safeZ = 0.5D;
        long candidate = -1L;
        double candX;
        double candZ;
        double lastFail = -1E9D;
        long processedSeen;
        final double[] target = new double[6];
        int setbacks;

        Sim(long seed) {
            r = new Random(seed);
            ctx.addTickListener(checks);
            ctx.addMotionListener(checks);
            ctx.addItemUseListener(checks);
            ctx.addHealthListener(checks);
            ctx.serverJoinGame(0L, 1);
            client.x = 0.5D;
            client.z = 0.5D;
            client.onGround = true;
            client.yaw = -90.0F;
        }

        double lag() {
            double d = oneWay + (r.nextDouble() * 2.0D - 1.0D) * jitter;
            if (r.nextDouble() < loss) {
                d += 200 + r.nextInt(200);
            }
            return d;
        }

        void down(Runnable run) {
            lastDown = Math.max(lastDown, now + lag());
            events.add(new Event(lastDown, order++, run));
        }

        void up(Runnable run) {
            lastUp = Math.max(lastUp, now + lag());
            events.add(new Event(lastUp, order++, run));
        }

        long nanos() {
            return (long) (now * 1E6D) + 1_000_000_000L;
        }

        final ArrayDeque<Runnable> clientInbox = new ArrayDeque<>();

        void transaction() {
            short sent = id;
            id = id == Short.MIN_VALUE + 1 ? -1 : (short) (id - 1);
            ctx.serverTransaction(nanos(), 0, sent, false);
            down(() -> clientInbox.add(() -> up(() -> ctx.clientTransaction(nanos(), 0, sent, true))));
        }

        void teleport(double x, double y, double z) {
            sx = x;
            sy = y;
            sz = z;
            moves = false;
            ctx.serverPlayerPosLook(nanos(), x, y, z, 0.0F, 0.0F, PlayerContext.RELATIVE_YAW | PlayerContext.RELATIVE_PITCH);
            down(() -> clientInbox.add(() -> {
                client.x = x;
                client.y = y;
                client.z = z;
                client.motionX = 0.0D;
                client.motionY = 0.0D;
                client.motionZ = 0.0D;
                float yaw = client.yaw;
                up(() -> received(true, x, y, z, true, yaw, false));
            }));
        }

        void noteAnswers() {
            long processed = ctx.teleportAnswers() + ctx.unansweredTeleports();
            if (processed != processedSeen) {
                processedSeen = processed;
                checks.teleportProcessed();
                flight.processed(processed);
                governor.processed();
            }
        }

        void received(boolean pos, double x, double y, double z, boolean look, float yaw, boolean g) {
            ctx.clientFlying(nanos(), pos, x, y, z, look, yaw, 0.0F, g);
            noteAnswers();
            inbox.add(new double[]{pos ? 1 : 0, x, y, z, g ? 1 : 0});
        }

        static boolean inWall(double x, double by) {
            return x + HALF - by > 3.0D && x - HALF + by < 4.0D;
        }

        /** {@code PlayerConnection.a(PacketPlayInFlying)} for a flat floor and the wall. */
        void handle(double[] p) {
            boolean pos = p[0] != 0;
            if (!moves) {
                double dy = p[2] - sy;
                if (pos && (p[1] - sx) * (p[1] - sx) + dy * dy + (p[3] - sz) * (p[3] - sz) < 0.25D) {
                    moves = true;
                }
            }
            if (!moves) {
                return;
            }
            if (!pos) {
                ground = p[4] != 0;
                return;
            }
            double px = sx;
            double py = sy;
            double pz = sz;
            boolean free = !inWall(px, 0.0625D);
            double dx = p[1] - px;
            double mx = dx;
            if (dx > 0.0D && px + HALF <= 3.0D + 1E-9D) {
                mx = Math.min(dx, 3.0D - HALF - px);
            } else if (dx < 0.0D && px - HALF >= 4.0D - 1E-9D) {
                mx = Math.max(dx, 4.0D + HALF - px);
            }
            double off = dx - mx;
            boolean wrong = off * off > 0.0625D;
            if (free && (wrong || inWall(p[1], 0.0625D))) {
                teleport(px, py, pz);
                return;
            }
            sx = p[1];
            sy = p[2];
            sz = p[3];
            ground = p[4] != 0;
            if (sx > farthest) {
                farthest = sx;
            }
        }

        /** The packets that came, then the drain and what {@code Setbacks} makes of it. */
        void serverTick() {
            while (!inbox.isEmpty()) {
                handle(inbox.removeFirst());
            }
            transaction();
            int before = flags;
            checks.drain(world, nanos());
            if (flags != before) {
                lastFail = now;
                candidate = -1L;
            }
            if (asked) {
                asked = false;
                askedSetback();
                return;
            }
            if (now - lastFail < 1000.0D) {
                candidate = -1L;
                return;
            }
            if (candidate >= 0L && checks.ticksJudged() > candidate) {
                safeX = candX;
                safeZ = candZ;
                candidate = -1L;
            }
            if (ground && candidate < 0L) {
                candidate = checks.ticksReceived();
                candX = sx;
                candZ = sz;
            }
        }

        void askedSetback() {
            boolean holds = checks.holdsSetback();
            if (holds && (flight.inFlight() || checks.setbackStale())) {
                return;
            }
            SetbackGovernor.Decision d = governor.decide(nanos(), 3, 5_000_000_000L);
            if (holds && !checks.setbackBeyond()) {
                if (d == SetbackGovernor.Decision.SEND && checks.takeSetbackTarget(target)) {
                    setbacks++;
                    governor.sent(nanos());
                    teleport(target[0], target[1], target[2]);
                    if (target[3] != 0.0D || target[4] != 0.0D || target[5] != 0.0D) {
                        int ix = (int) (target[3] * 8000.0D);
                        int iy = (int) (target[4] * 8000.0D);
                        int iz = (int) (target[5] * 8000.0D);
                        ctx.serverEntityVelocity(nanos(), 1, ix, iy, iz);
                        down(() -> clientInbox.add(() -> {
                            client.motionX = ix / 8000.0D;
                            client.motionY = iy / 8000.0D;
                            client.motionZ = iz / 8000.0D;
                        }));
                    }
                }
                return;
            }
            if (d == SetbackGovernor.Decision.SEND) {
                setbacks++;
                governor.sent(nanos());
                teleport(safeX, 0.0D, safeZ);
                flight.written(flight.sent(), ctx.teleportAnswers() + ctx.unansweredTeleports() + ctx.pendingTeleports(),
                        ctx.teleportAnswers() + ctx.unansweredTeleports());
            }
        }

        int dir = 1;
        boolean go;

        /** The live test's Phase bot: back and forth, and where the wall stops it the next position is behind it. */
        void clientTick() {
            while (!clientInbox.isEmpty()) {
                clientInbox.removeFirst().run();
            }
            boolean look = false;
            int forward = 0;
            if (go) {
                if (dir > 0 && client.x > 7.0D) {
                    dir = -1;
                } else if (dir < 0 && client.x < 0.0D) {
                    dir = 1;
                }
                double gz = 0.5D - client.z;
                float want = dir > 0 ? -90.0F + (float) (gz * 10.0D) : 90.0F - (float) (gz * 10.0D);
                float turn = want - client.yaw;
                while (turn > 180.0F) {
                    turn -= 360.0F;
                }
                while (turn < -180.0F) {
                    turn += 360.0F;
                }
                float step = Math.max(-5.0F, Math.min(5.0F, turn));
                client.yaw += step;
                look = step != 0.0F;
                forward = 1;
            }
            client.airSprinting = client.sprinting;
            client.moveSpeed = 0.1F;
            client.jumpTicks = 0;
            client.tick(world, forward, 0, false, false);
            if (client.collidedHorizontally && go) {
                client.x = dir > 0 ? 3.0D + 1.31D : 3.0D - 0.31D;
            }
            double x = client.x;
            double y = client.y;
            double z = client.z;
            float yaw = client.yaw;
            boolean g = client.onGround;
            boolean l = look;
            up(() -> received(true, x, y, z, l, yaw, g));
        }

        void run(int seconds) {
            double nextServer = 7.0D;
            double nextClient = 0.0D;
            double end = seconds * 1000.0D;
            while (now < end) {
                double next = Math.min(nextServer, nextClient);
                Event e = events.peek();
                if (e != null && e.at <= next) {
                    events.remove();
                    now = Math.max(now, e.at);
                    e.run.run();
                    continue;
                }
                now = next;
                if (nextClient <= nextServer) {
                    go = now > 8000.0D;
                    clientTick();
                    nextClient += 50.0D;
                } else {
                    serverTick();
                    nextServer += 50.0D;
                    if (freeze > 0 && now > 8000.0D && r.nextDouble() < 0.005D) {
                        nextServer += r.nextInt(freeze);
                    }
                }
            }
        }
    }

    /**
     * Seen once in the live test (a 3 s line): a setback put the client on the far side. While the server freezes, the
     * client's moves of seconds wait: through the wall, and later back through it. The server refuses the first, but the
     * moves after it were received before its teleport was written.
     */
    @ParameterizedTest(name = "freezes of up to {0} ms")
    @ValueSource(ints = {0, 2000, 5000})
    void noSetbackPutsItPastTheWall(int freeze) {
        int setbacks = 0;
        for (int seed = 0; seed < SEEDS; seed++) {
            Sim s = new Sim(seed);
            s.freeze = freeze;
            s.run(60);
            setbacks += s.setbacks;
            assertTrue(s.farthest < 2.95D, "seed " + seed + ": the server had it at " + s.farthest);
        }
        assertTrue(setbacks > 3 * SEEDS, "setbacks " + setbacks);
    }
}
