package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.blocks.OwnBody;
import com.rajozost.anticheat.core.blocks.PlayerBlocks;
import com.rajozost.anticheat.core.blocks.WorldBlocks;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.movement.BreakSpeed;
import com.rajozost.anticheat.core.movement.PredictionWorld;

import java.util.Arrays;

/**
 * The blocks a 1.8 client of a trace had, by the plugin's own model ({@link PlayerBlocks} over {@link WorldBlocks},
 * {@code client-blocks}), fed as the plugin feeds it: {@link #before} and {@link #after} around the context are its
 * bridges, {@link #tick} is what {@code WallService} does before a tick's drains. The server's blocks come from the
 * {@link BlockScript}; what the trace never told is not known ({@link TraceWorld}). The vanilla server answers every
 * click on a block with the two it was about, and a finished dig with its block: a trace has no record of that, so it is
 * played here.
 */
final class ReplayBlocks implements PredictionWorld {

    /** As {@code OwnBlocks}: drains after which no tick of then is read again, and drains without a read. */
    private static final int KEEP = 10;
    private static final int IDLE = 40;
    /** Ticks after a click in which its block shows in the trace; a server that catches up runs a few at once. */
    private static final int PLACED = 6;
    private static final int[][] FACES = {{0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}, {-1, 0, 0}, {1, 0, 0}};

    private final BlockScript script;
    /** What the trace has told so far. */
    private final TraceWorld told;
    private final PlayerContext player;
    private PlayerBlocks blocks = new PlayerBlocks(null);

    private int epoch;
    private BlockScript.Sections server;
    private WorldBlocks copy;
    /** The server's ticks, by its transactions; {@link #drained}: the last one {@link #tick} prepared. */
    private int tick;
    private int drained;
    private long tickNanos;
    private long tickSequence;

    /**
     * Blocks the client clicked or dug since the last tick, {@code x, y, z, state}: the server answers them in this one.
     * The state is what the trace shows a few ticks later, when a busy server got to the click only then, or 0.
     */
    private int[] asked = new int[64];
    private int askedSize;
    /** Clicks that placed a block, and those of them that did where {@link OwnBody} says that the player stands. */
    int placements;
    int intoItself;

    private long acked;
    private long nanos;
    private final long[] settleAcked = new long[KEEP];
    private final long[] settleNanos = new long[KEEP];
    private int drains;
    private int idle;
    private long readAcked;
    private long readNanos = Long.MAX_VALUE;

    ReplayBlocks(BlockScript script, TraceWorld told, PlayerContext player) {
        this.script = script;
        this.told = told;
        this.player = player;
        server = new BlockScript.Sections(script.epochs.get(0));
        copy = new WorldBlocks(server, -1);
    }

    /** What the network thread notes before the checks have the packet. */
    final ConnectionEvents before = new NoOpConnectionEvents() {
        @Override
        public void clientFlying(long at, boolean hasPos, double x, double y, double z, boolean hasLook, float yaw,
                                 float pitch, boolean onGround) {
            blocks.flying(hasLook ? yaw : player.self().yaw(), hasLook ? pitch : player.self().pitch(), at);
        }
    };

    /** What it notes after them. */
    final ConnectionEvents after = new NoOpConnectionEvents() {
        private int action;
        private int face;
        private int held;

        @Override
        public void clientHeldItemChange(long at, int slot) {
            held = 0;
        }

        @Override
        public void serverTransaction(long at, int windowId, short actionId, boolean accepted) {
            if (drained < tick) {
                tick(at);
            }
            tick++;
            tickNanos = at;
            tickSequence = player.latency().sentSequence();
            blocks.tickBegins(tick, tickSequence);
        }

        @Override
        public void clientDigging(long at, int digAction) {
            action = digAction;
        }

        @Override
        public void digTarget(long at, int x, int y, int z, int blockId, int itemId, int efficiency) {
            boolean finished = action == ConnectionEvents.DIG_FINISH;
            boolean atOnce = finished || blockId < 0
                    || BreakSpeed.mayBreakAtOnce(blockId, itemId, efficiency, 0, ClientChecks.PROTOCOL_1_8);
            blocks.dug(x, y, z, finished, atOnce, player.latency().ackedSequence(), at);
            if (atOnce) {
                ask(x, y, z, 0);
            }
        }

        @Override
        public void traceUsedItem(long at, int item, int data) {
            if (player.self().hasPosition()) {
                blocks.used(item, player.self().x(), player.self().y(), player.self().z(), player.latency().ackedSequence(),
                        at);
            }
        }

        @Override
        public void clientBlockPlace(long at, int clicked) {
            face = clicked;
        }

        @Override
        public void placeTarget(long at, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
            if (face < 0 || face >= FACES.length) {
                return;
            }
            int nx = x + FACES[face][0];
            int ny = y + FACES[face][1];
            int nz = z + FACES[face][2];
            // A trace does not say what the client held: the block that came of it, or of the click before with the same
            // slot (the server refused this one), or else nothing that places one.
            int here = script.becomes(x, y, z, tick, PLACED);
            int next = script.becomes(nx, ny, nz, tick, PLACED);
            int placed = here == 0 ? next : here;
            if (placed == 0) {
                placed = held;
            }
            held = placed;
            int item = item(placed >>> 4);
            int body = OwnBody.at(player, item, x, y, z, face, at);
            placements += here != 0 || next != 0 ? 1 : 0;
            if (here != 0 && (body & 1) != 0 || here == 0 && next != 0 && (body & 2) != 0) {
                intoItself++;
            }
            blocks.clicked(x, y, z, face, cursorY / 16.0F, item, placed & 15, player.self().sneaking(), body,
                    player.latency().ackedSequence(), at);
            ask(x, y, z, here);
            ask(nx, ny, nz, next);
        }

        @Override
        public void serverRespawn(long at) {
            if (!told.chunksRecorded()) {
                blocks.newWorld(player.latency().sentSequence(), false);
            }
        }

        @Override
        public void traceChunk(long at, int kind, int chunkX, int chunkZ) {
            long sequence = (kind & ConnectionEvents.CHUNK_ANSWERED) != 0 ? -1L : player.latency().sentSequence();
            switch (kind & ~ConnectionEvents.CHUNK_ANSWERED) {
                case ConnectionEvents.CHUNK_LOAD:
                    blocks.columnSent(chunkX, chunkZ, true, sequence, at);
                    break;
                case ConnectionEvents.CHUNK_UPDATE:
                    // Which sections is not told.
                    blocks.sectionsSent(chunkX, chunkZ, 0xFFFF, sequence, at);
                    break;
                case ConnectionEvents.CHUNK_UNLOAD:
                    blocks.columnSent(chunkX, chunkZ, false, sequence, at);
                    break;
                default:
                    blocks.newWorld(sequence,
                            (kind & ~ConnectionEvents.CHUNK_ANSWERED) == ConnectionEvents.CHUNK_NEW_WORLD);
            }
        }
    };

    /** The item that places the block; -1, any, for one of more than one block. */
    private static int item(int block) {
        switch (block) {
            case 43:
                return 44;
            case 26: case 64: case 71: case 175: case 193: case 194: case 195: case 196: case 197:
                return -1;
            default:
                return block;
        }
    }

    private void ask(int x, int y, int z, int becomes) {
        if (askedSize + 4 > asked.length) {
            asked = Arrays.copyOf(asked, 2 * asked.length);
        }
        asked[askedSize++] = x;
        asked[askedSize++] = y;
        asked[askedSize++] = z;
        asked[askedSize++] = becomes;
    }

    /** Before the drains of a server tick, whose transaction is written: true if there was one since the last call. */
    boolean tick(long now) {
        if (drained == tick) {
            return false;
        }
        drained = tick;
        change(script.changedBefore(tick));
        boolean all = !blocks.take(copy);
        while (epoch + 1 < script.epochs.size() && script.epochs.get(epoch + 1).from <= tick) {
            server = new BlockScript.Sections(script.epochs.get(++epoch));
            copy = new WorldBlocks(server, tick - 2);
            told.forgetBlocks();
        }
        copy.harvest(tick - 1, all);
        if (player.self().hasPosition()) {
            copy.near(floor(player.self().x()), floor(player.self().y()), floor(player.self().z()));
        }
        blocks.drain(copy);
        settle(now);
        // From here on the tick's own packets leave the server.
        send(script.changedBefore(tick + 1));
        return true;
    }

    /** As {@link TraceWorld#release}. */
    void release() {
        blocks = new PlayerBlocks(null);
        server = null;
        copy = null;
        told.release();
    }

    private void change(int[] changed) {
        for (int i = 0; i < changed.length; i += BlockScript.STRIDE) {
            server.set(changed[i], changed[i + 1], changed[i + 2], changed[i + 3]);
        }
    }

    private void send(int[] changed) {
        for (int i = 0; i < changed.length; i += BlockScript.STRIDE) {
            // Any time in the tick: a client tick read after its start may have it.
            blocks.packet(tickNanos);
            blocks.sent(changed[i], changed[i + 1], changed[i + 2], changed[i + 3], tickSequence);
        }
        for (int i = 0; i < askedSize; i += 4) {
            int state = asked[i + 3] != 0 ? asked[i + 3] : server.state(asked[i], asked[i + 1], asked[i + 2]);
            for (int j = 0; j < changed.length; j += BlockScript.STRIDE) {
                if (changed[j] == asked[i] && changed[j + 1] == asked[i + 1] && changed[j + 2] == asked[i + 2]) {
                    state = changed[j + 3];
                }
            }
            blocks.packet(tickNanos);
            blocks.sent(asked[i], asked[i + 1], asked[i + 2], state, tickSequence);
        }
        askedSize = 0;
    }

    /** As {@code OwnBlocks.drain}. */
    private void settle(long now) {
        if (readNanos == Long.MAX_VALUE) {
            if (++idle < IDLE) {
                return;
            }
            readAcked = player.latency().ackedSequence();
            readNanos = now;
        }
        idle = 0;
        int i = drains % KEEP;
        if (drains++ >= KEEP) {
            blocks.settle(settleAcked[i], settleNanos[i]);
        }
        settleAcked[i] = readAcked;
        settleNanos[i] = readNanos;
        readNanos = Long.MAX_VALUE;
    }

    /** The block with its data if the client is certain to have it ({@link PlayerBlocks#exact}). */
    int exact(int x, int y, int z, long ackedSequence, long at) {
        if (y < 0 || y > 255) {
            return UNKNOWN;
        }
        int state = blocks.exact(x, y, z, ackedSequence, at);
        return state != UNKNOWN && tells(x, y, z, ackedSequence, at) ? state : UNKNOWN;
    }

    /** Whether the trace has told what is there; where the client has no chunk, nothing is. */
    private boolean tells(int x, int y, int z, long ackedSequence, long at) {
        if (!told.chunksRecorded()) {
            told.at(ackedSequence);
            return told.told(x, y, z) != UNKNOWN && told.columnCertain(x, z);
        }
        return !told.columnUntold(x, z) && (told.told(x, y, z) != UNKNOWN
                || blocks.column(x, z, ackedSequence, at) == PlayerBlocks.EMPTY);
    }

    @Override
    public void at(long ackedSequence) {
        at(ackedSequence, nanos);
    }

    @Override
    public void at(long ackedSequence, long at) {
        acked = ackedSequence;
        nanos = at;
        if (at != Long.MIN_VALUE && at < readNanos) {
            readNanos = at;
            readAcked = ackedSequence;
        }
    }

    @Override
    public boolean noted(long ackedSequence, long at) {
        return blocks.noted(ackedSequence, at);
    }

    @Override
    public int state(int x, int y, int z) {
        if (y < 0 || y > 255) {
            return 0;
        }
        int state = blocks.state(x, y, z, acked, nanos);
        return state != UNKNOWN && tells(x, y, z, acked, nanos) ? state : UNKNOWN;
    }

    @Override
    public boolean columnLoaded(int x, int z) {
        return blocks.column(x, z, acked, nanos) != PlayerBlocks.EMPTY;
    }

    @Override
    public boolean columnInFlight(int x, int z) {
        return blocks.column(x, z, acked, nanos) == PlayerBlocks.MAYBE;
    }

    @Override
    public long decidedBy(int x, int y, int z) {
        return blocks.decidedBy(x, y, z, acked, nanos);
    }

    @Override
    public long columnDecidedBy(int x, int z) {
        return blocks.columnDecidedBy(x, z, acked, nanos);
    }

    @Override
    public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return true;
    }

    private static int floor(double v) {
        return (int) Math.floor(v);
    }
}
