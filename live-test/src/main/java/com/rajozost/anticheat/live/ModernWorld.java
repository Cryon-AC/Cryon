package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.Vec3;
import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The blocks as a 1.21.11 client shows them: the server's packets, its own changes before the server has answered
 * them ({@code BlockStatePredictionHandler}), and what both do to the fences beside ({@code Level.setBlock},
 * {@code Block.updateOrDestroy}). By the server's block state ids, whose names {@link States} has. Client thread.
 */
public final class ModernWorld {

    private static final int S_BLOCK_CHANGED_ACK = 0x04;
    private static final int S_BLOCK_UPDATE = 0x08;
    private static final int S_FORGET_LEVEL_CHUNK = 0x25;
    private static final int S_LEVEL_CHUNK_WITH_LIGHT = 0x2C;
    private static final int S_LOGIN = 0x30;
    private static final int S_RESPAWN = 0x50;
    private static final int S_SECTION_BLOCKS_UPDATE = 0x52;

    private static final int MIN_SECTION = -4;
    private static final int SECTIONS = 24;
    /** {@code Strategy.createForBlockStates}: palettes up to 8 bits, 15 for the state itself. */
    private static final int PALETTE_BITS = 8;
    private static final int BIOME_PALETTE_BITS = 3;

    /** x, z of the horizontal directions, and the fence's property for each; opposite ones are neighbours in the list. */
    private static final int[][] SIDES = {{0, -1}, {0, 1}, {-1, 0}, {1, 0}};
    private static final String[] SIDE_NAMES = {"north", "south", "west", "east"};

    /** The server's block states: their names by id, as {@code BlockState.toString} has them, and back. */
    public static final class States {
        /** What fences join to, of the blocks these tests use. */
        private static final Set<String> FULL = new HashSet<>(Arrays.asList("stone", "slime_block", "sand", "dirt",
                "bedrock", "grass_block"));
        private static final String SOURCE = "water[level=0]";
        private final String[] names;
        private final int[] table;
        private final double[][] boxes;
        private final double[][] outlines;
        private final double[][] inner;
        private final Map<String, Integer> ids = new HashMap<>();
        private final BlockTable cryon;

        /** Lines of id, the state in Cryon's table, the name, the collision boxes, the outline and the inside, by id. */
        public States(Path file) throws IOException {
            String[] lines = new String(Files.readAllBytes(file), StandardCharsets.UTF_8).split("\n");
            names = new String[lines.length];
            table = new int[lines.length];
            boxes = new double[lines.length][];
            outlines = new double[lines.length][];
            inner = new double[lines.length][];
            for (int i = 0; i < lines.length; i++) {
                String[] parts = lines[i].split("\t", -1);
                table[i] = Integer.parseInt(parts[1]);
                names[i] = parts[2].replace("Block{minecraft:", "").replace("}", "");
                ids.put(names[i], i);
                boxes[i] = numbers(parts[3]);
                outlines[i] = numbers(parts[4]);
                inner[i] = numbers(parts[5]);
            }
            cryon = cryon(file.resolveSibling(file.getFileName() + ".table"));
        }

        private static BlockTable cryon(Path file) throws IOException {
            BlockTable.Builder table = new BlockTable.Builder();
            int state = BlockTable.FIRST;
            for (String line : new String(Files.readAllBytes(file), StandardCharsets.UTF_8).split("\n")) {
                String[] parts = line.split("\t", -1);
                int added = table.add(numbers(parts[0]), numbers(parts[1]), Float.parseFloat(parts[2]),
                        Float.parseFloat(parts[3]), Float.parseFloat(parts[4]), Integer.parseInt(parts[5]),
                        Integer.parseInt(parts[6]));
                if (added != state++) {
                    throw new IOException("state " + (state - 1) + " of the table became " + added);
                }
            }
            return table.build();
        }

        /** The table on the server. */
        BlockTable table() {
            return cryon;
        }

        private static double[] numbers(String line) {
            return line.isEmpty() ? new double[0]
                    : Arrays.stream(line.trim().split(" ")).mapToDouble(Double::parseDouble).toArray();
        }

        public String name(int id) {
            return names[id];
        }

        /** What Cryon's block table has for it. */
        public int table(int id) {
            return table[id];
        }

        /** The server's collision boxes of it in the cell, six numbers each. */
        double[] boxes(int id) {
            return boxes[id];
        }

        int id(String name) {
            Integer id = ids.get(name);
            if (id == null) {
                throw new IllegalArgumentException("no block state " + name);
            }
            return id;
        }

        /** Air or water: what a click goes through and a placed block takes the place of. */
        boolean open(int id) {
            return id == 0 || names[id].startsWith("water[");
        }

        /** What the client leaves where it breaks the block: {@code getFluidState().createLegacyBlock()}. */
        int left(int id) {
            return names[id].contains("waterlogged=true") ? id(SOURCE) : 0;
        }

        /** {@code FluidState.getAmount} of its water in ninths of a block, 0 if it has none. */
        int water(int id) {
            String name = names[id];
            if (name.startsWith("water[level=")) {
                int level = Integer.parseInt(name.substring(12, name.length() - 1));
                return level < 8 ? 8 - level : 8;
            }
            return name.contains("waterlogged=true") ? 8 : 0;
        }

        /** The fence in the place of {@code replaced}. */
        int inside(int fence, int replaced) {
            return names[replaced].equals(SOURCE) ? id(names[fence].replace("waterlogged=false", "waterlogged=true")) : fence;
        }

        boolean fence(int id) {
            return names[id].startsWith("oak_fence[");
        }

        /** {@code FenceBlock.connectsTo}. */
        boolean joins(int id) {
            return fence(id) || FULL.contains(names[id]) || names[id].startsWith("grass_block[");
        }

        int joined(int fence, int side, boolean joined) {
            return id(names[fence].replace(SIDE_NAMES[side] + "=" + !joined, SIDE_NAMES[side] + "=" + joined));
        }
    }

    /** The player among the blocks. */
    interface Body {
        /** Its feet: a new array. */
        double[] feet();

        /** The server's answer changed a block back that the player had changed from {@code feet}. */
        void restored(int x, int y, int z, double[] feet);
    }

    /** Each chunk's sections: a state for each block, or one for all of them. */
    private final Map<Long, int[][]> columns = new HashMap<>();
    /** What the server last sent of the cells the client has changed itself: {x, y, z, state, sequence}. */
    private final Map<String, int[]> kept = new HashMap<>();
    /** Where the player stood when it began to keep them. */
    private final Map<String, double[]> stood = new HashMap<>();
    private Body body;
    /** What happened, for whoever reads why the test failed; only near the region ({@link #near}). */
    private final List<String> log = new ArrayList<>();
    private int nearX = Integer.MIN_VALUE;
    private int nearZ;
    private States states;
    private int sequence;
    private boolean predicting;

    /** Before the first click. */
    void states(States states) {
        this.states = states;
    }

    void body(Body body) {
        this.body = body;
    }

    double[] boxes(int x, int y, int z) {
        return states.boxes(state(x, y, z));
    }

    /** As Cryon's movement engine reads it. */
    BlockStates seen() {
        return seen;
    }

    private final BlockStates seen = new BlockStates() {
        @Override
        public int state(int x, int y, int z) {
            return loaded(x, z) ? states.table(ModernWorld.this.state(x, y, z)) : UNKNOWN;
        }

        @Override
        public BlockTable table() {
            return states.table();
        }

        @Override
        public int protocol() {
            return Connection.PROTOCOL_1_21_11;
        }
    };

    double[] boxes(int state) {
        return states.boxes(state);
    }

    /** What the crosshair stops at, as {@link #boxes}. */
    double[] outline(int state) {
        return states.outlines[state];
    }

    /** The part in there that has sides of its own ({@code getInteractionShape}). */
    double[] inner(int state) {
        return states.inner[state];
    }

    String name(int state) {
        return states.name(state);
    }

    boolean open(int state) {
        return states.open(state);
    }

    int left(int state) {
        return states.left(state);
    }

    int id(String name) {
        return states.id(name);
    }

    boolean loaded(int x, int z) {
        return columns.containsKey(column(x >> 4, z >> 4));
    }

    /** The state's id; 0 where the client has no chunk. */
    int state(int x, int y, int z) {
        int[][] c = columns.get(column(x >> 4, z >> 4));
        int s = (y >> 4) - MIN_SECTION;
        return c == null || s < 0 || s >= SECTIONS ? 0
                : c[s].length == 1 ? c[s][0] : c[s][(y & 15) << 8 | (z & 15) << 4 | x & 15];
    }

    /** {@code Entity.updateFluidOnEyes}: eyes at {@code y} are in water. */
    boolean underWater(double x, double y, double z) {
        int bx = floor(x);
        int by = floor(y);
        int bz = floor(z);
        int water = states.water(state(bx, by, bz));
        return water > 0 && by + (states.water(state(bx, by + 1, bz)) > 0 ? 1.0F : water / 9.0F) > y;
    }

    /** {@code startPredicting}: the number for the packet; what is {@link #set} until {@link #predicted} is a prediction. */
    int predict() {
        predicting = true;
        return ++sequence;
    }

    void predicted() {
        predicting = false;
    }

    /** {@code Level.setBlock} as the player's clicks call it (flags 11), and {@code ClientLevel}'s part of it. */
    void set(int x, int y, int z, int state) {
        set(x, y, z, state, true);
    }

    /** {@code joins}: the blocks beside are told of it. What the server sends (flags 19) leaves them as they are. */
    private void set(int x, int y, int z, int state, boolean joins) {
        int[][] c = columns.get(column(x >> 4, z >> 4));
        int old = state(x, y, z);
        if (c == null || old == state) {
            return;
        }
        int s = (y >> 4) - MIN_SECTION;
        if (c[s].length == 1) {
            int[] whole = new int[4096];
            Arrays.fill(whole, c[s][0]);
            c[s] = whole;
        }
        c[s][(y & 15) << 8 | (z & 15) << 4 | x & 15] = state;
        log(x, z, "shows " + x + " " + y + " " + z + " " + (states == null ? "" : states.name(state))
                + (predicting ? " by its own " + sequence : ""));
        for (int i = 0; joins && i < SIDES.length; i++) {
            int bx = x + SIDES[i][0];
            int bz = z + SIDES[i][1];
            int beside = state(bx, y, bz);
            // updateShape: only the side towards the change. A carpet without its floor stays: that is the server's.
            if (states.fence(beside)) {
                set(bx, y, bz, states.joined(beside, i ^ 1, states.joins(state)), true);
            }
        }
        if (predicting) {
            int[] k = kept.get(x + " " + y + " " + z);
            if (k == null) {
                kept.put(x + " " + y + " " + z, new int[] {x, y, z, old, sequence});
                if (body != null) {
                    stood.put(x + " " + y + " " + z, body.feet());
                }
            } else {
                k[4] = sequence;
            }
        }
    }

    /** {@code BlockItem.getPlacementState}. */
    int placed(int x, int y, int z, int state) {
        if (states.fence(state)) {
            state = states.inside(state, state(x, y, z));
        }
        for (int i = 0; states.fence(state) && i < SIDES.length; i++) {
            state = states.joined(state, i, states.joins(state(x + SIDES[i][0], y, z + SIDES[i][1])));
        }
        return state;
    }

    private static final double[] CUBE = {0.0D, 0.0D, 0.0D, 1.0D, 1.0D, 1.0D};

    /** {@code Entity.pick}: how far along the look the first block's outline is, or {@code far} if none is nearer. */
    double clip(double x, double y, double z, Vec3 look, double far) {
        return clip(x, y, z, look, far, false);
    }

    /** {@link #clip}, or with {@code cubes} only over the blocks that fill their cell. */
    double clip(double x, double y, double z, Vec3 look, double far, boolean cubes) {
        double nearest = far;
        Aabb box = new Aabb();
        for (int by = floor(Math.min(y, y + look.y * far)); by <= floor(Math.max(y, y + look.y * far)); by++) {
            for (int bx = floor(Math.min(x, x + look.x * far)); bx <= floor(Math.max(x, x + look.x * far)); bx++) {
                for (int bz = floor(Math.min(z, z + look.z * far)); bz <= floor(Math.max(z, z + look.z * far)); bz++) {
                    double[] b = outline(state(bx, by, bz));
                    if (cubes && !Arrays.equals(b, CUBE)) {
                        continue;
                    }
                    for (int i = 0; i < b.length; i += 6) {
                        box.set(bx + b[i], by + b[i + 1], bz + b[i + 2], bx + b[i + 3], by + b[i + 4], bz + b[i + 5]);
                        nearest = Math.min(nearest, Intersections.rayEntryDistance(x, y, z, look.x, look.y, look.z, box));
                    }
                }
            }
        }
        return nearest;
    }

    private static int floor(double v) {
        return (int) Math.floor(v);
    }

    void near(int x, int z) {
        nearX = x;
        nearZ = z;
    }

    List<String> log() {
        return log;
    }

    void log(int x, int z, String event) {
        if (nearX != Integer.MIN_VALUE && Math.abs(x - nearX) <= 16 && Math.abs(z - nearZ) <= 16) {
            log.add(event);
        }
    }

    /** {@code setServerVerifiedBlockState}. */
    private void sent(int x, int y, int z, int state) {
        int[] k = kept.get(x + " " + y + " " + z);
        log(x, z, "sent " + x + " " + y + " " + z + " " + (states == null ? "" : states.name(state))
                + (k == null ? "" : ", kept for " + k[4]));
        if (k == null) {
            set(x, y, z, state, false);
        } else {
            k[3] = state;
        }
    }

    void packet(int id, Buf in) {
        if (id == S_BLOCK_UPDATE) {
            long p = in.readLong();
            sent((int) (p >> 38), (int) (p << 52 >> 52), (int) (p << 26 >> 38), in.readVarInt());
        } else if (id == S_SECTION_BLOCKS_UPDATE) {
            long p = in.readLong();
            int x = (int) (p >> 42) << 4;
            int y = (int) (p << 44 >> 44) << 4;
            int z = (int) (p << 22 >> 42) << 4;
            for (int n = in.readVarInt(); n > 0; n--) {
                long change = in.readVarLong();
                sent(x + (int) (change >> 8 & 15), y + (int) (change & 15), z + (int) (change >> 4 & 15),
                        (int) (change >>> 12));
            }
        } else if (id == S_BLOCK_CHANGED_ACK) {
            answered(in.readVarInt());
        } else if (id == S_LEVEL_CHUNK_WITH_LIGHT) {
            chunk(in);
        } else if (id == S_FORGET_LEVEL_CHUNK) {
            long p = in.readLong();
            columns.remove(column((int) p, (int) (p >> 32)));
            log((int) p << 4, (int) (p >> 32) << 4, "no chunk " + (int) p + " " + (int) (p >> 32));
        } else if (id == S_LOGIN || id == S_RESPAWN) {
            columns.clear();
            kept.clear();
            stood.clear();
            sequence = 0;
        }
    }

    /** {@code endPredictionsUpTo}. */
    private void answered(int number) {
        log(nearX, nearZ, "answered " + number);
        for (Iterator<int[]> i = kept.values().iterator(); i.hasNext();) {
            int[] k = i.next();
            if (k[4] <= number) {
                i.remove();
                double[] from = stood.remove(k[0] + " " + k[1] + " " + k[2]);
                boolean back = state(k[0], k[1], k[2]) != k[3];
                set(k[0], k[1], k[2], k[3], false);
                // ClientLevel.syncBlockState
                if (back && from != null) {
                    body.restored(k[0], k[1], k[2], from);
                }
            }
        }
    }

    private void chunk(Buf in) {
        int chunkX = in.readInt();
        int chunkZ = in.readInt();
        for (int n = in.readVarInt(); n > 0; n--) {
            in.readVarInt();
            in.skip(8 * in.readVarInt());
        }
        in.readVarInt();
        log(chunkX << 4, chunkZ << 4, "chunk " + chunkX + " " + chunkZ);
        int[][] sections = new int[SECTIONS][];
        for (int s = 0; s < SECTIONS; s++) {
            in.readShort();
            sections[s] = container(in, 4096, PALETTE_BITS);
            container(in, 64, BIOME_PALETTE_BITS);
        }
        columns.put(column(chunkX, chunkZ), sections);
    }

    /** {@code PalettedContainer.read}: the data's length is not sent, it follows from the bits. One if all are alike. */
    private static int[] container(Buf in, int size, int paletteBits) {
        int bits = in.readUnsignedByte();
        if (bits == 0) {
            return new int[] {in.readVarInt()};
        }
        int[] out = new int[size];
        int[] palette = null;
        if (bits <= paletteBits) {
            palette = new int[in.readVarInt()];
            for (int i = 0; i < palette.length; i++) {
                palette[i] = in.readVarInt();
            }
        }
        int perLong = 64 / bits;
        long word = 0L;
        for (int i = 0; i < size; i++) {
            if (i % perLong == 0) {
                word = in.readLong();
            }
            int v = (int) (word >>> i % perLong * bits & (1L << bits) - 1L);
            out[i] = palette == null ? v : palette[v];
        }
        return out;
    }

    private static long column(int chunkX, int chunkZ) {
        return (long) chunkX << 32 | chunkZ & 0xFFFFFFFFL;
    }
}
