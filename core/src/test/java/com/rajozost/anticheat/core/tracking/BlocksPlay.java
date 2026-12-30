package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

/**
 * One client and a server in half-millisecond steps, with a few blocks that both change. The client neither moves nor
 * looks at them; whoever extends it may ({@link #moves} and the methods beside it).
 */
class BlocksPlay implements ClientBlocks.World {

    /** Three cubes, sixteen fences by the sides they join, a slab, three vines by the sides they hold on to. */
    static final BlockTable TABLE;
    static final int STONE = BlockTable.FIRST;
    static final int GRASS = STONE + 1;
    static final int FENCE = STONE + 3;
    static final int SLAB = FENCE + 16;
    /** Holds on to the blocks at x + 1 (1) and z + 1 (2) from here on: a side is there with that block or the vine above. */
    static final int VINE = SLAB;

    static {
        BlockTable.Builder b = new BlockTable.Builder();
        double[] cube = {0, 0, 0, 1, 1, 1};
        double[][] vines = {{0.9375, 0, 0, 1, 1, 1}, {0, 0, 0.9375, 1, 1, 1},
            {0.9375, 0, 0, 1, 1, 1, 0, 0, 0.9375, 1, 1, 1}};
        for (int i = 0; i < 23; i++) {
            double[] boxes = i < 3 ? cube : i < 19 ? fence(i - 3, 1.5) : i == 19 ? new double[] {0, 0, 0, 1, 0.5, 1}
                    : new double[0];
            double[] outline = i >= 20 ? vines[i - 20] : i >= 3 && i < 19 ? fence(i - 3, 1) : boxes;
            // Three cubes that are not the same.
            b.add(boxes, outline, i < 3 ? 0.6F + i : 0.6F, 1F, 1F, 0, i >= 3 && i != 19 ? BlockTable.JOINS : 0);
        }
        TABLE = b.build();
    }

    /** The post and an arm to each side it joins, in the order of {@link #beside}. */
    private static double[] fence(int sides, double height) {
        double[] boxes = new double[6 + 6 * Integer.bitCount(sides)];
        System.arraycopy(new double[] {0.375, 0, 0.375, 0.625, height, 0.625}, 0, boxes, 0, 6);
        int n = 6;
        for (int d = 0; d < 4; d++) {
            if ((sides & 1 << d) != 0) {
                double[] arm = {0.375, 0, 0.375, 0.625, height, 0.625};
                arm[d < 2 ? d == 0 ? 3 : 0 : d == 2 ? 5 : 2] = (d & 1) == 0 ? 1 : 0;
                System.arraycopy(arm, 0, boxes, n, 6);
                n += 6;
            }
        }
        return boxes;
    }

    private static final int UNKNOWN = BlockStates.UNKNOWN;
    /** Never said of a cell: only that it is unknown. */
    static final int NO_CHUNK = -9;

    static final int W = 6;
    static final int H = 6;
    static final int X = 13;
    static final int Y = -65;
    private static final int Z = -4;
    /** A dig begun, in place of the state set. */
    private static final int BEGUN = -5;
    /** A dig that breaks any block at once: with a tool or on a ground that the player has left by the end of the tick. */
    private static final int AT_ONCE = -6;
    private static final int ALL = 6;

    final Random random;
    final ClientBlocks blocks;
    private final int[] world = new int[W * W * H];
    private final boolean[] unsent = new boolean[W * W * H];
    final int[] shown = new int[W * W * H];
    private final boolean[] has = new boolean[2];
    private final Map<Integer, int[]> retained = new TreeMap<>();
    private final ArrayDeque<long[]> toClient = new ArrayDeque<>();
    private final Map<Long, int[]> chunks = new HashMap<>();
    private final ArrayDeque<long[]> toServer = new ArrayDeque<>();
    private final List<long[]> ticks = new ArrayList<>();
    private final List<int[]> seen = new ArrayList<>();
    private final ArrayDeque<long[]> handling = new ArrayDeque<>();
    private final Map<Long, int[]> saw = new HashMap<>();
    private final int[] gone = new int[2];
    private boolean back;
    private int fake = -1;
    /** What the server has sent and its network thread has not written yet, for {@link #behind} more ticks. */
    private final ArrayDeque<Runnable> written = new ArrayDeque<>();
    private int behind;
    /** Lines at the end of the server's ticks, as {@code BlockService} draws them. */
    private int drawn;
    private int crossed;
    private final int[] again = new int[3 * ClientBlocks.AGAIN];
    private long lastToClient;
    private long lastToServer;
    private long clientTicks;
    long now;
    private long sequence;
    private long answered;
    private int number;
    private int ack = -1;
    long known;
    long exact;
    long asked;
    /** Cells with two states that change with one before them in the same tick. */
    long together;
    /** A second reader keeps this many ticks back, as {@code PredictionChecks} does. */
    private static final int SLOW = 3;
    boolean slowly;
    private final ArrayDeque<long[]> slowTicks = new ArrayDeque<>();
    private final ArrayDeque<int[]> slowSeen = new ArrayDeque<>();
    private long lastSlow = -1L;
    long slowKnown;
    long slowAsked;
    /** Packets of whoever extends this, by their number in the queues. */
    private final Map<Long, Runnable> own = new HashMap<>();
    private long owned;
    /** When the packet that arrives did. */
    long arrival;

    boolean hangs;

    /** {@link ClientBlocks#keeps(boolean)}. */
    private final boolean keeps;

    BlocksPlay(int seed) {
        this(seed, true);
    }

    BlocksPlay(int seed, boolean keeps) {
        this.keeps = keeps;
        random = new Random(seed);
        blocks = new ClientBlocks(TABLE);
        blocks.keeps(keeps);
        blocks.newWorld();
        for (int i = 0; i < world.length; i++) {
            world[i] = first(i);
        }
        for (int i = world.length - 1; i >= 0; i--) {
            world[i] = joined(world, i, ALL);
        }
        sendChunk(0);
        sendChunk(1);
        write();
    }

    // What a player among the blocks adds.

    /** What stands in the cell at first, before it joins its neighbours. */
    int first(int i) {
        return random.nextInt(3) == 0 ? 0 : random.nextInt(4) == 0 ? FENCE : random.nextInt(3) == 0
                ? VINE + 1 + random.nextInt(3) : STONE + random.nextInt(3);
    }

    /** What is around the cells, for both sides alike. */
    int around(int x, int y, int z) {
        return 0;
    }

    /** The server's tick: a player's own packets go through {@link #toClient}. */
    void serverTick() {
    }

    void transactionWritten(long sequence) {
    }

    void transactionAnswered(long sequence, long nanos) {
    }

    /** The client's tick {@code tick} arrives. */
    void ticked(long tick, long nanos) {
    }

    /** The client's dig or click arrives. */
    void acted(long nanos) {
    }

    /** The client sends its dig, or the click that sets a block in the cell. */
    void clicks(int i, boolean dig) {
    }

    /** The ticks that arrived can be judged by {@link #blocks}. */
    void judged() {
    }

    /** The server sends a chunk again that the client had lost. */
    boolean chunksBack() {
        return back;
    }

    /** The client's own tick {@code tick} begins, with what it was sent so far. */
    void picks(long tick) {
    }

    /** The client's own tick {@code tick}, after its click. */
    void moves(long tick) {
    }

    /** The cell the client clicks. */
    int aims() {
        return random.nextInt(shown.length);
    }

    /** The client's player is where the block would be. */
    boolean stops(int i, int state) {
        return false;
    }

    /** The client keeps what the server says of the cell from now on, and shows its own. */
    void keeps(int i) {
    }

    /** The server's answer changed the cell back. */
    void restored(int i) {
    }

    /** Written with the rest of the tick; {@code arrival} is the client's. */
    void toClient(Runnable written, Runnable arrival) {
        this.written.add(() -> {
            written.run();
            own.put(owned, arrival);
            send(5, owned++, 0);
        });
    }

    void toServer(Runnable arrival) {
        own.put(owned, arrival);
        reply(3, owned++, 0, 0);
    }

    /** The collision boxes the client has in the cell. */
    double[] clientBoxes(int x, int y, int z) {
        int state = outside(x, y, z) ? around(x, y, z) : shown[index(x, y, z)];
        return state == 0 || !hasChunk(x, z) ? new double[0] : TABLE.boxes(state);
    }

    /** The two that hold the cells come and go; the client may also have others beside them. */
    boolean hasChunk(int x, int z) {
        int c = x >> 4;
        return c >= 0 && c < 2 && (z >> 4 == -1 ? has[c] : besides(z >> 4));
    }

    boolean besides(int chunkZ) {
        return false;
    }

    private void write() {
        while (!written.isEmpty()) {
            written.poll().run();
        }
    }

    private int delay() {
        return 10 + random.nextInt(20) + (random.nextInt(40) == 0 ? random.nextInt(200) : 0);
    }

    void run(int serverTicks) {
        long clientTick = random.nextInt(50);
        for (int t = 0; t < serverTicks; t++) {
            // The packets that came before the tick, then the scheduler: transaction and judging.
            handle();
            transaction();
            judge();
            change();
            serverTick();
            broadcast();
            if (ack >= 0) {
                int number = ack;
                written.add(() -> {
                    send(3, number, 0);
                    blocks.answered(number, sequence);
                });
                ack = -1;
            }
            drawn++;
            written.add(() -> crossed++);
            if (behind > 0) {
                behind--;
            } else if (random.nextInt(40) == 0) {
                behind = 1 + random.nextInt(3);
            }
            int until = behind > 0 ? 100 : random.nextInt(8) == 0 ? random.nextInt(50) : 0;
            // Now and then the server hangs.
            int length = hangs && random.nextInt(100) == 0 ? 50 * (5 + random.nextInt(40)) : 50;
            for (int ms = 0; ms < length; ms++) {
                if (ms == until) {
                    write();
                }
                now++;
                client();
                arrive();
                if (now >= clientTick) {
                    clientTick += 50;
                    clientTick();
                }
            }
        }
    }

    // The server.

    private void send(int kind, long a, long b) {
        lastToClient = Math.max(lastToClient, now + delay());
        toClient.add(new long[] {lastToClient, kind, a, b});
    }

    private void transaction() {
        written.add(() -> {
            sequence++;
            transactionWritten(sequence);
            send(0, sequence, 0);
        });
    }

    private void sendChunk(int column) {
        long id = random.nextLong();
        chunks.put(id, world.clone());
        written.add(() -> {
            send(2, column, id);
            blocks.chunk(column, -1, sequence);
        });
    }

    /** The server's own changes in a tick, among them some it takes back before they are sent. */
    private void change() {
        for (long[] p : toServer) {
            if (p[1] == 2 && random.nextInt(4) == 0) {
                set(world, unsent, (int) p[3], pick()); // where the client's next click goes
            }
        }
        if (random.nextInt(4) == 0) {
            set(world, unsent, random.nextInt(world.length), pick());
        }
        if (random.nextInt(30) == 0) {
            // A plugin's, without a word to the blocks beside it.
            int i = random.nextInt(world.length);
            world[i] = pick();
            unsent[i] = true;
        }
        int column = random.nextInt(2);
        if (gone[column] == 0 && random.nextInt(300) == 0) {
            sendChunk(column);
        }
        if (gone[column] == 0 && random.nextInt(300) == 0) {
            written.add(() -> {
                send(4, column, 0);
                blocks.unload(column, -1, sequence);
            });
            gone[column] = 1 + random.nextInt(30);
        }
        back = false;
        for (int c = 0; c < 2; c++) {
            if (gone[c] > 0 && --gone[c] == 0) {
                sendChunk(c);
                back = true;
            }
        }
        if (random.nextInt(60) == 0) {
            // A block for this player alone, put right later.
            int i = random.nextInt(world.length);
            if (!unsent[i] && gone[column(i)] == 0) {
                update(i, pick());
                fake = i;
                if (random.nextInt(8) == 0) {
                    // At once, by a chunk.
                    sendChunk(column(i));
                }
            }
        } else if (fake >= 0 && random.nextInt(20) == 0) {
            if (gone[column(fake)] == 0) {
                update(fake, world[fake]);
            }
            fake = -1;
        }
    }

    int pick() {
        int r = random.nextInt(6);
        return r < 2 ? 0 : r == 2 ? FENCE : r == 3 ? VINE + 1 + random.nextInt(3) : STONE + random.nextInt(3);
    }

    private void broadcast() {
        List<int[]> section = new ArrayList<>();
        boolean inOne = random.nextInt(3) > 0;
        for (int i = 0; i < world.length; i++) {
            if (unsent[i]) {
                unsent[i] = false;
                if (gone[column(i)] == 0 && inOne) {
                    section.add(new int[] {i, world[i]});
                } else if (gone[column(i)] == 0) {
                    update(i, world[i]);
                }
            }
        }
        if (!section.isEmpty()) {
            toClient(() -> {
                for (int[] c : section) {
                    blocks.sent(x(c[0]), y(c[0]), z(c[0]), c[1], sequence, c != section.get(0));
                }
            }, () -> section.forEach(c -> told(c[0], c[1])));
        }
    }

    /** updateKnownServerState comes first, also without the chunk. */
    private void told(int i, int state) {
        if (retained.containsKey(i)) {
            retained.get(i)[1] = state;
        } else if (has[column(i)]) {
            shown[i] = state;
        }
    }

    private void update(int i, int state) {
        written.add(() -> {
            send(1, i, state);
            blocks.sent(x(i), y(i), z(i), state, sequence);
        });
    }

    private void handle() {
        // The network thread may not have come to hand one over yet.
        while (!handling.isEmpty() && random.nextInt(50) != 0) {
            long[] p = handling.poll();
            int i = (int) p[2];
            boolean refused = random.nextInt(8) == 0;
            if (p[3] == AT_ONCE) {
                blocks.broken(x(i), y(i), z(i));
            }
            if (!refused) {
                if (p[3] != BEGUN && p[3] != AT_ONCE) {
                    set(world, unsent, i, (int) p[3]);
                } else if (p[3] == AT_ONCE || soft(world[i])) {
                    set(world, unsent, i, 0);
                }
            } else if (gone[column(i)] == 0 && (keeps || random.nextBoolean())) {
                update(i, world[i]);
            }
            ack = (int) p[1];
            if (random.nextInt(8) == 0) {
                // Another player's, in the same tick.
                int d = random.nextInt(7);
                int n = d == 6 ? i : beside(i, d);
                int state = pick();
                // Nobody breaks a fence and hangs a vine there in one tick, or the other way round.
                if (n >= 0 && !(joins(state) && (unsent[n] || joins(world[n])))) {
                    set(world, unsent, n, state);
                }
            }
        }
    }

    private static boolean joins(int state) {
        return state >= FENCE && state != SLAB;
    }

    private void arrive() {
        for (int n = 0; !toServer.isEmpty() && toServer.peek()[0] <= now; n++) {
            long[] p = toServer.poll();
            long nanos = arrival = now * 1000L + n;
            switch ((int) p[1]) {
                case 0:
                    answered = p[2];
                    transactionAnswered(answered, nanos);
                    break;
                case 1:
                    ticks.add(new long[] {answered, nanos});
                    seen.add(saw.remove(p[2]));
                    blocks.ticked(answered);
                    ticked(p[2], nanos);
                    break;
                case 3:
                    own.remove(p[2]).run();
                    break;
                default:
                    int i = (int) p[3];
                    acted(nanos);
                    act(i, (int) p[4], (int) p[2], nanos);
                    handling.add(new long[] {0, p[2], i, p[4]});
                    break;
            }
        }
    }

    /** What the plugin tells of a packet: a block goes only where the client saw room for it, as far as is known. */
    private void act(int i, int set, int number, long nanos) {
        int saw = blocks.peek(x(i), y(i), z(i), world[i], unsent[i], answered, nanos);
        boolean begun = set == BEGUN || set == AT_ONCE;
        int kind = set == 0 ? ClientBlocks.GONE : begun ? saw == world[i] ? ClientBlocks.START : ClientBlocks.MAYBE
                : ClientBlocks.MAYBE;
        if (!begun && set != 0 && saw != UNKNOWN && BlockStates.first(saw) != 0
                && !(BlockStates.twoStates(saw) && BlockStates.second(saw) == 0)) {
            if (!blocks.guessed()) {
                return;
            }
            kind = ClientBlocks.LATE;
        }
        blocks.act(kind, x(i), y(i), z(i), world[i],
                begun ? 0 : set >= FENCE ? ClientBlocks.stateOf(block(set)) : set, number, nanos,
                answered, sequence);
    }

    private void judge() {
        boolean whole = crossed == drawn;
        blocks.settle(this, answered, whole, !slowly ? Long.MAX_VALUE : lastSlow >= 0L ? lastSlow
                : !slowTicks.isEmpty() ? slowTicks.peek()[0] : ticks.isEmpty() ? answered : ticks.get(0)[0]);
        if (!whole) {
            return;
        }
        for (int n = blocks.takeAgain(again) - 1; n >= 0; n--) {
            int i = index(again[3 * n], again[3 * n + 1], again[3 * n + 2]);
            update(i, world[i]);
        }
        for (int t = 0; t < ticks.size(); t++) {
            read(ticks.get(t), seen.get(t), false);
        }
        if (slowly) {
            slowTicks.addAll(ticks);
            slowSeen.addAll(seen);
        }
        while (slowTicks.size() > SLOW) {
            lastSlow = slowTicks.peek()[0];
            read(slowTicks.poll(), slowSeen.poll(), true);
        }
        ticks.clear();
        seen.clear();
        judged();
    }

    /** What is said of every cell in a tick, and what the client saw. */
    private void read(long[] tick, int[] client, boolean slow) {
        long a = tick[0];
        Map<Long, Boolean> decided = new HashMap<>();
        for (int i = 0; i < world.length; i++) {
            int s = blocks.state(x(i), y(i), z(i), world[i], unsent[i], a, tick[1]);
            long by = blocks.decidedBy();
            int truth = client[i];
            if (slow) {
                slowAsked += truth == NO_CHUNK ? 0 : 1;
                slowKnown += s == UNKNOWN ? 0 : 1;
            } else {
                asked += truth == NO_CHUNK ? 0 : 1;
            }
            if (s == UNKNOWN) {
                continue;
            }
            boolean two = BlockStates.twoStates(s);
            if (!slow) {
                known++;
                exact += two ? 0 : 1;
            }
            if (BlockStates.first(s) != truth && !(two && BlockStates.second(s) == truth)) {
                throw new AssertionError("cell " + i + " tick " + a + (slow ? ", read late," : "") + " at " + now
                        + ": said " + BlockStates.first(s) + (two ? "/" + BlockStates.second(s) : "")
                        + ", saw " + truth + ", world " + world[i] + (unsent[i] ? " unsent" : ""));
            }
            if (two && by != 0L) {
                boolean second = BlockStates.first(s) != truth;
                Boolean others = decided.put(by, second);
                together += others != null ? 1 : 0;
                if (others != null && others != second) {
                    throw new AssertionError("cell " + i + " tick " + a + " at " + now + " did not change with those of "
                            + by);
                }
            }
        }
    }

    // The client.

    private void reply(long kind, long a, long b, long c) {
        lastToServer = Math.max(lastToServer, now + delay());
        toServer.add(new long[] {lastToServer, kind, a, b, c});
    }

    /** A frame each millisecond handles what has arrived. */
    private void client() {
        while (!toClient.isEmpty() && toClient.peek()[0] <= now) {
            long[] p = toClient.poll();
            int i = (int) p[2];
            switch ((int) p[1]) {
                case 0:
                    reply(0, p[2], 0, 0);
                    break;
                case 1:
                    told(i, (int) p[3]);
                    break;
                case 2:
                    int[] data = chunks.remove(p[3]);
                    has[i] = true;
                    for (int k = 0; k < shown.length; k++) {
                        if (column(k) == i) {
                            shown[k] = data[k]; // what it keeps for its predictions stays
                        }
                    }
                    break;
                case 3:
                    for (int k = 0; k < shown.length; k++) {
                        int[] r = retained.get(k);
                        if (r != null && r[0] <= p[2]) {
                            retained.remove(k);
                            int before = shown[k];
                            shown[k] = has[column(k)] ? r[1] : 0;
                            if (shown[k] != before) {
                                restored(k);
                            }
                        }
                    }
                    break;
                case 5:
                    own.remove(p[2]).run();
                    break;
                default:
                    has[i] = false;
                    for (int k = 0; k < shown.length; k++) {
                        if (column(k) == i) {
                            shown[k] = 0;
                        }
                    }
                    break;
            }
        }
    }

    private void clientTick() {
        picks(clientTicks);
        if (random.nextInt(5) == 0) {
            int i = aims();
            if (has[column(i)]) {
                number++;
                if (shown[i] != 0 && random.nextBoolean()) {
                    boolean atOnce = random.nextInt(4) == 0;
                    if (atOnce || soft(shown[i])) {
                        predict(i, 0);
                    }
                    clicks(i, true);
                    reply(2, number, i, atOnce ? AT_ONCE : BEGUN);
                } else {
                    int state = shown[i] != 0 ? 0 : random.nextInt(3) == 0 ? FENCE : random.nextInt(3) == 0 ? SLAB
                            : random.nextInt(3) == 0 ? VINE + 1 + random.nextInt(3) : STONE + random.nextInt(3);
                    if (!stops(i, state)) {
                        predict(i, state);
                        clicks(i, state == 0);
                        reply(2, number, i, state);
                    }
                }
            }
        }
        moves(clientTicks);
        int[] sees = shown.clone();
        for (int k = 0; k < sees.length; k++) {
            sees[k] = has[column(k)] ? sees[k] : NO_CHUNK;
        }
        saw.put(clientTicks, sees);
        reply(1, clientTicks++, 0, 0);
    }

    private void predict(int i, int state) {
        set(shown, null, i, state, this::retain);
        for (int k = 0; k < shown.length; k++) {
            if (!has[column(k)]) {
                shown[k] = 0;
            }
        }
    }

    /**
     * {@code ClientLevel.setBlock}: what was there is kept once the block is set, so after what that did to its
     * neighbours. One that this changed again has kept the state in between by then, not the first one.
     */
    private void retain(int k, int before) {
        if (has[column(k)] && keeps) {
            int[] r = retained.get(k);
            if (r == null) {
                retained.put(k, new int[] {number, before});
                keeps(k);
            } else {
                r[0] = number;
            }
        }
    }

    /** A block that breaks with the first hit. */
    private static boolean soft(int state) {
        return state == GRASS || state > VINE;
    }

    // Both: a block joins its neighbours, a vine lets go of a side.

    private interface Set {
        void set(int i, int before);
    }

    private static void set(int[] world, boolean[] changed, int i, int state) {
        set(world, changed, i, state, (k, before) -> { });
    }

    /** {@code Level.setBlock}; {@code changed} is the server's, null on the client. */
    private static void set(int[] world, boolean[] changed, int i, int state, Set done) {
        int before = world[i];
        world[i] = state;
        int joined = joined(world, i, ALL);
        world[i] = before;
        put(world, changed, i, joined, done);
    }

    private static void put(int[] world, boolean[] changed, int i, int state, Set done) {
        int before = world[i];
        world[i] = state;
        if (changed != null) {
            changed[i] = true;
        }
        for (int d = 0; d < 6; d++) {
            int n = beside(i, d);
            int s = n < 0 ? 0 : joined(world, n, d ^ 1);
            // Block.updateOrDestroy: only the server takes away what nothing holds any more.
            if (n >= 0 && s != world[n] && (s != 0 || changed != null)) {
                put(world, changed, n, s, done);
            }
        }
        done.set(i, before);
    }

    /**
     * {@code BlockState.updateShape} for a change in direction {@code from}: a fence looks only there, a vine all
     * around. {@link #ALL} for a block that is placed ({@code getStateForPlacement}).
     */
    private static int joined(int[] world, int i, int from) {
        int s = world[i];
        if (s > VINE) {
            int above = beside(i, 4);
            int sides = s - VINE & (above >= 0 && world[above] > VINE ? world[above] - VINE : 0);
            for (int d = 0; d < 2; d++) {
                int n = beside(i, 2 * d);
                if ((s - VINE & 1 << d) != 0 && n >= 0 && world[n] >= STONE && world[n] < FENCE) {
                    sides |= 1 << d;
                }
            }
            return sides == 0 ? 0 : VINE + sides;
        }
        if (s < FENCE || s >= SLAB) {
            return s;
        }
        int joined = s - FENCE;
        for (int d = 0; d < 4; d++) {
            int n = beside(i, d);
            if (from == d || from == ALL) {
                joined = n >= 0 && world[n] != 0 && world[n] <= VINE ? joined | 1 << d : joined & ~(1 << d);
            }
        }
        return FENCE + joined;
    }

    private static int beside(int i, int d) {
        int x = i % W + (d == 0 ? 1 : d == 1 ? -1 : 0);
        int z = i / W % W + (d == 2 ? 1 : d == 3 ? -1 : 0);
        int y = i / (W * W) + (d == 4 ? 1 : d == 5 ? -1 : 0);
        return x < 0 || y < 0 || z < 0 || x >= W || y >= H || z >= W ? -1 : (y * W + z) * W + x;
    }

    static int x(int i) {
        return X + i % W;
    }

    static int y(int i) {
        return Y + i / (W * W);
    }

    static int z(int i) {
        return Z - 2 + i / W % W;
    }

    private static int column(int i) {
        return (x(i) >> 4);
    }

    @Override
    public int state(int x, int y, int z) {
        return outside(x, y, z) ? around(x, y, z) : world[index(x, y, z)];
    }

    static boolean outside(int x, int y, int z) {
        return x < X || y < Y || z < Z - 2 || x >= X + W || y >= Y + H || z >= Z - 2 + W;
    }

    @Override
    public boolean unsent(int x, int y, int z) {
        return !outside(x, y, z) && unsent[index(x, y, z)];
    }

    @Override
    public boolean breaks(int x, int y, int z) {
        return soft(world[index(x, y, z)]);
    }

    @Override
    public int block(int x, int y, int z) {
        return block(state(x, y, z));
    }

    private static int block(int state) {
        return state > VINE ? VINE + 1 : state >= FENCE && state < SLAB ? FENCE : state;
    }

    @Override
    public int handled() {
        return ack;
    }

    static int index(int x, int y, int z) {
        return ((y - Y) * W + z - Z + 2) * W + x - X;
    }
}
