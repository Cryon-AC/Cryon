package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.fly.FlyChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryWalkChecks;
import com.rajozost.anticheat.core.check.jump.JumpChecks;
import com.rajozost.anticheat.core.check.keepsprint.KeepSprintChecks;
import com.rajozost.anticheat.core.check.noslow.NoSlowChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.speed.SpeedChecks;
import com.rajozost.anticheat.core.check.sprint.SprintChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.version.LowPrecisionVelocity;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.IntPredicate;

/**
 * A {@link VanillaClient} walking, jumping, sneaking, sprinting and swimming by random keys through a small walled
 * arena, as one connection through the movement checks: a transaction every tick, knockback now and then, a ping of
 * 50-200 ms with jitter, stops long enough for ticks without a packet. Deterministic for a seed and the client's own
 * moves. The features (one letter each) say what stands in the arena and what the player does:
 *
 * <ul>
 * <li>{@code s} soul sand, snow layers, a ladder and vines
 * <li>{@code w} water, {@code l} lava: a pool with steps, slabs, a ladder and soul sand, a shallow flow, waterfalls
 * <li>{@code b} cobwebs, {@code j} slime
 * <li>{@code d} Depth Strider boots, {@code u} draws a bow
 * <li>{@code t} teleports: somewhere else, back to where it was a few ticks ago, and off a vehicle it rode
 * <li>{@code r} 1.19+: digs under and around it that the server refuses, answered at once (a proxy) or two ticks later
 * <li>{@code K} no knockback
 * </ul>
 */
public final class VanillaClientRun implements VanillaClient.Output {

    private static final long TICK = 50_000_000L;
    private static final int SELF = 1;
    private static final int VEHICLE = 50;
    private static final int V1_21_6 = 771;

    private static final int TRANSACTION = 0;
    private static final int VELOCITY = 1;
    private static final int TELEPORT = 2;
    private static final int MOUNT = 3;
    private static final int BLOCK_BACK = 5;
    private static final int DISMOUNT = 4;

    /** Flags by check id. */
    public final Map<String, Integer> flags = new TreeMap<>();
    /** The first flags with the tick and detail. */
    public final List<String> details = new ArrayList<>();
    /** Ticks with a liquid at the player, and those PredictionA judged. */
    public int liquidTicks;
    public int liquidJudged;

    private final VanillaClient client;
    private final Arena arena;
    private final Random random;
    private final int ticks;
    private final String features;
    private final int protocol;
    private final PlayerContext player;
    private final PredictionChecks prediction;
    /** The translator ends every tick of a 1.21.2+ client with a flying packet (ViaVersion's setting). */
    private final boolean tickEnd;

    private final ArrayDeque<long[]> toClient = new ArrayDeque<>();
    private long oneWay;
    private long nextServerTick;
    private long lastDelivery;
    private long at;
    private long lastArrival;
    private short transaction = -1;
    private int knockbackIn = 80;
    private int teleportIn = 60;
    private int rideLeft;
    private boolean riding;
    private float yaw;
    private float pitch = 10;
    /** The last positions sent, for a setback. */
    private final double[][] sent = new double[8][];
    private int sentCount;
    private boolean sentFlying;
    private boolean shiftSent;
    private boolean usingItem;
    private int tick;
    /** Cells the client dug and the server refused: {@code x, y, z}, where the client stood, when it arrived. */
    private final List<double[]> digs = new ArrayList<>();
    /** ViaVersion runs on the proxy: it answers a dig at once. */
    private final boolean proxy;

    public VanillaClientRun(VanillaClient client, String features, int seed, int ticks) {
        this.client = client;
        this.ticks = ticks;
        this.features = features;
        random = new Random(seed * 1000003L + 7);
        proxy = (seed & 2) != 0;
        arena = new Arena(client);
        arena.build(features, new Random(seed));
        protocol = client.protocol();
        tickEnd = Protocols.sendsTickEnd(protocol) && (seed & 1) == 0;
        CheckConfig config = CheckConfig.defaults();
        ViolationSink sink = v -> {
            flags.merge(v.check.id(), 1, Integer::sum);
            if (details.size() < 40) {
                details.add("t" + tick + " " + v.check.id() + " " + v.detail);
            }
        };
        player = new PlayerContext(new UUID(protocol, seed), "sim");
        prediction = new PredictionChecks(() -> config, sink, 0);
        PhaseChecks phase = new PhaseChecks(() -> config, sink);
        prediction.setMoveOwner(phase);
        NoSlowChecks noSlow = new NoSlowChecks(() -> config, sink, 0);
        SpeedChecks speed = new SpeedChecks(() -> config, sink);
        FlyChecks fly = new FlyChecks(() -> config, sink);
        VelocityChecks velocity = new VelocityChecks(() -> config, sink);
        KeepSprintChecks keepSprint = new KeepSprintChecks(() -> config, sink);
        player.addListeners(new TimerChecks(() -> config, sink));
        player.addListeners(velocity);
        player.addListeners(keepSprint);
        player.addListeners(new BadPacketsChecks(() -> config, sink));
        SprintChecks sprint = null;
        if (Protocols.playerInputPacketId(protocol) >= 0) {
            sprint = new SprintChecks(() -> config, sink);
            player.addListeners(new JumpChecks(() -> config, sink));
            player.addListeners(new InventoryWalkChecks(() -> config, sink));
            player.addListeners(sprint);
        }
        player.addListeners(speed);
        player.addListeners(fly);
        player.addListeners(noSlow);
        player.addTickListener(phase);
        player.addTickListener(prediction);
        player.addMotionListener(prediction);
        player.addItemUseListener(prediction);
        player.addFlagListener(prediction);
        player.addHealthListener(prediction);
        BlockView walls = (x, y, z, sequence) -> {
            int state = arena.state(x, y, z);
            return state < PredictionWorld.OR_AIR && BlockShapes.fullCube(state >>> 4);
        };
        SprintChecks sprinting = sprint;
        player.addTickListener((p, nanos) -> {
            long before = prediction.judged();
            velocity.drain(arena);
            keepSprint.drain(arena);
            noSlow.drain(arena);
            speed.drain(arena);
            fly.drain(arena);
            if (sprinting != null) {
                sprinting.drain(arena);
            }
            phase.drain(walls, arena, false);
            prediction.drain(arena);
            if (inLiquid()) {
                liquidTicks++;
                if (prediction.judged() > before) {
                    liquidJudged++;
                }
            }
        });
    }

    public long judged() {
        return prediction.judged();
    }

    private static int floor(double v) {
        return (int) Math.floor(v);
    }

    private boolean inLiquid() {
        for (int y = floor(client.y()); y <= floor(client.y() + 1.8D); y++) {
            int id = arena.placed(floor(client.x()), y, floor(client.z())) >>> 4;
            if (id >= 8 && id <= 11) {
                return true;
            }
        }
        return false;
    }

    private void toClient(long sent, int kind, long a, long b, long c) {
        long when = Math.max(lastDelivery, sent + oneWay + 3_000_000L * random.nextInt(3));
        lastDelivery = when;
        toClient.add(new long[] {when, kind, a, b, c});
    }

    private void server(long until) {
        for (; nextServerTick <= until; nextServerTick += TICK) {
            long now = nextServerTick;
            if (!features.contains("K") && --knockbackIn <= 0) {
                knockbackIn = 40 + random.nextInt(120);
                int x = (int) (random.nextGaussian() * 3200);
                int z = (int) (random.nextGaussian() * 3200);
                player.serverEntityVelocity(now, SELF, x, 2880, z);
                toClient(now, VELOCITY, x, 2880, z);
            }
            if (features.contains("t")) {
                teleports(now);
            }
            for (double[] dig : digs) {
                if (dig[7] >= 0 && dig[6] <= now && --dig[7] < 0) {
                    // ViaVersion's answer.
                    toClient(now, BLOCK_BACK, (long) dig[0], (long) dig[1], (long) dig[2]);
                }
            }
            short id = transaction;
            transaction = (short) (id == Short.MIN_VALUE ? -1 : id - 1);
            player.serverTransaction(now, 0, id, false);
            toClient(now, TRANSACTION, id, 0, 0);
        }
    }

    private static final double[][] SPOTS = {{12.5, 4, 12.5}, {12.5, 7, 12.5}, {13.7, 4.42, 11.3}, {6.5, 2, 6.5},
            {6.5, 5, 6.5}};

    private void teleports(long now) {
        if (rideLeft > 0) {
            if (--rideLeft == 0) {
                player.serverAttachEntity(now, SELF, -1);
                toClient(now, DISMOUNT, 0, 0, 0);
                teleport(now, SPOTS[random.nextInt(SPOTS.length)]);
            }
        } else if (--teleportIn <= 0) {
            teleportIn = 20 + random.nextInt(100);
            int kind = random.nextInt(4);
            if (kind == 0) {
                rideLeft = 5 + random.nextInt(40);
                player.serverAttachEntity(now, SELF, VEHICLE);
                toClient(now, MOUNT, 0, 0, 0);
            } else if (kind == 1 || sentCount < sent.length) {
                teleport(now, SPOTS[random.nextInt(SPOTS.length)]);
            } else {
                teleport(now, sent[(sentCount - 1 - random.nextInt(sent.length)) & 7]);
            }
        }
    }

    private void teleport(long now, double[] to) {
        if (features.contains("r")
                && BlockShapes.fullCube(arena.placed(floor(to[0]), floor(to[1]), floor(to[2])) >>> 4)) {
            // Not into a block: put back there again and again, it would only show how a client leaves one.
            to = SPOTS[0];
        }
        player.serverPlayerPosLook(now, to[0], to[1], to[2], 0.0F, 0.0F, 0);
        toClient(now, TELEPORT, Double.doubleToRawLongBits(to[0]), Double.doubleToRawLongBits(to[1]),
                Double.doubleToRawLongBits(to[2]));
    }

    private void velocity(double x, double y, double z) {
        if (Protocols.lowPrecisionVelocity(protocol)) {
            double scale = LowPrecisionVelocity.scale(x, y, z);
            client.velocity(LowPrecisionVelocity.component(x, scale), LowPrecisionVelocity.component(y, scale),
                    LowPrecisionVelocity.component(z, scale));
        } else {
            client.velocity(x, y, z);
        }
    }

    public VanillaClientRun run() {
        long start = 1_000_000_000L;
        player.clientVersion(start, protocol);
        if (tickEnd) {
            player.clientTickEnd(start);
        }
        player.serverJoinGame(start, SELF);
        player.serverGameMode(start, ConnectionEvents.GAME_MODE_SURVIVAL);
        player.serverHealth(start, 20F, 20);
        yaw = random.nextFloat() * 360;
        client.spawn(12.5, 4, 12.5, yaw, pitch);
        if (features.contains("d")) {
            arena.strider = 1 + random.nextInt(3);
            client.depthStrider(arena.strider);
        }
        oneWay = (1 + random.nextInt(4)) * TICK / 2;
        nextServerTick = start + TICK;
        lastDelivery = start;
        lastArrival = start;
        long now = start;
        int keys = VanillaClient.SPRINT;
        int idle = 0;
        boolean liquid = features.contains("w") || features.contains("l");
        int seek = 0;
        double seekX = 0;
        double seekZ = 0;
        for (tick = 0; tick < ticks; tick++) {
            now += TICK;
            arena.now = tick;
            List<long[]> arrived = new ArrayList<>();
            while (!toClient.isEmpty() && toClient.peek()[0] <= now) {
                arrived.add(toClient.poll());
            }
            at = Math.max(lastArrival + 4, now + oneWay + 3_000_000L * random.nextInt(4));
            server(at);
            for (long[] p : arrived) {
                receive(p);
            }
            if (riding) {
                // A passenger's tick: the look and the keys.
                yaw += (float) (random.nextGaussian() * 10);
                lastArrival = at;
                player.clientFlying(at, false, 0, 0, 0, true, yaw, pitch, client.onGround());
                player.clientSteerVehicle(at, 0.0F, 0.98F, false, false);
                continue;
            }
            boolean wet = inLiquid();
            if (idle > 0) {
                idle--;
                keys &= VanillaClient.SHIFT;
            } else {
                keys = keys(keys, wet);
                if (random.nextInt(80) == 0) {
                    idle = 5 + random.nextInt(30);
                }
                if (liquid && seek == 0 && random.nextInt(150) == 0) {
                    seek = 60 + random.nextInt(60);
                    double[] goal = GOALS[random.nextInt(GOALS.length)];
                    seekX = goal[0];
                    seekZ = goal[1];
                }
                if (seek > 0) {
                    seek--;
                    keys = keys & ~VanillaClient.BACK | VanillaClient.FORWARD;
                    double goal = Math.toDegrees(Math.atan2(client.x() - seekX, seekZ - client.z()));
                    yaw += wrap((float) goal - yaw) + (float) random.nextGaussian();
                } else {
                    yaw += (float) (random.nextGaussian() * 10);
                }
                pitch = Math.max(-90, Math.min(90, pitch + (float) (random.nextGaussian() * (wet ? 8 : 2))));
                if (!wet && Math.abs(pitch) > 60) {
                    pitch *= 0.9F;
                }
            }
            if (features.contains("u") && random.nextInt(25) == 0) {
                useItem();
            }
            if (features.contains("r") && Protocols.putsBack(protocol) && tick > 5 && random.nextInt(4) == 0) {
                dig(random.nextInt(2) == 0);
            }
            sentFlying = false;
            client.tick(keys, yaw, pitch, this);
        }
        return this;
    }

    /** A packet at the client, before its tick. */
    private void receive(long[] p) {
        if (p[1] == TRANSACTION) {
            player.clientTransaction(at, 0, (short) p[2], true);
            lastArrival = at;
        } else if (p[1] == VELOCITY) {
            velocity(p[2] / 8000.0D, p[3] / 8000.0D, p[4] / 8000.0D);
        } else if (p[1] == TELEPORT) {
            double x = Double.longBitsToDouble(p[2]);
            double y = Double.longBitsToDouble(p[3]);
            double z = Double.longBitsToDouble(p[4]);
            yaw = 0.0F;
            pitch = 0.0F;
            client.teleport(x, y, z, yaw, pitch);
            lastArrival = at;
            player.clientFlying(at, true, x, y, z, true, yaw, pitch, false);
        } else if (p[1] == BLOCK_BACK) {
            int x = (int) p[2];
            int y = (int) p[3];
            int z = (int) p[4];
            for (int i = 0; i < digs.size(); i++) {
                double[] dig = digs.get(i);
                if (dig[0] == x && dig[1] == y && dig[2] == z) {
                    digs.remove(i);
                    client.blockBack(x, y, z, arena.placed(x, y, z), dig[3], dig[4], dig[5]);
                    break;
                }
            }
        } else {
            riding = p[1] == MOUNT;
        }
    }

    private static final double[][] GOALS = {{6, 6}, {8, 4}, {3, 5.5}, {18, 5}, {17.5, 21.5}, {15.5, 19.5}};

    private int keys(int keys, boolean wet) {
        if (random.nextInt(8) == 0) {
            keys &= ~15;
            keys |= random.nextInt(4) != 0 ? VanillaClient.FORWARD : random.nextInt(3) == 0 ? VanillaClient.BACK : 0;
            int side = random.nextInt(3);
            keys |= side == 0 ? 0 : side == 1 ? VanillaClient.LEFT : VanillaClient.RIGHT;
        }
        if (random.nextInt(wet ? 6 : 10) == 0) {
            keys &= ~VanillaClient.JUMP;
            if (random.nextInt(wet ? 2 : 3) == 0) {
                keys |= VanillaClient.JUMP;
            }
        }
        if (random.nextInt(30) == 0) {
            keys ^= VanillaClient.SHIFT;
        }
        if (random.nextInt(50) == 0) {
            keys &= ~VanillaClient.SHIFT;
        }
        if (random.nextInt(40) == 0) {
            if ((keys & VanillaClient.SPRINT) == 0) {
                keys |= VanillaClient.SPRINT;
            } else if (random.nextInt(3) == 0) {
                keys &= ~VanillaClient.SPRINT;
            }
        }
        return keys;
    }

    private static float wrap(float f) {
        f %= 360;
        return f >= 180 ? f - 360 : f < -180 ? f + 360 : f;
    }

    /** Breaks a stone or ice block at once: the one under its feet, or one ahead. */
    private void dig(boolean under) {
        double turn = Math.toRadians(yaw);
        int x = floor(client.x() - (under ? 0.0D : 0.8D * Math.sin(turn)));
        int y = floor(client.y() + 0.001D) - (under ? 1 : random.nextInt(3) - 1);
        int z = floor(client.z() + (under ? 0.0D : 0.8D * Math.cos(turn)));
        int state = arena.placed(x, y, z);
        if (y < 1 || x < 1 || z < 1 || x > 24 || z > 24 || !BlockShapes.fullCube(state >>> 4)) {
            return;
        }
        for (double[] dig : digs) {
            if (dig[0] == x && dig[1] == y && dig[2] == z) {
                return;
            }
        }
        client.block(x, y, z, 0);
        // Where the player stood when it changed the block; the server handles the dig in its next tick.
        digs.add(new double[] {x, y, z, client.x(), client.y(), client.z(), at, proxy ? -1 : 1});
        if (proxy) {
            toClient(at, BLOCK_BACK, x, y, z);
        }
        arena.soft(x, y, z, tick + 80);
        lastArrival = at;
        player.clientDigging(at, ConnectionEvents.DIG_START);
        player.digTarget(at, x, y, z, state >>> 4, 0, 0);
    }

    private void useItem() {
        usingItem = !usingItem;
        client.useItem(usingItem);
        lastArrival = at;
        if (usingItem) {
            player.traceItemUse(at, ConnectionEvents.USE_BOW);
            player.clientBlockPlace(at, ConnectionEvents.PLACE_FACE_USE_ITEM);
        } else {
            player.clientDigging(at, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        }
    }

    @Override
    public void flying(boolean pos, double x, double y, double z, boolean look, float yaw, float pitch,
            boolean ground) {
        sentFlying = true;
        lastArrival = at;
        if (pos) {
            sent[sentCount++ & 7] = new double[] {x, y, z};
        }
        player.clientFlying(at, pos, x, y, z, look, yaw, pitch, ground);
    }

    @Override
    public void action(int action) {
        player.clientEntityAction(at, action);
    }

    @Override
    public void input(int keys) {
        player.clientInput(at, keys);
        boolean shift = (keys & VanillaClient.SHIFT) != 0;
        if (protocol >= V1_21_6 && shift != shiftSent) {
            // The client no longer sends its sneaking; ViaVersion makes it from the keys.
            shiftSent = shift;
            player.clientEntityAction(at,
                    shift ? ConnectionEvents.ACTION_START_SNEAKING : ConnectionEvents.ACTION_STOP_SNEAKING);
        }
    }

    @Override
    public void tickEnd() {
        if (tickEnd && !sentFlying) {
            player.clientFlying(at, false, 0, 0, 0, false, 0, 0, client.onGround());
        }
    }

    /** The blocks of a run, as the server and the client know them; {@link MotionView} by the plugin's rules. */
    private static final class Arena implements PredictionWorld, MotionView {
        private static final int SIZE = 26;
        private static final int HEIGHT = 12;
        private static final int STONE = 1 << 4;

        private final int[] states = new int[SIZE * SIZE * HEIGHT];
        private final VanillaClient client;
        private int strider;
        private int[] softUntil;
        private int now;

        Arena(VanillaClient client) {
            this.client = client;
        }

        private void set(int x, int y, int z, int state) {
            states[(y * SIZE + z) * SIZE + x] = state;
            client.block(x, y, z, state);
        }

        private void fill(int x0, int y0, int z0, int x1, int y1, int z1, int state) {
            for (int x = x0; x <= x1; x++) {
                for (int y = y0; y <= y1; y++) {
                    for (int z = z0; z <= z1; z++) {
                        set(x, y, z, state);
                    }
                }
            }
        }

        void build(String features, Random random) {
            int end = SIZE - 1;
            fill(0, 0, 0, end, 3, end, STONE);
            fill(0, 4, 0, 0, 11, end, STONE);
            fill(end, 4, 0, end, 11, end, STONE);
            fill(0, 4, 0, end, 11, 0, STONE);
            fill(0, 4, end, end, 11, end, STONE);
            for (int x = 1; x < end; x++) {
                for (int z = 1; z < end; z++) {
                    if (!spawnArea(x, z)) {
                        clutter(x, z, random);
                    }
                }
            }
            if (features.contains("s")) {
                surfaces(random);
            }
            if (features.contains("w")) {
                liquid(9 << 4);
            } else if (features.contains("l")) {
                liquid(11 << 4);
            }
            if (features.contains("b")) {
                for (int i = 0; i < 14; i++) {
                    int x = 2 + random.nextInt(21);
                    int z = 2 + random.nextInt(21);
                    if (!spawnArea(x, z)) {
                        set(x, 4, z, 30 << 4);
                        if (random.nextBoolean()) {
                            set(x, 5, z, 30 << 4);
                        }
                    }
                }
            }
            if (features.contains("j")) {
                // Patches of the floor, some raised by a block, some with air or a slab of clutter above.
                for (int i = 0; i < 14; i++) {
                    int x = 1 + random.nextInt(20);
                    int z = 1 + random.nextInt(20);
                    int y = random.nextInt(4) == 0 ? 4 : 3;
                    boolean clear = random.nextInt(3) != 0;
                    for (int k = 0; k < 16; k++) {
                        int px = x + (k & 3);
                        int pz = z + (k >> 2);
                        if (y == 3 || !spawnArea(px, pz)) {
                            set(px, y, pz, 165 << 4);
                        }
                        if (clear && !spawnArea(px, pz)) {
                            fill(px, y + 1, pz, px, 8, pz, 0);
                        }
                    }
                }
            }
        }

        private static boolean spawnArea(int x, int z) {
            return x > 10 && x < 15 && z > 10 && z < 15;
        }

        /** Pillars, slabs, ice, carpet and low ceilings. */
        private void clutter(int x, int z, Random random) {
            double p = random.nextDouble();
            if (p < 0.04) {
                set(x, 4, z, STONE);
                if (random.nextBoolean()) {
                    set(x, 5, z, STONE);
                }
            } else if (p < 0.08) {
                set(x, 4, z, 44 << 4 | (random.nextInt(4) == 0 ? 8 : 0));
            } else if (p < 0.10) {
                set(x, 3, z, 79 << 4);
            } else if (p < 0.11) {
                set(x, 4, z, 171 << 4);
            } else if (p < 0.12) {
                set(x, 6, z, STONE);
            }
        }

        private void surfaces(Random random) {
            fill(3, 3, 9, 7, 3, 13, 88 << 4);
            for (int x = 15; x < 20; x++) {
                for (int z = 15; z < 20; z++) {
                    fill(x, 4, z, x, 9, z, 0);
                    set(x, 4, z, 78 << 4 | 1 + random.nextInt(7));
                }
            }
            for (int z : new int[] {4, 5, 6, 17, 18}) {
                fill(1, 4, z, 1, 9, z, 65 << 4 | 5);
            }
            for (int z : new int[] {8, 9, 15}) {
                fill(SIZE - 2, 4, z, SIZE - 2, 9, z, 106 << 4 | 8);
            }
        }

        private void liquid(int source) {
            boolean water = source == 9 << 4;
            int flowing = source - 16;
            // A pool 3 deep, flush with the ground: steps, slabs and a ladder out, soul sand, ice at its edge.
            fill(2, 1, 2, 11, 3, 9, source);
            fill(2, 4, 2, 11, 8, 9, 0);
            fill(4, 1, 4, 4, 2, 4, STONE);
            set(8, 3, 9, 44 << 4);
            set(9, 3, 9, 44 << 4 | 8);
            fill(6, 1, 6, 7, 1, 7, 88 << 4);
            fill(9, 4, 2, 11, 4, 4, 79 << 4);
            fill(2, 1, 5, 2, 4, 5, 65 << 4 | 5);
            // A shallow flow, lower with the distance from its source.
            for (int x = 14; x < 24; x++) {
                for (int z = 2; z < 10; z++) {
                    fill(x, 4, z, x, 8, z, 0);
                    int level = (z - 2) * (water ? 1 : 2);
                    if (level < 8) {
                        set(x, 4, z, flowing | level);
                    }
                }
            }
            fill(14, 4, 2, 23, 4, 2, source);
            // Falls down three sides of a tower.
            fill(14, 4, 20, 16, 7, 22, STONE);
            set(15, 8, 21, source);
            set(17, 8, 21, 0);
            for (int[] f : new int[][] {{17, 21}, {15, 19}, {13, 21}}) {
                fill(f[0], 4, f[1], f[0], 8, f[1], 0);
                fill(f[0], 4, f[1], f[0], 7, f[1], flowing | 8);
                set(f[0], 8, f[1], flowing | 1);
                for (int[] side : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                    if (placed(f[0] + side[0], 4, f[1] + side[1]) == 0) {
                        set(f[0] + side[0], 4, f[1] + side[1], flowing | (water ? 1 : 2));
                    }
                }
            }
        }

        /** The client may not have the block at this place until {@code tick} (as BlockSync knows it: 3 s). */
        void soft(int x, int y, int z, int tick) {
            if (softUntil == null) {
                softUntil = new int[states.length];
            }
            softUntil[(y * SIZE + z) * SIZE + x] = tick;
        }

        /** The server's block. */
        int placed(int x, int y, int z) {
            return x < 0 || z < 0 || x >= SIZE || z >= SIZE || y < 0 ? STONE
                    : y >= HEIGHT ? 0 : states[(y * SIZE + z) * SIZE + x];
        }

        @Override
        public int state(int x, int y, int z) {
            int state = placed(x, y, z);
            return softUntil == null || state == 0 || x < 0 || z < 0 || x >= SIZE || z >= SIZE || y < 0
                    || now > softUntil[(y * SIZE + z) * SIZE + x] ? state : state | OR_AIR;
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
            return strider;
        }

        private boolean all(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                IntPredicate id) {
            for (int x = floor(minX); x <= floor(maxX); x++) {
                for (int y = floor(minY); y <= floor(maxY); y++) {
                    for (int z = floor(minZ); z <= floor(maxZ); z++) {
                        if (!id.test(placed(x, y, z) >>> 4)) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }

        private static boolean slippery(int id) {
            return id == 79 || id == 165;
        }

        @Override
        public boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                long ackedSequence) {
            return all(minX, minY, minZ, maxX, maxY, maxZ, id -> id == 0);
        }

        @Override
        public boolean calm(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                long ackedSequence) {
            return all(minX, minY, minZ, maxX, maxY, maxZ, id -> !(id >= 8 && id <= 11) && id != 30 && id != 88);
        }

        @Override
        public boolean plainFloor(double x, double y, double z, long ackedSequence) {
            return !slippery(placed(floor(x), floor(y) - 1, floor(z)) >>> 4);
        }

        @Override
        public boolean plainFloorUnder(double x, double y, double z, long ackedSequence) {
            int below = floor(y - 0.5000001D);
            int feet = floor(y) - 1;
            return all(x - 0.33D, Math.min(below, feet), z - 0.33D, x + 0.33D, Math.max(below, feet), z + 0.33D,
                    id -> !slippery(id));
        }

        @Override
        public boolean soulSandUnder(double x, double y, double z, long ackedSequence) {
            int below = floor(y - 0.5000001D);
            return !all(x - 0.33D, below, z - 0.33D, x + 0.33D, below, z + 0.33D, id -> id != 88);
        }

        @Override
        public boolean stuck(double x, double y, double z, long ackedSequence) {
            int by = floor(y + 0.5D);
            for (int i = 0; i < 4; i++) {
                double cx = x + ((i & 1) == 0 ? -0.21D : 0.21D);
                double cz = z + ((i & 2) == 0 ? -0.21D : 0.21D);
                if (!all(cx, by, cz, cx, by + 1, cz, id -> id == 0)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean solidFloor(double minX, double minZ, double maxX, double maxZ, double y, long ackedSequence) {
            return all(minX, y - 0.001D, minZ, maxX, y - 0.001D, maxZ, BlockShapes::fullCube);
        }

        @Override
        public boolean unsupported(double minX, double minZ, double maxX, double maxZ, double minY, double maxY,
                long ackedSequence) {
            return all(minX, floor(minY) - 1, minZ, maxX, maxY, maxZ, id -> id == 0);
        }
    }
}
