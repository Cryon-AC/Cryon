package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Millisecond-stepped simulation of one 1.8.9 client on a real network, for the lag checks: what the server sees of a
 * legit player on a bad connection, and of a lag cheat. Deterministic for a seed.
 *
 * <h2>Client (vanilla 1.8.9)</h2>
 * Game frames at the configured frame rate; at the start of each frame the client handles every packet that arrived
 * (an own transaction is answered there), then runs the ticks that are due (at most 10 per frame, the rest is
 * dropped, as {@code net.minecraft.util.Timer}). Each tick writes its attack (swing, then use entity) and its flying
 * packet. Keep-alives are answered on the network thread as they arrive.
 *
 * <h2>Server</h2>
 * One own transaction per tick, the plugin's keep-alive every 250 ms (FakeLagC) and every 100 ms while no flying
 * packet came for 100 ms (BlinkB's probes), the vanilla keep-alive every 2 s, and knockback ({@code S12}) on the player
 * while fighting.
 *
 * <h2>Links</h2>
 * Each direction is one TCP stream: packets arrive in the order they were written. A packet takes the base delay plus
 * jitter; a lost one is resent after the retransmission timeout (at least 200 ms, doubling while losses repeat), and
 * everything behind it waits (head-of-line blocking). Bursts hold a direction for a while and release it at once (Wi-Fi
 * power save, a busy access point, a moving phone). A cheat adds its own holds on top, see {@link Cheat}.
 */
public final class NetworkSimulation {

    /** One direction of the connection. */
    public static final class Link {
        public double baseMs = 10;
        public double jitterMs = 3;
        public double loss;
        /** Bursts per second, each holding this direction for burstMinMs to burstMaxMs. */
        public double burstsPerSecond;
        public double burstMinMs = 100;
        public double burstMaxMs = 400;
        /** If set, bursts happen only inside these [from, to) ms windows. */
        public long[][] burstWindows;
        /** If above 0, burst lengths are whole multiples (1-3) of this, +-5 ms (Wi-Fi power save: beacon interval). */
        public long burstQuantumMs;

        public Link copy() {
            Link l = new Link();
            l.baseMs = baseMs;
            l.jitterMs = jitterMs;
            l.loss = loss;
            l.burstsPerSecond = burstsPerSecond;
            l.burstMinMs = burstMinMs;
            l.burstMaxMs = burstMaxMs;
            l.burstWindows = burstWindows;
            l.burstQuantumMs = burstQuantumMs;
            return l;
        }
    }

    /** What the client does to its own connection. */
    public enum Cheat {
        NONE,
        /** Holds every incoming packet for {@code cheatMs} while fighting (Drip/Vape Backtrack). */
        BACKTRACK,
        /** Holds incoming packets from a hit until the next hit, at most {@code cheatMs} (PeterPleb's Backtrack). */
        BACKTRACK_ON_HIT,
        /** Holds its own packets while fighting and flushes them every {@code cheatMs} (FakeLag, LagRange). */
        FAKELAG,
        /** Holds its own packets except keep-alive answers for {@code cheatMs}, every few seconds (Vape Blink). */
        BLINK,
        /** Delays every own packet by {@code cheatMs} from the start (constant FakeLag): plain ping, not detectable. */
        CONSTANT_DELAY
    }

    public static final class Config {
        public long seed = 1;
        public long durationMs = 120_000;
        public Link down = new Link();
        public Link up = new Link();
        public double fps = 60;
        /** Windows [from, to) ms with this frame interval instead (tabbed out, a slow PC). */
        public long[][] slowFrames = new long[0][];
        public long slowFrameMs = 250;
        /** Windows [from, to) ms without frames (a freeze: window dragged, GC pause, loading). */
        public long[][] freezes = new long[0][];
        /** Fights: [from, to) ms. Outside them the player walks around alone. */
        public long[][] fights = {{20_000, 45_000}, {65_000, 90_000}, {105_000, 115_000}};
        /** Chance per tick of an attack while fighting. */
        public double attackChance = 0.35;
        /** Knockback taken while fighting, per second. */
        public double knockbackPerSecond = 2;
        public Cheat cheat = Cheat.NONE;
        public long cheatMs = 100;
        /** BLINK: a blink starts this often (ms). */
        public long blinkEveryMs = 4_000;
        /** Added to every event time (nanos), to run the simulation right before a recorded trace. */
        public long offsetNanos;
        /** Leave out the join and spawn packets (the trace that follows has its own). */
        public boolean noSetup;
        /**
         * The target strafes sideways in front of the player (server moves every 2 ticks, as the 1.8 entity tracker
         * sends players), and the client aims at where it shows the target (1.8.9 interpolation, 3 increments) and
         * only attacks while that is within reach. Off: the target stands still and the client looks straight ahead.
         */
        public boolean movingTarget;
        /** movingTarget: distance from the player's feet to the target's feet along z. */
        public double targetDistance = 2.6;
        /** movingTarget: blocks per tick (sprinting 0.28). */
        public double strafeSpeed = 0.28;
        /** movingTarget: the target turns around this far from the centre line. */
        public double strafeHalfWidth = 2.0;
        /** Client game speed (Timer): ticks run every {@code 50 / timerSpeed} ms. 1.0 is vanilla. */
        public double timerSpeed = 1.0D;
    }

    private static final int SELF = 1;
    private static final int TARGET = 7;
    private static final long MS = 1_000_000L;

    private final Config cfg;
    private final Random random;
    private final ConnectionEvents sink;

    private final long[][] downBursts;
    private final long[][] upBursts;
    private long downLast;
    private long upLast;
    private int downLosses;
    private int upLosses;

    // In flight: {arrival ms, kind, id}; kinds below.
    private static final int TX = 0;
    private static final int KEEPALIVE = 1;
    private static final int FLYING = 2;
    private static final int ATTACK = 3;
    private static final int TX_ANSWER = 4;
    private static final int KEEPALIVE_ANSWER = 5;
    private static final int OTHER = 6;
    private static final int MOVE = 7;
    private final ArrayDeque<long[]> downQueue = new ArrayDeque<>();
    private final ArrayDeque<long[]> upQueue = new ArrayDeque<>();
    /** Arrived at the client, not yet handled by a frame. */
    private final ArrayDeque<long[]> received = new ArrayDeque<>();

    private long lastFlyingAtServer = -1;
    private long lastProbe = -1;
    private long lastAttack = -1_000_000;
    private long holdUntil = -1;

    // movingTarget: the server's position of the target (fixed point x), and the client's interpolation of it.
    private int serverTargetX;
    private double clientTargetX;
    private double shownX;
    private int increments;
    private float yaw;
    private float pitch;

    public NetworkSimulation(Config cfg, ConnectionEvents sink) {
        this.cfg = cfg;
        this.random = new Random(cfg.seed);
        this.sink = sink;
        this.downBursts = bursts(cfg.down);
        this.upBursts = bursts(cfg.up);
    }

    private long[][] bursts(Link link) {
        List<long[]> list = new ArrayList<>();
        if (link.burstsPerSecond > 0) {
            double t = 0;
            while (true) {
                t += -Math.log(1 - random.nextDouble()) * 1000.0 / link.burstsPerSecond;
                if (t >= cfg.durationMs) {
                    break;
                }
                long from = (long) t;
                if (link.burstWindows != null && !inside(link.burstWindows, from)) {
                    continue;
                }
                long len = link.burstQuantumMs > 0
                        ? link.burstQuantumMs * (1 + random.nextInt(3)) - 5 + random.nextInt(11)
                        : (long) (link.burstMinMs + random.nextDouble() * (link.burstMaxMs - link.burstMinMs));
                list.add(new long[]{from, from + len});
            }
        }
        return list.toArray(new long[0][]);
    }

    private static boolean inside(long[][] windows, long t) {
        for (long[] w : windows) {
            if (t >= w[0] && t < w[1]) {
                return true;
            }
        }
        return false;
    }

    private static long release(long[][] windows, long t) {
        for (long[] w : windows) {
            if (t >= w[0] && t < w[1]) {
                return w[1];
            }
        }
        return t;
    }

    private boolean fighting(long t) {
        return inside(cfg.fights, t);
    }

    private long delay(Link link, boolean downlink) {
        long d = Math.round(link.baseMs + random.nextDouble() * link.jitterMs);
        if (link.loss > 0 && random.nextDouble() < link.loss) {
            int losses = downlink ? ++downLosses : ++upLosses;
            long rtt = Math.round(cfg.down.baseMs + cfg.up.baseMs);
            if (losses == 1) {
                // Fast retransmit: three later segments (~20-40 packets a second each way) bring three duplicate
                // ACKs, and the sender resends after about one round trip more.
                d += rtt + 40 + random.nextInt(120);
            } else {
                // Lost again: the retransmission timeout (at least 200 ms on Linux, 300 ms on Windows), doubling.
                long rto = Math.max(200L + random.nextInt(100), 2 * rtt + 4 * Math.round(link.jitterMs));
                d += rtt + rto << Math.min(4, losses - 2);
            }
        } else if (downlink) {
            downLosses = 0;
        } else {
            upLosses = 0;
        }
        return d;
    }

    /** Server writes at {@code t}: when does it reach the client? */
    private long downArrival(long t) {
        long arrival = release(downBursts, t) + delay(cfg.down, true);
        arrival = Math.max(arrival, downLast);
        downLast = arrival;
        return arrival;
    }

    /** The client writes at {@code t} (after the cheat let it go): when does it reach the server? */
    private long upArrival(long t) {
        long arrival = release(upBursts, t) + delay(cfg.up, false);
        arrival = Math.max(arrival, upLast);
        upLast = arrival;
        return arrival;
    }

    /** When an outgoing packet written by the game at {@code t} leaves the client, given the cheat. */
    private long cheatOut(long t, int kind) {
        switch (cfg.cheat) {
            case FAKELAG:
                if (fighting(t)) {
                    return (t / cfg.cheatMs + 1) * cfg.cheatMs;
                }
                return t;
            case BLINK:
                if (kind != KEEPALIVE_ANSWER && t % cfg.blinkEveryMs < cfg.cheatMs && t > 5_000) {
                    return t - t % cfg.blinkEveryMs + cfg.cheatMs;
                }
                return t;
            case CONSTANT_DELAY:
                return t + cfg.cheatMs;
            default:
                return t;
        }
    }

    private long outLast;

    private void send(long t, int kind, long id) {
        long out = Math.max(outLast, cheatOut(t, kind));
        outLast = out;
        upQueue.add(new long[]{upArrival(out), kind, id});
    }

    /** When the client lets an incoming packet that arrived at {@code t} through, given the cheat. */
    private long cheatIn(long t) {
        switch (cfg.cheat) {
            case BACKTRACK:
                return fighting(t) ? t + cfg.cheatMs : t;
            case BACKTRACK_ON_HIT:
                return t < holdUntil ? holdUntil : t;
            default:
                return t;
        }
    }

    private long inLast;

    public void run() {
        if (!cfg.noSetup) {
            sink.serverJoinGame(cfg.offsetNanos, SELF);
            sink.serverSpawnPlayer(cfg.offsetNanos, TARGET, 0, 64 * 32,
                    cfg.movingTarget ? (int) Math.round(cfg.targetDistance * 32.0D) : 64);
        }
        short txId = -1;
        long keepAliveId = 1;
        double frameAt = 0;
        double tickMs = 50.0D / cfg.timerSpeed;
        double tickBase = 0;
        for (long t = 0; t < cfg.durationMs; t++) {
            long nanos = cfg.offsetNanos + t * MS + 1;
            // Server writes.
            if (t % 50 == 0) {
                sink.serverTransaction(nanos, 0, txId, false);
                downQueue.add(new long[]{downArrival(t), TX, txId});
                txId = (short) (txId == -30_000 ? -1 : txId - 1);
                if (cfg.movingTarget && t % 100 == 0) {
                    long period = Math.round(4 * cfg.strafeHalfWidth / cfg.strafeSpeed) * 50;
                    double phase = (double) (t % period) / period;
                    double x = (phase < 0.5 ? -1 + 4 * phase : 3 - 4 * phase) * cfg.strafeHalfWidth;
                    int fixed = (int) Math.floor(x * 32.0D);
                    if (fixed != serverTargetX) {
                        sink.serverEntityRelativeMove(nanos, TARGET, fixed - serverTargetX, 0, 0, true);
                        serverTargetX = fixed;
                        downQueue.add(new long[]{downArrival(t), MOVE, fixed});
                    }
                }
                if (fighting(t) && random.nextDouble() < cfg.knockbackPerSecond / 20.0) {
                    sink.serverEntityVelocity(nanos, SELF, 2000, 3000, 0);
                    downQueue.add(new long[]{downArrival(t), OTHER, 0});
                }
            }
            boolean silent = lastFlyingAtServer >= 0 && t - lastFlyingAtServer >= 100;
            if (t % 250 == 0 || t % 2000 == 0 || (silent && t - lastProbe >= 100)) {
                if (silent) {
                    lastProbe = t;
                }
                sink.serverKeepAlive(nanos, keepAliveId);
                downQueue.add(new long[]{downArrival(t), KEEPALIVE, keepAliveId});
                keepAliveId++;
            }
            // The client's packets reach the server.
            while (!upQueue.isEmpty() && upQueue.peek()[0] <= t) {
                long[] p = upQueue.poll();
                switch ((int) p[1]) {
                    case FLYING:
                        lastFlyingAtServer = t;
                        sink.clientFlying(nanos, true, 0, 64, 0, true, Float.intBitsToFloat((int) (p[2] >> 32)),
                                Float.intBitsToFloat((int) p[2]), true);
                        break;
                    case ATTACK:
                        sink.clientSwing(nanos);
                        sink.clientAttack(nanos, TARGET);
                        break;
                    case TX_ANSWER:
                        sink.clientTransaction(nanos, 0, (short) p[2], true);
                        break;
                    case KEEPALIVE_ANSWER:
                        sink.clientKeepAlive(nanos, p[2]);
                        break;
                    default:
                        break;
                }
            }
            // The server's packets reach the client; keep-alives are answered on the network thread.
            while (!downQueue.isEmpty() && downQueue.peek()[0] <= t) {
                long[] p = downQueue.poll();
                long through = Math.max(inLast, cheatIn(t));
                inLast = through;
                p[0] = through;
                received.add(p);
            }
            for (java.util.Iterator<long[]> it = received.iterator(); it.hasNext(); ) {
                long[] p = it.next();
                if (p[0] > t) {
                    break;
                }
                if (p[1] == KEEPALIVE) {
                    it.remove();
                    send(t, KEEPALIVE_ANSWER, p[2]);
                }
            }
            // A frame.
            if (t >= frameAt) {
                if (inside(cfg.freezes, t)) {
                    frameAt = release(cfg.freezes, t);
                    continue;
                }
                double interval = inside(cfg.slowFrames, t) ? cfg.slowFrameMs : 1000.0 / cfg.fps;
                frameAt = t + interval * (0.8 + 0.4 * random.nextDouble());
                while (!received.isEmpty() && received.peek()[0] <= t) {
                    long[] p = received.poll();
                    if (p[1] == TX) {
                        send(t, TX_ANSWER, p[2]);
                    } else if (p[1] == KEEPALIVE) {
                        send(t, KEEPALIVE_ANSWER, p[2]);
                    } else if (p[1] == MOVE) {
                        clientTargetX = p[2] / 32.0D;
                        increments = 3;
                    }
                }
                long due = (long) ((t - tickBase) / tickMs);
                if (due > 10) {
                    tickBase = t - 10 * tickMs;
                    due = 10;
                }
                for (long k = 0; k < due; k++) {
                    tickBase += tickMs;
                    // Nobody fights at a few frames a second: a tabbed-out player only takes hits.
                    boolean inReach = true;
                    if (cfg.movingTarget) {
                        // Aim at the centre of the target as shown (mouse-over sees the previous tick's update).
                        double dx = shownX;
                        double dz = cfg.targetDistance;
                        double dy = 0.9D - 1.62D;
                        yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
                        pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
                        // Nearest point of the shown box (0.6 wide, 1.8 high) within reach of the eye.
                        double ex = Math.max(0, Math.abs(dx) - 0.3D);
                        double ez = dz - 0.3D;
                        inReach = Math.sqrt(ex * ex + ez * ez) < 2.9D;
                    }
                    if (inReach && fighting(t) && !inside(cfg.slowFrames, t)
                            && random.nextDouble() < cfg.attackChance) {
                        send(t, ATTACK, 0);
                        lastAttack = t;
                        if (cfg.cheat == Cheat.BACKTRACK_ON_HIT) {
                            holdUntil = t + cfg.cheatMs;
                        }
                    }
                    send(t, FLYING, ((long) Float.floatToIntBits(yaw) << 32)
                            | (Float.floatToIntBits(pitch) & 0xFFFFFFFFL));
                    if (increments > 0) {
                        shownX += (clientTargetX - shownX) / increments;
                        increments--;
                    }
                }
            }
        }
    }
}
