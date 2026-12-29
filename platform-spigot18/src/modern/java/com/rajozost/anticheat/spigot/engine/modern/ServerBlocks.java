package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Queue;

import static com.rajozost.anticheat.spigot.engine.modern.ServerBlockReader.constant;
import static com.rajozost.anticheat.spigot.engine.modern.ServerBlockReader.type;

/**
 * Reads blocks out of a modern server's own chunks as states of {@link #TABLE}, without the {@code BlockData} that the
 * Bukkit API allocates for each. The vanilla classes are reached through method handles that are looked up once: Paper
 * names them as Mojang does from 1.20.5 on. Main thread, a drain lane while the main thread waits, or, for a block a
 * packet names, the network thread: the chunk map and the palettes may be read there, a block that changes meanwhile is
 * read before or after its change.
 */
final class ServerBlocks {

    private static final String LEVEL = "net.minecraft.server.level.ServerLevel";
    private static final String LEVEL_BASE = "net.minecraft.world.level.Level";
    private static final String SOURCE = "net.minecraft.server.level.ServerChunkCache";
    private static final String HOLDER = "net.minecraft.server.level.ChunkHolder";
    private static final String CHUNK = "net.minecraft.world.level.chunk.LevelChunk";

    // Resolved with the class, and final, so the JIT inlines through them.
    private static final MethodHandle GET_LEVEL = find("org.bukkit.craftbukkit.CraftWorld", "getHandle", LEVEL)
            .asType(MethodType.methodType(Object.class, Object.class));
    private static final MethodHandle GET_CHUNK = find(LEVEL, "getChunkIfLoaded", CHUNK, int.class, int.class)
            .asType(MethodType.methodType(Object.class, Object.class, int.class, int.class));
    private static final MethodHandle GET_SECTIONS = find(CHUNK, "getSections",
            "[Lnet.minecraft.world.level.chunk.LevelChunkSection;")
            .asType(MethodType.methodType(Object[].class, Object.class));
    private static final MethodHandle GET_STATE = find("net.minecraft.world.level.chunk.LevelChunkSection",
            "getBlockState", "net.minecraft.world.level.block.state.BlockState", int.class, int.class, int.class)
            .asType(MethodType.methodType(Object.class, Object.class, int.class, int.class, int.class));
    private static final MethodHandle GET_ID = find("net.minecraft.world.level.block.Block", "getId", "int",
            type("net.minecraft.world.level.block.state.BlockState"))
            .asType(MethodType.methodType(int.class, Object.class));

    // What the level has not sent yet (ChunkHolder.broadcastChanges does so after the scheduler's tasks).
    private static final MethodHandle GET_SOURCE = find(LEVEL, "getChunkSource", SOURCE)
            .asType(MethodType.methodType(Object.class, Object.class));
    private static final MethodHandle GET_HOLDER = hidden(SOURCE, "getVisibleChunkIfPresent", long.class)
            .asType(MethodType.methodType(Object.class, Object.class, long.class));
    private static final MethodHandle HAS_CHANGED = field(HOLDER, "hasChangedSections")
            .asType(MethodType.methodType(boolean.class, Object.class));
    private static final MethodHandle GET_CHANGED = field(HOLDER, "changedBlocksPerSection")
            .asType(MethodType.methodType(Object[].class, Object.class));
    private static final MethodHandle CONTAINS = find("it.unimi.dsi.fastutil.shorts.ShortCollection", "contains",
            "boolean", short.class).asType(MethodType.methodType(boolean.class, Object.class, short.class));

    private static final MethodHandle GET_PLAYER = find("org.bukkit.craftbukkit.entity.CraftPlayer", "getHandle",
            "net.minecraft.server.level.ServerPlayer").asType(MethodType.methodType(Object.class, Object.class));
    private static final MethodHandle GET_LISTENER = field("net.minecraft.server.level.ServerPlayer", "connection")
            .asType(MethodType.methodType(Object.class, Object.class));
    private static final MethodHandle GET_CONNECTION = field(
            "net.minecraft.server.network.ServerCommonPacketListenerImpl", "connection")
            .asType(MethodType.methodType(Object.class, Object.class));
    private static final MethodHandle GET_QUEUED = field("net.minecraft.network.Connection", "pendingActions")
            .asType(MethodType.methodType(Queue.class, Object.class));
    /** The last of a player's digs and clicks that was handled since the last BLOCK_CHANGED_ACK, or -1. */
    private static final MethodHandle GET_HANDLED = field(
            "net.minecraft.server.network.ServerGamePacketListenerImpl", "ackBlockChangesUpTo")
            .asType(MethodType.methodType(int.class, Object.class));
    private static final MethodHandle NEW_POSITION = position();
    /** {@code Level.isRaining}: from this strength on. */
    private static final float RAINS = 0.2F;
    private static final MethodHandle GET_RAIN = find(LEVEL_BASE, "getRainLevel", "float", float.class)
            .asType(MethodType.methodType(float.class, Object.class, float.class));
    private static final MethodHandle IS_RAINING = find(LEVEL_BASE, "isRainingAt", "boolean",
            ServerBlockReader.type("net.minecraft.core.BlockPos"))
            .asType(MethodType.methodType(boolean.class, Object.class, Object.class));
    private static final MethodHandle GET_PROGRESS = find(
            "net.minecraft.world.level.block.state.BlockBehaviour$BlockStateBase", "getDestroyProgress", "float",
            type("net.minecraft.world.entity.player.Player"), type("net.minecraft.world.level.BlockGetter"),
            type("net.minecraft.core.BlockPos")).asType(MethodType.methodType(float.class, Object.class, Object.class,
            Object.class, Object.class));
    private static final MethodHandle HAS_EYES_IN = find("net.minecraft.world.entity.Entity", "isEyeInFluid", "boolean",
            type("net.minecraft.tags.TagKey")).asType(MethodType.methodType(boolean.class, Object.class, Object.class));
    private static final Object WATER = constant("net.minecraft.tags.FluidTags", "WATER");

    /** What each of the server's block state ids is in {@link #TABLE}. */
    private static final short[] STATES;
    /** Which block each of the ids is a state of, counted from 0. */
    private static final short[] BLOCKS;
    /** What breaking each of the table's states leaves: its water. */
    private static final short[] REMAINS;
    static final BlockTable TABLE;

    static {
        BlockTable.Builder builder = new BlockTable.Builder();
        STATES = ServerBlockReader.read(builder);
        TABLE = builder.build();
        BLOCKS = ServerBlockReader.blocks(STATES.length);
        REMAINS = new short[TABLE.size()];
        int water = STATES[ServerBlockReader.waterSource()];
        for (int i = 0; i < REMAINS.length; i++) {
            REMAINS[i] = (short) (TABLE.fluid(BlockTable.FIRST + i) == BlockTable.DRY ? 0 : water);
        }
    }

    private ServerBlocks() {
    }

    /** Looks the handles up and builds the table (about 30,000 states), so the first tick does not. */
    static void load() {
    }

    /** The level behind a world, for {@link #sections}: to be asked once per drain, not kept. */
    static Object level(World world) {
        try {
            return (Object) GET_LEVEL.invokeExact((Object) world);
        } catch (Throwable e) {
            throw failed(e);
        }
    }

    /** The chunk's sections from the lowest up, or null if it is not loaded. */
    static Object[] sections(Object level, int chunkX, int chunkZ) {
        try {
            Object chunk = (Object) GET_CHUNK.invokeExact(level, chunkX, chunkZ);
            return chunk == null ? null : (Object[]) GET_SECTIONS.invokeExact(chunk);
        } catch (Throwable e) {
            throw failed(e);
        }
    }

    /**
     * The state at {@code x, y, z} (world coordinates) in the {@link #sections} of its chunk; {@code minSection} is the
     * world's lowest section. 0 above and below the world.
     */
    static int state(Object[] sections, int minSection, int x, int y, int z) {
        return state(id(sections, minSection, x, y, z));
    }

    /** As {@link #state(Object[], int, int, int, int)}, the {@link #block} there. */
    static int block(Object[] sections, int minSection, int x, int y, int z) {
        return block(id(sections, minSection, x, y, z));
    }

    private static int id(Object[] sections, int minSection, int x, int y, int z) {
        Object state = at(sections, minSection, x, y, z);
        try {
            return state == null ? 0 : (int) GET_ID.invokeExact(state);
        } catch (Throwable e) {
            throw failed(e);
        }
    }

    /** The server's own {@code BlockState} there, null above and below the world. */
    static Object at(Object[] sections, int minSection, int x, int y, int z) {
        int i = (y >> 4) - minSection;
        try {
            return i < 0 || i >= sections.length ? null
                    : (Object) GET_STATE.invokeExact(sections[i], x & 15, y & 15, z & 15);
        } catch (Throwable e) {
            throw failed(e);
        }
    }

    /** Which block a block state id is a state of. */
    static int block(int serverId) {
        return BLOCKS[serverId];
    }

    /** The table's state for a block state id of the server's protocol (as its packets carry them). */
    static int state(int serverId) {
        return serverId >= 0 && serverId < STATES.length ? STATES[serverId] : BlockStates.UNKNOWN;
    }

    /**
     * The blocks changed since the level last sent its changes: per section, or null if there are none in the chunk.
     * Main thread, a drain lane, or a network thread that is ready for what a set does while the main thread adds to it.
     */
    static Object[] changed(Object level, int chunkX, int chunkZ) {
        try {
            Object holder = (Object) GET_HOLDER.invokeExact((Object) GET_SOURCE.invokeExact(level),
                    chunkX & 0xFFFFFFFFL | (long) chunkZ << 32);
            return holder == null || !(boolean) HAS_CHANGED.invokeExact(holder) ? null
                    : (Object[]) GET_CHANGED.invokeExact(holder);
        } catch (Throwable e) {
            throw failed(e);
        }
    }

    /** True if the cell is among the chunk's {@link #changed}. */
    static boolean changed(Object[] sections, int minSection, int x, int y, int z) {
        int i = (y >> 4) - minSection;
        Object section = i < 0 || i >= sections.length ? null : sections[i];
        try {
            return section != null
                    && (boolean) CONTAINS.invokeExact(section, (short) ((x & 15) << 8 | (z & 15) << 4 | y & 15));
        } catch (Throwable e) {
            throw failed(e);
        }
    }

    /** How much of the block one tick of digging takes, as the server and the client reckon it: 1 breaks it at once. */
    static float digging(Player player, Object level, Object[] sections, int minSection, int x, int y, int z) {
        Object state = at(sections, minSection, x, y, z);
        try {
            return state == null ? 0F : (float) GET_PROGRESS.invokeExact(state, (Object) GET_PLAYER.invokeExact((Object) player), level,
                    (Object) NEW_POSITION.invokeExact(x, y, z));
        } catch (Throwable e) {
            throw failed(e);
        }
    }

    /** A {@code BlockPos}. */
    static Object position(int x, int y, int z) {
        try {
            return (Object) NEW_POSITION.invokeExact(x, y, z);
        } catch (Throwable e) {
            throw failed(e);
        }
    }

    /** The server's own player. */
    static Object player(Player player) {
        try {
            return (Object) GET_PLAYER.invokeExact((Object) player);
        } catch (Throwable e) {
            throw failed(e);
        }
    }

    /** True if {@link #digging} takes the player for one under water: its eyes were in the server's last tick. */
    static boolean underWater(Player player) {
        try {
            return (boolean) HAS_EYES_IN.invokeExact(player(player), WATER);
        } catch (Throwable e) {
            throw failed(e);
        }
    }

    /** {@code ClientBlocks.World.handled}. Main thread, or a drain lane. */
    static int handled(Player player) {
        try {
            Object listener = (Object) GET_LISTENER.invokeExact((Object) GET_PLAYER.invokeExact((Object) player));
            return listener == null ? -1 : (int) GET_HANDLED.invokeExact(listener);
        } catch (Throwable e) {
            throw failed(e);
        }
    }

    /** Paper keeps what follows a chunk's data until its anti-xray has made that ready ({@code Connection.send}). */
    static boolean holdsBack(Player player) {
        try {
            Object listener = (Object) GET_LISTENER.invokeExact((Object) GET_PLAYER.invokeExact((Object) player));
            return listener == null
                    || !((Queue<?>) GET_QUEUED.invokeExact((Object) GET_CONNECTION.invokeExact(listener))).isEmpty();
        } catch (Throwable e) {
            throw failed(e);
        }
    }

    /**
     * {@code Entity.isInRain}, there or a head higher, whatever the client has of a rain that comes or goes. Now and then
     * only: it makes the positions it asks for.
     */
    static boolean rain(Object level, double x, double y, double z) {
        try {
            float strength = (float) GET_RAIN.invokeExact(level, 1.0F);
            if (strength <= RAINS) {
                return strength > 0.0F;
            }
            int bx = PlayerPhysics.floor(x);
            int by = PlayerPhysics.floor(y);
            int bz = PlayerPhysics.floor(z);
            return (boolean) IS_RAINING.invokeExact(level, (Object) NEW_POSITION.invokeExact(bx, by, bz))
                    || (boolean) IS_RAINING.invokeExact(level, (Object) NEW_POSITION.invokeExact(bx, by + 2, bz));
        } catch (Throwable e) {
            throw failed(e);
        }
    }

    /** What a client leaves of a block that it breaks. */
    static int remains(int state) {
        return BlockTable.holds(state) ? REMAINS[state - BlockTable.FIRST] : state;
    }

    static MethodHandle find(String owner, String name, String returns, Class<?>... parameters) {
        try {
            Method m = type(owner).getMethod(name, parameters);
            // Covariant overrides leave bridges behind: take the method that returns what is meant.
            for (Method other : type(owner).getMethods()) {
                if (other.getName().equals(name) && other.getReturnType() == type(returns)
                        && Arrays.equals(other.getParameterTypes(), parameters)) {
                    m = other;
                }
            }
            return MethodHandles.lookup().unreflect(m);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("this server has no " + owner + "." + name, e);
        }
    }

    private static MethodHandle hidden(String owner, String name, Class<?>... parameters) {
        try {
            Method m = type(owner).getDeclaredMethod(name, parameters);
            m.setAccessible(true);
            return MethodHandles.lookup().unreflect(m);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("this server has no " + owner + "." + name, e);
        }
    }

    private static MethodHandle field(String owner, String name) {
        try {
            Field f = type(owner).getDeclaredField(name);
            f.setAccessible(true);
            return MethodHandles.lookup().unreflectGetter(f);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("this server has no " + owner + "." + name, e);
        }
    }

    private static MethodHandle position() {
        try {
            return MethodHandles.lookup().unreflectConstructor(type("net.minecraft.core.BlockPos")
                    .getConstructor(int.class, int.class, int.class))
                    .asType(MethodType.methodType(Object.class, int.class, int.class, int.class));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("this server has no BlockPos(int, int, int)", e);
        }
    }

    static RuntimeException failed(Throwable e) {
        if (e instanceof Error) {
            throw (Error) e;
        }
        return e instanceof RuntimeException ? (RuntimeException) e : new IllegalStateException(e);
    }
}
