package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.attribute.Attribute;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.entity.EntityPositionData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.pose.EntityPose;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.particle.type.ParticleTypes;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.teleport.RelativeFlag;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.protocol.util.LpVector3d;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.protocol.vector.positionpath.SteppedPositionPath;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerProjectilePower;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.movement.ClientSpeed;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.tracking.Fireballs;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongConsumer;

/**
 * The events of a simulated connection as the packets a client and a server of that release send for them
 * ({@link ModernWire}), each noted, and what the bridges make of the packets noted too. The client's packets are
 * written byte by byte from the vanilla codecs, the server's by PacketEvents.
 */
final class ModernEncoder implements InvocationHandler {

    /** The status of a dig after those of {@link ConnectionEvents}. */
    private static final int SWAP_WITH_OFFHAND = 7;
    /** Facts of the connection and events that no packet the bridges read carries. */
    private static final Set<String> NOT_ON_THE_WIRE = new HashSet<>(Arrays.asList("serverVersion", "clientVersion",
            "clientTickEnd", "serverJoinGame", "traceBlock", "traceChunk", "serverEntityVelocity", "serverExplosion",
            "clientRidingJump", "serverSpawnPlayer", "serverSpawnMob", "serverSpawnObject",
            "serverSpawnHanging", "serverEntityRelativeMove", "serverEntityTeleport",
            "serverPlayerPosLook", "serverFishSignal", "serverSlotItem", "socketSample", "serverSlimeSize", "serverMobBaby",
            "serverChestSlots", "serverWindowKind", "serverEntityLook", "serverEntityCue",
            "serverTransactionWaits"));

    private static final Set<String> WAITS_FOR_THE_NEXT = new HashSet<>(Arrays.asList("traceUsedItem", "traceItemUse",
            "clientBlockPlace", "clientUseRotation", "clientClickPoint", "clientBlockSequence", "clientRawFields"));

    /** The last effect of 1.20 to 1.20.4 ({@code darkness}). */
    private static final int EFFECTS_1_20 = 33;

    /** What the simulation sent and what the core got, in order, with their times. */
    final List<String> sent = new ArrayList<>();
    final List<String> got = new ArrayList<>();
    private final boolean record;
    private final ModernWire wire;
    private final Random r;
    private final long offset;
    /** Whether the client says itself which keys it holds. */
    private final boolean tellsKeys;
    /** Whether the client ends each tick with a packet the server has. */
    private final boolean tickEnds;
    /** Whether the next use has the rotation of the event before it. */
    private final boolean useNamesRotation;
    private float useYaw;
    /** The fields of the dig or entity action told next; null in a stream that tells none. */
    private Object[] raw;
    private float usePitch;
    /** The steps of the packet of a 26.3+ server that is not whole yet, and what the last step event said of the next. */
    private final List<int[]> path = new ArrayList<>();
    private final List<SteppedPositionPath.Step> places = new ArrayList<>();
    private int stepTicks;
    private boolean stepMore;
    private boolean atOnce;
    private int stateId;
    /** Of the next click, dig or use. */
    private int sequence;
    private float[] point;
    private boolean diggingPending;
    /** When a status-only packet that changed nothing came: the bridge makes it of the tick end right behind; -1 = none. */
    private long idleAt = -1L;
    private int digAction;
    /** A teleport's answer whose position is the next event ({@link Protocols#confirmsWithPosition}). */
    private boolean confirmPending;
    private int confirmId;
    private int placeFace = Integer.MIN_VALUE;
    /** What the next respawn packet keeps; it names the game mode too, so the event right after it is none of its own. */
    private int respawnKeeps;
    private boolean respawned;
    /** Right after it: a speed is what the bridge remembers, not a packet. */
    private boolean speedOfRespawn;
    /** The last health packet said 0: the death that follows is its. */
    private boolean healthGone;
    long packets;
    /** Runs between two packets, never inside a pair that belongs together; null = nothing. */
    LongConsumer between;

    ModernEncoder(ModernWire wire, int clientProtocol, long seed, boolean record) {
        this.wire = wire;
        this.r = new Random(seed);
        this.record = record;
        // The checks read the system clock when a session begins; the simulation's starts at 0.
        this.offset = System.nanoTime();
        this.tickEnds = clientProtocol >= Protocols.V1_21_2 && wire.serverProtocol >= Protocols.V1_21_2;
        this.tellsKeys = clientProtocol >= Protocols.V1_21_2;
        this.useNamesRotation = Protocols.useNamesRotation(clientProtocol, wire.serverProtocol);
        if (record) {
            wire.session.recorders.setTraceSink(events((proxy, method, args) -> {
                note(got, method, args, 0L);
                return null;
            }));
        }
    }

    ConnectionEvents events() {
        return events(this);
    }

    private static ConnectionEvents events(InvocationHandler h) {
        return (ConnectionEvents) Proxy.newProxyInstance(ConnectionEvents.class.getClassLoader(),
                new Class<?>[]{ConnectionEvents.class}, h);
    }

    private static void note(List<String> list, Method method, Object[] args, long offset) {
        if (method.getDeclaringClass() == Object.class) {
            return;
        }
        StringBuilder b = new StringBuilder(64).append(method.getName());
        for (int i = 0; i < args.length; i++) {
            Object a = i == 0 ? (Object) ((Long) args[0] + offset) : args[i];
            b.append(' ').append(a instanceof int[] ? Arrays.toString((int[]) a)
                    : a instanceof long[] ? Arrays.toString((long[]) a)
                    : a instanceof double[] ? Arrays.toString((double[]) a) : String.valueOf(a));
        }
        list.add(b.toString());
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] a) {
        String name = method.getName();
        if (NOT_ON_THE_WIRE.contains(name) || name.equals("clientInput") && (int) a[1] > 0x7F
                || name.equals("serverSelfFlags") && (int) a[1] < 0 || name.equals("clientRawFields") && !written(a)
                || name.endsWith("EntityEffect") && ((int) a[1] != SimSelf.ID || (int) a[2] < 1)
                || name.equals("clientSteerVehicle") && wire.serverProtocol >= Protocols.V1_21_2
                || name.startsWith("serverTick") && !wire.has(PacketType.Play.Server.TICKING_STATE)
                || name.endsWith("EntityEffect") && (int) a[2] > EFFECTS_1_20 && wire.serverProtocol < Protocols.V1_20_5
                || name.equals("serverFireballMotion") && (boolean) a[2]
                && !wire.has(PacketType.Play.Server.PROJECTILE_POWER)) {
            return null;
        }
        if (name.equals("clientAbilities")) {
            a = new Object[]{a[0], (int) a[1] & 2};
        }
        if (name.equals("serverOwnMotion")) {
            a = motion(a);
            if ((boolean) a[1] && (double) a[2] == 0.0D && (double) a[3] == 0.0D && (double) a[4] == 0.0D) {
                return null; // less than the wire's smallest step: no push
            }
        }
        long t = (Long) a[0] + offset;
        if (diggingPending && !name.equals("digTarget")) {
            // No block looked up: still a START or FINISH on the wire.
            dig(t);
        }
        if (idleAt >= 0L && !(name.equals("clientTickDone") && idleAt == t)) {
            // Another time than the tick end's: the client's own (the contact with a wall changed).
            boolean ground = wire.session.context().self().onGround();
            position(PacketType.Play.Client.PLAYER_FLYING, idleAt, false, 0.0D, 0.0D, 0.0D, false, 0.0F, 0.0F, ground);
        }
        idleAt = -1L;
        if (wire.serverProtocol >= Protocols.V26_1 && name.equals("clientInteractEntity")) {
            if (!(boolean) a[2]) {
                return null; // one packet a click there, with the point
            }
            Vector3d at = packed(new Vector3d((float) a[3], (float) a[4], (float) a[5]));
            a = new Object[]{a[0], a[1], true, (float) at.x, (float) at.y, (float) at.z};
        }
        if (record) {
            note(sent, method, a, offset);
        }
        packets++;
        encode(name, t, a);
        if (between != null && !diggingPending && !confirmPending && idleAt < 0L && !WAITS_FOR_THE_NEXT.contains(name)) {
            between.accept(t);
        }
        return null;
    }

    /** The packets still waiting for the rest of their event. */
    void finish() {
        if (diggingPending) {
            dig(System.nanoTime());
        }
        wire.session.held.flushUse();
        wire.session.held.flushAnswer();
    }

    private void encode(String name, long t, Object[] a) {
        switch (name) {
            case "clientFlying":
                flying(t, (boolean) a[1], (double) a[2], (double) a[3], (double) a[4], (boolean) a[5], (float) a[6],
                        (float) a[7], (boolean) a[8]);
                break;
            case "clientUseRotation":
                if (useNamesRotation) {
                    useYaw = (float) a[4];
                    usePitch = (float) a[5];
                    break;
                }
                position(PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION, t, true, (double) a[1], (double) a[2],
                        (double) a[3], true, (float) a[4], (float) a[5], (boolean) a[6]);
                break;
            case "clientAttack":
                if (wire.serverProtocol >= Protocols.V26_1) {
                    in(PacketType.Play.Client.ATTACK, t, b -> varInt(b, (int) a[1]));
                } else {
                    in(PacketType.Play.Client.INTERACT_ENTITY, t, b -> {
                        varInt(b, (int) a[1]);
                        varInt(b, 1);
                        b.writeBoolean(false);
                    });
                }
                break;
            case "clientInteractEntity":
                interact(t, (int) a[1], (boolean) a[2], (float) a[3], (float) a[4], (float) a[5], 0);
                break;
            case "clientSwing":
                if (wire.has(PacketType.Play.Client.PUNCH)) {
                    in(PacketType.Play.Client.PUNCH, t, b -> {
                    });
                    break;
                }
                in(PacketType.Play.Client.ANIMATION, t, b -> varInt(b, 0));
                break;
            case "clientClickPoint":
                point = new float[]{(float) a[6], (float) a[7], (float) a[8]};
                break;
            case "clientBlockSequence":
                sequence = (int) a[1];
                break;
            case "clientOffhand":
                offhand(t, (int) a[1], (int) a[2], (int) a[3], (int) a[4], (int) a[5], (int) a[6], (int) a[7]);
                break;
            case "clientRawFields":
                raw = a;
                break;
            case "clientDigging":
                digAction = (int) a[1];
                if (digAction == ConnectionEvents.DIG_START || digAction == ConnectionEvents.DIG_FINISH) {
                    diggingPending = true;
                } else {
                    dig(t);
                }
                break;
            case "digTarget":
                wire.engine.mainHand = (int) a[5];
                if (raw == null) {
                    diggingPending = false;
                    dig(t, digAction, (int) a[1], (int) a[2], (int) a[3], 1);
                } else {
                    dig(t);
                }
                break;
            case "traceUsedItem":
                wire.engine.mainHand = (int) a[1];
                break;
            case "traceItemUse":
                wire.engine.use = (int) a[1];
                break;
            case "clientBlockPlace":
                placeFace = (int) a[1];
                if (placeFace == ConnectionEvents.PLACE_FACE_USE_ITEM) {
                    use(t, 0);
                }
                break;
            case "placeTarget":
                useOn(t, 0, (int) a[1], (int) a[2], (int) a[3], placeFace, (int) a[4] / 16.0F, (int) a[5] / 16.0F,
                        (int) a[6] / 16.0F);
                break;
            case "clientTransaction":
                in(PacketType.Play.Client.PONG, t, b -> b.writeInt((short) a[2]));
                break;
            case "clientKeepAlive":
                in(PacketType.Play.Client.KEEP_ALIVE, t, b -> b.writeLong((long) a[1]));
                break;
            case "clientTeleportConfirm":
                if (Protocols.confirmsWithPosition(wire.serverProtocol)) {
                    confirmPending = true;
                    confirmId = (int) a[1];
                    break;
                }
                in(PacketType.Play.Client.TELEPORT_CONFIRM, t, b -> varInt(b, (int) a[1]));
                break;
            case "clientHeldItemChange":
                in(PacketType.Play.Client.HELD_ITEM_CHANGE, t, b -> b.writeShort((int) a[1]));
                break;
            case "clientEntityAction":
                action(t, (int) a[1]);
                break;
            case "clientSteerVehicle":
                in(PacketType.Play.Client.STEER_VEHICLE, t, b -> {
                    b.writeFloat((float) a[1]);
                    b.writeFloat((float) a[2]);
                    b.writeByte(((boolean) a[3] ? 1 : 0) | ((boolean) a[4] ? 2 : 0));
                });
                break;
            case "clientInput":
                in(PacketType.Play.Client.PLAYER_INPUT, t, b -> b.writeByte((int) a[1]));
                break;
            case "clientWindowClick":
                in(PacketType.Play.Client.CLICK_WINDOW, t, b -> {
                    window(b, (int) a[1]);
                    varInt(b, stateId++);
                    b.writeShort((int) a[2]);
                    b.writeByte((int) a[3]);
                    varInt(b, (int) a[4]);
                    varInt(b, 0);
                    varInt(b, 0);
                });
                break;
            case "clientCloseWindow":
                in(PacketType.Play.Client.CLOSE_WINDOW, t, b -> window(b, (int) a[1]));
                break;
            case "clientAbilities":
                in(PacketType.Play.Client.PLAYER_ABILITIES, t, b -> b.writeByte((int) a[1]));
                break;
            case "clientStatus":
                in(PacketType.Play.Client.CLIENT_STATUS, t, b -> varInt(b, (int) a[1] == 0 ? 0 : 1));
                break;
            case "clientTickDone":
                in(PacketType.Play.Client.CLIENT_TICK_END, t, b -> { });
                break;
            default:
                server(name, t, a);
        }
    }

    private void server(String name, long t, Object[] a) {
        boolean remembered = speedOfRespawn;
        boolean components = wire.serverProtocol >= Protocols.V1_20_5;
        int firstEffect = wire.serverProtocol >= Protocols.V1_20_2 ? 1 : 0;
        speedOfRespawn = false;
        switch (name) {
            case "serverSelfFlags":
                ownByte(t, 0, (int) a[1]);
                break;
            case "serverSelfUse":
                ownByte(t, 8, (int) a[1]);
                break;
            case "serverEntityEffect":
                wire.send(PacketType.Play.Server.ENTITY_EFFECT, t, b -> {
                    varInt(b, (int) a[1]);
                    varInt(b, (int) a[2] - firstEffect);
                    if (components) {
                        varInt(b, (int) a[3]);
                    } else {
                        b.writeByte((int) a[3]);
                    }
                    varInt(b, 200);
                    b.writeByte(0);
                    b.writeZero(components ? 0 : 1); // no factor data
                }, null);
                break;
            case "serverRemoveEntityEffect":
                wire.send(PacketType.Play.Server.REMOVE_ENTITY_EFFECT, t, b -> {
                    varInt(b, (int) a[1]);
                    varInt(b, (int) a[2] - firstEffect);
                }, null);
                break;
            case "serverMovementSpeed":
                if (!remembered) {
                    speed(t, (double) a[1], (long[]) a[2], (long[]) a[3], (double[]) a[4], (int[]) a[5]);
                }
                break;
            case "serverOwnMotion": {
                Vector3d v = new Vector3d((double) a[2], (double) a[3], (double) a[4]);
                boolean adds = (boolean) a[1];
                boolean apart = adds && wire.serverProtocol >= Protocols.V26_4;
                if (!adds || apart) {
                    PacketType.Play.Server type = apart ? PacketType.Play.Server.ADD_ENTITY_MOTION
                            : PacketType.Play.Server.ENTITY_VELOCITY;
                    wire.send(type, t, b -> {
                        varInt(b, SimSelf.ID);
                        velocity(b, v);
                    }, null);
                }
                if (adds) {
                    explosion(t, v);
                }
                break;
            }
            case "serverWorldBorder":
                border(t, (int) a[1], (double) a[2], (double) a[3], (double) a[4], (double) a[5], (long) a[6],
                        (int) a[7]);
                break;
            case "serverTransaction":
                wire.session.packets.pings.make((short) a[2]);
                wire.send(new WrapperPlayServerPing((short) a[2]), t);
                break;
            case "serverKeepAlive":
                wire.send(new WrapperPlayServerKeepAlive((long) a[1]), t);
                break;
            case "serverTeleport":
                wire.send(new WrapperPlayServerPlayerPositionAndLook((int) a[1],
                        new Vector3d((double) a[2], (double) a[3], (double) a[4]),
                        new Vector3d((double) a[5], (double) a[6], (double) a[7]), (float) a[8], (float) a[9],
                        new RelativeFlag((int) a[10])), t);
                break;
            case "serverRotation":
                if (((int) a[3] & ConnectionEvents.ROTATION_LOOK_AT) != 0) {
                    wire.send(new WrapperPlayServerFacePlayer(WrapperPlayServerFacePlayer.EntitySection.EYES,
                            new Vector3d(1.0D, 2.0D, 3.0D), null), t);
                } else if (wire.has(PacketType.Play.Server.PLAYER_ROTATION)) {
                    wire.send(new WrapperPlayServerPlayerRotation((float) a[1], ((int) a[3] & 0x08) != 0, (float) a[2],
                            ((int) a[3] & 0x10) != 0), t);
                }
                break;
            case "serverTotemPop":
                wire.send(new WrapperPlayServerEntityStatus(SimSelf.ID, 35), t);
                break;
            case "serverUseDone":
                wire.send(new WrapperPlayServerEntityStatus(SimSelf.ID, 9), t);
                break;
            case "serverTickRate":
                wire.send(new WrapperPlayServerTickingState((float) a[1], (boolean) a[2]), t);
                break;
            case "serverTickSteps":
                wire.send(new WrapperPlayServerTickingStep((int) a[1]), t);
                break;
            case "serverGameMode":
                if (respawned) {
                    respawned = false;
                    speedOfRespawn = true;
                    break;
                }
                wire.send(new WrapperPlayServerChangeGameState(
                        WrapperPlayServerChangeGameState.Reason.CHANGE_GAME_MODE, (int) a[1]), t);
                break;
            case "serverRespawnKeeps":
                respawnKeeps = (int) a[1];
                break;
            case "serverRespawn":
                respawn(t, 0);
                respawned = true;
                break;
            case "serverHealth":
                healthGone = (float) a[1] <= 0.0F;
                wire.send(PacketType.Play.Server.UPDATE_HEALTH, t, b -> {
                    b.writeFloat((float) a[1]);
                    varInt(b, (int) a[2]);
                    b.writeFloat(5.0F);
                }, null);
                break;
            case "serverSelfDeath":
                if (!healthGone) {
                    wire.send(PacketType.Play.Server.ENTITY_METADATA, t, b -> {
                        varInt(b, SimSelf.ID);
                        b.writeByte(9); // LivingEntity.DATA_HEALTH_ID
                        varInt(b, 3); // a float
                        b.writeFloat(0.0F);
                        b.writeByte(0xFF);
                    }, null);
                }
                healthGone = false;
                break;
            case "serverAbilities": {
                int f = (int) a[1];
                wire.send(new WrapperPlayServerPlayerAbilities((f & 1) != 0, (f & 2) != 0, (f & 4) != 0, (f & 8) != 0,
                        (float) a[2], (float) a[3]), t);
                break;
            }
            case "serverCamera":
                wire.send(new WrapperPlayServerCamera((int) a[1]), t);
                break;
            case "serverOpenWindow":
                wire.send(PacketType.Play.Server.OPEN_WINDOW, t, b -> {
                    varInt(b, (int) a[1]);
                    varInt(b, 2);
                    byte[] title = "\"Chest\"".getBytes(StandardCharsets.UTF_8);
                    if (wire.serverProtocol >= Protocols.V1_20_3) {
                        b.writeByte(8); // an NBT string
                        b.writeByte(0);
                    }
                    b.writeByte(title.length);
                    b.writeBytes(title);
                }, null);
                break;
            case "serverCloseWindow":
                wire.send(new WrapperPlayServerCloseWindow((int) a[1]), t);
                break;
            case "serverHeldItemChange":
                wire.send(new WrapperPlayServerHeldItemChange((int) a[1]), t);
                break;
            case "serverSetSlot":
                wire.send(PacketType.Play.Server.SET_SLOT, t, b -> {
                    window(b, (int) a[1]);
                    varInt(b, stateId++);
                    b.writeShort((int) a[2]);
                    varInt(b, 0);
                }, null);
                break;
            case "serverWindowItems":
                wire.send(PacketType.Play.Server.WINDOW_ITEMS, t, b -> {
                    window(b, (int) a[1]);
                    varInt(b, stateId++);
                    varInt(b, 0);
                    varInt(b, 0);
                }, null);
                break;
            case "serverEntitySpawn":
                if ((int) a[2] == -1 && wire.serverProtocol < Protocols.V1_20_2) {
                    wire.send(new WrapperPlayServerSpawnPlayer((int) a[1], new UUID(3L, (int) a[1]),
                            new Vector3d((double) a[3], (double) a[4], (double) a[5]), 0.0F, 0.0F,
                            Collections.emptyList()), t);
                    break;
                }
                wire.send(new WrapperPlayServerSpawnEntity((int) a[1], new UUID(3L, (int) a[1]),
                        (int) a[2] == -1 ? EntityTypes.PLAYER : (int) a[2] == ConnectionEvents.SPAWN_END_CRYSTAL
                                ? EntityTypes.END_CRYSTAL : EntityTypes.ZOMBIE,
                        new Location((double) a[3], (double) a[4], (double) a[5], 0.0F, 0.0F), 0.0F, 0,
                        Vector3d.zero()), t);
                break;
            case "serverSpawnFireball":
                spawnFireball(t, (int) a[1], (int) a[2] == Fireballs.LARGE, new Vector3d((double) a[3], (double) a[4],
                        (double) a[5]), new Vector3d((double) a[6], (double) a[7], (double) a[8]));
                break;
            case "serverFireballMotion":
                fireballMotion(t, (int) a[1], (boolean) a[2], new Vector3d((double) a[3], (double) a[4], (double) a[5]));
                break;
            case "serverRocket":
                wire.send(new WrapperPlayServerSpawnEntity((int) a[1], new UUID(4L, (int) a[1]),
                        EntityTypes.FIREWORK_ROCKET, new Location(0.0D, 0.0D, 0.0D, 0.0F, 0.0F), 0.0F, 0,
                        Vector3d.zero()), t);
                wire.send(new WrapperPlayServerEntityMetadata((int) a[1], Collections.singletonList(
                        new EntityData<>(9, EntityDataTypes.OPTIONAL_INT, Optional.of(SimSelf.ID)))), t);
                break;
            case "serverEntityStartsAtOnce":
                atOnce = true;
                break;
            case "serverEntityStep":
                stepTicks = (int) a[2];
                stepMore = (boolean) a[3];
                break;
            case "serverEntityBody":
            case "serverEntityPushes":
            case "serverEntityBoat":
                break; // its spawn says it
            case "serverEntityDelta":
                delta(t, (int) a[1], (int) a[2], (int) a[3], (int) a[4], (boolean) a[5]);
                break;
            case "serverEntityRotation":
                wire.send(new WrapperPlayServerEntityRotation((int) a[1], 10.0F, 20.0F, (boolean) a[2]), t);
                break;
            case "serverEntityPosition":
                entityPosition(t, (int) a[1], new Vector3d((double) a[2], (double) a[3], (double) a[4]), (boolean) a[5],
                        (boolean) a[6]);
                break;
            case "serverEntityPose": {
                EntityPose pose = EntityPose.getById(ClientVersion.V_1_20_5, Math.floorMod((int) a[2], 16));
                wire.send(new WrapperPlayServerEntityMetadata((int) a[1], Collections.singletonList(
                        new EntityData<>(6, EntityDataTypes.ENTITY_POSE, pose))), t);
                break;
            }
            case "serverEntityShield":
                wire.send(new WrapperPlayServerEntityEquipment((int) a[1], Collections.singletonList(new Equipment(
                        EquipmentSlot.OFF_HAND, ItemStack.builder().type(ItemTypes.SHIELD).amount(1).build()))), t);
                wire.send(new WrapperPlayServerEntityMetadata((int) a[1], Collections.singletonList(new EntityData<>(
                        RaisedShields.FLAGS_INDEX, EntityDataTypes.BYTE, (byte) ((boolean) a[2] ? 3 : 0)))), t);
                break;
            case "serverEntityAttribute": {
                Attribute attribute = (int) a[2] == ConnectionEvents.ATTRIBUTE_SCALE ? Attributes.SCALE
                        : (int) a[2] == ConnectionEvents.ATTRIBUTE_BLOCK_RANGE ? Attributes.BLOCK_INTERACTION_RANGE
                        : Attributes.ENTITY_INTERACTION_RANGE;
                wire.send(new WrapperPlayServerUpdateAttributes((int) a[1], Collections.singletonList(
                        new WrapperPlayServerUpdateAttributes.Property(attribute, (double) a[3],
                                new ArrayList<>()))), t);
                break;
            }
            case "serverDestroyEntities":
                wire.send(new WrapperPlayServerDestroyEntities((int[]) a[1]), t);
                break;
            case "serverAttachEntity":
                wire.send(new WrapperPlayServerSetPassengers((int) a[2], new int[]{(int) a[1]}), t);
                break;
            default:
                throw new IllegalStateException("no packet for " + name);
        }
    }

    private void ownByte(long t, int index, int value) {
        wire.send(PacketType.Play.Server.ENTITY_METADATA, t, b -> {
            varInt(b, SimSelf.ID);
            b.writeByte(index);
            varInt(b, 0); // a byte
            b.writeByte(value);
            b.writeByte(0xFF);
        }, null);
    }

    private void speed(long t, double base, long[] most, long[] least, double[] amounts, int[] ops) {
        List<WrapperPlayServerUpdateAttributes.PropertyModifier> modifiers = new ArrayList<>();
        for (int i = 0; i < amounts.length; i++) {
            UUID id = new UUID(most[i], least[i]);
            WrapperPlayServerUpdateAttributes.PropertyModifier.Operation op =
                    WrapperPlayServerUpdateAttributes.PropertyModifier.Operation.VALUES[ops[i]];
            modifiers.add(wire.serverProtocol < Protocols.V1_21
                    ? new WrapperPlayServerUpdateAttributes.PropertyModifier(id, amounts[i], op)
                    : new WrapperPlayServerUpdateAttributes.PropertyModifier(id.equals(ClientSpeed.SPRINT)
                            ? ResourceLocation.minecraft("sprinting") : id.equals(ClientSpeed.FROST)
                            ? ResourceLocation.minecraft("powder_snow") : new ResourceLocation("plugin", "speed" + i),
                            amounts[i], op));
        }
        wire.send(new WrapperPlayServerUpdateAttributes(SimSelf.ID, Collections.singletonList(
                new WrapperPlayServerUpdateAttributes.Property(Attributes.MOVEMENT_SPEED, base, modifiers))), t);
    }

    private void border(long t, int action, double x, double z, double from, double to, long millis, int size) {
        long time = wire.serverProtocol >= Protocols.V1_21_11 ? millis / 50L : millis;
        wire.send(action == 0 ? new WrapperPlayServerWorldBorderSize(to)
                : action == 1 ? new WrapperPlayWorldBorderLerpSize(from, to, time)
                : action == 2 ? new WrapperPlayServerWorldBorderCenter(x, z)
                : new WrapperPlayServerInitializeWorldBorder(x, z, from, to, time, size, 5, 15), t);
    }

    /** The knockback of an explosion that breaks nothing, written as the release does up to it; the rest is not read. */
    private void explosion(long t, Vector3d push) {
        int particle = ParticleTypes.EXPLOSION.getId(wire.serverVersion.toClientVersion());
        wire.send(PacketType.Play.Server.EXPLOSION, t, b -> {
            b.writeDouble(1.0D);
            b.writeDouble(64.0D);
            b.writeDouble(1.0D);
            if (wire.serverProtocol < Protocols.V1_21_2) {
                b.writeFloat(4.0F);
                varInt(b, 0);
                b.writeFloat((float) push.getX());
                b.writeFloat((float) push.getY());
                b.writeFloat((float) push.getZ());
                varInt(b, 0);
                varInt(b, particle);
                varInt(b, particle);
            } else {
                if (wire.serverProtocol >= Protocols.V1_21_9) {
                    b.writeFloat(4.0F);
                    b.writeInt(0);
                }
                b.writeBoolean(true);
                if (wire.serverProtocol < Protocols.V26_4) {
                    b.writeDouble(push.getX());
                    b.writeDouble(push.getY());
                    b.writeDouble(push.getZ());
                }
                varInt(b, particle);
            }
            if (wire.serverProtocol >= Protocols.V26_4) {
                b.writeBoolean(true);
            }
            if (wire.serverProtocol < Protocols.V1_20_5) {
                b.writeZero(2); // the sound: its name and no range of its own
            } else {
                varInt(b, 1);
            }
            if (wire.serverProtocol >= Protocols.V1_21_9) {
                varInt(b, 0);
            }
            if (wire.serverProtocol == Protocols.V26_3) {
                b.writeBoolean(false);
            }
        }, null);
    }

    /** The event with the motion the client is left with after the wire. */
    private Object[] motion(Object[] a) {
        double x = (double) a[2];
        double y = (double) a[3];
        double z = (double) a[4];
        if ((boolean) a[1] && wire.serverProtocol < Protocols.V26_4) {
            return wire.serverProtocol >= Protocols.V1_21_2 ? a
                    : new Object[]{a[0], a[1], (double) (float) x, (double) (float) y, (double) (float) z};
        }
        ByteBuf b = Unpooled.buffer();
        velocity(b, new Vector3d(x, y, z));
        if (wire.serverProtocol >= Protocols.V1_21_9) {
            Vector3d v = LpVector3d.read(PacketWrapper.createUniversalPacketWrapper(b));
            return new Object[]{a[0], a[1], v.getX(), v.getY(), v.getZ()};
        }
        return new Object[]{a[0], a[1], b.readShort() / 8000.0D, b.readShort() / 8000.0D, b.readShort() / 8000.0D};
    }

    private void velocity(ByteBuf b, Vector3d v) {
        velocity(b, v, wire.serverProtocol);
    }

    static void velocity(ByteBuf b, Vector3d v, int serverProtocol) {
        if (serverProtocol >= Protocols.V1_21_9) {
            pack(b, v.getX(), v.getY(), v.getZ());
        } else {
            b.writeShort(eighths(v.getX()));
            b.writeShort(eighths(v.getY()));
            b.writeShort(eighths(v.getZ()));
        }
    }

    /** {@code ClientboundAddEntityPacket}: the speed before the rotations from 1.21.9 on, and last before that. */
    private void spawnFireball(long t, int id, boolean large, Vector3d at, Vector3d speed) {
        EntityType type = large ? EntityTypes.FIREBALL : EntityTypes.SMALL_FIREBALL;
        boolean early = wire.serverProtocol >= Protocols.V1_21_9;
        wire.send(PacketType.Play.Server.SPAWN_ENTITY, t, b -> {
            varInt(b, id);
            b.writeLong(5L);
            b.writeLong(id);
            varInt(b, type.getId(wire.serverVersion.toClientVersion()));
            b.writeDouble(at.getX());
            b.writeDouble(at.getY());
            b.writeDouble(at.getZ());
            if (early) {
                velocity(b, speed);
            }
            b.writeZero(3);
            varInt(b, 0);
            if (!early) {
                velocity(b, speed);
            }
        }, null);
    }

    private void fireballMotion(long t, int id, boolean power, Vector3d v) {
        if (power) {
            wire.send(new WrapperPlayServerProjectilePower(id, v.getX(), v.getY(), v.getZ()), t);
            return;
        }
        wire.send(PacketType.Play.Server.ENTITY_VELOCITY, t, b -> {
            varInt(b, id);
            velocity(b, v);
        }, null);
    }

    /** {@code ClientboundSetEntityMotionPacket} up to 1.21.8: in 1/8000, at most 3.9 blocks a tick. */
    private static int eighths(double v) {
        return (int) (Math.max(-3.9D, Math.min(3.9D, v)) * 8000.0D);
    }

    private void flying(long t, boolean pos, double x, double y, double z, boolean look, float yaw, float pitch,
                        boolean ground) {
        if (confirmPending) {
            confirmPending = false;
            in(PacketType.Play.Client.TELEPORT_CONFIRM, t, b -> {
                varInt(b, confirmId);
                b.writeDouble(x);
                b.writeDouble(y);
                b.writeDouble(z);
                b.writeFloat(yaw);
                b.writeFloat(pitch);
            });
            return;
        }
        if (tickEnds && !pos && !look && ground == wire.session.context().self().onGround()) {
            idleAt = t;
        } else {
            position(pos ? look ? PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION
                    : PacketType.Play.Client.PLAYER_POSITION : look ? PacketType.Play.Client.PLAYER_ROTATION
                    : PacketType.Play.Client.PLAYER_FLYING, t, pos, x, y, z, look, yaw, pitch, ground);
        }
    }

    private void position(PacketTypeCommon type, long t, boolean pos, double x, double y, double z, boolean look,
                          float yaw, float pitch, boolean ground) {
        in(type, t, b -> {
            if (pos) {
                b.writeDouble(x);
                b.writeDouble(y);
                b.writeDouble(z);
            }
            if (look) {
                b.writeFloat(yaw);
                b.writeFloat(pitch);
            }
            b.writeByte((ground ? 1 : 0) | (wire.serverProtocol >= Protocols.V1_21_2 && r.nextBoolean() ? 2 : 0));
        });
    }

    private void interact(long t, int id, boolean at, float x, float y, float z, int hand) {
        in(PacketType.Play.Client.INTERACT_ENTITY, t, b -> {
            varInt(b, id);
            if (wire.serverProtocol >= Protocols.V26_1) {
                varInt(b, hand);
                pack(b, x, y, z);
            } else if (at) {
                varInt(b, 2);
                b.writeFloat(x);
                b.writeFloat(y);
                b.writeFloat(z);
                varInt(b, hand);
            } else {
                varInt(b, 0);
                varInt(b, hand);
            }
            b.writeBoolean(r.nextBoolean());
        });
    }

    /** What is left of a vector after 26.1's packed form of it (15 bits an axis), read as the client packed it. */
    private static Vector3d packed(Vector3d v) {
        ByteBuf b = Unpooled.buffer();
        pack(b, v.x, v.y, v.z);
        return LpVector3d.read(PacketWrapper.createUniversalPacketWrapper(b));
    }

    /** {@code LpVec3.write} for a point on an entity (PacketEvents' own needs a newer Netty than a 1.8 server's). */
    private static void pack(ByteBuf b, double x, double y, double z) {
        double max = Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z)));
        if (max < 3.051944088384301E-5D) {
            b.writeByte(0);
            return;
        }
        long scale = (long) Math.ceil(max);
        boolean more = scale > 3L;
        long bits = (more ? scale & 3L | 4L : scale) | axis(x / scale) << 3 | axis(y / scale) << 18
                | axis(z / scale) << 33;
        b.writeByte((int) bits);
        b.writeByte((int) (bits >> 8));
        b.writeInt((int) (bits >> 16));
        if (more) {
            varInt(b, (int) (scale >> 2));
        }
    }

    private static long axis(double v) {
        return Math.round((v * 0.5D + 0.5D) * 32766.0D);
    }

    private void offhand(long t, int kind, int item, int use, int x, int y, int z, int face) {
        if (kind == ConnectionEvents.OFFHAND_SWAP) {
            wire.engine.mainHand = item;
        } else {
            wire.engine.offHand = item;
        }
        wire.engine.use = use;
        switch (kind) {
            case ConnectionEvents.OFFHAND_SWING:
                in(PacketType.Play.Client.ANIMATION, t, b -> varInt(b, 1));
                break;
            case ConnectionEvents.OFFHAND_USE:
                use(t, 1);
                break;
            case ConnectionEvents.OFFHAND_USE_ON:
                useOn(t, 1, x, y, z, face, 0.5F, 1.0F, 0.5F);
                break;
            case ConnectionEvents.OFFHAND_INTERACT:
                interact(t, x, false, 0.0F, 0.0F, 0.0F, 1);
                break;
            default:
                dig(t, SWAP_WITH_OFFHAND, 0, 0, 0, 0);
        }
    }

    private void use(long t, int hand) {
        // What the item does is told only here; the server's own item did the same when it was used on a block.
        wire.session.used.onBlock(wire.engine, null, hand == 1 ? ServerEngine.SLOT_OFFHAND : wire.session.heldSlot(), t);
        in(PacketType.Play.Client.USE_ITEM, t, b -> {
            varInt(b, hand);
            varInt(b, sequence);
            if (wire.serverProtocol >= Protocols.V1_21) {
                b.writeFloat(useYaw);
                b.writeFloat(usePitch);
            }
        });
        sequence = 0;
    }

    private void useOn(long t, int hand, int x, int y, int z, int face, float cx, float cy, float cz) {
        in(PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT, t, b -> {
            varInt(b, hand);
            block(b, x, y, z);
            varInt(b, face);
            b.writeFloat(point == null ? cx : point[0]);
            b.writeFloat(point == null ? cy : point[1]);
            b.writeFloat(point == null ? cz : point[2]);
            b.writeBoolean(false);
            if (wire.serverProtocol >= Protocols.V1_21_2) {
                b.writeBoolean(false);
            }
            varInt(b, sequence);
        });
        point = null;
        sequence = 0;
    }

    /** Whether a packet carries the fields: a click on a block has none of them, sneaking none from 1.21.6 on. */
    private boolean written(Object[] a) {
        int kind = (int) a[1];
        int action = (int) a[2];
        return kind == ConnectionEvents.RAW_DIG || kind == ConnectionEvents.RAW_ENTITY_ACTION && action != 2
                && action != 5 && (action > 2 || wire.serverProtocol < Protocols.V1_21_6);
    }

    private void dig(long t) {
        diggingPending = false;
        if (digAction > ConnectionEvents.DIG_RELEASE_USE_ITEM || raw == null) {
            dig(t, digAction, 0, 0, 0, 0);
        } else {
            dig(t, digAction, (int) raw[3], (int) raw[4], (int) raw[5], (int) raw[6]);
        }
    }

    private void dig(long t, int action, int x, int y, int z, int face) {
        in(PacketType.Play.Client.PLAYER_DIGGING, t, b -> {
            // 26.3 has a CHANGE_DESTROY_DIRECTION right after START_DESTROY_BLOCK, 26.4 a CANCEL_USE_ITEM.
            varInt(b, action + (wire.serverProtocol >= Protocols.V26_3 && action > 0 ? 1 : 0)
                    - (wire.serverProtocol < Protocols.V26_4 && action == SWAP_WITH_OFFHAND ? 1 : 0));
            block(b, x, y, z);
            b.writeByte(face);
            varInt(b, sequence);
        });
        sequence = 0;
    }

    private void action(long t, int action) {
        boolean keysSneak = wire.serverProtocol >= Protocols.V1_21_6;
        if (keysSneak && action < 2) {
            if (!tellsKeys) { // ViaBackwards makes the keys of an older client's sneak; the others' said it
                in(PacketType.Play.Client.PLAYER_INPUT, t,
                        b -> b.writeByte(action == ConnectionEvents.ACTION_START_SNEAKING ? InputKeys.SHIFT : 0));
            }
            return;
        }
        int id = action == ConnectionEvents.ACTION_OPEN_HORSE_INVENTORY ? 7 : action;
        in(PacketType.Play.Client.ENTITY_ACTION, t, b -> {
            varInt(b, SimSelf.ID);
            varInt(b, keysSneak ? id - 2 : id);
            varInt(b, 0);
        });
    }

    /** The player's entity id of the simulation. */
    private static final class SimSelf {
        static final int ID = com.rajozost.anticheat.replay.SimulatedClient.SELF;
    }

    /** 26.4 left out the seed's hash and whether it is a debug world. */
    private void respawn(long t, int mode) {
        wire.send(PacketType.Play.Server.RESPAWN, t, b -> {
            varInt(b, 0); // up to 1.20.4 a name, an empty one
            byte[] world = "minecraft:overworld".getBytes(StandardCharsets.UTF_8);
            varInt(b, world.length);
            b.writeBytes(world);
            if (wire.serverProtocol < Protocols.V26_4) {
                b.writeLong(5L);
            }
            b.writeByte(mode);
            b.writeByte(wire.serverProtocol >= Protocols.V26_3 ? 0 : -1); // no earlier game mode
            if (wire.serverProtocol < Protocols.V26_4) {
                b.writeBoolean(false);
            }
            b.writeBoolean(false);
            if (wire.serverProtocol < Protocols.V1_20_2) {
                b.writeByte(respawnKeeps);
            }
            b.writeBoolean(false);
            varInt(b, 0);
            if (wire.serverProtocol >= Protocols.V1_21_2) {
                varInt(b, 63);
            }
            if (wire.serverProtocol >= Protocols.V1_20_2) {
                b.writeByte(respawnKeeps);
            }
        }, null);
    }

    private void delta(long t, int id, int dx, int dy, int dz, boolean ground) {
        if (stepTicks > 0) {
            path.add(new int[]{stepTicks, dx, dy, dz});
            stepTicks = 0;
            if (stepMore) {
                return;
            }
        }
        boolean rotates = r.nextBoolean();
        List<int[]> steps = new ArrayList<>(path);
        path.clear();
        boolean restarts = atOnce;
        atOnce = false;
        // Half of them have been read by another plugin's listener first.
        boolean read = r.nextBoolean();
        wire.send(rotates ? PacketType.Play.Server.ENTITY_RELATIVE_MOVE_AND_ROTATION
                : PacketType.Play.Server.ENTITY_RELATIVE_MOVE, t, b -> {
            varInt(b, id);
            if (Protocols.statesSteps(wire.serverProtocol)) {
                varInt(b, (ground ? 1 : 0) | steps.size() << 1);
            }
            if (!steps.isEmpty() && Protocols.statesStart(wire.serverProtocol)) {
                b.writeBoolean(restarts);
            }
            for (int[] step : steps) {
                varInt(b, step[0]);
                b.writeShort(step[1]);
                b.writeShort(step[2]);
                b.writeShort(step[3]);
            }
            if (steps.isEmpty()) {
                b.writeShort(dx);
                b.writeShort(dy);
                b.writeShort(dz);
            }
            if (rotates) {
                b.writeShort(r.nextInt());
            }
            if (!Protocols.statesSteps(wire.serverProtocol)) {
                b.writeBoolean(ground);
            }
        }, !read ? null : event -> {
            if (rotates) {
                new WrapperPlayServerEntityRelativeMoveAndRotation(event);
            } else {
                new WrapperPlayServerEntityRelativeMove(event);
            }
        });
    }

    private void entityPosition(long t, int id, Vector3d at, boolean base, boolean ground) {
        if (stepTicks > 0) {
            places.add(new SteppedPositionPath.Step(at, stepTicks));
            stepTicks = 0;
            if (!stepMore) {
                wire.send(new WrapperPlayServerEntityPositionSync(id, new SteppedPositionPath(new ArrayList<>(places),
                        atOnce), 10.0F, 20.0F, ground), t);
                places.clear();
                atOnce = false;
            }
            return;
        }
        if (wire.serverProtocol < Protocols.V1_21_2) {
            wire.send(new WrapperPlayServerEntityTeleport(id, at, 10.0F, 20.0F, ground), t);
        } else if (base) {
            wire.send(new WrapperPlayServerEntityPositionSync(id, new EntityPositionData(at, Vector3d.zero(), 10.0F,
                    20.0F), ground), t);
        } else {
            wire.send(new WrapperPlayServerEntityTeleport(id, new EntityPositionData(at, Vector3d.zero(), 10.0F, 20.0F),
                    new RelativeFlag(0), ground), t);
        }
    }

    private void in(PacketTypeCommon type, long t, ModernWire.Body body) {
        wire.receive(type, t, body);
    }

    /** A container id: a VarInt from 1.21.2, a byte before. */
    private void window(ByteBuf b, int id) {
        if (wire.serverProtocol >= Protocols.V1_21_2) {
            varInt(b, id);
        } else {
            b.writeByte(id);
        }
    }

    private static void block(ByteBuf b, int x, int y, int z) {
        b.writeLong((x & 0x3FFFFFFL) << 38 | (z & 0x3FFFFFFL) << 12 | y & 0xFFFL);
    }

    private static void varInt(ByteBuf b, int v) {
        ByteBufHelper.writeVarInt(b, v);
    }
}
