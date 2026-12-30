package com.rajozost.anticheat.core.blocks;

import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.util.LongObjectMap;

import java.util.Arrays;

/**
 * The blocks one 1.8 client has: those the server has sent ({@link WorldBlocks}), except where the client has yet to
 * handle a packet, did something itself, or was sent something the world does not hold. Only those cells are kept per
 * player ({@link CellHistory}), until the client is certain to hold what the world was sent.
 *
 * <p>The network thread notes what happens ({@link #tickBegins} to {@link #clicked}) in the client's order. Once a tick,
 * after {@link WorldBlocks#harvest}, the main thread takes that over ({@link #drain}), reads ({@link #state}) and forgets
 * what no tick still to be read can need ({@link #settle}).
 */
public final class PlayerBlocks {

    private static final int MAX_CELLS = 1 << 15;
    private static final int POOL = 256;
    private static final long LOST = Long.MAX_VALUE;
    private static final int TICKS = 64;
    /** Ticks in which the server has answered what the client did to its own blocks. */
    private static final int ANSWER = 20;

    /** {@link #column}: the client has no such chunk, it has it, or it may have either. */
    public static final int EMPTY = 0;
    public static final int LOADED = 1;
    public static final int MAYBE = -1;
    /** In {@link BlockLog#SECTIONS}' value: the whole column. */
    private static final int COLUMN = 1 << 16;

    private WorldBlocks world;
    private final BlockLog log = new BlockLog();
    /** The last packet with blocks: its time, one of its own ({@link #packet}). */
    private long packet;
    private boolean anyPacket;
    /** The log is taken and waits for {@link #drain}. */
    private boolean taken;

    // Main thread.
    private final LongObjectMap<CellHistory> cells = new LongObjectMap<>();
    private final CellHistory[] free = new CellHistory[POOL];
    private int freeCount;
    /** Every packet up to this tick is written, so {@link WorldBlocks#at} this tick is what the others show. */
    private int done;
    /** Nothing is known until the client has answered this; {@link #LOST} until the tick {@link #lostTick} says what. */
    private long knownFrom = Long.MIN_VALUE;
    private int lostTick;
    /** What the client did when it had answered no more than this, it did in the world before. */
    private long oldWorld = Long.MIN_VALUE;
    /** The transaction each of the last ticks began with. */
    private final long[] began = new long[TICKS];
    private int firstTick;
    /** The last transaction noted; a client that has answered a later one may have handled packets that are not. */
    private long newest = Long.MIN_VALUE;
    final SentColumns columns = new SentColumns();
    private final SentSections sentSections = new SentSections();
    private final LostSections lostSections = new LostSections();
    private boolean timed;
    private final StateSet states = new StateSet();
    private final StateSet scratch = new StateSet();
    private long settledAcked = Long.MIN_VALUE;
    private long settledNanos = Long.MIN_VALUE;
    private long[] settled = new long[16];
    private final WaitingClicks clicks = new WaitingClicks(this);
    final Unanswered unanswered = new Unanswered();

    /** {@code world}: null for a client that has yet to be sent one ({@link #newWorld}). */
    public PlayerBlocks(WorldBlocks world) {
        this.world = world;
        this.done = world == null ? -1 : world.tick();
        this.firstTick = Integer.MAX_VALUE;
    }

    // Network thread.

    /**
     * The server's tick {@code tick} begins with transaction {@code sequence}; every packet of the ticks before it has
     * been written.
     */
    public void tickBegins(int tick, long sequence) {
        log.add(BlockLog.TICK, 0, 0, false, 0L, tick, sequence, 0L);
    }

    /**
     * {@code S01}, {@code S07}, sent after {@code sequence}: the client's world is a new one, the one its player is in at
     * the next {@link #drain}. {@code all}: every column it gets from here on is told, so it has no others.
     */
    public void newWorld(long sequence, boolean all) {
        log.add(BlockLog.WORLD, 0, 0, false, 0L, all ? 1L : 0L, sequence, 0L);
    }

    /**
     * A packet with single blocks is about to be written: call once per packet, before its {@link #sent}. A client tick
     * that was read before {@code nanos} cannot have handled it.
     */
    public void packet(long nanos) {
        packet = anyPacket && nanos - packet <= 0L ? packet + 1L : nanos;
        anyPacket = true;
    }

    /** {@code S22}, {@code S23}: the block was sent as {@code state} ({@code id << 4 | data}) after {@code sequence}. */
    public void sent(int x, int y, int z, int state, long sequence) {
        log.add(BlockLog.BLOCK, 0, 0, false, BlockKeys.key(x, y, z), state & 0xFFFFL, sequence, packet);
    }

    /** {@code S0E}: a falling block of this id was spawned in the cell after {@code sequence}. */
    public void falls(int x, int y, int z, int id, long sequence, long nanos) {
        packet(nanos);
        log.add(BlockLog.FALL, 0, 0, false, BlockKeys.key(x, y, z), id, sequence, packet);
    }

    /** {@code S21}, {@code S26}: the whole column was sent after {@code sequence}, or taken from the client. */
    public void columnSent(int chunkX, int chunkZ, boolean load, long sequence, long nanos) {
        packet(nanos);
        log.add(BlockLog.SECTIONS, 0, 0, false, BlockKeys.key(chunkX, 0, chunkZ), load ? COLUMN | 0xFFFFL : COLUMN, sequence,
                packet);
    }

    /** {@code S21}: some whole sections of the chunk ({@code mask}) were sent after {@code sequence}. */
    public void sectionsSent(int chunkX, int chunkZ, int mask, long sequence, long nanos) {
        packet(nanos);
        log.add(BlockLog.SECTIONS, 0, 0, false, BlockKeys.key(chunkX, 0, chunkZ), mask & 0xFFFFL, sequence, packet);
    }

    /**
     * {@code C07} START or FINISH, when the client had answered {@code acked}. {@code atOnce}: a START may break the
     * block whatever it is made of.
     */
    public void dug(int x, int y, int z, boolean finished, boolean atOnce, long acked, long nanos) {
        log.add(finished ? BlockLog.DIG_FINISH : BlockLog.DIG_START, 0, 0, false, BlockKeys.key(x, y, z), atOnce ? 1L : 0L,
                acked, nanos);
    }

    /**
     * {@code C08} on a block's side {@code face}, clicked {@code hitY} up it, with the item in hand (0 none, -1 not
     * known) and its damage. {@link #flying} tells the look.
     */
    public void clicked(int x, int y, int z, int face, float hitY, int item, int data, boolean sneaking, long acked,
            long nanos) {
        log.add(BlockLog.CLICK, face, item & 0xFFFF | (data & 0xFFFF) << 16, sneaking, BlockKeys.key(x, y, z),
                Float.floatToRawIntBits(hitY), acked, nanos);
    }

    /** {@code C08} in the air with the item in hand, the feet at {@code x, y, z}. {@link #flying} tells the look. */
    public void used(int item, double x, double y, double z, long acked, long nanos) {
        // Higher or lower no look reaches a block.
        if (UsedItems.follows(item) && y > -8.0D && y < 264.0D) {
            log.add(BlockLog.USE, 0, item, false,
                    BlockKeys.key((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z)), BlockLog.parts(x, y, z),
                    acked, nanos);
        }
    }

    /** A flying packet of any kind, before the checks have it, with what the client looked along in its tick. */
    public void flying(float yaw, float pitch, long nanos) {
        log.look(yaw, pitch, nanos);
    }

    // Main thread.

    /**
     * Takes what the network thread noted and tells {@code current}, the copy this player was near, what of it was sent.
     * Before {@link WorldBlocks#harvest}, for a player whose {@link #drain} follows. False if that may not be all.
     */
    public boolean take(WorldBlocks current) {
        // Taken and never drained: gone, as if the log had run over.
        boolean missed = taken;
        log.take();
        log.takenLost |= missed;
        taken = true;
        boolean all = current != null && !log.takenLost;
        long[] a = log.taken;
        for (int i = 0; all && i < log.takenSize * BlockLog.STRIDE; i += BlockLog.STRIDE) {
            int kind = BlockLog.kind(a[i]);
            long key = a[i + 1];
            if (kind == BlockLog.BLOCK) {
                current.sent(key);
            } else if (kind == BlockLog.SECTIONS) {
                current.sectionsSent(BlockKeys.x(key), BlockKeys.z(key), (int) a[i + 2]);
            }
            all = kind != BlockLog.WORLD;
        }
        return all;
    }

    /**
     * Takes over what the network thread noted. After {@link WorldBlocks#harvest}, before any read. {@code current}: the
     * world the player is in.
     */
    public void drain(WorldBlocks current) {
        if (!taken) {
            log.take();
        }
        taken = false;
        if (log.takenLost) {
            lose();
            columns.clear(true);
        }
        if (world == null && current != null) {
            world = current;
        }
        long[] a = log.taken;
        for (int i = 0; i < log.takenSize * BlockLog.STRIDE; i += BlockLog.STRIDE) {
            long head = a[i];
            long key = a[i + 1];
            long value = a[i + 2];
            long sequence = a[i + 3];
            int kind = BlockLog.kind(head);
            if (sequence <= oldWorld && BlockLog.own(kind)) {
                continue;
            }
            if (kind == BlockLog.TICK || kind == BlockLog.BLOCK || kind == BlockLog.SECTIONS
                    || kind == BlockLog.FALL) {
                newest = sequence;
            }
            switch (kind) {
                case BlockLog.TICK:
                    begin((int) value, sequence);
                    break;
                case BlockLog.WORLD:
                    world = current;
                    forget();
                    columns.clear(value == 0L);
                    oldWorld = sequence;
                    knownFrom = sequence + 1L;
                    break;
                case BlockLog.BLOCK:
                    int state = (int) value;
                    if (!columns.follows(BlockKeys.x(key), BlockKeys.z(key))) {
                        columns.setInBlank(BlockKeys.x(key), BlockKeys.y(key), BlockKeys.z(key));
                    }
                    history(key).sent(state == 0xFFFF ? BlockStates.UNKNOWN : state, sequence, a[i + 4]);
                    break;
                case BlockLog.FALL:
                    history(key).falls((int) value, sequence, a[i + 4]);
                    break;
                case BlockLog.SECTIONS:
                    int mask = (int) value & 0xFFFF;
                    if (value >= COLUMN) {
                        columns.sent(key, mask != 0, sequence, a[i + 4], done + 1);
                    }
                    if (mask != 0) {
                        sections(key, mask, sequence, a[i + 4]);
                    }
                    break;
                case BlockLog.CLICK:
                case BlockLog.USE:
                    clicks.add(a, i);
                    break;
                case BlockLog.LOOK:
                    clicks.look(Float.intBitsToFloat((int) value), Float.intBitsToFloat((int) (value >> 32)));
                    break;
                default:
                    own(key, kind == BlockLog.DIG_FINISH ? OwnClicks.GONE : OwnClicks.START, 0, (int) value,
                            sequence, a[i + 4]);
            }
        }
    }

    private void begin(int tick, long sequence) {
        if (firstTick == Integer.MAX_VALUE || tick != done + 2) {
            firstTick = tick;
        }
        done = tick - 1;
        began[Math.floorMod(tick, TICKS)] = sequence;
        lostSections.tick(sequence, world == null ? null : world.changes(done));
        if (knownFrom == LOST && tick >= lostTick) {
            knownFrom = sequence;
        }
    }

    /** What the client did itself is forgotten: until the server has answered that, its blocks are not known. */
    private void lose() {
        knownFrom = LOST;
        lostTick = done + 1 + ANSWER;
        forget();
    }

    private void forget() {
        clicks.clear();
        unanswered.clear();
        cells.clear(64);
        sentSections.clear();
        lostSections.clear();
    }

    private CellHistory history(long key) {
        CellHistory h = cells.get(key);
        if (h == null) {
            h = freeCount > 0 ? free[--freeCount] : new CellHistory();
            h.cell = key;
            sentSections.begin(h, world, columns.followed(BlockKeys.x(key), BlockKeys.z(key), done));
            if (lostSections.has(key, Long.MIN_VALUE)) {
                h.forget();
            }
            cells.put(key, h);
        }
        return h;
    }

    /** The client did {@code kind} ({@link OwnClicks}) to the cell. */
    void own(long key, int kind, int face, int state, long acked, long nanos) {
        int x = BlockKeys.x(key);
        int z = BlockKeys.z(key);
        if (columns.at(x, z, acked, nanos) != LOADED) {
            columns.setInBlank(x, BlockKeys.y(key), z);
        }
        history(key).own(kind, face, state, acked, nanos);
    }

    private void sections(long chunk, int mask, long sequence, long packet) {
        int now = done + 1;
        TickChanges changes = world.changes(now);
        if (changes == null) {
            lose();
            return;
        }
        for (int i = 0; i < changes.pendingSectionCount(); i++) {
            long s = changes.pendingSection(i);
            if (BlockKeys.x(s) == BlockKeys.x(chunk) && BlockKeys.z(s) == BlockKeys.z(chunk)
                    && (mask >> BlockKeys.y(s) & 1) != 0) {
                lostSections.add(s);
            }
        }
        for (int i = 0; i < cells.capacity(); i++) {
            resent(cells.valueAt(i), changes, now, chunk, mask, sequence, packet);
        }
        resent(cells.zeroValue(), changes, now, chunk, mask, sequence, packet);
        if (!sentSections.add(chunk, mask, sequence, now, packet)) {
            lose();
        }
    }

    private void resent(CellHistory h, TickChanges changes, int now, long chunk, int mask, long sequence, long packet) {
        if (h == null) {
            return;
        }
        int x = BlockKeys.x(h.cell);
        int y = BlockKeys.y(h.cell);
        int z = BlockKeys.z(h.cell);
        if (SentSections.within(x, y, z, chunk, mask)) {
            // A block that changed again in the same tick was sent as it was then, which the copy does not know.
            boolean unknown = lostSections.next(h.cell) || changes.isPending(h.cell);
            h.sent(unknown ? BlockStates.UNKNOWN : world.at(x, y, z, now), sequence, packet);
        }
    }

    /** Leaves in {@link #states} what the block may be in that client tick. */
    StateSet read(int x, int y, int z, long acked, long nanos) {
        CellHistory h = y < 0 || y > 255 ? null : cells.get(BlockKeys.key(x, y, z));
        if (h == null) {
            sentSections.read(world, x, y, z, acked, nanos, columns.followed(x, z, done), states);
        } else {
            h.fold(h.size, acked, nanos, states, scratch);
        }
        return states;
    }

    /**
     * After {@link #drain}: hands over the blocks the client may hold differently after a click whose answer does not name
     * them, for the server to send as it holds them. {@code nanos}: now.
     */
    public void answer(long nanos, Unanswered.Answer to) {
        unanswered.answer(this, done, nanos, to);
    }

    /**
     * The block in a client tick at {@code nanos} that had answered {@code acked}, as {@link BlockStates#state} gives it:
     * two states with the older first, {@link BlockStates#UNKNOWN} if it may be more than two. Its data is 0 where the
     * movement does not read it.
     */
    public int state(int x, int y, int z, long acked, long nanos) {
        timed = true;
        if (!within(acked, nanos)) {
            return BlockStates.UNKNOWN;
        }
        int column = columns.at(x, z, acked, nanos);
        if (column == EMPTY) {
            return columns.isBlank(x, y, z) ? 0 : BlockStates.UNKNOWN;
        }
        if (column == MAYBE) {
            return maybe(x, y, z, acked, nanos);
        }
        if (!copied(x, y, z, acked) || lostSections.has(BlockKeys.key(x, y, z), acked)) {
            return BlockStates.UNKNOWN;
        }
        return known(x, y, z, acked, nanos);
    }

    /**
     * The block with its data in such a client tick ({@link #state}), {@link BlockStates#UNKNOWN} unless it is certain
     * to be that one.
     */
    public int exact(int x, int y, int z, long acked, long nanos) {
        int s = state(x, y, z, acked, nanos);
        if (s == 0) {
            return 0;
        }
        // One it is certain to be may still have been read with other data.
        return s == BlockStates.UNKNOWN || BlockStates.twoStates(s) || states.size != 1 ? BlockStates.UNKNOWN
                : states.states[0];
    }

    /** What is in a column the client may have, or air. */
    private int maybe(int x, int y, int z, long acked, long nanos) {
        long packet = columns.decidedBy(x, z, acked, nanos);
        boolean loads = packet != 0L && columns.loads(x, z);
        if (packet == 0L || !columns.isBlank(x, y, z) || !copied(x, y, z, acked) || lostSections.has(BlockKeys.key(x, y, z), acked)
                || doubt(x, y, z, acked, nanos) != (loads ? packet : 0L)) {
            return BlockStates.UNKNOWN;
        }
        // With the column it has what the load brought.
        int s = known(x, y, z, loads ? acked + 1L : acked, nanos);
        timed = true;
        return s == 0 ? 0 : s == BlockStates.UNKNOWN || BlockStates.twoStates(s) ? BlockStates.UNKNOWN : s | BlockStates.OR_AIR;
    }

    private int known(int x, int y, int z, long acked, long nanos) {
        timed = sentSections.any() || cells.get(BlockKeys.key(x, y, z)) != null || columns.timed(x, z, acked);
        read(x, y, z, acked, nanos);
        int first = shape(states.states[0]);
        int second = first;
        for (int i = 0; i < states.size; i++) {
            int s = shape(states.states[i]);
            if (s == BlockStates.UNKNOWN || s != first && second != first && s != second) {
                return BlockStates.UNKNOWN;
            }
            second = s == first ? second : s;
        }
        return first == second ? first : second == 0 ? first | BlockStates.OR_AIR : first | BlockStates.OR_STATE | second << 16;
    }

    /** Whether the client has the chunk in that client tick ({@link #state}): {@link #EMPTY}, {@link #LOADED}, {@link #MAYBE}. */
    public int column(int x, int z, long acked, long nanos) {
        return within(acked, nanos) ? columns.at(x, z, acked, nanos) : MAYBE;
    }

    /** Not 0 if the client may have the column or not, and one packet decides it ({@link #decidedBy}). */
    public long columnDecidedBy(int x, int z, long acked, long nanos) {
        return within(acked, nanos) ? columns.decidedBy(x, z, acked, nanos) : 0L;
    }

    /** Whether all that decides a block in such a client tick is noted, and none of it forgotten. */
    private boolean within(long acked, long nanos) {
        return world != null && nanos <= log.takenLooked && nanos >= settledNanos && acked >= knownFrom
                && acked >= settledAcked && acked <= newest;
    }

    /** Whether what the client had done and been sent in such a tick was taken over by the last {@link #drain}. */
    public boolean noted(long acked, long nanos) {
        return nanos <= log.takenLooked && acked <= newest;
    }

    /** Whether the last {@link #state} may be another in a client tick that had answered the same. */
    public boolean timed() {
        return timed;
    }

    /** Whether the client has handled all that was sent up to the tick the section's copy is of. */
    private boolean copied(int x, int y, int z, long acked) {
        int since = world.since(x, y, z);
        if (columns.sentIn(x, z) >= since) {
            // All it has of the column came with that and after it.
            return true;
        }
        int after = Math.max(Math.max(since + 1, done + 2 - TICKS), firstTick);
        return after <= done + 1 && acked >= began[Math.floorMod(after, TICKS)];
    }

    private static int shape(int state) {
        return state < 0 || BlockShapes.dataMatters(state >>> 4) ? state : state & ~15;
    }

    /** {@link BlockStates#decidedBy} for a cell {@link #state} gave two states. */
    public long decidedBy(int x, int y, int z, long acked, long nanos) {
        long column = columns.decidedBy(x, z, acked, nanos);
        if (column != 0L) {
            return column;
        }
        return doubt(x, y, z, acked, nanos);
    }

    private long doubt(int x, int y, int z, long acked, long nanos) {
        CellHistory h = cells.get(BlockKeys.key(x, y, z));
        return h == null ? sentSections.decidedBy(x, y, z, acked, nanos) : h.decidedBy(acked, nanos);
    }

    /**
     * Forgets what only decides ticks before {@code nanos} or ones that had answered less than {@code acked}: they are
     * {@link BlockStates#UNKNOWN} from now on.
     */
    public void settle(long acked, long nanos) {
        settledAcked = acked;
        settledNanos = nanos;
        sentSections.settle(acked);
        lostSections.settle(acked);
        columns.settle(acked);
        int gone = 0;
        for (int i = -1; i < cells.capacity(); i++) {
            CellHistory h = i < 0 ? cells.zeroValue() : cells.valueAt(i);
            if (h == null) {
                continue;
            }
            h.settle(acked, nanos, states, scratch);
            if (h.size == 0 && asSent(h)) {
                if (gone == settled.length) {
                    settled = Arrays.copyOf(settled, 2 * gone);
                }
                settled[gone++] = h.cell;
            }
        }
        for (int i = 0; i < gone; i++) {
            CellHistory h = cells.remove(settled[i]);
            if (freeCount < POOL) {
                free[freeCount++] = h;
            }
        }
        if (cells.size() > MAX_CELLS) {
            lose();
        }
    }

    /**
     * Whether the client is certain to hold what the copy does, or will once there is one. After a packet whose state is
     * not known it holds what the server had sent by then, and so does the copy: a later change would be an event.
     */
    private boolean asSent(CellHistory h) {
        int x = BlockKeys.x(h.cell);
        int y = BlockKeys.y(h.cell);
        int z = BlockKeys.z(h.cell);
        boolean known = h.base.size == 1 && h.base.states[0] != BlockStates.UNKNOWN;
        return !h.own && (!known || world.since(x, y, z) == Integer.MAX_VALUE)
                || known && h.base.states[0] == world.at(x, y, z, columns.followed(x, z, done));
    }

    /** The world its blocks are read from. */
    public WorldBlocks world() {
        return world;
    }

    /** What is known of the block, for logs. */
    public String describe(int x, int y, int z) {
        CellHistory h = cells.get(BlockKeys.key(x, y, z));
        return "copy " + Integer.toHexString(world.at(x, y, z, done)) + " at " + done + " since " + world.since(x, y, z)
                + (h == null ? "" : ", " + h);
    }

    /** Cells kept for this player alone. */
    public int size() {
        return cells.size();
    }
}
