package com.rajozost.anticheat.replay;

/**
 * Binary trace format, version 1. Big-endian ({@link java.io.DataOutputStream}).
 *
 * <pre>
 * header : int magic 'ACTR' | short version | utf playerName | long uuidMost | long uuidLeast | utf comment
 * record : byte type | long nanos | type-specific payload (see {@link TraceWriter})
 * end    : byte TYPE_END
 * </pre>
 *
 * Records mirror {@link com.rajozost.anticheat.core.ConnectionEvents} one to one, so a trace replays into the core
 * exactly as the live connection did. New record types may be added; existing ones never change meaning (bump the
 * version instead).
 */
public final class TraceFormat {

    public static final int MAGIC = 0x41435452; // "ACTR"
    public static final short VERSION = 1;

    public static final byte TYPE_END = 0;
    public static final byte CLIENT_FLYING = 1;
    public static final byte CLIENT_ATTACK = 2;
    public static final byte CLIENT_SWING = 3;
    public static final byte CLIENT_ENTITY_ACTION = 4;
    public static final byte CLIENT_TRANSACTION = 5;
    public static final byte CLIENT_KEEP_ALIVE = 6;
    public static final byte CLIENT_DIGGING = 7;
    public static final byte CLIENT_BLOCK_PLACE = 8;
    public static final byte CLIENT_HELD_ITEM_CHANGE = 9;
    public static final byte CLIENT_WINDOW_CLICK = 10;
    public static final byte CLIENT_CLOSE_WINDOW = 11;
    public static final byte CLIENT_STATUS = 12;
    public static final byte SERVER_TRANSACTION = 20;
    public static final byte SERVER_KEEP_ALIVE = 21;
    public static final byte SERVER_SPAWN_PLAYER = 22;
    public static final byte SERVER_ENTITY_RELATIVE_MOVE = 23;
    public static final byte SERVER_ENTITY_TELEPORT = 24;
    public static final byte SERVER_DESTROY_ENTITIES = 25;
    public static final byte SERVER_PLAYER_POS_LOOK = 26;
    public static final byte SERVER_RESPAWN = 27;
    public static final byte SERVER_GAME_MODE = 28;
    public static final byte SERVER_JOIN_GAME = 29;
    public static final byte SERVER_ATTACH_ENTITY = 30;
    public static final byte SERVER_CAMERA = 31;
    /** Trace-only record (not a packet): see {@code ConnectionEvents.traceSelfState}. */
    public static final byte TRACE_SELF_STATE = 40;
    public static final byte SERVER_ENTITY_VELOCITY = 32;
    public static final byte SERVER_EXPLOSION = 33;
    public static final byte SERVER_ENTITY_EFFECT = 34;
    public static final byte SERVER_REMOVE_ENTITY_EFFECT = 35;
    public static final byte SERVER_OPEN_WINDOW = 36;
    public static final byte SERVER_CLOSE_WINDOW = 37;
    public static final byte SERVER_HELD_ITEM_CHANGE = 38;
    public static final byte SERVER_SET_SLOT = 39;
    /** Platform record (not a packet): see {@code ConnectionEvents.digTarget}. */
    public static final byte DIG_TARGET = 41;
    /** Trace-only record (not a packet): see {@code ConnectionEvents.traceItemUse}. */
    public static final byte TRACE_ITEM_USE = 42;
    public static final byte SERVER_WINDOW_ITEMS = 43;
    /** Platform record (not a packet): see {@code ConnectionEvents.placeTarget}. */
    public static final byte PLACE_TARGET = 44;
    public static final byte SERVER_SELF_DEATH = 45;
    /** Trace-only record (not a packet): see {@code ConnectionEvents.traceBlock}. */
    public static final byte TRACE_BLOCK = 46;
    public static final byte SERVER_ABILITIES = 47;
    /** {@code S20} for the own entity, movement speed only: see {@code ConnectionEvents.serverMovementSpeed}. */
    public static final byte SERVER_MOVEMENT_SPEED = 48;
    /** Platform record (not a packet): see {@code ConnectionEvents.serverFishBite}. */
    public static final byte SERVER_FISH_BITE = 49;
    /** {@code S06 UpdateHealth}: float health, unsigned byte food (from 2026-11-19). */
    public static final byte SERVER_HEALTH = 50;
    /** {@code C0B} RIDING_JUMP: int boost (from 2026-11-22). */
    public static final byte CLIENT_RIDING_JUMP = 51;
    /** {@code C0C SteerVehicle}: float strafe, float forward, byte flags (1 jump, 2 unmount) (from 2026-11-22). */
    public static final byte CLIENT_STEER_VEHICLE = 52;
    /**
     * {@code C02 UseEntity} INTERACT or INTERACT_AT: int entity id, byte at (0/1), and for INTERACT_AT three floats
     * (the hit point relative to the entity) (from 2026-11-22).
     */
    public static final byte CLIENT_INTERACT_ENTITY = 53;
    /** {@code C13 PlayerAbilities}: byte flags (1 invulnerable, 2 flying, 4 may fly, 8 creative) (from 2026-11-22). */
    public static final byte CLIENT_ABILITIES = 54;
    /** {@code long rttNanos, long ageNanos}: the server-list ping before the join (PingSpoofE). */
    public static final byte STATUS_PING = 55;
    /** {@code short itemId}: the 1.8 item id a {@code C0E} carries, -1 for empty; precedes its click (from 2026-11-23). */
    public static final byte CLIENT_CLICKED_ITEM = 56;
    /** {@code long rttNanos}: the keep-alive round trip before JoinGame (PingSpoofF, from 2026-11-23). */
    public static final byte JOIN_PING = 57;
    /** {@code short actionNumber}: the action number a {@code C0E} carries; precedes its click (from 2026-11-23). */
    public static final byte CLIENT_CLICK_ACTION = 58;
    /**
     * {@code byte kind, int a, b, c, d, e}: raw C07/C08/C0B fields; precedes the packet's record (from 2026-11-23).
     * Kind 4 is a {@code C18} spectate on its own (from 2026-12-22).
     */
    public static final byte CLIENT_RAW_FIELDS = 59;
    /** {@code byte kind, int hookId, b, c, d}: a signal about the own fishing hook (from 2026-11-24). */
    public static final byte SERVER_FISH_SIGNAL = 60;
    /** {@code int entityId}: a cancelled attack on an entity only this client has (from 2026-11-29). */
    public static final byte CLIENT_HIDDEN_ATTACK = 61;
    /** {@code int entityId, short type, int x, y, z}: {@code S0F} spawn of a mob, 1.8 type id (from 2026-12-11). */
    public static final byte SERVER_SPAWN_MOB = 62;
    /**
     * {@code short protocol}: the client's protocol when it is not 47 (1.7 = 4/5); first record (from 2026-12-13), and
     * again when a proxy names the real version after the join (from 2026-12-20).
     */
    public static final byte CLIENT_VERSION = 63;
    /**
     * Trace-only record (not a packet): {@code utf check, byte confirmed, int count, float magnitude, int pingMillis,
     * utf detail}, a live flag for the staff viewer (from 2026-12-16). See {@code ConnectionEvents.traceFlag}.
     */
    public static final byte TRACE_FLAG = 64;

    /** {@code short itemId, short data}: the held item of a {@code C08} item use; precedes it (from 2026-12-19). */
    public static final byte TRACE_USED_ITEM = 65;

    /**
     * {@code short flags}: {@code S1C} watcher index 0 for the own entity, the server's echo of its flags (from
     * 2026-12-19). Every trace starts with one carrying -1 (a marker: the stream reports them).
     */
    public static final byte SERVER_SELF_FLAGS = 66;

    /**
     * {@code int entityId, short flags}: watcher index 0 of another tracked player, from its spawn (when not 0) and
     * each {@code S1C} carrying it (from 2026-12-20; 1.14+ viewers show a sneaking player crouched).
     */
    public static final byte SERVER_ENTITY_FLAGS = 67;

    /**
     * No payload: the translator ends each tick of this 1.21.2+ client with a flying packet (ViaVersion 5.13+ on the
     * server); right after {@link #CLIENT_VERSION} (from 2026-12-20). See {@code ConnectionEvents.clientTickEnd}.
     */
    public static final byte CLIENT_TICK_END = 68;

    /**
     * {@code double x, y, z, float yaw, pitch, boolean onGround}: a {@code C06} ViaVersion wrote before a 1.21+ client's
     * use-item packet (from 2026-12-20), and from 2026-12-22 also the one a 1.17-1.20.6 client sends itself before each
     * use-item packet. See {@code ConnectionEvents.clientUseRotation}.
     */
    public static final byte CLIENT_USE_ROTATION = 69;

    /**
     * {@code byte action, double centerX, centerZ, oldDiameter, newDiameter, long lerpMillis, int worldSize}: an
     * {@code S44} world border packet, actions 0-3 (from 2026-12-20). See {@code ConnectionEvents.serverWorldBorder}.
     */
    public static final byte SERVER_WORLD_BORDER = 70;

    /**
     * Trace-only record (not a packet): {@code byte kind, int chunkX, int chunkZ}, a chunk column loaded, unloaded or
     * a new client world (from 2026-12-21). See {@code ConnectionEvents.traceChunk}.
     */
    public static final byte TRACE_CHUNK = 71;

    /**
     * Trace-only record (not a packet): {@code int entityId, double minX, minY, minZ, maxX, maxY, maxZ}, the box the
     * client may show an entity in that a trace or replay segment starts with, right after its spawn (from 2026-12-22).
     * See {@code ConnectionEvents.traceEntityView}.
     */
    public static final byte TRACE_ENTITY_VIEW = 72;

    /**
     * {@code short flags}: a 1.21.2+ client's {@code PLAYER_INPUT} keys, read before ViaVersion; with bit 8 set no
     * packet but the keys held when the stream starts reporting them (from 2026-12-22). See
     * {@code ConnectionEvents.clientInput}.
     */
    public static final byte CLIENT_INPUT = 73;

    /**
     * {@code int settings}: the options of ViaVersion on the server ({@code ViaSettings} bits); right after
     * {@link #CLIENT_VERSION} (from 2026-12-22). See {@code ConnectionEvents.clientViaSettings}.
     */
    public static final byte CLIENT_VIA_SETTINGS = 74;

    /**
     * {@code int entityId, boolean onGround}: an {@code S16} rotation-only packet (from 2026-12-22; before, it was a
     * {@link #SERVER_ENTITY_RELATIVE_MOVE} of 0). See {@code ConnectionEvents.serverEntityRotation}.
     */
    public static final byte SERVER_ENTITY_ROTATION = 75;

    /**
     * {@code int protocol}: the server's own protocol when it is not 1.8.8's 47; first record, before
     * {@link #CLIENT_VERSION} (from 2026-12-22). See {@code ConnectionEvents.serverVersion}.
     */
    public static final byte SERVER_VERSION = 76;

    /**
     * Trace-only record (not a packet): {@code boolean reset, int x0, short y0, int z0, int x1, short y1, int z1}, the
     * box of cells the platform scans around the player from now on; a cell in it with no {@code TRACE_BLOCK} is air;
     * {@code reset}: all blocks known before are void (from 2026-12-22). See
     * {@code ConnectionEvents.traceScan}.
     */
    public static final byte TRACE_SCAN = 77;

    /**
     * {@code float speed}: the attack speed ViaVersion on the server writes into this 1.9+ client's own {@code S20}s;
     * right after {@link #CLIENT_VERSION} and {@link #CLIENT_TICK_END} when it does (from 2026-12-22). See
     * {@code ConnectionEvents.serverViaAttackSpeed}.
     */
    public static final byte SERVER_VIA_ATTACK_SPEED = 78;

    /**
     * {@code byte windowId, short slot, int item}: the item of a hotbar stack in window 0 ({@code id << 16 | data},
     * data 0 with durability, -1 empty), right before the {@code S2F} or {@code S30} that sends it (from 2026-12-22).
     * See {@code ConnectionEvents.serverSlotItem}.
     */
    public static final byte SERVER_SLOT_ITEM = 79;

    /**
     * {@code int id, double x, y, z, vx, vy, vz, float yaw, pitch, int relativeFlags}: a modern server's teleport (from
     * 2026-12-22). See {@code ConnectionEvents.serverTeleport}.
     */
    public static final byte SERVER_TELEPORT = 80;

    /** {@code int id}: the client confirmed a teleport (from 2026-12-22). See {@code ConnectionEvents.clientTeleportConfirm}. */
    public static final byte CLIENT_TELEPORT_CONFIRM = 81;

    /** {@code float rate, boolean frozen} (from 2026-12-22). See {@code ConnectionEvents.serverTickRate}. */
    public static final byte SERVER_TICK_RATE = 82;

    /** {@code int steps} (from 2026-12-22). See {@code ConnectionEvents.serverTickSteps}. */
    public static final byte SERVER_TICK_STEPS = 83;

    /**
     * {@code int entityId, byte type, int fixedX, fixedY, fixedZ, short speedX, speedY, speedZ}: an {@code S0E} object,
     * its raw 1.8 type and the packet's speed shorts, from 2026-12-22: fireballs (63 large, 64 small, 66 wither skull;
     * the speed is the acceleration times 8000, their {@code S12}s are {@link #SERVER_ENTITY_VELOCITY}) and, for 1.9+
     * clients, end crystals (51). From 2026-12-28 for every client boats (1), minecarts (10), end crystals and armor
     * stands (78). See {@code ConnectionEvents.serverSpawnObject}.
     */
    public static final byte SERVER_SPAWN_OBJECT = 84;

    /**
     * {@code int id, int type, double x, y, z}: a modern server's spawn (from 2026-12-22). See
     * {@code ConnectionEvents.serverEntitySpawn}.
     */
    public static final byte SERVER_ENTITY_SPAWN = 85;

    /**
     * {@code int id, short dx, dy, dz, boolean onGround}: a modern server's relative move in 1/4096 blocks (from
     * 2026-12-22). See {@code ConnectionEvents.serverEntityDelta}.
     */
    public static final byte SERVER_ENTITY_DELTA = 86;

    /**
     * {@code int id, double x, y, z, boolean base, boolean onGround}: a modern server's position of an entity (from
     * 2026-12-22). See {@code ConnectionEvents.serverEntityPosition}.
     */
    public static final byte SERVER_ENTITY_POSITION = 87;

    /** {@code int id, byte pose} (from 2026-12-22). See {@code ConnectionEvents.serverEntityPose}. */
    public static final byte SERVER_ENTITY_POSE = 88;

    /** {@code int id, byte attribute, double value} (from 2026-12-22). See {@code ConnectionEvents.serverEntityAttribute}. */
    public static final byte SERVER_ENTITY_ATTRIBUTE = 89;

    /**
     * {@code byte kind, short item, byte use, int x, y, z, byte face}: the off hand on a modern server (from 2026-12-22).
     * See {@code ConnectionEvents.clientOffhand}.
     */
    public static final byte CLIENT_OFFHAND = 90;

    /**
     * {@code float yaw, pitch, byte flags}: a modern server's rotation of the player without a teleport (from
     * 2026-12-22). See {@code ConnectionEvents.serverRotation}.
     */
    public static final byte SERVER_ROTATION = 91;

    /**
     * {@code boolean adds, double x, y, z}: a modern server's motion for the player (from 2026-12-28). See {@code
     * ConnectionEvents.serverOwnMotion}.
     */
    public static final byte SERVER_OWN_MOTION = 92;

    /** {@code byte kept}: what the next respawn keeps (from 2026-12-22). See {@code ConnectionEvents.serverRespawnKeeps}. */
    public static final byte SERVER_RESPAWN_KEEPS = 96;

    /**
     * {@code boolean offHand, int x, y, z, byte face, float cursorX, cursorY, cursorZ}: the exact point of a right click
     * on a block (from 2026-12-22). See {@code ConnectionEvents.clientClickPoint}.
     */
    public static final byte CLIENT_CLICK_POINT = 93;

    /** Nothing: a totem of this player's popped (from 2026-12-22). See {@code ConnectionEvents.serverTotemPop}. */
    public static final byte SERVER_TOTEM_POP = 94;

    /** {@code int sequence}: a block prediction's number (from 2026-12-22). See {@code ConnectionEvents.clientBlockSequence}. */
    public static final byte CLIENT_BLOCK_SEQUENCE = 95;

    /**
     * {@code int id, byte ticks, boolean more}: the entity's next move is a step (26.3+ servers, from 2026-12-22). See
     * {@code ConnectionEvents.serverEntityStep}.
     */
    public static final byte SERVER_ENTITY_STEP = 97;

    /**
     * {@code int id, byte width, height, int x, short y, int z, byte facing}: a painting or an item frame (from
     * 2026-12-25). See {@code ConnectionEvents.serverSpawnHanging}.
     */
    public static final byte SERVER_SPAWN_HANGING = 98;

    /**
     * {@code long readNanos, byte peer, long writtenNanos, long inOrderSince, int rttMicros, int queuedBytes}: a reading
     * of the connection's socket (from 2026-12-26). See {@code ConnectionEvents.socketSample}.
     */
    public static final byte SOCKET_SAMPLE = 99;

    /**
     * {@code int entityId, byte kind, float width, height, speed, step, jump, double gravity} (from 2026-12-31; 100 to 103 were
     * kept free since 2026-12-22). See {@code ConnectionEvents.serverVehicle}.
     */
    public static final byte SERVER_VEHICLE = 100;
    /** {@code double x, y, z, float yaw, pitch}. See {@code ConnectionEvents.clientVehicleMove}. */
    public static final byte CLIENT_VEHICLE_MOVE = 101;
    /** {@code double x, y, z, float yaw, pitch}. See {@code ConnectionEvents.serverVehicleMove}. */
    public static final byte SERVER_VEHICLE_MOVE = 102;
    /** {@code int entityId, double x, y, z}. See {@code ConnectionEvents.serverVehicleMotion}. */
    public static final byte SERVER_VEHICLE_MOTION = 103;

    /**
     * {@code byte slot}: the hotbar stack in the {@code S2F} or {@code S30} that follows has Knockback (from
     * 2026-12-26). See {@code ConnectionEvents.serverSlotKnockback}.
     */
    public static final byte SERVER_SLOT_KNOCKBACK = 104;

    /**
     * {@code int item}: the stack the {@code C08} that follows names (from 2026-12-27). See {@code
     * ConnectionEvents.clientUsedStack}.
     */
    public static final byte CLIENT_USED_STACK = 105;

    /**
     * {@code byte action, int decoyId, int realId, int value}: a copy of a player only this client is shown (from
     * 2026-12-27). See {@code ConnectionEvents.serverDecoy}.
     */
    public static final byte SERVER_DECOY = 106;

    /** {@code int id, byte size} (from 2026-12-28). See {@code ConnectionEvents.serverSlimeSize}. */
    public static final byte SERVER_SLIME_SIZE = 107;

    /** {@code byte slots} (from 2026-12-28). See {@code ConnectionEvents.serverChestSlots}. */
    public static final byte SERVER_CHEST_SLOTS = 108;

    /** {@code int id, boolean baby} (from 2026-12-28). See {@code ConnectionEvents.serverMobBaby}. */
    public static final byte SERVER_MOB_BABY = 109;

    /** {@code int id, byte yaw, pitch} (from 2026-12-28). See {@code ConnectionEvents.serverEntityLook}. */
    public static final byte SERVER_ENTITY_LOOK = 110;

    /** {@code int id, byte cue} (from 2026-12-28). See {@code ConnectionEvents.serverEntityCue}. */
    public static final byte SERVER_ENTITY_CUE = 111;

    /**
     * No payload: a 1.21.2+ client's {@code CLIENT_TICK_END} (from 2026-12-28). See
     * {@code ConnectionEvents.clientTickDone}.
     */
    public static final byte CLIENT_TICK_DONE = 112;

    /** {@code byte action, int x, short y, int z, short state} (from 2026-12-28). See {@code ConnectionEvents.serverBlockBait}. */
    public static final byte SERVER_BLOCK_BAIT = 113;

    /** {@code byte flags}: the item use a modern server has of the player (from 2026-12-28), {@code USE_FLAG}s. */
    public static final byte SERVER_SELF_USE = 114;
    /**
     * {@code int entityId, double x, y, z, float halfWidth, float height}: an entity that may push the client's player
     * (from 2026-12-28). See {@code ConnectionEvents.serverEntityBody}.
     */
    public static final byte SERVER_ENTITY_BODY = 115;

    /** {@code int entityId}: a rocket that carries the client's glide (from 2026-12-29). See {@code ConnectionEvents.serverRocket}. */
    public static final byte SERVER_ROCKET = 116;
    /** {@code int block, float speed, float hardness, byte flags} (from 2026-12-29). See {@code ConnectionEvents.digSpeed}. */
    public static final byte DIG_SPEED = 117;
    /** No payload (from 2026-12-29). See {@code ConnectionEvents.serverTransactionWaits}. */
    public static final byte SERVER_TRANSACTION_WAITS = 118;
    /** {@code byte flags} (from 2026-12-29). See {@code ConnectionEvents.serverOffhandTotem}. */
    public static final byte SERVER_OFFHAND_TOTEM = 119;
    /** {@code byte flags} (from 2026-12-29). See {@code ConnectionEvents.serverHotbarItems}. */
    public static final byte SERVER_HOTBAR_ITEMS = 120;
    /** No payload (from 2026-12-29). See {@code ConnectionEvents.serverUseDone}. */
    public static final byte SERVER_USE_DONE = 121;
    /** {@code int id} (from 2026-12-29). See {@code ConnectionEvents.serverEntityStartsAtOnce}. */
    public static final byte SERVER_ENTITY_STARTS_AT_ONCE = 122;
    /**
     * {@code int id, byte type, double x, y, z, double speedX, speedY, speedZ} (from 2026-12-30). See {@code
     * ConnectionEvents.serverSpawnFireball}.
     */
    public static final byte SERVER_SPAWN_FIREBALL = 123;
    /** {@code int id, bool power, double x, y, z} (from 2026-12-30). See {@code ConnectionEvents.serverFireballMotion}. */
    public static final byte SERVER_FIREBALL_MOTION = 124;
    /**
     * {@code short state, boxes, boxes outline, float friction, speed, jump, byte fluid, int traits}, boxes as
     * {@code byte count} and six doubles each (from 2026-12-30). Trace-only: see {@code ConnectionEvents.traceBlockState}.
     */
    public static final byte TRACE_BLOCK_STATE = 125;
    /** {@code int x, y, z} (from 2026-12-30). See {@code ConnectionEvents.serverPiston}. */
    public static final byte SERVER_PISTON = 126;
    /** No payload (from 2026-12-30). See {@code ConnectionEvents.serverRodPull}. */
    public static final byte SERVER_ROD_PULL = 127;
    /** {@code int entityId} (from 2026-12-30). See {@code ConnectionEvents.serverEntityPushes}. */
    public static final byte SERVER_ENTITY_PUSHES = -128;
    /** {@code int entityId, float halfWidth} (from 2026-12-30). See {@code ConnectionEvents.serverEntityBoat}. */
    public static final byte SERVER_ENTITY_BOAT = -127;
    /** {@code int entityId} (from 2026-12-31). See {@code ConnectionEvents.serverVehicleTeleport}. */
    public static final byte SERVER_VEHICLE_TELEPORT = -126;
    /** {@code boolean menu} (from 2026-12-31). See {@code ConnectionEvents.serverWindowKind}. */
    public static final byte SERVER_WINDOW_KIND = -125;
    /** {@code byte action, byte place, int x, short y, int z} (from 2026-12-31). See {@code ConnectionEvents.serverOreBait}. */
    public static final byte SERVER_ORE_BAIT = -124;
    /** {@code long slots, byte real} (from 2027-01-01). See {@code ConnectionEvents.serverSpareTotems}. */
    public static final byte SERVER_SPARE_TOTEMS = -123;
    /** {@code int id, boolean up} (from 2026-12-31). See {@code ConnectionEvents.serverEntityShield}. */
    public static final byte SERVER_ENTITY_SHIELD = -122;

    private TraceFormat() {
    }
}
