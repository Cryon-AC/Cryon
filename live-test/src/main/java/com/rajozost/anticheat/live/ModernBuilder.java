package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;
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
    private static final int UP = 1;
    private static final int C_PLAYER_ACTION = 0x28;
    private static final int C_SET_CARRIED_ITEM = 0x34;
    private static final int C_SWING = 0x3C;
    private static final int C_USE_ITEM_ON = 0x3F;
    private static final int DIG_START = 0;
    private static final int DIG_ABORT = 1;
    private static final int DIG_STOP = 2;
    /** Ticks from a block that broke to the next dig ({@code destroyDelay}). */
    private static final int DIG_DELAY = 5;
    /** The most ticks between two right clicks of a held button ({@code rightClickDelay}). */
    static final int USE_DELAY = 4;

    final ModernWorld world = new ModernWorld();
    private final boolean creative;
    /** {@code BLOCK_BREAK_SPEED}, as the server was told to set it; 1 for a client that knows nothing of it. */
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
    private volatile int brokenEarly;
    /** Of the pickaxe on stone, a diamond one. */
    private volatile float pickaxe = 8.0F;
    /** Its attribute {@code mining_efficiency}. */
    float efficiency;
    /** The eyes of the client's own player were in water at the start of its last tick ({@code isEyeInFluid}). */
    boolean underWater;
    private int slot;
    private BlockHit digging;
    private float progress;
    private int delay;
    private int placeDelay;

    public ModernBuilder(boolean creative, float speed, long seed) {
        this.creative = creative;
        this.speed = ModernServer.chosen().tellsDigSpeed() ? speed : 1.0F;
        random = new Random(seed);
    }

    /** {@code columns}: x and z of the players that stand in the region; nothing is built there. */
    public void region(ModernStates states, int x, int y, int z, int sizeX, int sizeY, int sizeZ, int... columns) {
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

    /** Whether the server has sent it all of the ground between the two. */
    public boolean sees(int fromX, int fromZ, int toX, int toZ) {
        return world.loaded(fromX, fromZ, toX, toZ);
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

    /** Before the damage was whole ({@link #breaksAt}). */
    final int brokenEarly() {
        return brokenEarly;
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
        if (!world.loaded(x0, z0, x0 + sizeX - 1, z0 + sizeZ - 1)) {
            return;
        }
        placeDelay -= placeDelay > 0 ? 1 : 0;
        if (busy()) {
            if (digging != null) {
                stopDigging(out);
            }
        } else if (digging != null) {
            keepDigging(out);
        } else if (delay > 0) {
            delay--;
        } else {
            click(out);
        }
        int[] now = new int[sizeX * sizeY * sizeZ];
        for (int i = 0; i < now.length; i++) {
            now[i] = world.state(x0 + i % sizeX, y0 + i / sizeX / sizeZ, z0 + i / sizeX % sizeZ);
        }
        seen.put(tick, now);
        world.log(x0, z0, "tick " + tick);
    }

    /** Clicks a cell without looking: a block is dug, in the air one is placed against a block beside it. */
    void click(Connection out) throws IOException {
        int[] cell = aims();
        int x = cell[0];
        int y = cell[1];
        int z = cell[2];
        if (stands(x, z) || !reaches(x, y, z) || random.nextInt(3) == 0) {
            return;
        }
        if (!world.open(world.state(x, y, z))) {
            dig(out, BlockHit.middle(x, y, z, UP));
            return;
        }
        int first = random.nextInt(BlockHit.FACES.length);
        for (int i = 0; i < BlockHit.FACES.length; i++) {
            int face = (first + i) % BlockHit.FACES.length;
            int[] d = BlockHit.FACES[face];
            // Its own or the other's column is behind the player.
            if (!world.open(world.state(x - d[0], y - d[1], z - d[2])) && (!stands(x - d[0], z - d[2]) || d[1] != 0)
                    && place(out, BlockHit.middle(x - d[0], y - d[1], z - d[2], face), x, y, z)) {
                return;
            }
        }
    }

    /** What it digs, still, or another block, or nothing: null. */
    BlockHit stillAt(BlockHit digging) {
        return reaches(digging.x, digging.y, digging.z) ? digging : null;
    }

    /** The damage at which it says that the block is broken. */
    float breaksAt() {
        return 1.0F;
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

    /** {@code startDestroyBlock}. False in a tick in which it takes the pickaxe first. */
    final boolean dig(Connection out, BlockHit at) throws IOException {
        int x = at.x;
        int y = at.y;
        int z = at.z;
        if (slot != 0) {
            hold(out, 0);
            return false;
        }
        int number = world.predict();
        if (creative || speed(world.state(x, y, z)) >= 1.0F) {
            destroy(x, y, z);
        } else {
            digging = at;
            progress = 0.0F;
        }
        world.predicted();
        action(out, DIG_START, at, at.face, number);
        swing(out);
        if (digging != null) {
            keepDigging(out); // Minecraft.handleKeybinds: startAttack, then continueAttack
        }
        return true;
    }

    /** {@code continueDestroyBlock}. */
    private void keepDigging(Connection out) throws IOException {
        BlockHit at = stillAt(digging);
        if (at == null || !at.sameBlock(digging)) {
            stopDigging(out);
            return;
        }
        int state = world.state(at.x, at.y, at.z);
        if (world.open(state)) {
            digging = null;
            return;
        }
        progress += speed(state);
        if (progress >= breaksAt()) {
            int number = world.predict();
            destroy(at.x, at.y, at.z);
            world.predicted();
            action(out, DIG_STOP, at, at.face, number);
            digging = null;
            brokenEarly += progress < 1.0F ? 1 : 0;
        }
        swing(out);
    }

    /** {@code stopDestroyBlock}: always with the block's underside. */
    private void stopDigging(Connection out) throws IOException {
        action(out, DIG_ABORT, digging, 0, 0);
        digging = null;
    }

    private void destroy(int x, int y, int z) {
        world.set(x, y, z, world.left(world.state(x, y, z)));
        delay = DIG_DELAY;
        digs++;
    }

    /** How fast its pickaxe is on stone. */
    public final void pickaxe(float speed) {
        pickaxe = speed;
    }

    /** {@code getDestroyProgress} with the pickaxe: the hardness, and what is not its to dig. */
    private float speed(int state) {
        String name = world.name(state);
        float hardness = hardness(name);
        return hardness == 0.0F ? 1.0F
                : (name.equals("stone") ? pickaxe + efficiency : 1.0F) * speed * (underWater ? 0.2F : 1.0F)
                        / (grounded() ? 1.0F : 5.0F)
                        / hardness / 30.0F;
    }

    /** {@code getDestroySpeed} of what the tests put where it digs. Another block is a mistake of the test. */
    private static float hardness(String state) {
        switch (state.contains("[") ? state.substring(0, state.indexOf('[')) : state) {
            case "slime_block":
            case "honey_block":
                return 0.0F;
            case "white_carpet":
                return 0.1F;
            case "sand":
                return 0.5F;
            case "grass_block":
                return 0.6F;
            case "dragon_head":
                return 1.0F;
            case "stone":
                return 1.5F;
            case "oak_fence":
                return 2.0F;
            default:
                throw new IllegalStateException("how hard " + state + " is");
        }
    }

    /** The client's own player stood on the ground after its last move. */
    boolean grounded() {
        return true;
    }

    /** {@code useItemOn}: one of its blocks into that cell. False if that cannot be, or so soon after the last. */
    final boolean place(Connection out, BlockHit at, int x, int y, int z) throws IOException {
        if (placeDelay > 0) {
            return false;
        }
        int item = random.nextInt(ITEMS.length);
        if (inTheWay(x, y, z, world.placed(x, y, z, world.id(PLACED[item])))) {
            return false;
        }
        hold(out, 1 + item);
        int number = world.predict();
        if (!ITEMS[item].equals("white_carpet") || world.state(x, y - 1, z) != 0) {
            world.set(x, y, z, world.placed(x, y, z, world.id(PLACED[item])));
        }
        world.predicted();
        useOn(out, 0, at, number);
        swing(out);
        places++;
        placeDelay = 1 + random.nextInt(USE_DELAY);
        return true;
    }

    /** {@code useItemOn}. */
    static void useOn(Connection out, int hand, BlockHit at, int number) throws IOException {
        out.send(C_USE_ITEM_ON, at.write(new Buf().writeVarInt(hand)).writeVarInt(number));
    }

    final void hold(Connection out, int wanted) throws IOException {
        if (slot != wanted) {
            slot = wanted;
            out.send(C_SET_CARRIED_ITEM, new Buf().writeShort(wanted));
        }
    }

    static void swing(Connection out) throws IOException {
        out.send(C_SWING, new Buf().writeVarInt(0));
    }

    private static void action(Connection out, int action, BlockHit at, int face, int number) throws IOException {
        out.send(C_PLAYER_ACTION, new Buf().writeVarInt(action).writePosition14(at.x, at.y, at.z).writeByte(face)
                .writeVarInt(number));
    }
}
