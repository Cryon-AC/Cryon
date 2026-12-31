package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.version.Protocols;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.rajozost.anticheat.spigot.engine.modern.ServerNames.constant;
import static com.rajozost.anticheat.spigot.engine.modern.ServerNames.method;
import static com.rajozost.anticheat.spigot.engine.modern.ServerNames.type;

/**
 * Asks a modern server for the shape and the effects of every block state it has, once at startup, so nothing about
 * them is written down here per release. Plain reflection: about 30,000 states, a dozen questions each.
 */
final class ServerBlockReader {

    private static final String BLOCKS = "net.minecraft.world.level.block.";
    private static final String STATE = BLOCKS + "state.BlockBehaviour$BlockStateBase";
    private static final String GETTER = "net.minecraft.world.level.BlockGetter";
    private static final String POSITION = "net.minecraft.core.BlockPos";
    private static final String DRAGON_HEAD = "block.minecraft.dragon_head";
    private static final String HONEY = "block.minecraft.honey_block";
    private static final String GRATE = "copper_grate";
    private static final String CHORUS = "block.minecraft.chorus_flower";
    private static final String PETALS = "block.minecraft.pink_petals";
    private static final String TORCHFLOWER = "block.minecraft.torchflower_crop";
    private static final String ROOTS = "block.minecraft.hanging_roots";
    private static final String END_PORTAL = "block.minecraft.end_portal";
    private static final String LEAVES = "_leaves";
    private static final String[] DIRECTIONS = {"down", "up", "north", "south", "west", "east"};

    private final Object nowhere = constant("net.minecraft.world.level.EmptyBlockGetter", "INSTANCE");
    private final Object origin = constant(POSITION, "ZERO");
    private final Method getBlock = method(STATE, "getBlock");
    private final Method getCollision = method(STATE, "getCollisionShape", type(GETTER), type(POSITION));
    private final Method getOutline = method(STATE, "getShape", type(GETTER), type(POSITION));
    private final Method getInner = method(STATE, "getInteractionShape", type(GETTER), type(POSITION));
    private final Method getFluid = method(STATE, "getFluidState");
    private final Method suffocates = method(STATE, "isSuffocating", type(GETTER), type(POSITION));
    private final Method replaceable = method(STATE, "canBeReplaced");
    /** What a flow does not go through: a method of the state, a tag from 26.3. */
    private final Method motion;
    private final Object blocksFlow;
    private final Method sturdy = method(STATE, "isFaceSturdy", type(GETTER), type(POSITION),
            type("net.minecraft.core.Direction"));
    /** North, east, south, west: the order of {@link BlockTable#STURDY}. */
    private final Object[] around = {constant("net.minecraft.core.Direction", "NORTH"),
        constant("net.minecraft.core.Direction", "EAST"), constant("net.minecraft.core.Direction", "SOUTH"),
        constant("net.minecraft.core.Direction", "WEST")};
    private final Class<?> ice = type(BLOCKS + "IceBlock");
    private final Method offset = method(STATE, "hasOffsetFunction");
    private final Method isTagged = method(STATE, "is", type("net.minecraft.tags.TagKey"));
    private final Method toBoxes = method("net.minecraft.world.phys.shapes.VoxelShape", "toAabbs");
    private final Field[] sides = new Field[6];
    private final Method fluidEmpty = method("net.minecraft.world.level.material.FluidState", "isEmpty");
    private final Method fluidAmount = method("net.minecraft.world.level.material.FluidState", "getAmount");
    private final Method fluidTagged = method("net.minecraft.world.level.material.FluidState", "is",
            type("net.minecraft.tags.TagKey"));
    private final Object lava = constant("net.minecraft.tags.FluidTags", "LAVA");
    private final Object climbable = constant("net.minecraft.tags.BlockTags", "CLIMBABLE");
    private final Object fences = constant("net.minecraft.tags.BlockTags", "FENCES");
    private final Object walls = constant("net.minecraft.tags.BlockTags", "WALLS");
    private final Class<?> gate = type(BLOCKS + "FenceGateBlock");
    private final Class<?> trapdoor = type(BLOCKS + "TrapDoorBlock");
    private final Class<?> ladder = type(BLOCKS + "LadderBlock");
    private final Class<?> bed = type(BLOCKS + "BedBlock");
    private final Class<?> piston = type(BLOCKS + "piston.PistonBaseBlock");
    private final Class<?> pistonHead = type(BLOCKS + "piston.PistonHeadBlock");
    /**
     * Whose {@code updateShape} gives another shape, asked of every state of 1.21.11. {@link #known}: a name a release
     * lacks, 26.x has others for two of them.
     */
    private final Class<?>[] joining = {type(BLOCKS + "CrossCollisionBlock"), type(BLOCKS + "WallBlock"),
        type(BLOCKS + "StairBlock"), type(BLOCKS + "DoorBlock"), type(BLOCKS + "ChestBlock"),
        type(BLOCKS + "PipeBlock"), gate, type(BLOCKS + "VineBlock"), ServerNames.known(BLOCKS + "MultifaceBlock"),
        type(BLOCKS + "BellBlock"), ServerNames.known(BLOCKS + "BigDripleafBlock"), ServerNames.known(BLOCKS + "PointedDripstoneBlock"),
        ServerNames.known(BLOCKS + "SpeleothemBlock"), ServerNames.known(BLOCKS + "RedStoneWireBlock"), ServerNames.known(BLOCKS + "RedstoneWireBlock"),
        type(BLOCKS + "TripWireBlock"), type(BLOCKS + "FireBlock"), type(BLOCKS + "AttachedStemBlock"),
        type(BLOCKS + "GrowingPlantBlock"), ServerNames.known(BLOCKS + "MossyCarpetBlock"), ServerNames.known(BLOCKS + "HangingMossBlock")};
    private final Class<?>[] clickable = {type(BLOCKS + "DoorBlock"), trapdoor, gate, type(BLOCKS + "CakeBlock"),
        ServerNames.known(BLOCKS + "CandleCakeBlock"), type(BLOCKS + "TntBlock")};
    private final Method friction = method(BLOCKS + "Block", "getFriction");
    private final Method speed = method(BLOCKS + "Block", "getSpeedFactor");
    private final Method jump = method(BLOCKS + "Block", "getJumpFactor");
    private final Method dynamic = method(BLOCKS + "Block", "hasDynamicShape");
    private final Method describe = method(BLOCKS + "Block", "getDescriptionId");
    private final Map<Object, Integer> perBlock = new HashMap<>();

    /** A block state that a release changed: what it is on the other side of that release from the server. */
    static final class Changed {
        final int id;
        final int release;
        final short otherwise;

        Changed(int id, int release, short otherwise) {
            this.id = id;
            this.release = release;
            this.otherwise = otherwise;
        }
    }

    private ServerBlockReader() throws ReflectiveOperationException {
        String[] names = {"minX", "minY", "minZ", "maxX", "maxY", "maxZ"};
        Method blocks = null;
        try {
            blocks = ServerNames.method(type(STATE), "blocksMotion");
        } catch (NoSuchMethodException e) {
            // 26.3+
        }
        motion = blocks;
        blocksFlow = blocks != null ? null : constant("net.minecraft.tags.BlockTags", "BLOCKS_FLUID_FLOW");
        for (int i = 0; i < 6; i++) {
            sides[i] = ServerNames.publicField("net.minecraft.world.phys.AABB", names[i]);
        }
    }

    /**
     * The table's state per state id of the server ({@code Block.BLOCK_STATE_REGISTRY}); into {@code changed} those that
     * clients of another release may have otherwise.
     */
    static short[] read(BlockTable.Builder table, List<Changed> changed) {
        try {
            Object registry = constant(BLOCKS + "Block", "BLOCK_STATE_REGISTRY");
            Method byId = method("net.minecraft.core.IdMapper", "byId", int.class);
            short[] states = new short[(Integer) method("net.minecraft.core.IdMapper", "size").invoke(registry)];
            ServerBlockReader reader = new ServerBlockReader();
            for (int id = 0; id < states.length; id++) {
                Object state = byId.invoke(registry, id);
                states[id] = (short) (state == null ? BlockStates.UNKNOWN : reader.add(state, table, false));
                int release = state == null ? 0 : release((String) reader.describe.invoke(reader.getBlock.invoke(state)));
                if (release != 0) {
                    changed.add(new Changed(id, release, (short) reader.add(state, table, true)));
                }
            }
            return states;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot read this server's blocks", e);
        }
    }

    /**
     * The release that changed the block for who stands in, on or before it, 0 for all the others: every release's blocks
     * from 1.16.5 to 26.4.1 were compared with the next one's (docs/PHYSICS-ORACLE.md).
     */
    private static int release(String block) {
        switch (block) {
            case END_PORTAL:
                return Protocols.V1_17;
            case ROOTS:
                return Protocols.V1_18;
            case TORCHFLOWER:
                return Protocols.V1_20;
            case PETALS:
            case CHORUS:
                return Protocols.V1_20_2;
            case DRAGON_HEAD:
                return Protocols.V26_3;
            case HONEY:
                return Protocols.V26_4;
            default:
                return block.endsWith(LEAVES) ? Protocols.V1_19 : block.endsWith(GRATE) ? Protocols.V26_4 : 0;
        }
    }

    /** The state id of a water source, what a waterlogged block leaves. */
    static int waterSource() {
        try {
            return id(method(BLOCKS + "Block", "defaultBlockState").invoke(constant(BLOCKS + "Blocks", "WATER")));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot read this server's water", e);
        }
    }

    private static int id(Object state) throws ReflectiveOperationException {
        return (Integer) method(BLOCKS + "Block", "getId", type(BLOCKS + "state.BlockState")).invoke(null, state);
    }

    /** The id of the state a block has when nothing says otherwise. */
    static int usual(Object block) throws ReflectiveOperationException {
        return id(method(BLOCKS + "Block", "defaultBlockState").invoke(block));
    }

    /** The table's state for a source of a fluid, or for a block that has only one. */
    static int onlyState(String name, ClientView view) throws ReflectiveOperationException {
        Object block = constant(BLOCKS + "Blocks", name.toUpperCase(Locale.ROOT));
        return name.equals("water") || name.equals("lava")
                ? view.state(usual(block)) : onlyState(block, view);
    }

    /** Which block each state id is of, counted from 0: a block's ids follow each other. */
    static short[] blocks(int size) {
        try {
            Object registry = constant(BLOCKS + "Block", "BLOCK_STATE_REGISTRY");
            Method byId = method("net.minecraft.core.IdMapper", "byId", int.class);
            Method getBlock = method(STATE, "getBlock");
            short[] blocks = new short[size];
            Object last = null;
            for (int id = 0; id < size; id++) {
                Object state = byId.invoke(registry, id);
                Object block = state == null ? null : getBlock.invoke(state);
                blocks[id] = (short) (id == 0 ? 0 : block == last ? blocks[id - 1] : blocks[id - 1] + 1);
                last = block;
            }
            return blocks;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot read this server's blocks", e);
        }
    }

    /** {@link ServerBlocks#block} of a block. */
    static int blockOf(Object block) throws ReflectiveOperationException {
        return ServerBlocks.block(usual(block));
    }

    /** Whether a client that is shown others for some blocks has this one itself. */
    static boolean known(Object block, ClientView view) throws ReflectiveOperationException {
        int id = usual(block);
        return view.shown(id) == id;
    }

    /** The table's state if all of the block's are the same there, else {@link BlockStates#UNKNOWN}. */
    static int onlyState(Object block, ClientView view) throws ReflectiveOperationException {
        Object states = method(BLOCKS + "Block", "getStateDefinition").invoke(block);
        int only = BlockStates.UNKNOWN;
        for (Object state : (List<?>) method(BLOCKS + "state.StateDefinition", "getPossibleStates").invoke(states)) {
            int s = view.state(id(state));
            if (only != BlockStates.UNKNOWN && s != only) {
                return BlockStates.UNKNOWN;
            }
            only = s;
        }
        return only;
    }

    static boolean door(Object block) {
        return type(BLOCKS + "DoorBlock").isInstance(block);
    }

    /** A block's id in the registry, as a block event carries it. */
    static int blockId(String name) throws ReflectiveOperationException {
        Object registry = constant("net.minecraft.core.registries.BuiltInRegistries", "BLOCK");
        return (Integer) method("net.minecraft.core.Registry", "getId", Object.class)
                .invoke(registry, constant(BLOCKS + "Blocks", name.toUpperCase(Locale.ROOT)));
    }

    /** {@code otherwise}: as it is on the other side of the {@link #release} that changed it. */
    private int add(Object state, BlockTable.Builder table, boolean otherwise) throws ReflectiveOperationException {
        Object block = getBlock.invoke(state);
        Integer known = perBlock.get(block);
        if (known == null) {
            known = blockTraits(block);
            perBlock.put(block, known);
        }
        int traits = known;
        if ((Boolean) isTagged.invoke(state, climbable)) {
            traits |= BlockTable.CLIMBABLE;
        }
        if ((Boolean) isTagged.invoke(state, fences) || (Boolean) isTagged.invoke(state, walls)) {
            traits |= BlockTable.TALL;
        }
        if ((Boolean) suffocates.invoke(state, nowhere, origin)) {
            traits |= BlockTable.SUFFOCATES;
        }
        if ((Boolean) replaceable.invoke(state)) {
            traits |= BlockTable.REPLACEABLE;
        }
        if ((Boolean) offset.invoke(state)) {
            traits |= BlockTable.OFFSET;
        }
        if (boxes(getInner.invoke(state, nowhere, origin)).length > 0) {
            traits |= BlockTable.INNER_SHAPE;
        }
        if ((Boolean) (motion != null ? motion.invoke(state) : isTagged.invoke(state, blocksFlow))) {
            traits |= BlockTable.MOTION;
        }
        for (int d = 0; d < 4; d++) {
            if (!ice.isInstance(block) && (Boolean) sturdy.invoke(state, nowhere, origin, around[d])) {
                traits |= BlockTable.STURDY << d;
            }
        }
        double[] boxes = boxes(getCollision.invoke(state, nowhere, origin));
        double[] outline = boxes(getOutline.invoke(state, nowhere, origin));
        int fluid = fluid(getFluid.invoke(state));
        String changed = otherwise ? (String) describe.invoke(block) : "";
        if (changed.equals(DRAGON_HEAD) && outline[1] == 0.0D) { // not on a wall
            outline[4] = outline[4] == 0.5D ? 0.53125D : 0.5D;
        } else if (changed.equals(HONEY)) {
            traits ^= BlockTable.STURDY * 0xF; // from 26.4 on a flow stops at it
        } else if (changed.endsWith(GRATE) && fluid != BlockTable.DRY) {
            fluid ^= BlockTable.FALLING; // until 26.4 the water in it counts as falling
        } else if (changed.equals(PETALS)) {
            outline = new double[] {0.0D, 0.0D, 0.0D, 1.0D, 0.1875D, 1.0D}; // up to 1.20.1 as wide with one as with four
        } else if (changed.equals(END_PORTAL)) {
            outline = new double[] {0.0D, 0.0D, 0.0D, 1.0D, 0.75D, 1.0D};
        } else if (changed.equals(ROOTS)) {
            outline = new double[] {0.25D, 0.5625D, 0.25D, 0.75D, 1.0D, 0.75D};
        } else if (changed.endsWith(LEAVES)) {
            fluid = BlockTable.DRY; // before 1.19 no leaves held water
        } else if (changed.equals(TORCHFLOWER)) {
            outline[4] = 0.625D; // in 1.19.4 as high when it is new
        } else if (changed.equals(CHORUS)) {
            traits |= BlockTable.STURDY * 0xF; // up to 1.20.1 a flow stops at it
        }
        return table.add(boxes, outline, (Float) friction.invoke(block), (Float) speed.invoke(block),
                (Float) jump.invoke(block), fluid, traits | stateKind(block, state, boxes));
    }

    /** What the state makes of the block: the way it faces, open or not, which way it carries. */
    private int stateKind(Object block, Object state, double[] boxes) {
        if (ladder.isInstance(block)) {
            return BlockTable.Builder.kind(BlockTable.LADDER) | facing(state);
        }
        if (trapdoor.isInstance(block) && property(state, "open").equals("true")) {
            return BlockTable.Builder.kind(BlockTable.TRAPDOOR_OPEN) | facing(state);
        }
        if (pistonHead.isInstance(block) && property(state, "short").equals("false")) {
            for (int i = 0; i < boxes.length; i++) {
                // The arm's part in the piston's own cell: BlockTable.PISTON.
                boxes[i] = Math.max(0.0D, Math.min(1.0D, boxes[i]));
            }
            return BlockTable.Builder.kind(BlockTable.PISTON_HEAD) | facing(state);
        }
        if (piston.isInstance(block) && property(state, "extended").equals("true")) {
            return BlockTable.Builder.kind(BlockTable.PISTON) | facing(state);
        }
        String drag = property(state, "drag");
        if (!drag.isEmpty()) {
            return BlockTable.Builder.kind(drag.equals("true") ? BlockTable.BUBBLES_DOWN : BlockTable.BUBBLES_UP);
        }
        return property(state, "bottom").equals("true") && !property(state, "distance").equals("0")
                ? BlockTable.HANGS : 0;
    }

    private int blockTraits(Object block) throws ReflectiveOperationException {
        int traits = (Boolean) dynamic.invoke(block) ? BlockTable.UNSURE : 0;
        switch ((String) describe.invoke(block)) {
            case "block.minecraft.cobweb":
                traits |= BlockTable.Builder.kind(BlockTable.COBWEB);
                break;
            case "block.minecraft.sweet_berry_bush":
                traits |= BlockTable.Builder.kind(BlockTable.BERRY_BUSH);
                break;
            case "block.minecraft.powder_snow":
                traits |= BlockTable.Builder.kind(BlockTable.POWDER_SNOW);
                break;
            case "block.minecraft.slime_block":
                traits |= BlockTable.Builder.kind(BlockTable.SLIME);
                break;
            case HONEY:
                traits |= BlockTable.Builder.kind(BlockTable.HONEY);
                break;
            case "block.minecraft.scaffolding":
                traits |= BlockTable.Builder.kind(BlockTable.SCAFFOLDING) | BlockTable.HELD_CUBE;
                break;
            case "block.minecraft.light":
                traits |= BlockTable.HELD_CUBE;
                break;
            default:
                break;
        }
        if (gate.isInstance(block)) {
            traits |= BlockTable.TALL;
        }
        if (bed.isInstance(block)) {
            traits |= BlockTable.Builder.kind(BlockTable.BED);
        }
        for (Class<?> c : joining) {
            if (c != null && c.isInstance(block)) {
                traits |= BlockTable.JOINS;
            }
        }
        for (Class<?> c : clickable) {
            if (c != null && c.isInstance(block) && !((String) describe.invoke(block)).startsWith("block.minecraft.iron_")) {
                traits |= BlockTable.USABLE;
            }
        }
        return traits;
    }

    private int fluid(Object fluid) throws ReflectiveOperationException {
        if ((Boolean) fluidEmpty.invoke(fluid)) {
            return BlockTable.DRY;
        }
        int amount = (Integer) fluidAmount.invoke(fluid);
        return amount | (falling(fluid, amount) ? BlockTable.FALLING : 0)
                | ((Boolean) fluidTagged.invoke(fluid, lava) ? BlockTable.LAVA : 0);
    }

    /** {@code FluidState.isFalling}: a property of its own until 26.3, a full amount that is no source from 26.4. */
    private static boolean falling(Object fluid, int amount) {
        return property(fluid, "falling").equals("true") || property(fluid, "source").equals("false") && amount == 8;
    }

    private double[] boxes(Object shape) throws ReflectiveOperationException {
        List<?> list = (List<?>) toBoxes.invoke(shape);
        double[] out = new double[list.size() * 6];
        for (int i = 0; i < list.size(); i++) {
            for (int k = 0; k < 6; k++) {
                out[i * 6 + k] = sides[k].getDouble(list.get(i));
            }
        }
        return out;
    }

    private static int facing(Object state) {
        String facing = property(state, "facing");
        for (int i = 0; i < DIRECTIONS.length; i++) {
            if (DIRECTIONS[i].equals(facing)) {
                return BlockTable.Builder.facing(i);
            }
        }
        throw new IllegalStateException("no facing: " + state);
    }

    /** A property's value from the state's text ({@code Block{minecraft:ladder}[facing=north,open=false]}), or "". */
    private static String property(Object state, String name) {
        String s = state.toString();
        int at = Math.max(s.indexOf('[' + name + '='), s.indexOf(',' + name + '='));
        if (at < 0) {
            return "";
        }
        int from = at + name.length() + 2;
        int comma = s.indexOf(',', from);
        return s.substring(from, comma < 0 ? s.indexOf(']', from) : comma);
    }
}
