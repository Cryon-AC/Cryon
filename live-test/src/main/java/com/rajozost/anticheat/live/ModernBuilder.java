package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What a {@link ModernClient} does that stands still in a small region and builds and digs in it at random, as fast as
 * a 1.21.11 client can click ({@code MultiPlayerGameMode}), and what it sees there in each of its ticks. Its hotbar:
 * a diamond pickaxe, then {@link #ITEMS}. Turned by {@link #YAW} per tick, so that the server's side of the test
 * ({@code LiveHelper}'s {@code liveblocks}) knows its ticks.
 */
public class ModernBuilder implements ModernClient.Script {

    static final float YAW = 0.01F;
    /** The blocks it places, from the second slot on. */
    static final String[] ITEMS = {"stone", "slime_block", "oak_fence", "white_carpet", "sand"};
    private static final String[] PLACED = {"stone", "slime_block",
            "oak_fence[east=false,north=false,south=false,waterlogged=false,west=false]", "white_carpet", "sand"};
    /** {@code Direction}: down, up, north, south, west, east. */
    private static final int[][] FACES = {{0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}, {-1, 0, 0}, {1, 0, 0}};
    private static final int C_PLAYER_ACTION = 0x28;
    private static final int C_SET_CARRIED_ITEM = 0x34;
    private static final int C_SWING = 0x3C;
    private static final int C_USE_ITEM_ON = 0x3F;
    private static final int DIG_START = 0;
    private static final int DIG_ABORT = 1;
    private static final int DIG_STOP = 2;
    /** Ticks from a block that broke to the next dig ({@code destroyDelay}). */
    private static final int DIG_DELAY = 5;

    final ModernWorld world = new ModernWorld();
    private final boolean creative;
    /** {@code BLOCK_BREAK_SPEED}, as the server was told to set it. */
    private final float speed;
    private final Random random;
    private int x0;
    private int y0;
    private int z0;
    private int sizeX;
    private int sizeY;
    private int sizeZ;
    private int[] columns;
    private volatile boolean on;
    /** The states the client saw at the end of each tick, y before z before x; none without the chunks. */
    private final Map<Integer, int[]> seen = new ConcurrentHashMap<>();
    private volatile int places;
    private volatile int digs;
    private int slot;
    private int[] digging;
    private float progress;
    private int delay;

    public ModernBuilder(boolean creative, float speed, long seed) {
        this.creative = creative;
        this.speed = speed;
        random = new Random(seed);
    }

    /** {@code columns}: x and z of the players that stand in the region; nothing is built there. */
    public void region(ModernWorld.States states, int x, int y, int z, int sizeX, int sizeY, int sizeZ, int... columns) {
        world.states(states);
        world.near(x + sizeX / 2, z + sizeZ / 2);
        x0 = x;
        y0 = y;
        z0 = z;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.columns = columns;
    }

    public void on(boolean on) {
        this.on = on;
    }

    public Map<Integer, int[]> seen() {
        return seen;
    }

    /** What the client was sent and did in and near the region, after it was connected. */
    public List<String> log() {
        return world.log();
    }

    public int places() {
        return places;
    }

    public int digs() {
        return digs;
    }

    @Override
    public void packet(int id, Buf in) {
        world.packet(id, in);
    }

    @Override
    public float yaw(int tick, float now) {
        return tick * YAW;
    }

    @Override
    public void tick(int tick, Connection out) throws IOException {
        if (!on) {
            digging = null;
            return;
        }
        if (!world.loaded(x0, z0) || !world.loaded(x0 + sizeX - 1, z0) || !world.loaded(x0, z0 + sizeZ - 1)
                || !world.loaded(x0 + sizeX - 1, z0 + sizeZ - 1)) {
            return;
        }
        if (busy()) {
            if (digging != null) {
                action(out, DIG_ABORT, digging[0], digging[1], digging[2], 0);
                digging = null;
            }
        } else if (digging != null) {
            keepDigging(out);
        } else if (delay > 0) {
            delay--;
        } else {
            int[] cell = aims();
            int x = cell[0];
            int y = cell[1];
            int z = cell[2];
            if (!stands(x, z) && reaches(x, y, z) && random.nextInt(3) > 0) {
                if (!world.open(world.state(x, y, z))) {
                    dig(out, x, y, z);
                } else {
                    place(out, x, y, z);
                }
            }
        }
        int[] now = new int[sizeX * sizeY * sizeZ];
        for (int i = 0; i < now.length; i++) {
            now[i] = world.state(x0 + i % sizeX, y0 + i / sizeX / sizeZ, z0 + i / sizeX % sizeZ);
        }
        seen.put(tick, now);
        world.log(x0, z0, "tick " + tick);
    }

    /** Its hand did something else in this tick. */
    boolean busy() {
        return false;
    }

    /** The cell of the region that it clicks next, if it does. */
    int[] aims() {
        return new int[] {x0 + random.nextInt(sizeX), y0 + random.nextInt(sizeY), z0 + random.nextInt(sizeZ)};
    }

    final boolean inRegion(int x, int y, int z) {
        return x >= x0 && x < x0 + sizeX && y >= y0 && y < y0 + sizeY && z >= z0 && z < z0 + sizeZ;
    }

    /** The client can click it from where it stands. */
    boolean reaches(int x, int y, int z) {
        return true;
    }

    /** The client's own player is in the way of the block. */
    boolean inTheWay(int x, int y, int z, int state) {
        return false;
    }

    private boolean stands(int x, int z) {
        for (int i = 0; i < columns.length; i += 2) {
            if (columns[i] == x && columns[i + 1] == z) {
                return true;
            }
        }
        return false;
    }

    /** {@code startDestroyBlock}. */
    private void dig(Connection out, int x, int y, int z) throws IOException {
        hold(out, 0);
        int number = world.predict();
        if (creative || speed(world.state(x, y, z)) >= 1.0F) {
            destroy(x, y, z);
        } else {
            digging = new int[] {x, y, z};
            progress = 0.0F;
        }
        world.predicted();
        action(out, DIG_START, x, y, z, number);
        swing(out);
    }

    /** {@code continueDestroyBlock}, in the ticks after the first. */
    private void keepDigging(Connection out) throws IOException {
        if (!reaches(digging[0], digging[1], digging[2])) {
            action(out, DIG_ABORT, digging[0], digging[1], digging[2], 0);
            digging = null;
            return;
        }
        int state = world.state(digging[0], digging[1], digging[2]);
        if (world.open(state)) {
            digging = null;
            return;
        }
        progress += speed(state);
        if (progress >= 1.0F) {
            int number = world.predict();
            destroy(digging[0], digging[1], digging[2]);
            world.predicted();
            action(out, DIG_STOP, digging[0], digging[1], digging[2], number);
            digging = null;
        }
        swing(out);
    }

    private void destroy(int x, int y, int z) {
        world.set(x, y, z, world.left(world.state(x, y, z)));
        delay = DIG_DELAY;
        digs++;
    }

    /** {@code getDestroyProgress} with a diamond pickaxe: the hardness, and what is not its to dig. */
    private float speed(int state) {
        String name = world.name(state);
        float hardness = name.startsWith("slime") ? 0.0F : name.equals("stone") ? 1.5F : name.equals("white_carpet") ? 0.1F
                : name.startsWith("oak_fence") ? 2.0F : name.startsWith("grass") ? 0.6F : 0.5F;
        return hardness == 0.0F ? 1.0F
                : (name.equals("stone") ? 8.0F : 1.0F) * speed * (underWater() ? 0.2F : 1.0F) / (grounded() ? 1.0F : 5.0F)
                        / hardness / 30.0F;
    }

    /** The eyes of the client's own player were in water at the start of its last tick ({@code isEyeInFluid}). */
    boolean underWater() {
        return false;
    }

    /** The client's own player stood on the ground after its last move. */
    boolean grounded() {
        return true;
    }

    /** {@code useItemOn} against a block beside the cell, if there is one: the middle of its face. */
    private void place(Connection out, int x, int y, int z) throws IOException {
        int first = random.nextInt(FACES.length);
        for (int i = 0; i < FACES.length; i++) {
            int face = (first + i) % FACES.length;
            int[] d = FACES[face];
            int against = world.state(x - d[0], y - d[1], z - d[2]);
            // Its own or the other's column is behind the player.
            if (world.open(against) || stands(x - d[0], z - d[2]) && d[1] == 0) {
                continue;
            }
            int item = random.nextInt(ITEMS.length);
            if (inTheWay(x, y, z, world.placed(x, y, z, world.id(PLACED[item])))) {
                continue;
            }
            hold(out, 1 + item);
            int number = world.predict();
            if (!ITEMS[item].equals("white_carpet") || world.state(x, y - 1, z) != 0) {
                world.set(x, y, z, world.placed(x, y, z, world.id(PLACED[item])));
            }
            world.predicted();
            out.send(C_USE_ITEM_ON, new Buf().writeVarInt(0).writePosition14(x - d[0], y - d[1], z - d[2])
                    .writeVarInt(face).writeFloat(0.5F + 0.5F * d[0]).writeFloat(0.5F + 0.5F * d[1])
                    .writeFloat(0.5F + 0.5F * d[2]).writeBoolean(false).writeBoolean(false).writeVarInt(number));
            swing(out);
            places++;
            return;
        }
    }

    private void hold(Connection out, int wanted) throws IOException {
        if (slot != wanted) {
            slot = wanted;
            out.send(C_SET_CARRIED_ITEM, new Buf().writeShort(wanted));
        }
    }

    private static void swing(Connection out) throws IOException {
        out.send(C_SWING, new Buf().writeVarInt(0));
    }

    private static void action(Connection out, int action, int x, int y, int z, int number) throws IOException {
        out.send(C_PLAYER_ACTION, new Buf().writeVarInt(action).writePosition14(x, y, z).writeByte(1)
                .writeVarInt(number));
    }
}
