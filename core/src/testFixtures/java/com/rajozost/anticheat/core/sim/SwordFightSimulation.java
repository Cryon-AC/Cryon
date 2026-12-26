package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.self.SwordWear;

import java.util.ArrayDeque;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * A 1.8.9 client that block-hits with a sword in a fight on flat ground, and the 1.8.8 server behind it: mouse events by
 * hand, read by the first tick of a frame as in {@code Minecraft.runTick}; the client's own movement
 * ({@link PlayerPhysics}); and what ends a sword block without a release: the {@code S2F} for the sword's durability after
 * a hit that lands, and the one of the plugin's sword block fix when a player hits while the server sees them block. The
 * client stops its use in {@code EntityPlayer.onUpdate} of the first tick after such a packet, behind that tick's clicks.
 */
public final class SwordFightSimulation {

    /** What the player does with its hits. */
    public enum Style {
        /** One hit on the way down of every jump, and a block right after it. */
        CRITS,
        /** Clicks all the time, and a block after some of them. */
        CLICKS
    }

    public static final class Config {
        public long seed = 1;
        public long durationMs = 60_000;
        public Style style = Style.CRITS;
        /** One way, each direction, and what is added at random. */
        public double latencyMs = 25;
        public double jitterMs = 3;
        public double fps = 200;
        /** The use key: ms after the click, how long it is down, and the spread of both (log-normal). */
        public double blockAfterMs = 40;
        public double blockMs = 110;
        public double sigma = 0.3D;
        /** Share of the hits a block follows. */
        public double blockShare = 1.0D;
        /** CLICKS: clicks per second. */
        public double cps = 8;
        /** Share of the clicks that find the opponent. */
        public double inReach = 0.9D;
        /** The sword loses durability, so every hit that lands sends the stack in hand again ({@code S2F}). */
        public boolean breakable = true;
        /** The opponent moves every tick, so the plugin writes a transaction behind the packets of every tick. */
        public boolean opponentMoves = true;
        /** {@code mitigation.sword-block-fix}. */
        public boolean blockFix = true;
        /** {@code mitigation.sword-wear-waits}. */
        public boolean wearWaits = true;
        /** NoItemRelease: the release is never sent. */
        public boolean noRelease;
        /** Ticks between the opponent's hits, about (0: none). */
        public int hurtEvery = 14;
    }

    public static final int SELF = 1;
    public static final int TARGET = 7;
    private static final double GROUND = 64.0D;
    private static final int SWORD_SLOT = 36;
    /** The diamond sword, as {@link ConnectionEvents#serverSlotItem} names it: without its wear. */
    private static final int SWORD = 276 << 16;
    /** {@code EntityLivingBase.maxHurtResistantTime} / 2. */
    private static final int HURT_TICKS = 10;

    // Client to server.
    private static final int FLYING = 0;
    private static final int ATTACK = 1;
    private static final int SWING = 2;
    private static final int USE = 3;
    private static final int RELEASE = 4;
    private static final int ACTION = 5;
    private static final int ANSWER = 6;
    // Server to client.
    private static final int TRANSACTION = 0;
    private static final int SET_SLOT = 1;
    private static final int VELOCITY = 2;
    // Mouse.
    private static final int CLICK = 0;
    private static final int USE_DOWN = 1;
    private static final int USE_UP = 2;

    private final Config cfg;
    private final ConnectionEvents sink;
    private final Random hand;
    private final Random net;
    private final Random foe;

    private final ArrayDeque<double[]> up = new ArrayDeque<>();
    private final ArrayDeque<double[]> down = new ArrayDeque<>();
    private double upLast;
    private double downLast;

    // The server.
    private boolean serverBlocks;
    private boolean slotDirty;
    private int damage;
    private final SwordWear wear = new SwordWear();
    /** This tick wrote a packet the plugin writes a transaction behind ({@code schedulePostTransaction}). */
    private boolean burst;
    private int serverTick;
    private int lastHurt = -HURT_TICKS;
    private int nextHurt;
    private short transaction;
    private final ArrayDeque<Integer> read = new ArrayDeque<>();

    // The client.
    private final PlayerPhysics p = new PlayerPhysics();
    private final PriorityQueue<double[]> mouse = new PriorityQueue<>((a, b) -> Double.compare(a[0], b[0]));
    private boolean useHeld;
    private int useDelay;
    private boolean using;
    private int stack;
    private int usedStack;
    private boolean sprinting;
    private boolean sentSprint;
    private int strafe;
    private boolean clickPlanned;
    private double nextClick;
    private double sentX;
    private double sentY;
    private double sentZ;
    private int sinceSent;
    private float pitch;
    private float sentPitch;

    /** Blocks the client started, hits that landed, and blocks a server packet ended with the key still down. */
    public int blocks;
    public int landed;
    public int endedByServer;
    /** Releases the client sent, or (NoItemRelease) kept back. */
    public int releases;
    /** Server ticks with the block up on the server, and those of them with none on the client. */
    public int serverBlockTicks;
    public int ghostBlockTicks;

    public SwordFightSimulation(Config cfg, ConnectionEvents sink) {
        this.cfg = cfg;
        this.sink = sink;
        this.hand = new Random(cfg.seed * 31L + 7L);
        this.net = new Random(cfg.seed * 17L + 3L);
        this.foe = new Random(cfg.seed * 13L + 11L);
    }

    public void run() {
        sink.serverJoinGame(0L, SELF);
        sink.serverHealth(0L, 20.0F, 20);
        sink.serverHeldItemChange(0L, 0);
        sink.serverSlotItem(0L, 0, SWORD_SLOT, SWORD);
        sink.serverSetSlot(0L, 0, SWORD_SLOT);
        wear.holds(0, SWORD >> 16, 1, 0, 0L);
        p.x = 0.5D;
        p.y = GROUND;
        p.z = 0.5D;
        p.onGround = true;
        sink.clientFlying(1_000_000L, true, p.x, p.y, p.z, true, 0.0F, 0.0F, true);
        nextHurt = cfg.hurtEvery;
        double nextServerTick = 10.0D;
        double frameAt = 5.0D;
        double tickAt = 20.0D + hand.nextInt(50);
        nextClick = 500.0D;
        for (int t = 2; t < cfg.durationMs; t++) {
            if (t >= nextServerTick) {
                nextServerTick += 50.0D;
                serverTick(t);
            }
            deliver(t);
            if (t < frameAt) {
                continue;
            }
            frameAt = t + 1000.0D / cfg.fps * (0.7D + 0.6D * hand.nextDouble());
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

    private double through(double t) {
        return t + cfg.latencyMs + cfg.jitterMs * net.nextDouble();
    }

    private void send(int t, int kind, double... args) {
        double[] packet = new double[9];
        packet[1] = kind;
        System.arraycopy(args, 0, packet, 2, args.length);
        upLast = packet[0] = Math.max(upLast, through(t));
        up.add(packet);
    }

    private void write(int t, int kind, double... args) {
        double[] packet = new double[5];
        packet[1] = kind;
        System.arraycopy(args, 0, packet, 2, args.length);
        downLast = packet[0] = Math.max(downLast, through(t));
        down.add(packet);
    }

    /** What reaches the server: the netty thread sees it now, the main thread in its next tick. */
    private void deliver(int t) {
        long nanos = t * 1_000_000L;
        while (!up.isEmpty() && up.peek()[0] <= t) {
            double[] a = up.poll();
            int kind = (int) a[1];
            switch (kind) {
                case FLYING:
                    sink.clientFlying(nanos, a[2] != 0.0D, a[3], a[4], a[5], a[7] != 0.0D, 0.0F, (float) a[8],
                            a[6] != 0.0D);
                    if (wear.due(nanos)) {
                        wear.sent();
                        setSlot(t);
                        transaction(t); // schedulePostTransaction
                    }
                    break;
                case ATTACK:
                    wear.attacked();
                    sink.clientAttack(nanos, TARGET);
                    read.add(kind);
                    break;
                case SWING:
                    sink.clientSwing(nanos);
                    break;
                case USE:
                    wear.used();
                    sink.traceItemUse(nanos, ConnectionEvents.USE_BLOCK);
                    sink.clientBlockPlace(nanos, ConnectionEvents.PLACE_FACE_USE_ITEM);
                    read.add(kind);
                    break;
                case RELEASE:
                    wear.stopped();
                    sink.clientDigging(nanos, ConnectionEvents.DIG_RELEASE_USE_ITEM);
                    read.add(kind);
                    break;
                case ACTION:
                    sink.clientEntityAction(nanos, (int) a[2]);
                    break;
                default:
                    sink.clientTransaction(nanos, 0, (short) a[2], true);
                    break;
            }
        }
    }

    // ---- the server ------------------------------------------------------------------------------------------------

    private void serverTick(int t) {
        serverTick++;
        transaction(t);
        while (!read.isEmpty()) {
            int kind = read.poll();
            if (kind == ATTACK) {
                attacked(t);
            } else {
                serverBlocks = kind == USE;
            }
        }
        if (slotDirty) {
            slotDirty = false;
            stack(t);
        }
        if (serverBlocks) {
            serverBlockTicks++;
            ghostBlockTicks += using ? 0 : 1;
        }
        if (cfg.hurtEvery > 0 && --nextHurt <= 0) {
            nextHurt = cfg.hurtEvery - 3 + foe.nextInt(7);
            double a = foe.nextDouble() * Math.PI * 2.0D;
            int x = (int) (Math.cos(a) * 0.4D * 8000);
            int y = (int) (0.36D * 8000);
            int z = (int) (Math.sin(a) * 0.4D * 8000);
            transaction(t);
            sink.serverEntityVelocity(t * 1_000_000L, SELF, x, y, z);
            write(t, VELOCITY, x, y, z);
            burst = true;
        }
        if (cfg.opponentMoves || burst) {
            transaction(t);
        }
        burst = false;
    }

    private void transaction(int t) {
        short id = --transaction;
        if (id == Short.MIN_VALUE) {
            transaction = -1;
        }
        sink.serverTransaction(t * 1_000_000L, 0, id, false);
        write(t, TRANSACTION, id);
    }

    /** The server has another stack for the client: sent, unless only its wear is new and may wait. */
    private void stack(int t) {
        if (!wear.waits(t * 1_000_000L, 0, 0, SWORD >> 16, 1, damage, 0L) || !cfg.wearWaits) {
            wear.sent();
            setSlot(t);
            burst = true;
        }
    }

    private void setSlot(int t) {
        sink.serverSlotItem(t * 1_000_000L, 0, SWORD_SLOT, SWORD);
        sink.serverSetSlot(t * 1_000_000L, 0, SWORD_SLOT);
        write(t, SET_SLOT);
    }

    private void attacked(int t) {
        if (serverTick - lastHurt < HURT_TICKS) {
            return;
        }
        lastHurt = serverTick;
        landed++;
        if (serverBlocks && cfg.blockFix) {
            // ItemUseFix: an equal copy in the hand, which ends the use on both sides.
            serverBlocks = false;
            stack(t);
        }
        if (cfg.breakable) {
            slotDirty = true;
            damage = (damage + 1) % 1500;
        }
    }

    // ---- the client ------------------------------------------------------------------------------------------------

    private void received(int t) {
        while (!down.isEmpty() && down.peek()[0] <= t) {
            double[] a = down.poll();
            if (a[1] == TRANSACTION) {
                send(t, ANSWER, a[2]);
            } else if (a[1] == SET_SLOT) {
                stack++;
            } else {
                p.motionX = a[2] / 8000.0D;
                p.motionY = a[3] / 8000.0D;
                p.motionZ = a[4] / 8000.0D;
            }
        }
    }

    private void tick(int t, boolean readsMouse) {
        plan(t);
        if (useDelay > 0) {
            useDelay--;
        }
        int clicks = 0;
        int presses = 0;
        while (readsMouse && !mouse.isEmpty() && mouse.peek()[0] <= t) {
            int event = (int) mouse.poll()[1];
            clicks += event == CLICK ? 1 : 0;
            presses += event == USE_DOWN ? 1 : 0;
            useHeld = event == USE_DOWN || event != USE_UP && useHeld;
        }
        boolean slowedByHit = false;
        if (using) {
            if (!useHeld) {
                using = false;
                releases++;
                if (!cfg.noRelease) {
                    send(t, RELEASE);
                }
            }
        } else {
            for (int i = 0; i < clicks; i++) {
                send(t, SWING);
                if (hand.nextDouble() < cfg.inReach) {
                    send(t, ATTACK);
                    slowedByHit |= sprinting;
                }
            }
            for (int i = 0; i < presses; i++) {
                use(t);
            }
        }
        if (useHeld && useDelay == 0 && !using) {
            use(t);
        }
        if (using && usedStack != stack) {
            using = false; // EntityPlayer.onUpdate: another stack in the hand
            endedByServer++;
        }
        move(t, slowedByHit);
    }

    private void use(int t) {
        useDelay = 4;
        send(t, USE);
        if (!using) {
            blocks++;
        }
        using = true;
        usedStack = stack;
    }

    /** The hand's next click, and the block after it. */
    private void plan(int t) {
        if (cfg.style == Style.CLICKS) {
            while (nextClick <= t + 50) {
                clickAt(nextClick);
                nextClick += Math.max(35.0D, around(1000.0D / cfg.cps));
            }
            return;
        }
        boolean falling = !p.onGround && p.motionY < -0.05D;
        if (falling && !clickPlanned && t > 500) {
            clickAt(t + 100.0D * hand.nextDouble());
        }
        clickPlanned = falling;
    }

    private void clickAt(double at) {
        mouse.add(new double[]{at, CLICK});
        if (!useHeld && mouse.stream().noneMatch(e -> e[1] == USE_UP) && hand.nextDouble() < cfg.blockShare) {
            double down = at + around(cfg.blockAfterMs);
            mouse.add(new double[]{down, USE_DOWN});
            mouse.add(new double[]{down + around(cfg.blockMs), USE_UP});
        }
    }

    private double around(double mean) {
        return mean * Math.exp(cfg.sigma * hand.nextGaussian() - cfg.sigma * cfg.sigma / 2.0D);
    }

    private void move(int t, boolean slowedByHit) {
        if (hand.nextInt(12) == 0) {
            strafe = hand.nextInt(3) - 1;
        }
        boolean was = sprinting;
        if (slowedByHit) {
            // attackTargetEntityWithCurrentItem; the held sprint key starts it again in this tick's onLivingUpdate.
            p.motionX *= 0.6D;
            p.motionZ *= 0.6D;
        }
        sprinting = !using && !p.collidedHorizontally;
        p.airSprinting = was; // jumpMovementFactor is set at the end of the tick before
        p.sprinting = sprinting;
        p.moveSpeed = sprinting ? (float) (0.1D * (1.0D + (double) 0.3F)) : 0.1F;
        p.yaw = 0.0F;
        boolean jump = cfg.style == Style.CRITS && p.onGround;
        p.tick(SwordFightSimulation::flat, 1, strafe, jump, using);
        if (sprinting != sentSprint) {
            sentSprint = sprinting;
            send(t, ACTION, sprinting ? PlayerContext.ACTION_START_SPRINTING : PlayerContext.ACTION_STOP_SPRINTING);
        }
        double dx = p.x - sentX;
        double dy = p.y - sentY;
        double dz = p.z - sentZ;
        boolean moved = dx * dx + dy * dy + dz * dz > 9.0E-4D || ++sinceSent >= 20;
        if (moved) {
            sentX = p.x;
            sentY = p.y;
            sentZ = p.z;
            sinceSent = 0;
        }
        boolean looked = hand.nextInt(4) != 0;
        pitch = looked ? (float) (10.0D + hand.nextInt(40) * 0.15D) : pitch;
        send(t, FLYING, moved ? 1 : 0, p.x, p.y, p.z, p.onGround ? 1 : 0, pitch != sentPitch ? 1 : 0, pitch);
        sentPitch = pitch;
    }

    /** Stone up to y 63. */
    public static int flat(int x, int y, int z) {
        return y < (int) GROUND ? 1 << 4 : 0;
    }
}
