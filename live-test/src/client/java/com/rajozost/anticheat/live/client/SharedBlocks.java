package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;

import com.rajozost.anticheat.core.version.Protocols;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * One world for both: the client asks for the {@code BlockState} at a position, the movement engine for the state of
 * its {@link BlockTable}, which the plugin's own reader made from this client's registry. Air wherever nothing was put.
 */
final class SharedBlocks implements BlockStates {

    private static final String READER = "com.rajozost.anticheat.spigot.engine.modern.ServerBlockReader";
    /** {@code ServerBlockReader} asks for the client's classes by name, and a server's older names through the other. */
    static final String[] LOADED_WITH_THE_CLIENT = {READER, READER + "$Changed",
            "com.rajozost.anticheat.spigot.engine.modern.ServerNames",
            "com.rajozost.anticheat.spigot.engine.modern.ReleaseChanges"};

    private final Reach reach;
    private final BlockTable table;
    /** The table's state per state id of the registry. */
    final short[] states;
    /** {@code ServerBlockReader.Changed}: the blocks whose physics a release changed. */
    final List<Object> changed = new ArrayList<>();
    private final int protocol;
    private final Map<Long, Block> blocks = new HashMap<>();
    private final Map<String, Block> byText = new HashMap<>();
    /** Where the geysers of 26.2+ erupt, in the order they came into the world: the order they push in. */
    final Map<Long, int[]> geysers = new LinkedHashMap<>();
    private final Object registry;
    private final Block air;
    private final Method getFluid;
    private final Constructor<?> position;
    private final Method getX;
    private final Method getY;
    private final Method getZ;

    private record Block(Object state, Object fluid, int ours) {
    }

    SharedBlocks(Reach reach, ClassLoader loader, int protocol) throws ReflectiveOperationException {
        this.reach = reach;
        this.protocol = protocol;
        BlockTable.Builder builder = new BlockTable.Builder();
        states = (short[]) reach.callStatic(Class.forName(READER, true, loader), "read", builder, changed);
        table = builder.build();
        registry = reach.constant("core.registries.BuiltInRegistries", "BLOCK");
        getFluid = reach.method(reach.type("world.level.block.state.BlockBehaviour$BlockStateBase"), "getFluidState", 0);
        position = reach.type("core.BlockPos").getConstructor(int.class, int.class, int.class);
        getX = reach.method(position.getDeclaringClass(), "getX", 0);
        getY = reach.method(position.getDeclaringClass(), "getY", 0);
        getZ = reach.method(position.getDeclaringClass(), "getZ", 0);
        air = parse("air");
    }

    void clear() {
        blocks.clear();
        geysers.clear();
    }

    /** Puts {@code oak_stairs[facing=east,half=top]} there; properties not named keep the block's default. */
    void put(int x, int y, int z, String text) throws ReflectiveOperationException {
        Block block = byText.get(text);
        if (block == null) {
            block = parse(text);
            byText.put(text, block);
        }
        blocks.put(key(x, y, z), block);
        if (text.startsWith("potent_sulfur[") && (text.contains("=erupting") || text.contains("=continuous"))) {
            geysers.put(key(x, y, z), new int[] {x, y, z});
        } else {
            geysers.remove(key(x, y, z));
        }
    }

    private Object find(String name) throws ReflectiveOperationException {
        for (Object block : (Iterable<?>) registry) {
            if (reach.call(registry, "getKey", block).toString().equals("minecraft:" + name)) {
                return block;
            }
        }
        if (name.equals("chain")) {
            return find("iron_chain"); // 1.21.9
        }
        if (protocol < Protocols.V1_20) {
            return find("air"); // one of the scenes' blocks came later
        }
        throw new IllegalArgumentException("no block " + name);
    }

    private Block parse(String text) throws ReflectiveOperationException {
        int open = text.indexOf('[');
        Object block = find(open < 0 ? text : text.substring(0, open));
        Object state = reach.call(block, "defaultBlockState");
        Object properties = reach.call(block, "getStateDefinition");
        boolean later = open >= 0 && reach.call(state, "isAir").equals(true);
        for (String pair : open < 0 || later ? new String[0] : text.substring(open + 1, text.length() - 1).split(",")) {
            int equals = pair.indexOf('=');
            Object property = reach.call(properties, "getProperty", pair.substring(0, equals));
            if (property == null && protocol < Protocols.V1_16_2) {
                continue; // a chain only hangs
            }
            String word = pair.substring(equals + 1);
            Optional<?> value = (Optional<?>) reach.call(property, "getValue", word);
            if (value.isEmpty() && protocol < Protocols.V1_16) {
                value = Optional.of(!word.equals("none")); // a wall's side is low or not there
            }
            state = reach.call(state, "setValue", property, value.orElseThrow());
        }
        int id = (Integer) reach.callStatic(reach.type("world.level.block.Block"), "getId", state);
        return new Block(state, reach.call(state, "getFluidState"), states[id]);
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | (long) y & 0xFFF;
    }

    private Block at(int x, int y, int z) {
        return blocks.getOrDefault(key(x, y, z), air);
    }

    private Block at(Object position) throws ReflectiveOperationException {
        return at((Integer) getX.invoke(position), (Integer) getY.invoke(position), (Integer) getZ.invoke(position));
    }

    /** The client's {@code BlockState} at its {@code BlockPos}. */
    Object state(Object position) throws ReflectiveOperationException {
        return at(position).state;
    }

    Object fluid(Object position) throws ReflectiveOperationException {
        return at(position).fluid;
    }

    /** 26.4+ {@code BlockScanUtils.sectionBasedScan}, its arguments: whether the visitor stops at a block. */
    boolean scan(Object[] scan) throws ReflectiveOperationException {
        @SuppressWarnings("unchecked")
        Predicate<Object> filter = (Predicate<Object>) scan[7];
        for (int x = (Integer) scan[1]; x <= (Integer) scan[4]; x++) {
            for (int z = (Integer) scan[3]; z <= (Integer) scan[6]; z++) {
                for (int y = (Integer) scan[2]; y <= (Integer) scan[5]; y++) {
                    Object state = at(x, y, z).state;
                    if (filter.test(state) && (Boolean) reach.call(
                            reach.call(scan[8], "apply", position.newInstance(x, y, z), state), "shouldAbort")) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    @Override
    public int state(int x, int y, int z) {
        return at(x, y, z).ours;
    }

    @Override
    public int protocol() {
        return protocol;
    }

    @Override
    public BlockTable table() {
        return table;
    }

    /** The blocks around a place, for a failure's message. */
    String around(double x, double y, double z) {
        StringBuilder text = new StringBuilder();
        for (int i = (int) Math.floor(x - 1.3D); i <= Math.floor(x + 1.3D); i++) {
            for (int j = (int) Math.floor(y - 1.0D); j <= Math.floor(y + 2.0D); j++) {
                for (int k = (int) Math.floor(z - 1.3D); k <= Math.floor(z + 1.3D); k++) {
                    Block b = at(i, j, k);
                    if (b != air) {
                        text.append(i).append(',').append(j).append(',').append(k).append('=')
                                .append(b.state.toString().replace("Block{minecraft:", "").replace("}", "")).append(' ');
                    }
                }
            }
        }
        return text.toString();
    }
}
