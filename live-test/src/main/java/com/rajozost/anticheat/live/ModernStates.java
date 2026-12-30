package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The block states of a 1.21.11 client ({@link ModernServer#states}): their names by id, as {@code BlockState.toString}
 * has them, their boxes, and what each is in Cryon's table on the server.
 */
public final class ModernStates {

    /** What {@link #joined} means, by the number of the side: opposite ones are neighbours. */
    private static final String[] SIDE_NAMES = {"north", "south", "west", "east"};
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

    /**
     * {@code own}: from a 1.21.11 server, lines of id, the state in Cryon's table there, the name, the collision boxes,
     * the outline and the inside, by id; that table is in {@code <own>.table}. {@code server}: the same from the server
     * the client plays on, whose blocks have other ids; a state is what has the same boxes and traits in its table. For
     * a client before 1.20 {@code own} is from a 1.20.1 server ({@link EarlierBlocks}).
     */
    ModernStates(Path own, Path server) throws IOException {
        String[] lines = EarlierBlocks.of(Connection.BOTS, lines(own));
        names = new String[lines.length];
        table = new int[lines.length];
        boxes = new double[lines.length][];
        outlines = new double[lines.length][];
        inner = new double[lines.length][];
        List<String> here = Arrays.asList(lines(table(own)));
        List<String> there = Arrays.asList(lines(table(server)));
        for (int i = 0; i < lines.length; i++) {
            String[] parts = lines[i].split("\t", -1);
            int state = Integer.parseInt(parts[1]);
            int same = state < BlockTable.FIRST ? -1 : there.indexOf(here.get(state - BlockTable.FIRST));
            table[i] = state < BlockTable.FIRST ? state : same < 0 ? BlockStates.UNKNOWN : BlockTable.FIRST + same;
            names[i] = parts[2].replace("Block{minecraft:", "").replace("}", "");
            ids.put(names[i], i);
            boxes[i] = numbers(parts[3]);
            outlines[i] = numbers(parts[4]);
            inner[i] = numbers(parts[5]);
        }
        cryon = cryon(there);
    }

    private static Path table(Path states) {
        return states.resolveSibling(states.getFileName() + ".table");
    }

    private static String[] lines(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8).split("\n");
    }

    private static BlockTable cryon(List<String> lines) throws IOException {
        BlockTable.Builder table = new BlockTable.Builder();
        int state = BlockTable.FIRST;
        for (String line : lines) {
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

    /** What Cryon's block table on the server has for it, {@code UNKNOWN} if nothing there is like it. */
    public int table(int id) {
        return table[id];
    }

    /** The collision boxes of it in the cell, six numbers each. */
    double[] boxes(int id) {
        return boxes[id];
    }

    /** What the crosshair stops at, as {@link #boxes}. */
    double[] outline(int id) {
        return outlines[id];
    }

    /** The part in there that has sides of its own ({@code getInteractionShape}). */
    double[] inner(int id) {
        return inner[id];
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
