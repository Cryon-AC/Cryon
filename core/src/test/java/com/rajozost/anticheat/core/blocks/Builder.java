package com.rajozost.anticheat.core.blocks;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.movement.PredictionWorld;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * A 1.8 client that builds, digs and walks over what it builds, and its server, which hears of it a trip later, turns the
 * blocks by the look of the tick before and refuses some. The client's own blocks change at once. What a click sets is
 * written out here once more, apart from {@link OwnClicks}. {@link PredictionChecks} judges it over {@link PlayerBlocks}.
 */
final class Builder {

    static final int[] ITEMS = {1, 5, 44, 126, 182, 44, 126, 182, 53, 85, 102, 107, 96, 50, 30, 171, 380, 276, 280, 323};
    private static final int STONE = 1;
    private static final int SIDE = 24;
    private static final long TICK = 50_000_000L;
    private static final long MS = 1_000_000L;
    private static final double WALK = 0.10000000149011612D;
    private static final int KEEP = 10;

    /** What a click or a dig said: {@code kind}, the block, side and sixteenth, the item, and the look the server has. */
    private static final class Act {
        boolean dig;
        int x;
        int y;
        int z;
        int face;
        int hit;
        int item;
        int data;
        float yaw;
        boolean sneaking;
        double[] feet;
    }

    final List<String> wrong = new ArrayList<>();
    final PredictionChecks prediction;
    int clicks;
    int ticks;
    /** An item it clicks the block under its feet with in every tick, instead of building. */
    int steady;
    /** Falls no faster than this. */
    double glide = Double.NaN;

    private final Random random;
    private final long ping;
    /** Every so many ticks a packet is lost, and all after it wait for it; 0 none. */
    private final int lossy;
    private final Map<Long, Integer> client = new HashMap<>();
    private final Map<Long, Integer> server = new HashMap<>();
    private final TestWorld source = new TestWorld();
    private final WorldBlocks copy;
    private final PlayerContext player = new PlayerContext(new UUID(0L, 1L), "builder");
    private final PlayerBlocks blocks = new PlayerBlocks(null);
    private final View view = new View();
    private final PlayerPhysics body = new PlayerPhysics();
    /** On the way to the client: when it comes, a transaction's id, or a block and its state. */
    private final ArrayDeque<long[]> down = new ArrayDeque<>();
    private final List<Act> up = new ArrayList<>();
    private final long[][] settles = new long[KEEP][];
    private long downHeld;
    private long upHeld;
    private int tick;
    private int drains;
    private int digging;
    private Act dug;
    private float yaw;

    Builder(long seed, int pingMs, int lossy) {
        random = new Random(seed);
        ping = pingMs * MS;
        this.lossy = lossy;
        CheckConfig config = CheckConfig.defaults();
        prediction = new PredictionChecks(() -> config, v -> wrong.add(v.detail + " in tick " + tick));
        player.addListeners(prediction);
        for (int x = -SIDE; x < SIDE; x++) {
            for (int z = -SIDE; z < SIDE; z++) {
                for (int y = 60; y < 64; y++) {
                    place(x, y, z, STONE << 4);
                }
                if (random.nextInt(16) == 0 && Math.abs(x) > 2) {
                    place(x, 64, z, random.nextBoolean() ? STONE << 4 : 44 << 4);
                }
            }
        }
        copy = new WorldBlocks(source, -1);
    }

    private void place(int x, int y, int z, int state) {
        client.put(BlockKeys.key(x, y, z), state);
        serverSets(x, y, z, state);
    }

    private void serverSets(int x, int y, int z, int state) {
        server.put(BlockKeys.key(x, y, z), state);
        source.set(x, y, z, state);
    }

    private static int floor(double v) {
        return (int) Math.floor(v);
    }

    // The client.

    void run(int count) {
        long start = 1_000_000_000L;
        player.serverJoinGame(start, 1);
        player.serverGameMode(start, ConnectionEvents.GAME_MODE_SURVIVAL);
        player.serverHealth(start, 20.0F, 20);
        body.x = 0.5D;
        body.y = 64.0D;
        body.z = 0.5D;
        body.onGround = true;
        long nextTick = start + TICK;
        long last = start;
        int forward = 1;
        int strafe = 0;
        boolean jump = false;
        boolean sneak = false;
        for (ticks = 0; ticks < count; ticks++) {
            long now = start + ticks * TICK + 7 * MS;
            upHeld = lost() ? now + (200 + random.nextInt(600)) * MS : upHeld;
            long at = Math.max(Math.max(last + 10, upHeld), now + ping / 2 + random.nextInt(4) * 10 * MS);
            last = at;
            for (; nextTick <= at; nextTick += TICK) {
                serverTick(nextTick);
            }
            receive(now, at);
            if (random.nextInt(12) == 0) {
                forward = random.nextInt(5) == 0 ? -1 : 1;
                strafe = random.nextInt(3) - 1;
                jump = random.nextInt(3) == 0;
                sneak = random.nextInt(4) == 0;
            }
            boolean far = Math.abs(body.x) > SIDE - 5 || Math.abs(body.z) > SIDE - 5;
            yaw = far ? (float) Math.toDegrees(Math.atan2(body.x, -body.z)) : yaw + (random.nextFloat() - 0.5F) * 40.0F;
            if (player.latency().ackedSequence() > 20) {
                if (steady != 0) {
                    click(underFeet(steady), at + 1);
                } else if (random.nextInt(4) == 0) {
                    click(somewhere(), at + 1);
                }
                dig(at + 2);
            }
            move(far ? 1 : forward, far ? 0 : strafe, jump, sneak, at + 3);
        }
    }

    private boolean lost() {
        return lossy > 0 && random.nextInt(lossy) == 0;
    }

    private void receive(long now, long at) {
        while (!down.isEmpty() && down.peek()[0] <= now) {
            long[] packet = down.poll();
            if (packet.length == 2) {
                player.clientTransaction(at, 0, (short) packet[1], true);
            } else {
                client.put(packet[1], (int) packet[2]);
            }
        }
    }

    private void move(int forward, int strafe, boolean jump, boolean sneak, long at) {
        if (body.sneaking != sneak) {
            player.clientEntityAction(at, sneak ? ConnectionEvents.ACTION_START_SNEAKING
                    : ConnectionEvents.ACTION_STOP_SNEAKING);
        }
        body.sneaking = sneak;
        body.airSprinting = body.sprinting;
        boolean sprint = forward > 0 && !sneak && !body.collidedHorizontally && (body.sprinting || random.nextInt(6) == 0);
        if (body.sprinting != sprint) {
            player.clientEntityAction(at, sprint ? ConnectionEvents.ACTION_START_SPRINTING
                    : ConnectionEvents.ACTION_STOP_SPRINTING);
        }
        body.sprinting = sprint;
        body.moveSpeed = (float) (WALK * (sprint ? 1.0D + 0.30000001192092896D : 1.0D));
        body.yaw = yaw;
        if (!body.onGround && body.motionY < glide) {
            body.motionY = glide;
        }
        body.tick((x, y, z) -> client.getOrDefault(BlockKeys.key(x, y, z), 0), forward, strafe, jump, false);
        blocks.flying(yaw, 40.0F, at);
        view.expect(player.latency().ackedSequence(), at);
        player.clientFlying(at, true, body.x, body.y, body.z, true, yaw, 40.0F, body.onGround);
    }

    private Act underFeet(int item) {
        Act a = new Act();
        a.x = floor(body.x);
        a.y = floor(body.y) - 1;
        a.z = floor(body.z);
        while (a.y > 60 && at(client, a.x, a.y, a.z) == 0) {
            a.y--;
        }
        a.face = 1;
        a.item = item;
        return a;
    }

    /** A block near it with an open side, now and then the one in its way. */
    private Act somewhere() {
        Act a = new Act();
        a.item = ITEMS[(ticks / 40 * 7 + random.nextInt(2)) % ITEMS.length];
        a.data = a.item == 126 ? random.nextInt(2) : 0;
        for (int tries = 0; tries < 30; tries++) {
            boolean ahead = tries < 15;
            int reach = random.nextInt(3);
            a.x = ahead ? floor(body.x - Math.sin(Math.toRadians(yaw)) * reach) : floor(body.x) + random.nextInt(7) - 3;
            a.z = ahead ? floor(body.z + Math.cos(Math.toRadians(yaw)) * reach) : floor(body.z) + random.nextInt(7) - 3;
            a.y = floor(body.y) + random.nextInt(ahead ? 2 : 4) - (ahead ? 1 : 2);
            a.face = ahead && random.nextBoolean() ? 1 : random.nextInt(6);
            int[] next = next(a);
            if (at(client, a.x, a.y, a.z) != 0 && !BlockShapes.fullCube(at(client, next[0], next[1], next[2]) >>> 4)) {
                return a;
            }
        }
        return underFeet(a.item);
    }

    private void click(Act a, long at) {
        float hit = a.face == 1 ? 1.0F : a.face == 0 ? 0.0F : random.nextFloat();
        a.hit = (int) (hit * 16.0F);
        a.yaw = player.self().yaw();
        a.sneaking = body.sneaking;
        a.feet = new double[] {body.x, body.y, body.z};
        int[] set = sets(client, a, hit, yaw);
        blocks.clicked(a.x, a.y, a.z, a.face, a.hit / 16.0F, a.item, a.data, body.sneaking,
                OwnBody.at(player, a.item, a.x, a.y, a.z, a.face, at), player.latency().ackedSequence(), at);
        if (set != null) {
            client.put(BlockKeys.key(set[0], set[1], set[2]), set[3]);
        }
        up.add(a);
        clicks++;
    }

    private void dig(long at) {
        if (digging > 0 && --digging == 0 && at(client, dug.x, dug.y, dug.z) != 0) {
            blocks.dug(dug.x, dug.y, dug.z, true, false, player.latency().ackedSequence(), at);
            client.put(BlockKeys.key(dug.x, dug.y, dug.z), 0);
            up.add(dug);
        } else if (digging == 0 && steady == 0) {
            dug = somewhere();
            dug.dig = true;
            digging = dug.y < 62 || at(client, dug.x, dug.y, dug.z) >>> 4 == 50 ? 0 : 2 + random.nextInt(8);
        }
    }

    // The server.

    private void serverTick(long now) {
        if (tick == 0) {
            blocks.newWorld(player.latency().sentSequence(), false);
        }
        boolean all = blocks.take(copy);
        copy.harvest(tick - 1, !all);
        if (player.self().hasPosition()) {
            copy.near(floor(player.self().x()), floor(player.self().y()), floor(player.self().z()));
        }
        blocks.drain(copy);
        view.compare();
        prediction.drain(view);
        blocks.answer(now, (x, y, z, state) -> send(x, y, z, now));
        view.settle();
        downHeld = lost() ? now + (200 + random.nextInt(600)) * MS : downHeld;
        short id = (short) -(tick % 30_000 + 1);
        player.serverTransaction(now, 0, id, false);
        toClient(now, id);
        blocks.tickBegins(tick++, player.latency().sentSequence());
        List<Act> acts = new ArrayList<>(up);
        up.clear();
        for (Act a : acts) {
            int[] set = a.dig ? new int[] {a.x, a.y, a.z, 0} : sets(server, a, a.hit / 16.0F, a.yaw);
            boolean refused = steady == 0 && random.nextInt(5) == 0;
            if (!refused && set != null) {
                serverSets(set[0], set[1], set[2], set[3]);
                send(set[0], set[1], set[2], now);
            }
            send(a.x, a.y, a.z, now);
            if (!a.dig) {
                int[] next = next(a);
                send(next[0], next[1], next[2], now);
            }
        }
    }

    private void send(int x, int y, int z, long now) {
        int state = at(server, x, y, z);
        blocks.packet(now);
        blocks.sent(x, y, z, state, player.latency().sentSequence());
        toClient(now, BlockKeys.key(x, y, z), state);
    }

    private void toClient(long now, long... packet) {
        long before = down.isEmpty() ? 0L : down.peekLast()[0];
        long[] sent = new long[packet.length + 1];
        sent[0] = Math.max(Math.max(before, downHeld), now + ping / 2 + random.nextInt(4) * 10 * MS);
        System.arraycopy(packet, 0, sent, 1, packet.length);
        down.add(sent);
    }

    // Vanilla 1.8.9.

    private static int at(Map<Long, Integer> world, int x, int y, int z) {
        return world.getOrDefault(BlockKeys.key(x, y, z), 0);
    }

    private static int[] next(Act a) {
        return new int[] {a.x + (a.face == 4 ? -1 : a.face == 5 ? 1 : 0), a.y + (a.face == 0 ? -1 : a.face == 1 ? 1 : 0),
                a.z + (a.face == 2 ? -1 : a.face == 3 ? 1 : 0)};
    }

    /** {@code onBlockActivated}, then {@code onItemUse}: the block the click changes and its new state, or null. */
    private int[] sets(Map<Long, Integer> world, Act a, float hit, float look) {
        int clicked = at(world, a.x, a.y, a.z);
        int[] next = next(a);
        int beside = at(world, next[0], next[1], next[2]);
        if (!a.sneaking && (clicked >>> 4 == 107 || clicked >>> 4 == 96)) {
            return new int[] {a.x, a.y, a.z, clicked ^ 4};
        }
        boolean slab = a.item == 44 || a.item == 126 || a.item == 182;
        int half = a.item << 4 | a.data;
        boolean joins = slab && (clicked == half && a.face == 1 || clicked == (half | 8) && a.face == 0);
        if (joins || slab && (beside & ~8) == half) {
            int[] at = joins ? new int[] {a.x, a.y, a.z} : next;
            return inItself(1, at, a.feet) ? null : new int[] {at[0], at[1], at[2], half - 16};
        }
        int state = placed(a, hit, look, clicked);
        if (clicked == 0 || beside != 0 || state == 0 || inItself(state >>> 4, next, a.feet)) {
            return null;
        }
        return new int[] {next[0], next[1], next[2], state};
    }

    /** {@code Block.onBlockPlaced}, and what it asks of the block below or behind it. */
    private int placed(Act a, float hit, float look, int clicked) {
        int quarter = floor(look * 4.0F / 360.0F + 0.5D) & 3;
        boolean upper = a.face == 0 || a.face != 1 && hit > 0.5F;
        boolean onCube = BlockShapes.normalCube(clicked >>> 4);
        switch (a.item) {
            case 1: case 5: case 85: case 102: case 30: case 171:
                return a.item << 4;
            case 380:
                return 118 << 4;
            case 44: case 126: case 182:
                return a.item << 4 | a.data | (upper ? 8 : 0);
            case 53:
                return 53 << 4 | new int[] {2, 1, 3, 0}[quarter] | (upper ? 4 : 0);
            case 107:
                return 107 << 4 | quarter;
            case 96:
                return a.face < 2 || !onCube ? 0 : 96 << 4 | a.face - 2 | (hit > 0.5F ? 8 : 0);
            case 50:
                return a.face == 1 && onCube ? 50 << 4 | 5 : 0;
            default:
                return 0;
        }
    }

    /**
     * {@code World.canBlockBePlaced}: whether the box of the block's kind meets the player. For slabs and stairs it is the
     * one the last of them was asked for.
     */
    private boolean inItself(int id, int[] at, double[] feet) {
        double lowX = 0.0D;
        double lowZ = 0.0D;
        double highX = 1.0D;
        double highZ = 1.0D;
        double low = 0.0D;
        double high = 1.0D;
        switch (id) {
            case 30: case 50:
                return false;
            case 171:
                high = 0.0625D;
                break;
            case 96:
                high = 0.1875D;
                break;
            case 44: case 126: case 182:
                low = random.nextInt(2) * 0.5D;
                high = low + 0.5D;
                break;
            case 53:
                lowX = random.nextInt(2) * 0.5D;
                lowZ = random.nextInt(2) * 0.5D;
                low = random.nextInt(2) * 0.5D;
                highX = lowX + 0.5D;
                highZ = lowZ + 0.5D;
                high = low + 0.5D;
                break;
            case 85: case 107:
                lowX = id == 85 ? 0.375D : 0.0D;
                highX = 1.0D - lowX;
                lowZ = 0.375D;
                highZ = 0.625D;
                high = id == 85 ? 1.0D : 1.5D;
                break;
            case 102:
                highX = 0.5D;
                lowZ = 0.4375D;
                highZ = 0.5625D;
                break;
            default:
        }
        return feet[0] - 0.3D < at[0] + highX && feet[0] + 0.3D > at[0] + lowX && feet[1] < at[1] + high
                && feet[1] + 1.8D > at[1] + low && feet[2] - 0.3D < at[2] + highZ && feet[2] + 0.3D > at[2] + lowZ;
    }

    /** The client's blocks as the plugin has them, read as {@code BukkitPredictionWorld} does. */
    private final class View implements PredictionWorld {
        private long acked;
        private long nanos;
        private long firstAcked;
        private long firstNanos = Long.MAX_VALUE;
        /** For each tick since the last drain: what it had answered, its time, and the client's blocks around it. */
        private final List<long[]> expected = new ArrayList<>();

        void expect(long answered, long time) {
            long[] near = new long[2 + 2 * 100];
            near[0] = answered;
            near[1] = time;
            for (int i = 0; i < 100; i++) {
                long key = BlockKeys.key(floor(body.x) - 2 + i % 5, floor(body.y) - 1 + i / 25, floor(body.z) - 2 + i / 5 % 5);
                near[2 + 2 * i] = key;
                near[3 + 2 * i] = client.getOrDefault(key, 0);
            }
            expected.add(near);
        }

        /** Notes each block that the client had and the plugin says it had not. */
        void compare() {
            for (long[] near : expected) {
                for (int i = 2; i < 202; i += 2) {
                    int x = BlockKeys.x(near[i]);
                    int y = BlockKeys.y(near[i]);
                    int z = BlockKeys.z(near[i]);
                    int has = (int) near[i + 1];
                    int said = blocks.state(x, y, z, near[0], near[1]);
                    if (said != UNKNOWN && !alike(has, said & 0x1FFF) && !alike(has, other(said))) {
                        wrong.add((has >>> 4) + ":" + (has & 15) + " at " + x + "," + y + "," + z + " in tick " + tick
                                + " is not " + Integer.toHexString(said));
                    }
                }
            }
            expected.clear();
        }

        private int other(int said) {
            return (said & OR_AIR) != 0 ? 0 : (said & OR_STATE) != 0 ? said >>> 16 & 0x1FFF : said & 0x1FFF;
        }

        private boolean alike(int a, int b) {
            return a >>> 4 == b >>> 4 && (a == b || !BlockShapes.dataMatters(a >>> 4)
                    || ShapedItems.shape(a) == ShapedItems.shape(b));
        }

        void settle() {
            if (firstNanos != Long.MAX_VALUE) {
                long[] old = settles[drains % KEEP];
                settles[drains++ % KEEP] = new long[] {firstAcked, firstNanos};
                firstNanos = Long.MAX_VALUE;
                if (old != null) {
                    blocks.settle(old[0], old[1]);
                }
            }
        }

        @Override
        public void at(long ackedSequence) {
            at(ackedSequence, nanos);
        }

        @Override
        public void at(long ackedSequence, long tickNanos) {
            acked = ackedSequence;
            nanos = tickNanos;
            if (tickNanos != Long.MIN_VALUE && tickNanos < firstNanos) {
                firstNanos = tickNanos;
                firstAcked = ackedSequence;
            }
        }

        @Override
        public boolean noted(long ackedSequence, long tickNanos) {
            return blocks.noted(ackedSequence, tickNanos);
        }

        @Override
        public int state(int x, int y, int z) {
            return y < 0 || y > 255 ? 0 : blocks.state(x, y, z, acked, nanos);
        }

        @Override
        public long decidedBy(int x, int y, int z) {
            return blocks.decidedBy(x, y, z, acked, nanos);
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }

        @Override
        public boolean knockbackItem() {
            return false;
        }

        @Override
        public int depthStrider() {
            return 0;
        }
    }
}
