package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;

import java.util.ArrayDeque;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * A 1.8.9 client that stands and blocks with its sword while an opponent runs in and hits it as often as it can be hurt:
 * by hand, or with an AutoBlock that counts the ticks of its own hurt time. Mouse events in ms, read by the first tick of
 * a frame as in {@code Minecraft.runTick}; server packets are handled at the start of a frame, before its ticks.
 */
public final class HurtBlockSimulation {

    /** Who blocks, and when. */
    public enum Blocker {
        /** Aims at the next hit, or answers the last one: {@link Config#aimMs} after it, {@link Config#spreadMs} off. */
        AIMS,
        /** A block after each of its own hits that lands, the same way. */
        OWN_HITS,
        /** The use button {@link Config#cps} times a second. */
        SPAMS,
        /** AutoBlock: blocks in the tick its hurt time is down to {@link Config#hurtTime}, with an opponent in range. */
        MODULE
    }

    public static final class Config {
        public long seed = 1;
        public long durationMs = 300_000;
        public Blocker blocker = Blocker.AIMS;
        public double aimMs = 350;
        public double spreadMs = 35;
        /** Clicks per second of OWN_HITS and SPAMS, and how uneven they are. */
        public double cps = 10;
        public double cpsSpread = 0.2D;
        /** MODULE. */
        public int hurtTime = 4;
        public double range = 3.5D;
        /** Share of the hits taken the module does nothing about, and those it answers 1-3 ticks late. */
        public double skips;
        public double late;
        public double holdMs = 150;
        /** One way, each direction, and what is added at random. */
        public double latencyMs = 25;
        public double jitterMs = 3;
        public double fps = 200;
        /** Ticks the opponent needs beyond the 10 of hurt resistance: 0 to this. */
        public int slack = 3;
        /** The opponent keeps this far away, about, and the knockback opens as much again. */
        public double distance = 2.2D;
        public double opens = 1.6D;
    }

    private static final int SELF = 1;
    private static final int FOE = 7;
    private static final int GROUND = 64;
    private static final int SWORD = 276 << 16;
    private static final int SWORD_SLOT = 36;
    private static final int RESIST = 10;

    private static final int FLYING = 0;
    private static final int ANSWER = 1;
    private static final int USE = 2;
    private static final int RELEASE = 3;
    private static final int CLICK = 4;
    private static final int TRANSACTION = 5;
    private static final int HURT = 6;
    private static final int MOVE = 7;
    private static final int LANDED = 8;

    private final Config cfg;
    private final ConnectionEvents sink;
    private final Random hand;
    private final Random net;
    private final Random foe;
    private final ArrayDeque<double[]> up = new ArrayDeque<>();
    private final ArrayDeque<double[]> down = new ArrayDeque<>();
    private final PriorityQueue<double[]> mouse = new PriorityQueue<>((a, b) -> Double.compare(a[0], b[0]));
    private double upLast;
    private double downLast;

    private short transaction;
    private int serverTick;
    private int nextHurt = 40;
    private int foeHurt = -RESIST;
    private boolean clickedServer;
    private int flyings;
    private double gap;
    private int foeZ;

    private boolean useHeld;
    private boolean using;
    private double usedAt;
    private int hurtTicks;
    /** Where the client shows the opponent, on its way to where the server put it ({@code setPositionAndRotation2}). */
    private double seenGap;
    private double shownTo;
    private int increments;
    private int moduleAt = -1;
    private double nextClick = 1_000;
    private float yaw;

    /** Hits taken, and sword blocks started. */
    public int hits;
    public int blocks;

    public HurtBlockSimulation(Config cfg, ConnectionEvents sink) {
        this.cfg = cfg;
        this.sink = sink;
        this.hand = new Random(cfg.seed * 31L + 7L);
        this.net = new Random(cfg.seed * 17L + 3L);
        this.foe = new Random(cfg.seed * 13L + 11L);
        this.gap = seenGap = shownTo = cfg.distance;
    }

    public void run() {
        sink.serverJoinGame(0L, SELF);
        sink.serverHealth(0L, 20.0F, 20);
        sink.serverHeldItemChange(0L, 0);
        sink.serverSlotItem(0L, 0, SWORD_SLOT, SWORD);
        sink.serverSetSlot(0L, 0, SWORD_SLOT);
        foeZ = fixed(gap);
        sink.serverSpawnPlayer(0L, FOE, 0, GROUND * 32, foeZ);
        sink.clientFlying(1_000_000L, true, 0.0D, GROUND, 0.0D, true, 0.0F, 0.0F, true);
        double frameAt = 5.0D;
        double tickAt = 20.0D + hand.nextInt(50);
        for (int t = 2; t < cfg.durationMs; t++) {
            if (t % 50 == 10) {
                serverTick(t);
            }
            deliver(t);
            if (t < frameAt) {
                continue;
            }
            frameAt = Math.max(t, frameAt + 1000.0D / cfg.fps * (0.7D + 0.6D * hand.nextDouble()));
            received(t);
            boolean first = true;
            while (tickAt <= t) {
                tickAt += 50.0D;
                tick(t, first);
                first = false;
            }
        }
    }

    // ---- the line --------------------------------------------------------------------------------------------------

    private void send(int t, int kind, double value) {
        upLast = Math.max(upLast, t + cfg.latencyMs + cfg.jitterMs * net.nextDouble());
        up.add(new double[]{upLast, kind, value});
    }

    private void write(int t, int kind, double value) {
        downLast = Math.max(downLast, t + cfg.latencyMs + cfg.jitterMs * net.nextDouble());
        down.add(new double[]{downLast, kind, value});
    }

    private void deliver(int t) {
        long nanos = t * 1_000_000L;
        while (!up.isEmpty() && up.peek()[0] <= t) {
            double[] a = up.poll();
            switch ((int) a[1]) {
                case FLYING:
                    // A player who stands still sends its position once a second.
                    sink.clientFlying(nanos, ++flyings % 20 == 0, 0.0D, GROUND, 0.0D, true, (float) a[2], 0.0F, true);
                    break;
                case ANSWER:
                    sink.clientTransaction(nanos, 0, (short) a[2], true);
                    break;
                case USE:
                    sink.traceItemUse(nanos, ConnectionEvents.USE_BLOCK);
                    sink.clientBlockPlace(nanos, ConnectionEvents.PLACE_FACE_USE_ITEM);
                    break;
                case RELEASE:
                    sink.clientDigging(nanos, ConnectionEvents.DIG_RELEASE_USE_ITEM);
                    break;
                default:
                    sink.clientSwing(nanos);
                    sink.clientAttack(nanos, FOE);
                    clickedServer = true;
                    break;
            }
        }
    }

    // ---- the server ------------------------------------------------------------------------------------------------

    private void serverTick(int t) {
        serverTick++;
        long nanos = t * 1_000_000L;
        transaction(t);
        if (clickedServer && serverTick - foeHurt >= RESIST) {
            foeHurt = serverTick;
            write(t, LANDED, 0);
        }
        clickedServer = false;
        double to = cfg.distance + 0.5D * Math.sin(serverTick * 0.13D);
        gap += Math.max(-0.28D, Math.min(0.28D, to - gap));
        if (--nextHurt <= 0 && gap <= 3.0D) {
            nextHurt = RESIST + foe.nextInt(cfg.slack + 1);
            hits++;
            transaction(t);
            sink.serverEntityVelocity(nanos, SELF, 0, 2_880, -3_200);
            write(t, HURT, 0);
        } else if (nextHurt > 4) {
            gap = Math.min(cfg.distance + cfg.opens * (0.6D + 0.8D * foe.nextDouble()), gap + 0.45D);
        }
        int z = fixed(gap);
        if (z != foeZ) {
            sink.serverEntityRelativeMove(nanos, FOE, 0, 0, z - foeZ, true);
            foeZ = z;
            write(t, MOVE, foeZ / 32.0D - 0.3D);
        }
        transaction(t);
    }

    private static int fixed(double z) {
        return (int) Math.floor((z + 0.3D) * 32.0D);
    }

    private void transaction(int t) {
        transaction = transaction == Short.MIN_VALUE + 1 ? -1 : (short) (transaction - 1);
        sink.serverTransaction(t * 1_000_000L, 0, transaction, false);
        write(t, TRANSACTION, transaction);
    }

    // ---- the client ------------------------------------------------------------------------------------------------

    private void received(int t) {
        while (!down.isEmpty() && down.peek()[0] <= t) {
            double[] a = down.poll();
            switch ((int) a[1]) {
                case TRANSACTION:
                    send(t, ANSWER, a[2]);
                    break;
                case HURT:
                    hurtTicks = RESIST;
                    moduleAt = hand.nextDouble() < cfg.skips ? -1
                            : cfg.hurtTime - (hand.nextDouble() < cfg.late ? 1 + hand.nextInt(3) : 0);
                    if (cfg.blocker == Blocker.AIMS) {
                        press(t + cfg.aimMs + cfg.spreadMs * hand.nextGaussian());
                    }
                    break;
                case LANDED:
                    if (cfg.blocker == Blocker.OWN_HITS) {
                        press(t + cfg.aimMs + cfg.spreadMs * hand.nextGaussian());
                    }
                    break;
                default:
                    shownTo = a[2];
                    increments = 3;
                    break;
            }
        }
    }

    private void press(double at) {
        mouse.add(new double[]{at, USE});
        mouse.add(new double[]{at + cfg.holdMs * Math.exp(0.3D * hand.nextGaussian()), RELEASE});
    }

    private void tick(int t, boolean readsMouse) {
        plan(t);
        if (hurtTicks > 0) {
            hurtTicks--;
        }
        boolean pressed = false;
        int clicks = 0;
        while (readsMouse && !mouse.isEmpty() && mouse.peek()[0] <= t) {
            int event = (int) mouse.poll()[1];
            clicks += event == CLICK ? 1 : 0;
            pressed |= event == USE;
            useHeld = event == USE || event != RELEASE && useHeld;
        }
        if (cfg.blocker == Blocker.MODULE) {
            pressed = !using && moduleAt >= 0 && hurtTicks <= moduleAt && seenGap <= cfg.range;
            useHeld = pressed || using && t - usedAt < cfg.holdMs;
            moduleAt = pressed ? -1 : moduleAt;
        }
        if (using && !useHeld) {
            using = false;
            send(t, RELEASE, 0);
        } else if (!using) {
            for (int i = 0; i < clicks && seenGap <= 3.0D; i++) {
                send(t, CLICK, 0);
            }
            if (pressed) {
                using = useHeld;
                usedAt = t;
                blocks++;
                send(t, USE, 0);
                if (!useHeld) {
                    // Down and up within the tick: released in the next one.
                    using = true;
                }
            }
        }
        if (increments > 0) {
            seenGap += (shownTo - seenGap) / increments--;
        }
        yaw += hand.nextFloat() * 0.6F - 0.3F;
        send(t, FLYING, yaw);
    }

    private void plan(int t) {
        while ((cfg.blocker == Blocker.OWN_HITS || cfg.blocker == Blocker.SPAMS) && nextClick <= t + 50) {
            if (cfg.blocker == Blocker.SPAMS) {
                mouse.add(new double[]{nextClick, USE});
                mouse.add(new double[]{nextClick + 400.0D / cfg.cps, RELEASE});
            } else {
                mouse.add(new double[]{nextClick, CLICK});
            }
            nextClick += 1000.0D / cfg.cps * Math.max(0.3D, 1.0D + cfg.cpsSpread * hand.nextGaussian());
        }
    }
}
