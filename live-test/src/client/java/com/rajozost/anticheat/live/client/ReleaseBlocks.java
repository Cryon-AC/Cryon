package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.ToolBlocks;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * What every block is to one release's client, in a file, so that two releases can be compared: ViaVersion shows a
 * player of another release the server's blocks, and the plugin takes it that they are to that client what they are to
 * the server, but for those that {@code ServerBlockReader} names as changed by a release.
 */
final class ReleaseBlocks {

    static final String FILE = "blocks.tsv";
    /** Which blocks are fences and walls is a tag: a client has the server's. */
    private static final int TAGGED = BlockTable.TALL;
    /**
     * States that no world has: an upper half before the plant has one, a wall without a post or a side, what 1.21.3
     * had in an experiment alone.
     */
    private static final List<String> NOWHERE = List.of("{minecraft:pitcher_crop}", "{minecraft:resin_brick_wall}",
            "{minecraft:pale_hanging_moss}",
            "Block{minecraft:vine}[east=false,north=false,south=false,up=false,west=false]");

    /** The tag or the blocks of a tool's rule. */
    private static final Pattern NAME = Pattern.compile("(?:block / |Block\\{)minecraft:([a-z_/]+)");
    private static final Pattern HARDNESS = Pattern.compile("hardness [0-9.]+");
    private static final String TOOL = "Tool ";
    private static final String NEEDS_TOOL = " with its tool";
    /** Up to 1.21.4 bamboo itself broke at once for a sword; up to 26.1 the shears named what they cut. */
    private static final String[][] SAME = {{", Optional[3.4028235E38] Optional.empty sword_instantly_mines", ""},
            {"shears_extreme_breaking_speed", "leaves"}, {"shears_major_breaking_speed", "wool"},
            {"shears_minor_breaking_speed", "vine vine glow_lichen glow_lichen"}};
    /** Up to 1.19.4 their material gave way to other blocks, though no click did that to them. */
    private static final Pattern FLOWERS = Pattern.compile(".*minecraft:(sunflower|lilac|rose_bush|peony)}.*");
    /** Up to 1.15 kelp had classes of its own, which {@code ServerBlockReader} does not ask for. */
    private static final Pattern KELP = Pattern.compile(".*minecraft:kelp(_plant)?}.*");
    /** New names of blocks that were there before, and the old ones. */
    private static final Map<String, String> RENAMED = Map.of("dirt_path", "grass_path", "short_grass", "grass",
            "iron_chain", "chain");

    private ReleaseBlocks() {
    }

    /**
     * A line each: the state's name, what it is, how it breaks, and where a release changed what it is, its protocol
     * and what it is without. Then the tools.
     */
    static void write(RealClient client, Path file) throws ReflectiveOperationException, IOException {
        SharedBlocks blocks = client.blocks;
        String[] otherwise = new String[blocks.states.length];
        for (Object changed : blocks.changed) {
            int id = (Integer) field(changed, "id");
            otherwise[id] = (otherwise[id] == null ? "" : otherwise[id]) + "\t" + field(changed, "release") + "\t"
                    + physics(blocks.table(), (Short) field(changed, "otherwise"), 0);
        }
        Object registry = client.reach.constant("world.level.block.Block", "BLOCK_STATE_REGISTRY");
        Method byId = client.reach.method(registry.getClass(), "byId", 1);
        List<String> lines = new ArrayList<>();
        lines.add(String.valueOf(blocks.protocol()));
        for (int id = 0; id < blocks.states.length; id++) {
            Object state = byId.invoke(registry, id);
            int stays = FLOWERS.matcher(state.toString()).matches() ? BlockTable.REPLACEABLE
                    : KELP.matcher(state.toString()).matches() ? BlockTable.JOINS : 0;
            lines.add(state + "\t" + physics(blocks.table(), blocks.states[id], stays) + "\t" + digs(client.reach, state)
                    + (otherwise[id] == null ? "" : otherwise[id]));
        }
        tools(client.reach, lines);
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    /** How long it takes to break: {@code ServerDigs} tells the server's. */
    private static String digs(Reach reach, Object state) throws ReflectiveOperationException {
        float hardness = (Float) reach.call(state, "getDestroySpeed", null, null);
        return "hardness " + hardness
                + (hardness >= 0.0F && (Boolean) reach.call(state, "requiresCorrectToolForDrops") ? NEEDS_TOOL : "");
    }

    /** The items that dig faster than a hand, and what: the server tells a client only what a plugin changed of it. */
    private static void tools(Reach reach, List<String> lines) throws ReflectiveOperationException {
        if (!reach.has("core.component.DataComponents")) {
            return; // before 1.20.5 in the code of each item
        }
        Object tool = reach.constant("core.component.DataComponents", "TOOL");
        if (reach.has("core.component.DataComponentInitializers")) { // 26.1+: made once the data packs are read
            Class<?> vanilla = reach.type("data.registries.VanillaRegistries");
            Object packs = reach.callStatic(vanilla, reach.method(vanilla, "createLookup", 0) != null ? "createLookup"
                    : "createWorldLookup"); // 26.3+
            Object made = reach.call(reach.constant("core.registries.BuiltInRegistries", "DATA_COMPONENT_INITIALIZERS"),
                    "build", packs);
            for (Object of : (Iterable<?>) made) {
                reach.call(of, "apply");
            }
        }
        for (Object item : (Iterable<?>) reach.constant("core.registries.BuiltInRegistries", "ITEM")) {
            Object has = reach.call(reach.call(item, "components"), "get", tool);
            if (has == null) {
                continue;
            }
            StringBuilder rules = new StringBuilder().append(reach.call(has, "defaultMiningSpeed"));
            for (Object rule : (Iterable<?>) reach.call(has, "rules")) {
                rules.append(", ").append(reach.call(rule, "speed")).append(' ')
                        .append(reach.call(rule, "correctForDrops"));
                Matcher blocks = NAME.matcher(String.valueOf(reach.call(rule, "blocks")));
                while (blocks.find()) {
                    rules.append(' ').append(blocks.group(1));
                }
            }
            String said = rules.toString();
            for (String[] same : SAME) {
                said = said.replace(same[0], same[1]);
            }
            // 1.20.5's have no namespace.
            lines.add(TOOL + item.toString().replace("minecraft:", "") + "\t" + said);
        }
    }

    private static Object field(Object of, String name) throws ReflectiveOperationException {
        Field field = of.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(of);
    }

    private static String physics(BlockTable table, int state, int stays) {
        return !BlockTable.holds(state) ? "state " + state : String.join(" ", shape(table.boxes(state)),
                shape(table.outline(state)), "" + table.friction(state), "" + table.speed(state),
                "" + table.jump(state), "" + table.fluid(state),
                Integer.toHexString(table.traits(state) & ~TAGGED & ~stays));
    }

    /** What the boxes fill, however a release cuts it into boxes: where that changes on each axis, and which cells. */
    private static String shape(double[] boxes) {
        double[][] cuts = new double[3][];
        for (int axis = 0; axis < 3; axis++) {
            int on = axis;
            cuts[axis] = IntStream.range(0, boxes.length).filter(i -> i % 3 == on).mapToDouble(i -> boxes[i]).sorted()
                    .distinct().toArray();
        }
        for (int axis = 0; axis < 3; axis++) {
            for (int i = cuts[axis].length - 2; i > 0; i--) {
                if (slice(boxes, cuts, axis, i - 1).equals(slice(boxes, cuts, axis, i))) {
                    int cut = i;
                    double[] all = cuts[axis];
                    cuts[axis] = IntStream.range(0, all.length).filter(k -> k != cut).mapToDouble(k -> all[k]).toArray();
                }
            }
        }
        StringBuilder cells = new StringBuilder(Arrays.deepToString(cuts));
        for (int i = 0; i < cuts[0].length - 1; i++) {
            cells.append(' ').append(slice(boxes, cuts, 0, i));
        }
        return cells.toString();
    }

    /** Which cells the boxes fill between two cuts that follow each other on an axis. */
    private static String slice(double[] boxes, double[][] cuts, int axis, int i) {
        StringBuilder cells = new StringBuilder();
        double[] at = new double[3];
        at[axis] = (cuts[axis][i] + cuts[axis][i + 1]) / 2.0D;
        int one = (axis + 1) % 3;
        int two = (axis + 2) % 3;
        for (int j = 0; j < cuts[one].length - 1; j++) {
            at[one] = (cuts[one][j] + cuts[one][j + 1]) / 2.0D;
            for (int k = 0; k < cuts[two].length - 1; k++) {
                at[two] = (cuts[two][k] + cuts[two][k + 1]) / 2.0D;
                boolean filled = false;
                for (int b = 0; b < boxes.length; b += 6) {
                    filled |= at[0] > boxes[b] && at[0] < boxes[b + 3] && at[1] > boxes[b + 1] && at[1] < boxes[b + 4]
                            && at[2] > boxes[b + 2] && at[2] < boxes[b + 5];
                }
                cells.append(filled ? '#' : '.');
            }
        }
        return cells.toString();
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
        newer(ones, others, wrong);
        return wrong;
    }

    /** What the later release has more must be what the plugin says that it brought (blocks-since.txt). */
    private static void newer(List<String> older, List<String> newer, Map<String, String> wrong) {
        Set<String> had = names(older);
        Set<String> brought = names(newer);
        brought.removeAll(had);
        Set<String> told = since(Integer.parseInt(older.get(0)));
        for (String name : brought) {
            boolean tool = name.startsWith(TOOL);
            if (!told.contains(tool ? name.substring(TOOL.length()) : name) && !RENAMED.containsKey(name)
                    && (!tool || had.stream().anyMatch(n -> n.startsWith(TOOL)))) {
                wrong.putIfAbsent(name, "is new in protocol " + newer.get(0) + ", and blocks-since.txt has it not");
            }
        }
        told.removeAll(since(Integer.parseInt(newer.get(0))));
        told.retainAll(had);
        told.forEach(name -> wrong.putIfAbsent(name, "is in protocol " + older.get(0) + ", not new after it"));
    }

    /** The blocks by name, and the tools behind {@link #TOOL}. */
    private static Set<String> names(List<String> lines) {
        Set<String> names = new HashSet<>();
        for (String line : lines.subList(1, lines.size())) {
            names.add(line.startsWith(TOOL) ? line.substring(0, line.indexOf('\t'))
                    : line.substring(line.indexOf(':') + 1, line.indexOf('}')));
        }
        return names;
    }

    @SuppressWarnings("unchecked")
    private static Set<String> since(int client) {
        try {
            Method since = Class.forName("com.rajozost.anticheat.spigot.engine.modern.NewerBlocks")
                    .getDeclaredMethod("since", int.class);
            since.setAccessible(true);
            return (Set<String>) since.invoke(null, client);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void compare(List<String> client, List<String> server, Map<String, String> wrong) {
        int clients = Integer.parseInt(client.get(0));
        int servers = Integer.parseInt(server.get(0));
        if (servers < Protocols.V1_20_5) {
            return; // no server Cryon runs on
        }
        Map<String, String[]> there = new HashMap<>();
        for (String line : server.subList(1, server.size())) {
            String[] state = line.split("\t");
            there.put(state[0], state);
            RENAMED.forEach((name, before) -> {
                if (state[0].startsWith("Block{minecraft:" + name + "}")) {
                    there.put(state[0].replace(name, before), state);
                }
            });
        }
        for (String line : client.subList(1, client.size())) {
            String[] own = line.split("\t");
            // Before 1.19 leaves held no water, and ViaBackwards shows those that do as dry ones.
            String[] served = there.get(clients < Protocols.V1_19 && own[0].contains("_leaves}")
                    ? own[0].replace("]", ",waterlogged=true]") : own[0]);
            String block = own[0].startsWith(TOOL) ? own[0] : own[0].substring(5, own[0].indexOf('}') + 1);
            if (served == null || NOWHERE.contains(block) || NOWHERE.contains(own[0])) {
                continue;
            }
            // As ClientView has it, and ServerDigs.
            String shown = served[1];
            for (int i = 3; i < served.length; i += 2) {
                int release = Integer.parseInt(served[i]);
                shown = clients >= release != servers >= release ? served[i + 1] : shown;
            }
            // Bamboo stands off the middle, up to 1.16.5 without saying so.
            boolean unsure = !block.startsWith(TOOL) && unsure(served[1]);
            String is = (unsure ? own[1] : shown)
                    + (own.length < 3 ? "" : " " + digs(served[2], block, clients));
            String has = own[1] + (own.length < 3 ? "" : " " + own[2]);
            if (!has.equals(is)) {
                wrong.putIfAbsent(block, "to protocol " + clients + " " + own[0] + " is " + has + ", on a server of "
                        + servers + " Cryon says " + is);
            }
        }
    }

    /** Nothing is judged by what it is. */
    private static boolean unsure(String physics) {
        return (Integer.parseInt(physics.substring(physics.lastIndexOf(' ') + 1), 16) & BlockTable.UNSURE) != 0;
    }

    private static String digs(String served, String block, int client) {
        String name = block.substring(block.indexOf(':') + 1, block.length() - 1);
        if (client < ToolBlocks.hardSince(name)) {
            return HARDNESS.matcher(served).replaceFirst("hardness " + ToolBlocks.hardnessBefore(name));
        }
        int since = ToolBlocks.freeSince(name);
        return since == 0 ? served : served.replace(NEEDS_TOOL, "") + (client < since ? NEEDS_TOOL : "");
    }
}
