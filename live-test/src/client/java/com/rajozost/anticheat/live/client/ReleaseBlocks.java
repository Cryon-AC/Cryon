package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.movement.BlockTable;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What every block is to one release's client, in a file, so that two releases can be compared: ViaVersion shows a
 * player of another release the server's blocks, and the plugin takes it that they are to that client what they are to
 * the server, but for those that {@code ServerBlockReader} names as changed by a release.
 */
final class ReleaseBlocks {

    static final String FILE = "blocks.tsv";
    /** Which blocks are fences and walls is a tag: a client has the server's. */
    private static final int TAGGED = BlockTable.TALL;
    /** States that no world has: an upper half before the plant has one, a wall without a post or a side. */
    private static final List<String> NOWHERE = List.of("{minecraft:pitcher_crop}", "{minecraft:resin_brick_wall}");

    private ReleaseBlocks() {
    }

    /** A line each: the state's name, what it is, and where a release changed that, its protocol and what it is without. */
    static void write(RealClient client, Path file) throws ReflectiveOperationException, IOException {
        SharedBlocks blocks = client.blocks;
        String[] otherwise = new String[blocks.states.length];
        for (Object changed : blocks.changed) {
            otherwise[(Integer) field(changed, "id")] = "\t" + field(changed, "release") + "\t"
                    + physics(blocks.table(), (Short) field(changed, "otherwise"));
        }
        Object registry = client.reach.constant("world.level.block.Block", "BLOCK_STATE_REGISTRY");
        Method byId = client.reach.method(registry.getClass(), "byId", 1);
        List<String> lines = new ArrayList<>();
        lines.add(String.valueOf(blocks.protocol()));
        for (int id = 0; id < blocks.states.length; id++) {
            lines.add(byId.invoke(registry, id) + "\t" + physics(blocks.table(), blocks.states[id])
                    + (otherwise[id] == null ? "" : otherwise[id]));
        }
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    private static Object field(Object of, String name) throws ReflectiveOperationException {
        Field field = of.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(of);
    }

    private static String physics(BlockTable table, int state) {
        return !BlockTable.holds(state) ? "state " + state : String.join(" ", Arrays.toString(table.boxes(state)),
                Arrays.toString(table.outline(state)), "" + table.friction(state), "" + table.speed(state),
                "" + table.jump(state), "" + table.fluid(state), Integer.toHexString(table.traits(state) & ~TAGGED));
    }

    /**
     * The blocks that both have and that are not to the one's client what the plugin says on the other's server, either
     * way: per block an example.
     */
    static Map<String, String> different(Path one, Path other) throws IOException {
        Map<String, String> wrong = new LinkedHashMap<>();
        List<String> ones = Files.readAllLines(one, StandardCharsets.UTF_8);
        List<String> others = Files.readAllLines(other, StandardCharsets.UTF_8);
        compare(ones, others, wrong);
        compare(others, ones, wrong);
        return wrong;
    }

    private static void compare(List<String> client, List<String> server, Map<String, String> wrong) {
        int clients = Integer.parseInt(client.get(0));
        int servers = Integer.parseInt(server.get(0));
        Map<String, String[]> there = new HashMap<>();
        for (String line : server.subList(1, server.size())) {
            String[] state = line.split("\t");
            there.put(state[0], state);
        }
        for (String line : client.subList(1, client.size())) {
            String[] own = line.split("\t");
            String[] served = there.get(own[0]);
            String block = own[0].substring(5, own[0].indexOf('}') + 1);
            if (served == null || NOWHERE.contains(block)) {
                continue;
            }
            // As ClientView has it.
            boolean across = served.length > 2 && clients >= Integer.parseInt(served[2]) != servers >= Integer.parseInt(served[2]);
            if (!own[1].equals(served[across ? 3 : 1])) {
                wrong.putIfAbsent(block, "to protocol " + clients + " " + own[0] + " is " + own[1] + ", on a server of "
                        + servers + " Cryon says " + served[across ? 3 : 1]);
            }
        }
    }
}
