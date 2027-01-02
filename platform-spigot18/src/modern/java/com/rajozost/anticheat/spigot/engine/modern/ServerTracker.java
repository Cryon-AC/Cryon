package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.spigot.engine.PlayerTracker;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffectType;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Set;

import static com.rajozost.anticheat.spigot.engine.modern.ServerNames.constant;
import static com.rajozost.anticheat.spigot.engine.modern.ServerNames.field;
import static com.rajozost.anticheat.spigot.engine.modern.ServerNames.find;
import static com.rajozost.anticheat.spigot.engine.modern.ServerNames.hidden;
import static com.rajozost.anticheat.spigot.engine.modern.ServerNames.type;

/** A modern server's {@code ChunkMap.TrackedEntity}: one per player, with the connections it is sent to. */
final class ServerTracker implements PlayerTracker {

    private static final String SOURCE = "net.minecraft.server.level.ServerChunkCache";
    private static final String TRACKED = "net.minecraft.server.level.ChunkMap$TrackedEntity";
    private static final String PLAYER = "net.minecraft.server.level.ServerPlayer";
    private static final String LIVING = "net.minecraft.world.entity.LivingEntity";
    private static final String STATE = "net.minecraft.world.level.block.state.BlockBehaviour$BlockStateBase";

    private static final MethodType GET = MethodType.methodType(Object.class, Object.class);
    private static final MethodType DO = MethodType.methodType(void.class, Object.class, Object.class);
    private static final MethodHandle GET_SOURCE = find("net.minecraft.server.level.ServerLevel", "getChunkSource", SOURCE)
            .asType(GET);
    // Not by its name: Paper takes ChunkMap for Spigot's name of another class up to 1.21.11.
    private static final MethodHandle MAP = field(SOURCE, "chunkMap");
    private static final MethodHandle GET_MAP = MAP.asType(GET);
    private static final MethodHandle GET_ENTITIES = field(MAP.type().returnType(), "entityMap").asType(GET);
    private static final MethodHandle GET_ENTITY = find("it.unimi.dsi.fastutil.ints.Int2ObjectMap", "get",
            "java.lang.Object", int.class).asType(MethodType.methodType(Object.class, Object.class, int.class));
    private static final MethodHandle GET_RANGE = hidden(TRACKED, "getEffectiveRange")
            .asType(MethodType.methodType(int.class, Object.class));
    private static final MethodHandle GET_SEEN_BY = field(TRACKED, "seenBy")
            .asType(MethodType.methodType(Set.class, Object.class));
    private static final MethodHandle REMOVE = hidden(TRACKED, "removePlayer", type(PLAYER)).asType(DO);
    private static final MethodHandle UPDATE = hidden(TRACKED, "updatePlayer", type(PLAYER)).asType(DO);
    private static final MethodHandle GET_CONNECTION = field(PLAYER, "connection").asType(GET);
    /** The attribute, effects and sprinting included. */
    private static final MethodHandle GET_SPEED = find("net.minecraft.world.entity.player.Player", "getSpeed", "float")
            .asType(MethodType.methodType(float.class, Object.class));
    private static final MethodHandle GET_JUMP = hidden(LIVING, "getJumpPower")
            .asType(MethodType.methodType(float.class, Object.class));
    private static final MethodHandle GET_JUMP_BOOST = hidden(LIVING, "getJumpBoostPower")
            .asType(MethodType.methodType(float.class, Object.class));

    private static final MethodHandle GET_HOOK = field("net.minecraft.world.entity.player.Player", "fishing").asType(GET);
    private static final MethodHandle GET_ID = find("net.minecraft.world.entity.Entity", "getId", "int")
            .asType(MethodType.methodType(int.class, Object.class));

    private static final double WALK = 0.1D;
    private static final double SPRINT = 1.3D;
    /** What a player's jump gives without effects, and a little more. */
    private static final float JUMP = 0.43F;
    private static final double TALL = 1.81D;
    private static final double WIDE = 0.61D;

    /** By block state id. */
    private final boolean[] opaque;
    /** The same as a 1.8 client is shown them, null without such clients. */
    private final boolean[] old;

    ServerTracker(boolean[] old) {
        this.old = old;
        opaque = solid(ServerBlocks.STATES.length);
    }

    /** {@code BlockState.isSolidRender}: whole and opaque, so nothing behind it is drawn. */
    private static boolean[] solid(int states) {
        boolean[] solid = new boolean[states];
        MethodHandle ask;
        try {
            ask = handle();
            for (int i = 0; i < states; i++) {
                solid[i] = (boolean) ask.invoke(ServerBlocks.byId(i));
            }
        } catch (Throwable e) {
            throw ServerBlocks.failed(e);
        }
        return solid;
    }

    private static MethodHandle handle() throws IllegalAccessException {
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        try {
            return lookup.unreflect(ServerNames.method(type(STATE), "isSolidRender"));
        } catch (NoSuchMethodException before1212) {
            MethodHandle at = find(STATE, "isSolidRender", "boolean", type("net.minecraft.world.level.BlockGetter"),
                    type("net.minecraft.core.BlockPos"));
            return MethodHandles.insertArguments(at, 1, constant("net.minecraft.world.level.EmptyBlockGetter", "INSTANCE"),
                    ServerBlocks.position(0, 0, 0));
        }
    }

    @Override
    public int range(Player target) {
        try {
            Object tracked = tracked(target, target.getEntityId());
            return tracked == null ? 0 : (int) GET_RANGE.invokeExact(tracked);
        } catch (Throwable e) {
            throw ServerBlocks.failed(e);
        }
    }

    @Override
    public boolean respawn(Player target, Player viewer, Last last) {
        try {
            Object tracked = tracked(target, target.getEntityId());
            Object to = ServerBlocks.player(viewer);
            if (tracked == null || !((Set<?>) GET_SEEN_BY.invokeExact(tracked))
                    .contains((Object) GET_CONNECTION.invokeExact(to))) {
                return false;
            }
            last.asSent();
            REMOVE.invokeExact(tracked, to);
            UPDATE.invokeExact(tracked, to);
            Object hook = (Object) GET_HOOK.invokeExact(ServerBlocks.player(target));
            Object line = hook == null ? null : tracked(target, (int) GET_ID.invokeExact(hook));
            if (line != null) {
                REMOVE.invokeExact(line, to);
                UPDATE.invokeExact(line, to);
            }
            return true;
        } catch (Throwable e) {
            throw ServerBlocks.failed(e);
        }
    }

    private static Object tracked(Player target, int id) throws Throwable {
        Object source = (Object) GET_SOURCE.invokeExact(ServerBlocks.level(target.getWorld()));
        Object entities = (Object) GET_ENTITIES.invokeExact((Object) GET_MAP.invokeExact(source));
        return (Object) GET_ENTITY.invokeExact(entities, id);
    }

    @Override
    public boolean fishing(Player player) {
        try {
            return (Object) GET_HOOK.invokeExact(ServerBlocks.player(player)) != null;
        } catch (Throwable e) {
            throw ServerBlocks.failed(e);
        }
    }

    @Override
    public double walk(Player player) {
        try {
            return (float) GET_SPEED.invokeExact(ServerBlocks.player(player)) / WALK / (player.isSprinting() ? SPRINT : 1.0D);
        } catch (Throwable e) {
            throw ServerBlocks.failed(e);
        }
    }

    @Override
    public boolean walks(Player player) {
        if (player.isGliding() || player.isSwimming() || player.isRiptiding() || player.getHeight() > TALL
                || player.getWidth() > WIDE || player.hasPotionEffect(PotionEffectType.LEVITATION)) {
            return false;
        }
        try {
            Object p = ServerBlocks.player(player);
            return (float) GET_JUMP.invokeExact(p) - (float) GET_JUMP_BOOST.invokeExact(p) <= JUMP;
        } catch (Throwable e) {
            throw ServerBlocks.failed(e);
        }
    }

    @Override
    public boolean opaque(World world, int x, int y, int z, boolean old) {
        Object[] sections = ServerBlocks.sections(ServerBlocks.level(world), x >> 4, z >> 4);
        if (sections == null) {
            return false;
        }
        int id = ServerBlocks.id(sections, world.getMinHeight() >> 4, x, y, z);
        // A 1.8 client's world is no deeper and no higher.
        return opaque[id] && (!old || y >= 0 && y <= 255 && this.old != null && this.old[id]);
    }
}
