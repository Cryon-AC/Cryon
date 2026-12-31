package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.self.ClientBorder;
import com.rajozost.anticheat.core.sight.BlockView;

import java.util.Arrays;

/**
 * The blocks one client of a modern server sees in one of its ticks ({@link ClientBlocks}), for the checks that move its
 * player against them. One for each drain lane, set to one player after the other ({@link #of}) and to one tick after
 * the other ({@link #at}). It keeps what it found for the tick: a move's checks ask for the same few cells many times.
 */
public final class ClientWorld implements PredictionWorld, BlockView {

    /** What the server alone knows of the player and its world. Asked where the blocks are read. */
    public interface Owner {

        /** It rides or sleeps. */
        boolean away();

        /** It wears something it can glide with. */
        boolean glider();

        /** The highest Riptide of the tridents it may use. */
        int riptide();

        /** {@link PredictionWorld#rain}. */
        boolean rain(double x, double y, double z);

        /** {@link PredictionWorld#worn}. */
        int worn();

        /** {@link PredictionWorld#ultraWarm}. */
        boolean ultraWarm();
    }

    /** More cells than one move touches. A power of two. */
    private static final int KEPT = 256;

    private final BlockTable table;
    private final ClientBlocks.World server;
    private final long[] keys = new long[KEPT];
    private final int[] states = new int[KEPT];
    private final long[] decided = new long[KEPT];
    private ClientBlocks client;
    /** Null where no one tells: nothing but the blocks is known then. */
    private ClientBorder border;
    private Owner owner;
    private final double[] bounds = new double[8];
    private int inside;
    private int protocol;
    private long answered;
    private long tick;

    /** @param server the world the players are in, set up for each before {@link #of} */
    public ClientWorld(BlockTable table, ClientBlocks.World server) {
        this.table = table;
        this.server = server;
    }

    public ClientWorld of(ClientBlocks client, int protocol) {
        return of(client, protocol, null, null);
    }

    public ClientWorld of(ClientBlocks client, int protocol, ClientBorder border, Owner owner) {
        this.client = client;
        this.protocol = protocol;
        this.border = border;
        this.owner = owner;
        tick = Long.MIN_VALUE;
        inside = ClientBorder.OUTSIDE;
        forget();
        return this;
    }

    @Override
    public void at(long ackedSequence) {
        at(ackedSequence, Long.MAX_VALUE);
    }

    @Override
    public void at(long ackedSequence, long tickNanos) {
        if (ackedSequence != answered || tickNanos != tick) {
            if (border != null && tickNanos != tick) {
                inside = border.at(tickNanos, bounds);
            }
            answered = ackedSequence;
            tick = tickNanos;
            forget();
        }
    }

    private void forget() {
        Arrays.fill(keys, Long.MIN_VALUE);
    }

    /** A state of the {@link #table}, 0 for air, or {@link #UNKNOWN}, also for a shape no state tells. */
    @Override
    public int state(int x, int y, int z) {
        long key = key(x, y, z);
        int slot = slot(x, y, z);
        if (keys[slot] == key) {
            return states[slot];
        }
        int state = client.state(x, y, z, server.state(x, y, z), server.unsent(x, y, z), answered, tick);
        if (state > 0 && (unsure(BlockStates.first(state)) || unsure(BlockStates.second(state)))) {
            state = UNKNOWN;
        }
        keys[slot] = key;
        states[slot] = state;
        decided[slot] = client.decidedBy();
        return state;
    }

    private static long key(int x, int y, int z) {
        return (long) x << 38 | (long) (z & 0x3FFFFFF) << 12 | y & 0xFFF;
    }

    private static int slot(int x, int y, int z) {
        return x * 31 + z + y * 17 & KEPT - 1;
    }

    @Override
    public long decidedBy(int x, int y, int z) {
        state(x, y, z);
        long by = decided[slot(x, y, z)];
        // Even, or else the cell itself.
        return by != 0L ? by : key(x, y, z) << 1 | 1L;
    }

    /**
     * True if a block may have moved the player whose feet are in the cell after its own tick: a piston, or a shulker box
     * beside it.
     */
    public boolean mayPush(int x, int y, int z) {
        if (client.nearPiston(x, y, z, tick)) {
            return true;
        }
        for (int dy = -1; dy <= 2; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    int state = server.state(x + dx, y + dy, z + dz);
                    if (state > 0 && unsure(state)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    @Override
    public boolean mayMove(int x, int y, int z) {
        int state = server.state(x, y, z);
        return state > 0 && unsure(state) || client.nearPiston(x, y, z, tick);
    }

    /** Not powder snow or scaffolding: those only hold a player by what it does, and look the same to every one. */
    private boolean unsure(int state) {
        return state != 0 && table.is(state, BlockTable.UNSURE) && table.kind(state) == 0;
    }

    @Override
    public int serverState(int x, int y, int z) {
        return server.state(x, y, z);
    }

    @Override
    public int returns(long since, double[] out) {
        return client.returns(since, answered, tick, out);
    }

    @Override
    public BlockTable table() {
        return table;
    }

    @Override
    public int protocol() {
        return protocol;
    }

    /** True if the client certainly has a block there whose collision box is the whole cell. */
    @Override
    public boolean solid(int x, int y, int z, long ackedSequence) {
        int state = state(x, y, z);
        return state > 0 && !BlockStates.twoStates(state) && table.fullCube(state);
    }

    /**
     * The border is no wall of blocks here but a shape with its own edges ({@code CollisionGetter.borderCollision}): a
     * column is either surely clear of it, or what stops a move there is not known.
     */
    @Override
    public int borderWall(int x, int z) {
        return inside == ClientBorder.OUTSIDE
                || inside != ClientBorder.NOT_KNOWN && ClientBorder.contains(bounds, x, z) == 1 ? 0 : -1;
    }

    /** Not known from here: whom the client may meet comes with its ticks ({@link Bodies}). */
    @Override
    public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return false;
    }

    @Override
    public boolean pushFree(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return false;
    }

    @Override
    public boolean flying() {
        return owner != null && owner.away();
    }

    @Override
    public boolean glider() {
        return owner == null || owner.glider();
    }

    @Override
    public int riptide() {
        return owner == null ? 0 : owner.riptide();
    }

    @Override
    public boolean rain(double x, double y, double z) {
        return owner == null || owner.rain(x, y, z);
    }

    @Override
    public int worn() {
        return owner == null ? 0 : owner.worn();
    }

    @Override
    public boolean ultraWarm() {
        return owner != null && owner.ultraWarm();
    }
}
