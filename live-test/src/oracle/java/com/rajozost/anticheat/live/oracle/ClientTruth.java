package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.blocks.ClickEffects;
import com.rajozost.anticheat.core.blocks.PlayerBlocks;
import com.rajozost.anticheat.core.blocks.WorldBlocks;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BoxList;
import com.rajozost.anticheat.core.sight.RayShapes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.minecraft.server.BlockPosition;
import net.minecraft.server.ChunkSection;

/**
 * {@link WorldBlocks} and {@link PlayerBlocks} beside a vanilla client: before each of its ticks the blocks around it are
 * noted, and what the server makes of that tick later is compared with them.
 */
final class ClientTruth {

    private static final int WIDE = 5;
    private static final int HIGH = 6;
    private static final int CELLS = WIDE * WIDE * HIGH;
    /** Ticks PredictionA may still read after it was handed them. */
    private static final int HELD = 6;

    /** In {@link Tick#read}: {@link PlayerBlocks#timed} was not said of it. */
    private static final int KEPT = 1 << 28;

    /** Sums over the ticks of one run. */
    static final class Count {
        long cells;
        long unknown;
        long two;
        long wrong;
        long ticks;
        long unknownTicks;
        final List<String> first = new ArrayList<>();

        void add(Count o) {
            cells += o.cells;
            unknown += o.unknown;
            two += o.two;
            wrong += o.wrong;
            ticks += o.ticks;
            unknownTicks += o.unknownTicks;
        }

        @Override
        public String toString() {
            return String.format(Locale.ROOT, "%d cells: %d unknown, %d one of two, %d wrong; %d ticks, %d with an unknown "
                    + "cell", cells, unknown, two, wrong, ticks, unknownTicks);
        }
    }

    private static final class Tick {
        /** What the client had, and what was read for it; {@link #KEPT}: for every tick that had answered the same. */
        final int[] states = new int[CELLS];
        final int[] read = new int[CELLS];
        int x;
        int y;
        int z;
        long acked;
        long nanos;
    }

    final WorldBlocks world;
    final PlayerBlocks player;
    private final Count count;
    private final String name;
    private final int late;
    private final Deque<Tick> waiting = new ArrayDeque<>();
    private final Deque<Tick> held = new ArrayDeque<>();

    /** The copy is kept only from the {@code late}th of every 400 ticks on, as for a player who comes near a section. */
    ClientTruth(VanillaWorld server, Set<BlockPosition> unsent, Count count, String name, int late) {
        this.late = late;
        this.count = count;
        this.name = name;
        world = new WorldBlocks(new WorldBlocks.Source() {
            @Override
            public char[] section(int x, int y, int z) {
                ChunkSection s = server.getChunkAt(x, z).getSections()[y];
                return s == null ? WorldBlocks.EMPTY : s.getIdArray();
            }

            @Override
            public int unsent(int x, int y, int z, short[] out) {
                int all = 0;
                int count = 0;
                for (BlockPosition p : unsent) {
                    if (p.getX() >> 4 == x && p.getZ() >> 4 == z) {
                        all++;
                        if (p.getY() >> 4 == y && count < out.length) {
                            out[count++] = (short) ((p.getY() & 15) << 8 | (p.getZ() & 15) << 4 | p.getX() & 15);
                        }
                    }
                }
                return all >= 64 ? WorldBlocks.ANY : count;
            }
        }, -1);
        player = new PlayerBlocks(world);
    }

    /** The client is about to run a tick at this position; the result goes to {@link #sent}. */
    Object before(VanillaWorld client, double x, double y, double z) {
        Tick t = new Tick();
        t.x = (int) Math.floor(x) - WIDE / 2;
        t.y = (int) Math.floor(y) - 2;
        t.z = (int) Math.floor(z) - WIDE / 2;
        for (int i = 0; i < CELLS; i++) {
            t.states[i] = BlockChangesTest.state(client, new BlockPosition(t.x + i % WIDE, t.y + i / (WIDE * WIDE),
                    t.z + i / WIDE % WIDE));
        }
        return t;
    }

    /** That tick's packet reached the server at {@code nanos}, with {@code acked} answered. */
    void sent(Object tick, long acked, long nanos) {
        Tick t = (Tick) tick;
        t.acked = acked;
        t.nanos = nanos;
        waiting.add(t);
    }

    /** The server's next tick begins, {@code done} is over: the new packets are taken over and compared. */
    void drain(int done) {
        world.harvest(done, !player.take(world));
        player.drain(world);
        last = new Tick();
        for (Tick t : waiting) {
            compare(t);
            held.add(t);
        }
        waiting.clear();
    }

    /** After the checks read them. */
    void settle(double x, double y, double z) {
        while (held.size() > HELD) {
            held.poll();
        }
        if (!held.isEmpty()) {
            player.settle(held.peek().acked, held.peek().nanos);
        }
        if (count.ticks % 400 > late) {
            world.near((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
        }
    }

    private Tick last = new Tick();

    private void compare(Tick t) {
        boolean again = t.acked == last.acked && t.x == last.x && t.y == last.y && t.z == last.z;
        boolean unknown = false;
        for (int i = 0; i < CELLS; i++) {
            int x = t.x + i % WIDE;
            int y = t.y + i / (WIDE * WIDE);
            int z = t.z + i / WIDE % WIDE;
            int got = player.state(x, y, z, t.acked, t.nanos);
            count.cells++;
            boolean timed = player.timed();
            t.read[i] = timed || got == BlockStates.UNKNOWN ? BlockStates.UNKNOWN : got | KEPT;
            if (again && last.read[i] != BlockStates.UNKNOWN && last.read[i] != (got | KEPT)) {
                wrong(x, y, z, last.read[i] & ~KEPT, got, "read before");
            }
            int exact = player.exact(x, y, z, t.acked, t.nanos);
            if (exact != BlockStates.UNKNOWN && RayShapes.shape(exact) != RayShapes.shape(t.states[i])
                    || exact != BlockStates.UNKNOWN && exact >>> 4 != t.states[i] >>> 4) {
                wrong(x, y, z, t.states[i], exact, "exactly");
            }
            if (got == BlockStates.UNKNOWN) {
                count.unknown++;
                unknown = true;
                continue;
            }
            count.two += BlockStates.twoStates(got) ? 1 : 0;
            int client = shape(t.states[i]);
            if (!same(BlockStates.first(got), client)
                    && !(BlockStates.twoStates(got) && same(BlockStates.second(got), client))) {
                wrong(x, y, z, client, got, "or");
            }
        }
        last = t;
        count.ticks++;
        count.unknownTicks += unknown ? 1 : 0;
    }

    private void wrong(int x, int y, int z, int client, int got, String how) {
        count.wrong++;
        if (count.first.size() < 5) {
            count.first.add(name + " tick " + count.ticks + " at " + x + "," + y + "," + z + ": client "
                    + Integer.toHexString(client) + ", got " + how + " " + Integer.toHexString(got));
        }
    }

    private static int shape(int state) {
        return BlockShapes.dataMatters(state >>> 4) ? state : state & ~15;
    }

    /** Alike for the movement: a chest's facing or a repeater's delay changes nothing it collides with. */
    private static boolean same(int a, int b) {
        return ClickEffects.sameShape(a, b) || a >>> 4 == b >>> 4 && a >= 0 && b >= 0 && boxes(a).size() > 0
                && sameBoxes(boxes(a), boxes(b));
    }

    /** The boxes of the block with nothing beside it. */
    private static BoxList boxes(int state) {
        BoxList out = new BoxList();
        BlockShapes.collect((x, y, z) -> x == 0 && y == 0 && z == 0 ? state : 0, 0, 0, 0, -1, -1, -1, 2, 2, 2, out);
        return out;
    }

    private static boolean sameBoxes(BoxList a, BoxList b) {
        boolean same = a.size() == b.size() && !a.uncertain() && !b.uncertain();
        for (int i = 0; same && i < a.size(); i++) {
            same = a.minX(i) == b.minX(i) && a.minY(i) == b.minY(i) && a.minZ(i) == b.minZ(i) && a.maxX(i) == b.maxX(i)
                    && a.maxY(i) == b.maxY(i) && a.maxZ(i) == b.maxZ(i);
        }
        return same;
    }
}
