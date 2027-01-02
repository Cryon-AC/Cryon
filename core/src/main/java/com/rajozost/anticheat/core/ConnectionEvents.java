package com.rajozost.anticheat.core;

/**
 * The normalized packet contract between a platform adapter and the core. Every method corresponds to one packet as
 * seen on the wire for one player connection, in wire order, and must be called on that connection's network thread.
 *
 * <p>Inbound methods are named {@code client*}, outbound methods {@code server*}. Positions in outbound entity
 * packets are the protocol's fixed-point values (1/32 block), exactly as written, because the client rebuilds its
 * view of other players from those integers. {@code nanos} is {@link System#nanoTime()} when the packet was read or
 * written by the network layer.
 *
 * <p>The same contract is what traces record and replay, so anything a check needs must arrive through here.
 */
public interface ConnectionEvents {

    int ACTION_START_SNEAKING = 0;
    int ACTION_STOP_SNEAKING = 1;
    int ACTION_START_SPRINTING = 3;
    int ACTION_STOP_SPRINTING = 4;
    /** {@code C0B OPEN_INVENTORY}: the 1.8.9 client sends it only for the inventory key while riding a horse. */
    int ACTION_OPEN_HORSE_INVENTORY = 6;
    /** The client opened its elytra (1.9+, on a modern server). */
    int ACTION_START_GLIDING = 8;

    int GAME_MODE_SURVIVAL = 0;
    int GAME_MODE_CREATIVE = 1;
    int GAME_MODE_ADVENTURE = 2;
    int GAME_MODE_SPECTATOR = 3;

    /** {@code C07 PlayerDigging} status values, as on the wire in 1.8. */
    int DIG_START = 0;
    int DIG_ABORT = 1;
    int DIG_FINISH = 2;
    int DIG_DROP_STACK = 3;
    int DIG_DROP_ITEM = 4;
    int DIG_RELEASE_USE_ITEM = 5;
    /**
     * 26.4+ {@code CANCEL_USE_ITEM}: the pause menu opened over an item in use, which ends the use as a release does
     * but shoots or throws nothing. Sent between two ticks, and without the slot first.
     */
    int DIG_CANCEL_USE_ITEM = 6;

    /** {@code C16 ClientStatus} action sent by the death screen's respawn button. */
    int STATUS_PERFORM_RESPAWN = 0;

    /** {@code C16 ClientStatus} action sent each time the player opens their own inventory (1.8 client). */
    int STATUS_OPEN_INVENTORY = 2;

    /** {@code C08 BlockPlacement} face sent when the client uses its held item without targeting a block. */
    int PLACE_FACE_USE_ITEM = 255;

    /**
     * What the held item does on a {@code C08} item use, as the server saw it when the packet arrived (see
     * {@link #traceItemUse}). Unknown when no {@code traceItemUse} came before the {@code C08} (older traces).
     */
    int USE_UNKNOWN = -1;
    /** Nothing that the client keeps using: no item, a block, a snowball, a rod, a splash potion, a bow without arrows. */
    int USE_NONE = 0;
    /** A sword: blocks until released, for 72000 ticks. */
    int USE_BLOCK = 1;
    /** A bow with arrows (or in creative): drawn until released. */
    int USE_BOW = 2;
    /** Food the player can eat, a drinkable potion or milk: used for 32 ticks, until the server says it finished. */
    int USE_CONSUME = 3;
    /**
     * Food at a hunger level where client and server may disagree whether it can be eaten, and a brush, whose use the
     * client may end without a word.
     */
    int USE_UNCLEAR = 4;
    /**
     * Modern servers (from 2026-12-30): used until released or done, with the slowdown of any use, if the client starts
     * to: a shield, a crossbow, food at such a level, an item on cooldown. Sure once the server says so ({@link
     * #serverSelfUse}).
     */
    int USE_HELD = 5;
    /**
     * Modern servers (from 2026-12-30): as {@link #USE_UNCLEAR}, for an item whose {@code use_effects} (1.21.11+) slow
     * its player to another share of the keys than a fifth: this plus the share in percent.
     */
    int USE_PACE = 10;

    /** {@code C03}-{@code C06}. Position is feet position; {@code hasPos}/{@code hasLook} say which fields were sent. */
    void clientFlying(long nanos, boolean hasPos, double x, double y, double z,
                      boolean hasLook, float yaw, float pitch, boolean onGround);

    /** {@code C02 UseEntity} with action ATTACK. */
    void clientAttack(long nanos, int entityId);

    /** {@code C0A Animation} (arm swing). */
    void clientSwing(long nanos);

    /** {@code C07 PlayerDigging}; {@code action} is the raw status ({@code DIG_*} constants). */
    void clientDigging(long nanos, int action);

    /**
     * {@code C08 BlockPlacement}; {@code face} is the raw face id, {@link #PLACE_FACE_USE_ITEM} for a use-item click
     * (sword block, eating, bow).
     */
    void clientBlockPlace(long nanos, int face);

    /** {@code C0B EntityAction}; {@code action} uses the {@code ACTION_*} constants (other values are passed through). */
    void clientEntityAction(long nanos, int action);

    /** {@code C0F ConfirmTransaction}. */
    void clientTransaction(long nanos, int windowId, short actionId, boolean accepted);

    /** {@code C00 KeepAlive}. */
    void clientKeepAlive(long nanos, long id);

    /** {@code S32 ConfirmTransaction}. */
    void serverTransaction(long nanos, int windowId, short actionId, boolean accepted);

    /** {@code S00 KeepAlive}. */
    void serverKeepAlive(long nanos, long id);

    /** {@code S0C SpawnPlayer}. */
    void serverSpawnPlayer(long nanos, int entityId, int fixedX, int fixedY, int fixedZ);

    /**
     * The protocol the client joined with, when it is not 1.8's 47 (ViaRewind: 4 or 5 for 1.7). Before every other
     * record of a session or trace; a trace without it is a 1.8 client (recorded from 2026-12-13). Behind a proxy with
     * ViaVersion on it, once more when the proxy names the client's own version a moment after the join (from
     * 2026-12-20); the checks follow it from that packet on.
     */
    default void clientVersion(long nanos, int protocol) {
    }

    /**
     * Not a packet, a fact of the connection: the protocol of the server itself ({@code Protocols}) when it is not
     * 1.8.8's 47. Before every other record of a session or trace, before {@link #clientVersion}; a trace without it
     * comes from a 1.8.8 server (from 2026-12-22, {@code docs/design/multi-server-version.md}).
     */
    default void serverVersion(long nanos, int protocol) {
    }

    /** {@link #serverSpawnObject}: an end crystal. */
    int OBJECT_ENDER_CRYSTAL = 51;

    /**
     * {@code S0E SpawnObject}: {@code type} is the packet's own 1.8 object type, not an {@code EntityList} id. Sent for
     * a fireball (63 large, 64 small, 66 wither skull), a boat, an end crystal and, from 2026-12-28, a minecart and an
     * armor stand (before, boats only to a 1.8 client and crystals only to a 1.9+ one). {@code speed*} are the
     * packet's shorts, for a fireball its acceleration times 8000, all 0 when the packet carried none (no shooter, a
     * crystal). Recorded from 2026-12-22.
     */
    default void serverSpawnObject(long nanos, int entityId, int type, int fixedX, int fixedY, int fixedZ, int speedX,
                                   int speedY, int speedZ) {
    }

    /**
     * {@code S10 SpawnPainting}, or an item frame's {@code S0E}: hung in block {@code x, y, z} (the one before the wall),
     * the picture facing {@code facing} (0 south, 1 west, 2 north, 3 east). {@code width} and {@code height} are the
     * painting's in blocks, 0 for an item frame, -1 for a picture no 1.8 client knows (it shows one of its own choice).
     */
    default void serverSpawnHanging(long nanos, int entityId, int width, int height, int x, int y, int z, int facing) {
    }

    /** {@code S0F SpawnMob}: {@code type} is the 1.8 {@code EntityList} id (recorded from 2026-12-11). */
    default void serverSpawnMob(long nanos, int entityId, int type, int fixedX, int fixedY, int fixedZ) {
    }

    /**
     * {@code S15}/{@code S17} entity relative move (with or without look). Deltas are in 1/32 block. Traces before
     * 2026-12-22 carry {@code S16} here too, as a move of 0 ({@link #serverEntityRotation} since).
     */
    void serverEntityRelativeMove(long nanos, int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround);

    /**
     * {@code S16} rotation-only packet (from 2026-12-22). It restarts the client's interpolation, towards the server
     * position up to 1.14.4 and towards the shown position or the running target on later releases
     * ({@code Protocols.rotationOnly}). By default it is the move of 0 older traces carry.
     */
    default void serverEntityRotation(long nanos, int entityId, boolean onGround) {
        serverEntityRelativeMove(nanos, entityId, 0, 0, 0, onGround);
    }

    /** {@code S18 EntityTeleport}. */
    void serverEntityTeleport(long nanos, int entityId, int fixedX, int fixedY, int fixedZ, boolean onGround);

    /**
     * {@code ClientboundAddEntityPacket} of a modern server (from 2026-12-22), whose position is in blocks.
     * {@code type}: -1 for a player, else the entity type's id in the server's own protocol ({@link #serverVersion}).
     */
    default void serverEntitySpawn(long nanos, int entityId, int type, double x, double y, double z) {
    }

    /**
     * An entity of a modern server that may push the client's own player or stand in its way (from 2026-12-28): written
     * with its spawn, and again when its size changes, with the place the server last gave it. Its later places come as
     * {@link #serverEntityDelta} and {@link #serverEntityPosition}, its scale as {@link #ATTRIBUTE_SCALE}. Other players
     * need none: their {@link #serverEntitySpawn} says as much.
     */
    default void serverEntityBody(long nanos, int entityId, double x, double y, double z, double halfWidth,
                                  double height) {
    }

    /** Right after its {@link #serverEntityBody}: it only pushes, as another player does (from 2026-12-30). */
    default void serverEntityPushes(long nanos, int entityId) {
    }

    /**
     * Right after its {@link #serverEntityBody}, which holds all it pushes: it is a boat, whose own box is this wide and
     * stands in the client's way (from 2026-12-30).
     */
    default void serverEntityBoat(long nanos, int entityId, double halfWidth) {
    }

    /**
     * A fireball that a modern server shows the client ({@code ClientboundAddEntityPacket}; from 2026-12-30), instead of
     * a {@link #serverEntitySpawn}. {@code type} as in {@link #serverSpawnObject}: 63 large, 64 small, 66 wither skull.
     * The position is in blocks, {@code speed*} what the packet carries, in blocks per tick: up to 1.20.6 the direction
     * it speeds up in, later its motion. Its later places come as {@link #serverEntityDelta} and
     * {@link #serverEntityPosition}.
     */
    default void serverSpawnFireball(long nanos, int entityId, int type, double x, double y, double z, double speedX,
                                     double speedY, double speedZ) {
    }

    /**
     * The motion a modern server gives such a fireball ({@code ClientboundSetEntityMotionPacket}, blocks per tick), or
     * with {@code power} what each tick adds to it from now on ({@code ClientboundProjectilePowerPacket}): a vector up
     * to 1.20.6, later how much along the motion, in {@code x} alone. From 2026-12-30.
     */
    default void serverFireballMotion(long nanos, int entityId, boolean power, double x, double y, double z) {
    }

    /**
     * {@code ClientboundMoveEntityPacket} with a position, of a modern server (from 2026-12-22). Deltas are in 1/4096
     * block, added to the entity's last position rounded to 1/4096 on every axis that moves
     * ({@code VecDeltaCodec.decode}). One without a position is {@link #serverEntityRotation}.
     */
    default void serverEntityDelta(long nanos, int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround) {
    }

    /**
     * An entity's position in blocks from a modern server (from 2026-12-22). {@code base}: the following
     * {@link #serverEntityDelta}s add to it ({@code ClientboundEntityPositionSyncPacket}; {@code
     * ClientboundTeleportEntityPacket} up to 1.21.1). A 1.21.2+ teleport only moves the shown entity: vanilla sends it to
     * a vehicle's riders ({@code handleTeleportEntity} leaves the position codec alone).
     */
    default void serverEntityPosition(long nanos, int entityId, double x, double y, double z, boolean base,
                                      boolean onGround) {
    }

    /**
     * The entity's next {@link #serverEntityDelta} or {@link #serverEntityPosition} is a step of {@code ticks} ticks, as
     * a 26.3+ server states every move ({@code VecDelta.Stepped}, {@code PositionPath.Stepped}; from 2026-12-22).
     * {@code more}: the step after it is of the same packet. Without this event the packet states no ticks.
     */
    default void serverEntityStep(long nanos, int entityId, int ticks, boolean more) {
    }

    /**
     * Before the first {@link #serverEntityStep} of a packet: its steps start at once, as a 26.4+ server says of an
     * entity that was hit or pushed ({@code startImmediately}; from 2026-12-29).
     */
    default void serverEntityStartsAtOnce(long nanos, int entityId) {
    }

    /** {@link #serverEntityPose}: the {@code net.minecraft.world.entity.Pose} ids that change a player's box. */
    int POSE_STANDING = 0;
    int POSE_FALL_FLYING = 1;
    int POSE_SLEEPING = 2;
    int POSE_SWIMMING = 3;
    int POSE_SPIN_ATTACK = 4;
    int POSE_CROUCHING = 5;
    int POSE_DYING = 7;

    /**
     * The pose a modern server's metadata gives an entity, which decides its box: a client does not work out another
     * player's pose itself ({@code RemotePlayer.updatePlayerPose} is empty). From 2026-12-22.
     */
    default void serverEntityPose(long nanos, int entityId, int pose) {
    }

    /**
     * A modern server shows this client that another player lifts a shield, or has it up no more: a transaction follows.
     * From 2026-12-31.
     */
    default void serverEntityShield(long nanos, int entityId, boolean up) {
    }

    /** {@link #serverEntityAttribute}: {@code entity_interaction_range}, how far this client may hit an entity. */
    int ATTRIBUTE_ENTITY_RANGE = 0;
    /** {@link #serverEntityAttribute}: {@code scale}, which multiplies a living entity's box and eye height. */
    int ATTRIBUTE_SCALE = 1;
    /** {@link #serverEntityAttribute}: {@code block_interaction_range}, how far this client may click a block. */
    int ATTRIBUTE_BLOCK_RANGE = 2;
    /** {@link #serverEntityAttribute}: {@code step_height}, how high this client steps up without a jump. */
    int ATTRIBUTE_STEP_HEIGHT = 3;
    /** {@link #serverEntityAttribute}: {@code sneaking_speed}, what a sneak leaves of the keys (1.21+: Swift Sneak). */
    int ATTRIBUTE_SNEAKING_SPEED = 4;
    /** {@link #serverEntityAttribute}: {@code water_movement_efficiency} (1.21+: Depth Strider). */
    int ATTRIBUTE_WATER_EFFICIENCY = 5;
    /** {@link #serverEntityAttribute}: {@code movement_efficiency} on slow blocks (1.21+: Soul Speed). */
    int ATTRIBUTE_MOVEMENT_EFFICIENCY = 6;
    /** {@link #serverEntityAttribute}: {@code gravity}. */
    int ATTRIBUTE_GRAVITY = 7;
    /** {@link #serverEntityAttribute}: {@code jump_strength}. */
    int ATTRIBUTE_JUMP_STRENGTH = 8;
    /** {@link #serverEntityAttribute}: {@code air_drag_modifier} (26.2+), as the two below from 2026-12-28. */
    int ATTRIBUTE_AIR_DRAG = 9;
    /** {@link #serverEntityAttribute}: {@code friction_modifier} (26.2+). */
    int ATTRIBUTE_FRICTION = 10;
    /** {@link #serverEntityAttribute}: {@code bounciness} (26.2+). */
    int ATTRIBUTE_BOUNCINESS = 11;
    /** {@link #serverEntityAttribute}: {@code attack_speed}, how fast an attack charges (from 2026-12-28). */
    int ATTRIBUTE_ATTACK_SPEED = 12;
    /** {@link #serverEntityAttribute}: {@code block_break_speed}, times which a dig goes. */
    int ATTRIBUTE_BLOCK_BREAK_SPEED = 13;
    /** {@link #serverEntityAttribute}: {@code mining_efficiency}, what the Efficiency in the hand adds (1.21+). */
    int ATTRIBUTE_MINING_EFFICIENCY = 14;
    /** {@link #serverEntityAttribute}: {@code submerged_mining_speed}: a dig's with the eyes in water (1.21+). */
    int ATTRIBUTE_SUBMERGED_MINING_SPEED = 15;
    /** One more than the last {@code ATTRIBUTE_}. */
    int ATTRIBUTES = 16;

    /**
     * The value of an entity's attribute after its modifiers, from {@code ClientboundUpdateAttributesPacket} of a modern
     * server (from 2026-12-22). The client applies no modifiers of its own: equipment and creative mode reach it here.
     */
    default void serverEntityAttribute(long nanos, int entityId, int attribute, double value) {
    }

    /** {@code S13 DestroyEntities}. */
    void serverDestroyEntities(long nanos, int[] entityIds);

    /** {@code S08 PlayerPosLook} sent to this player. {@code relativeFlags} is the protocol bit set. */
    void serverPlayerPosLook(long nanos, double x, double y, double z, float yaw, float pitch, int relativeFlags);

    /**
     * {@link #serverPlayerPosLook} of a modern server ({@link #serverVersion}): with the id the client confirms
     * ({@link #clientTeleportConfirm}) and the motion it sets ({@code vx, vy, vz}, blocks per tick; 1.21.2+).
     * {@code relativeFlags} is the protocol's bit set: 1.8's five bits, then 5-7 for each motion axis and 8 for a
     * motion turned with the rotation.
     */
    default void serverTeleport(long nanos, int id, double x, double y, double z, double vx, double vy, double vz,
                                float yaw, float pitch, int relativeFlags) {
    }

    /**
     * {@link #serverRotation}: the client turns to look at a point ({@code ClientboundPlayerLookAtPacket}) and sends no
     * packet for it; {@code yaw} and {@code pitch} are 0.
     */
    int ROTATION_LOOK_AT = 0x01;

    /**
     * A modern server set the player's rotation without a teleport (from 2026-12-22): {@code
     * ClientboundPlayerRotationPacket} (1.21.2+), which the client answers with a movement packet in its new rotation at
     * once, outside its ticks; or {@link #ROTATION_LOOK_AT}. {@code flags} may also hold
     * {@code PlayerContext.RELATIVE_YAW} and {@code RELATIVE_PITCH} (1.21.9+: added to the client's own).
     */
    default void serverRotation(long nanos, float yaw, float pitch, int flags) {
    }

    /**
     * {@code ACCEPT_TELEPORTATION} (1.9+): the client handled the teleport with this id. Vanilla sends its position
     * right after it, with nothing between ({@code ClientPacketListener.handleMovePlayer}, 1.21.11).
     */
    default void clientTeleportConfirm(long nanos, int id) {
    }

    /**
     * {@code ClientboundTickingStatePacket} (1.20.3+; {@code /tick}, and at each join and world change): the client
     * ticks every {@code max(50 ms, 1 s / rate)}, and every 50 ms while {@code frozen} (from 2026-12-22,
     * {@link com.rajozost.anticheat.core.latency.TickRate}).
     */
    default void serverTickRate(long nanos, float rate, boolean frozen) {
    }

    /** {@code ClientboundTickingStepPacket}: a frozen client runs this many ticks normally (from 2026-12-22). */
    default void serverTickSteps(long nanos, int steps) {
    }

    /** {@link #serverRespawnKeeps}: the new player entity has the old one's attribute modifiers. */
    int RESPAWN_KEEPS_ATTRIBUTES = 1;
    /** {@link #serverRespawnKeeps}: it has the old one's data, last sent keys and sprint flag. */
    int RESPAWN_KEEPS_DATA = 2;

    /**
     * Right before {@link #serverRespawn} on a 1.19.3+ server: what that packet lets the client keep, the
     * {@code RESPAWN_KEEPS} bits of {@code ClientboundRespawnPacket.dataToKeep} (from 2026-12-22). A vanilla server keeps
     * the data in a world change and not after a death. Without it the release alone decides
     * ({@code Protocols.respawnKeepsKeys}).
     */
    default void serverRespawnKeeps(long nanos, int kept) {
    }

    /** {@code S07 Respawn} (death respawn or world change). */
    void serverRespawn(long nanos);

    /**
     * This player died: {@code S19 EntityStatus} 3 for its own entity, {@code S1C EntityMetadata} for its own entity
     * with health (index 6) at or below 0, or {@code S06 UpdateHealth} with health at or below 0. Each sets the client's
     * health to 0; the first one is the death. The client's {@code EntityPlayer.onDeath} sets its motion (0.1 up, 0.1 along {@code attackedAtYaw}) and
     * shrinks its box to 0.2, and {@code isMovementBlocked} zeroes its input until {@link #serverRespawn}.
     */
    void serverSelfDeath(long nanos);

    /**
     * {@code S19 EntityStatus} 9 for this player: the server finished its meal (from 2026-12-29, modern servers a day
     * later: there the own flag byte that ends the use as well follows a tick after it). The client
     * stops whatever use it is in when it processes it ({@code EntityPlayer.onItemUseFinish}); the {@code S2F} of the
     * eaten stack comes up to some ticks later. The server counts the 32 ticks of a meal in the client's flying packets
     * ({@code EntityPlayer.l}) from the first {@code C08} of a stack on, so neither its own ticks nor the client's last
     * {@code C08} tell when it ends.
     */
    default void serverUseDone(long nanos) {
    }

    /**
     * Not a packet: the platform saw the server write the bite splash ({@code S29 random.splash}) at this player's own
     * fishing hook, right before that sound packet. The client hears the bite once it handled the packet.
     */
    void serverFishBite(long nanos);

    /**
     * The game mode the client switches to: from {@code S01 JoinGame}, {@code S07 Respawn} (sent right after
     * {@link #serverRespawn}) and {@code S2B ChangeGameState} reason 3. Uses the {@code GAME_MODE_*} constants.
     */
    void serverGameMode(long nanos, int gameMode);

    /** {@code S01 JoinGame}: the entity id of this connection's own player. */
    void serverJoinGame(long nanos, int selfEntityId);

    /**
     * {@code S1B AttachEntity} that is not a leash: {@code entityId} now rides {@code vehicleId}, or dismounted when
     * {@code vehicleId} is -1.
     */
    void serverAttachEntity(long nanos, int entityId, int vehicleId);

    /**
     * {@code S43 Camera}: the client renders through {@code entityId} (its own id to return). While the camera is on
     * another entity the client sends no flying packets but still clicks, from that entity's eyes (client reference
     * M1).
     */
    void serverCamera(long nanos, int entityId);

    /**
     * Not a packet: the attacker's position and look as last reported, written when a trace starts mid-session so the
     * replay knows them before the first full movement packet. Never called from the wire.
     */
    void traceSelfState(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround);

    /**
     * {@code S12 EntityVelocity}. Velocity as the raw protocol shorts, in 1/8000 block per tick. Sent for the own
     * player and, from 2026-12-22, for a fireball {@link #serverSpawnObject} announced. From 2026-12-28 for the mobs a
     * 1.7 client has too, with the motion of the {@link #serverSpawnMob} right after it.
     */
    void serverEntityVelocity(long nanos, int entityId, int velX, int velY, int velZ);

    /**
     * A modern server's motion for the own player, as exact as the client reads it (from 2026-12-28): {@code
     * ClientboundSetEntityMotionPacket}, which replaces the client's motion, or with {@code adds} the knockback of a
     * {@code ClientboundExplodePacket}, which the client adds to it. Blocks per tick.
     */
    default void serverOwnMotion(long nanos, boolean adds, double x, double y, double z) {
    }

    /** {@code S27 Explosion}: only the player motion fields, which the client adds to its own motion. */
    void serverExplosion(long nanos, float motionX, float motionY, float motionZ);

    /**
     * {@code S1D EntityEffect}; {@code effectId} is the potion id, {@code amplifier} 0 for level I. A modern server's
     * effects keep the numbers they had up to 1.20.1: counted from 1.
     */
    void serverEntityEffect(long nanos, int entityId, int effectId, int amplifier);

    /** {@code S1E RemoveEntityEffect}. */
    void serverRemoveEntityEffect(long nanos, int entityId, int effectId);

    /** {@code C09 HeldItemChange}: the hotbar slot (0-8) the client now holds. */
    void clientHeldItemChange(long nanos, int slot);

    /** {@code C0E ClickWindow}; {@code mode} is the raw 1.8 click mode (0 click, 1 shift, 2 number key, ...). */
    void clientWindowClick(long nanos, int windowId, int slot, int button, int mode);

    /** {@code C0D CloseWindow}. */
    void clientCloseWindow(long nanos, int windowId);

    /** {@code C16 ClientStatus}; {@code action} is the raw 1.8 value ({@link #STATUS_OPEN_INVENTORY} and others). */
    void clientStatus(long nanos, int action);

    /**
     * The window the {@code S2D} that follows opens is a chest of {@code slots} slots, 9 in a row (from 2026-12-28); not
     * sent for any other window. Sent right before {@link #serverOpenWindow}.
     */
    default void serverChestSlots(long nanos, int slots) {
    }

    /**
     * Whose the window is that the {@code S2D} that follows opens (from 2026-12-31): {@code menu}: a plugin made it, as an
     * NPC's menu; false: a block's or an entity's. Sent for every window the server announces to its plugins. Once a
     * connection has had one, a window without it came from a plugin's own packet, and is a menu too.
     */
    default void serverWindowKind(long nanos, boolean menu) {
    }

    /** {@code S2D OpenWindow}: a container window (chest, furnace, ...) opened by the server. */
    void serverOpenWindow(long nanos, int windowId);

    /**
     * {@code S2E CloseWindow}: the server closed the open window. Also a packet that puts another screen in its place,
     * which the client does without a {@code C0D} (the sign editor {@code S36}, a book).
     */
    void serverCloseWindow(long nanos, int windowId);

    /** {@code S09 HeldItemChange}: the server set the hotbar slot the client holds. */
    void serverHeldItemChange(long nanos, int slot);

    /**
     * Not a packet: what the held item does when used ({@link #USE_NONE} ... {@link #USE_PACE}), from the server's
     * inventory, food level and game mode. The platform calls it directly before every {@code clientBlockPlace} with
     * {@link #PLACE_FACE_USE_ITEM}; it applies to that packet only.
     */
    void traceItemUse(long nanos, int kind);

    /** {@code S2F SetSlot}: the server replaced the stack in {@code slot} of window {@code windowId} (-1 = cursor). */
    void serverSetSlot(long nanos, int windowId, int slot);

    /** {@code S30 WindowItems}: the server replaced every stack of window {@code windowId}. */
    void serverWindowItems(long nanos, int windowId);

    /**
     * Not a packet: what a {@code C07} START or FINISH dug, written by the platform right after that packet. {@code x,
     * y, z} is the packet's block position, {@code blockId} the 1.8 block id there in the server's world (-1 if the
     * chunk is not loaded), {@code itemId} the 1.8 item id the player holds (0 for an empty hand) and
     * {@code efficiency} that item's Efficiency level.
     */
    void digTarget(long nanos, int x, int y, int z, int blockId, int itemId, int efficiency);

    /** {@link #digSpeed}: the block drops something when the held item breaks it. */
    int DIG_DROPS = 1;
    /** {@link #digSpeed}: it would for an empty hand too. */
    int DIG_DROPS_BY_HAND = 2;

    /**
     * Not a packet: how a modern server says the held item breaks the block of a START or FINISH, right before its {@link
     * #digTarget} (whose 1.8 ids say nothing there); missing if it could not be read. {@code block} is the server's
     * number of the block, {@code speed} the item's on it before the player's attributes and effects (1: a hand's), {@code
     * hardness} the block's (-1: it cannot be broken), {@code flags} the {@code DIG_} bits. From 2026-12-28.
     */
    default void digSpeed(long nanos, int block, float speed, float hardness, int flags) {
    }

    /**
     * Not a packet: where a {@code C08} that targets a block points, written by the platform right after every
     * {@code clientBlockPlace} whose face is not {@link #PLACE_FACE_USE_ITEM}. {@code x, y, z} is the packet's block
     * position; {@code cursorX/Y/Z} the cursor bytes as on the wire (hit point inside the block, in 1/16 block, 0-255).
     */
    void placeTarget(long nanos, int x, int y, int z, int cursorX, int cursorY, int cursorZ);

    /**
     * Not a packet, traces only: the server world's block state ({@code id << 4 | data}, as 1.8 sends it) at
     * {@code x, y, z} near the traced player, written by the platform when the cell is first scanned and whenever it
     * changes. Lets a replay rebuild the collision world the movement checks need. Live connections never get it. On a
     * modern server the state is the client's one of a {@code BlockTable}, named by {@link #traceBlockState} before, or
     * {@link #STATE_UNKNOWN}.
     */
    default void traceBlock(long nanos, int x, int y, int z, int state) {
    }

    /** {@link #traceBlock} on a modern server: a block whose shape is not known. */
    int STATE_UNKNOWN = 0xFFFF;

    /**
     * Not a packet, traces only: what {@code state} is in the {@code BlockTable} of a modern server (which differs from
     * one release to the next), before the first {@link #traceBlock} that has it and again after each
     * {@link #traceScan} with {@code reset} (from 2026-12-30). The rest as {@code BlockTable} gives it.
     */
    default void traceBlockState(long nanos, int state, double[] boxes, double[] outline, float friction, float speed,
                                 float jump, int fluid, int traits) {
    }

    /** {@link #traceChunk}: the client drops the column ({@code S21}, ground-up with no sections). */
    int CHUNK_UNLOAD = 0;
    /** {@link #traceChunk}: the client gets the whole column ({@code S21} ground-up, or one of an {@code S26}). */
    int CHUNK_LOAD = 1;
    /** {@link #traceChunk}: a new client world ({@code S01}/{@code S07}): no columns until they are sent again. */
    int CHUNK_NEW_WORLD = 2;
    /** {@link #traceChunk}: sections of a column the client may have ({@code S21} not ground-up). */
    int CHUNK_UPDATE = 3;
    /**
     * {@link #traceChunk}: a new client world while the platform does not follow this client's chunks yet (the join,
     * before the checks are attached): a column not sent since stays not known.
     */
    int CHUNK_NEW_WORLD_UNFOLLOWED = 4;
    /**
     * Or'ed into a {@link #traceChunk} kind written at the start of a trace or replay segment: the client had already
     * handled it (answered past the transaction it was written after).
     */
    int CHUNK_ANSWERED = 8;

    /**
     * Not a packet: the chunk column {@code chunkX, chunkZ} as the platform follows it for this client
     * ({@code BlockSync}), {@code kind} {@link #CHUNK_UNLOAD}, {@link #CHUNK_LOAD}, {@link #CHUNK_UPDATE},
     * {@link #CHUNK_NEW_WORLD} or {@link #CHUNK_NEW_WORLD_UNFOLLOWED} (coordinates 0 for the last two), written where
     * the packet goes out, and as the columns stand (maybe with {@link #CHUNK_ANSWERED}) where a trace starts. Lets a replay know which columns the client has, like the
     * plugin's prediction world (from 2026-12-21). A live connection gets the ones of its packets.
     */
    default void traceChunk(long nanos, int kind, int chunkX, int chunkZ) {
    }

    /**
     * Not a packet, traces only: entity {@code entityId} (a player or mob a trace or replay segment starts with, written
     * as a spawn at its server position) is shown by the client somewhere in this box of positions: the live tracker's
     * branches with their radius, their targets and every update the client had not yet applied (from 2026-12-22).
     * Right after that spawn. Live connections never get it.
     */
    default void traceEntityView(long nanos, int entityId, double minX, double minY, double minZ, double maxX,
                                 double maxY, double maxZ) {
    }

    /**
     * Trace-only: the platform read every cell of the box {@code x0..x1, y0..y1, z0..z1} (inclusive) around the player
     * in this server tick and wrote each block there that was new or changed ({@link #traceBlock}); a cell in the box
     * that no block was written for is air. Written when the box moves (from 2026-12-22), so a replay knows which air
     * the server had, and since when. {@code reset}: the platform forgot what it had written (new world, a full memory,
     * a new segment), so everything known before is void and the blocks written after this are the whole world; the box
     * is then empty ({@code y1 < y0}) if its chunks were not all loaded.
     */
    default void traceScan(long nanos, boolean reset, int x0, int y0, int z0, int x1, int y1, int z1) {
    }

    /**
     * {@code S06 UpdateHealth}: the player's health (without absorption) and food level as the server sent them. The
     * 1.8 server sends it from its world tick whenever either changed.
     */
    default void serverHealth(long nanos, float health, int food) {
    }

    /**
     * {@code S39 PlayerAbilities}: {@code flags} 1 invulnerable, 2 flying, 4 may fly, 8 creative; the fly speed and the
     * walk speed (FOV modifier) as sent.
     */
    default void serverAbilities(long nanos, int flags, float flySpeed, float walkSpeed) {
    }

    /**
     * {@code S20 EntityProperties} for the own entity, {@code generic.movementSpeed} only: the base value and every
     * modifier (UUID halves, amount, operation 0 add / 1 multiply base / 2 multiply total). The client replaces its
     * modifiers with these (the sprint modifier included).
     */
    /**
     * {@code C0B EntityAction} RIDING_JUMP (1.8 action 5): {@code boost} as sent, {@code (int) (horseJumpPower * 100)}.
     * The client sends it from {@code EntityPlayerSP.onLivingUpdate} in the tick it releases the jump key on a saddled
     * horse.
     */
    default void clientRidingJump(long nanos, int boost) {
    }

    /**
     * {@code C0C SteerVehicle}, sent every tick while riding (after the tick's {@code C05}): the strafe and forward
     * input and this tick's jump and sneak (dismount) keys.
     */
    default void clientSteerVehicle(long nanos, float strafe, float forward, boolean jump, boolean unmount) {
    }

    /** {@link #serverVehicle}: this player steers nothing (on foot, in a minecart, in a passenger's seat). */
    int VEHICLE_NONE = 0;
    /** {@link #serverVehicle}: a boat, raft or chest boat. */
    int VEHICLE_BOAT = 1;
    /** {@link #serverVehicle}: a saddled horse, donkey, mule or undead horse ({@code LivingEntity.travelRidden}). */
    int VEHICLE_HORSE = 2;
    /** {@link #serverVehicle}: one whose movement is not modelled, or that may not be steered. */
    int VEHICLE_OTHER = 3;
    /** {@link #serverVehicle}: a strider: as {@link #VEHICLE_PIG}, but lava carries it. */
    int VEHICLE_STRIDER = 4;
    /** {@link #serverVehicle}: a pig, steered only while its rider holds the carrot on a stick. */
    int VEHICLE_PIG = 5;
    /** {@link #serverVehicle}: a camel: as {@link #VEHICLE_HORSE}, but it dashes where a horse jumps. */
    int VEHICLE_CAMEL = 6;
    /** {@link #serverVehicle}: a happy ghast in its harness, which flies where its rider looks (1.21.6+). */
    int VEHICLE_GHAST = 7;
    /** {@link #serverVehicle}: a nautilus: in water it swims where its rider looks (1.21.11+). */
    int VEHICLE_NAUTILUS = 8;

    /**
     * Modern servers only: the vehicle this client moves itself from now on, or new facts about it; {@code entityId} -1
     * with {@link #VEHICLE_NONE} when it is on foot. A 1.8.8 server moves every vehicle itself.
     *
     * @param width   of its box, and {@code height}
     * @param speed   the highest speed its movement may have: the {@code movement_speed} attribute as the client has it,
     *                times what the vehicle makes of it (pig 0.225, strider 0.55, each times 2.15 for a boost); the
     *                {@code flying_speed} of a happy ghast; 0 for a boat
     * @param step    how high it steps; 0 for a boat
     * @param jump    how fast a full jump of a horse, or a dash of a camel or a nautilus on land, lifts it; 0 for the
     *                others
     * @param gravity per tick (boat 0.04, others 0.08), NaN while an effect changes how it falls
     */
    default void serverVehicle(long nanos, int entityId, int kind, float width, float height, float speed, float step,
                               float jump, double gravity) {
    }

    /**
     * {@code ServerboundMoveVehiclePacket} (modern servers): where the client moved the vehicle it steers, right after
     * the tick's flying packet ({@code LocalPlayer.tick}); also its answer to {@link #serverVehicleMove}.
     */
    default void clientVehicleMove(long nanos, double x, double y, double z, float yaw, float pitch) {
    }

    /**
     * {@code ClientboundMoveVehiclePacket} (modern servers): the server puts the steered vehicle back. The client moves
     * it there, keeps its motion and answers at once with {@link #clientVehicleMove}.
     */
    default void serverVehicleMove(long nanos, double x, double y, double z, float yaw, float pitch) {
    }

    /** {@code ClientboundSetEntityMotionPacket} for the steered vehicle (modern servers), as decoded. */
    default void serverVehicleMotion(long nanos, int entityId, double x, double y, double z) {
    }

    /**
     * {@code ClientboundTeleportEntityPacket} for the steered vehicle (1.21.2+ servers): a client of 1.21.2+ takes it
     * though it steers. Up to 64 blocks away it glides there over its next three ticks while it steers on; farther it is
     * there at once and answers with {@link #clientVehicleMove}.
     */
    default void serverVehicleTeleport(long nanos, int entityId) {
    }

    /**
     * {@code C13 PlayerAbilities}: {@code flags} as on the wire (1 invulnerable, 2 flying, 4 may fly, 8 creative). The
     * 1.8.9 client sends it only when it starts or stops flying ({@code EntityPlayerSP.sendPlayerAbilities}).
     */
    default void clientAbilities(long nanos, int flags) {
    }

    /**
     * The server-list ping (status {@code S00} response written to {@code C01} ping read) from this player's own
     * address, measured {@code ageNanos} before {@code nanos}, before the player joined. The 1.8.9 client sends
     * {@code C01} on its network thread the moment it has read the response ({@code ServerPinger}), outside the game
     * connection a lag cheat holds. The largest such round trip in the two minutes before the join.
     */
    default void statusPing(long nanos, long rttNanos, long ageNanos) {
    }

    /**
     * The join ping: a keep-alive written right after {@code JoinGame}, to its answer. Clients answer keep-alives on
     * their network thread and have no world yet, so lag modules that act only in a world do not hold it (PingSpoofF,
     * {@code SocketAcks.direct}). From 2026-12-28 for every version, and up to four a join: the fastest counts.
     */
    default void joinPing(long nanos, long rttNanos) {
    }

    /**
     * {@code C02 UseEntity} with action INTERACT ({@code at} false) or INTERACT_AT ({@code at} true, with the hit point
     * relative to the entity's position as the three floats on the wire; NaN for INTERACT). A 1.8.9 right click on an
     * entity sends INTERACT_AT and then INTERACT ({@code PlayerControllerMP.isPlayerRightClickingOnEntity},
     * {@code interactWithEntitySendPacket}).
     */
    default void clientInteractEntity(long nanos, int entityId, boolean at, float x, float y, float z) {
    }

    /**
     * The item a {@code C0E ClickWindow} carries (1.8: the stack the client saw in the clicked slot), as its 1.8 item
     * id, or -1 for an empty slot. Sent right before {@link #clientWindowClick} for the same packet (from 2026-11-23).
     * On a modern server only for shift-clicks (from 2026-12-30): what the click moved, or -1 if it moved nothing; an item
     * without such an id has the server's, shifted by 16 bits.
     */
    default void clientClickedItem(long nanos, int itemId) {
    }

    /**
     * The action number a {@code C0E ClickWindow} carries ({@code Container.getNextTransactionID}: +1 per click on the
     * open container, from 1 in a new one). Sent right before {@link #clientClickedItem} for the same packet (from
     * 2026-11-23).
     */
    default void clientClickAction(long nanos, int actionNumber) {
    }

    /** {@link #clientRawFields}: {@code C07} digging; a = 1.8 action id, b/c/d = block position, e = face id. */
    int RAW_DIG = 1;
    /**
     * {@link #clientRawFields}: {@code C08}; a = face id (255 = use item), b/c/d = position, e = cursor bytes
     * x<<16|y<<8|z, plus {@link #RAW_PLACE_NO_ITEM} if the packet carried no item (from 2026-12-22).
     */
    int RAW_PLACE = 2;
    /** Bit of a {@link #RAW_PLACE} {@code e}: the {@code C08} carried no item stack (absent or air). */
    int RAW_PLACE_NO_ITEM = 1 << 24;
    /** {@link #clientRawFields}: {@code C0B}; a = 1.8 action id, b = entity id, c = aux (jump boost). */
    int RAW_ENTITY_ACTION = 3;
    /**
     * {@link #clientRawFields}: a {@code C18} spectate, with no other event of its own and no fields (from 2026-12-22,
     * BadPacketsW).
     */
    int RAW_SPECTATE = 4;

    /**
     * Raw fields of a {@code C07}, {@code C08} or {@code C0B} (the {@code RAW_*} kinds), sent right before the packet's
     * own event (from 2026-11-23), or a {@code C18} ({@link #RAW_SPECTATE}). Fields the 1.8.9 client fills with
     * constants (BadPacketsT).
     */
    default void clientRawFields(long nanos, int kind, int a, int b, int c, int d, int e) {
    }

    /** {@link #serverFishSignal}: {@code S29} near the own hook; b = volume * 1000, c = sound name hash, d = distance * 100. */
    int FISH_SOUND = 1;
    /** {@link #serverFishSignal}: {@code S12} on the own hook; b/c/d = velocity x/y/z in 1/8000 block per tick. */
    int FISH_VELOCITY = 2;
    /** {@link #serverFishSignal}: {@code S2A} near the own hook; b = count, c = particle name hash, d = distance * 100. */
    int FISH_PARTICLE = 3;
    /** {@link #serverFishSignal}: a bait (AutoFishB or {@code /ac probe}) was written; b = variant, c = 1 if forced. */
    int FISH_BAIT = 4;

    /**
     * Not a packet the client sends: what the server wrote about the player's own fishing hook {@code hookId} (the
     * {@code FISH_*} kinds), so a trace shows which signal an AutoFish reels in on (from 2026-11-24). The hook's
     * moves are the ordinary entity move records.
     */
    default void serverFishSignal(long nanos, int kind, int hookId, int b, int c, int d) {
    }

    /**
     * A totem of undying of this player's popped: entity status 35 for its own entity (1.11+ servers, from 2026-12-22).
     * The client shows it in the frame that handles the packet; the emptied hand follows with the server's next slots.
     */
    default void serverTotemPop(long nanos) {
    }

    /**
     * The piston at {@code x, y, z} moves (the block event that has the client move its blocks itself, from
     * 2026-12-30): what stands at them it pushes along in the ticks that follow, a boat and the client's own player.
     */
    default void serverPiston(long nanos, int x, int y, int z) {
    }

    /**
     * A fishing hook that holds this player was reeled in (entity status 31 of a modern server, from 2026-12-30): the
     * client adds a tenth of the way from the hook to the angler, as it sees both, to its motion ({@code
     * FishingHook.pullEntity}).
     */
    default void serverRodPull(long nanos) {
    }

    /** {@link #serverOffhandTotem}: a totem of undying was written into the client's off hand, or its look-alike. */
    int TOTEM_SHOWN = 1;
    /** ... another item that looks exactly like one: the server holds the totem. */
    int TOTEM_LOOKALIKE = 2;
    /** ... with one more totem in the hotbar, so whoever misses one in the off hand can put it there. */
    int TOTEM_MORE = 4;
    /** ... in a packet of our own; else in the server's, as its totem came into an off hand that held none. */
    int TOTEM_ASKED = 8;

    /**
     * Not a packet: what the client was just given to see in its off hand (AutoTotemB, 1.21.2+ clients and servers, from
     * 2026-12-29), written right after the slot and before the transaction that follows it. {@code flags} is {@link
     * #TOTEM_SHOWN} with any of the other {@code TOTEM_*}, or 0 once the server or we have written something else there.
     */
    default void serverOffhandTotem(long nanos, int flags) {
    }

    /** {@link #serverHotbarItems}: the client's items of that kind were just written anew. */
    int HOTBAR_SHOWN = 1;
    /** ... as something that only looks like them: the server's hotbar has the real ones. */
    int HOTBAR_LOOKALIKE = 2;
    /** ... glowstone, not end crystals. */
    int HOTBAR_GLOWSTONE = 4;
    /** ... totems of undying (2026-12-31 only; then {@link #serverSpareTotems}). */
    int HOTBAR_TOTEMS = 8;

    /**
     * Not a packet: what the client was just given to see where its hotbar holds end crystals (CrystalAuraB, 1.21.2+
     * clients and servers, from 2026-12-29) or glowstone (AnchorAuraB, from 2026-12-30), written right after the slots and
     * before the transaction that follows them. {@code flags} is {@link #HOTBAR_SHOWN}, with {@link #HOTBAR_LOOKALIKE} or
     * not, or neither once the server or we have written something else there; with {@link #HOTBAR_GLOWSTONE} for that.
     */
    default void serverHotbarItems(long nanos, int flags) {
    }

    /**
     * Not a packet: where the client was just given its spare totems of undying anew (AutoTotemC, 1.21.2+ clients and
     * servers, from 2027-01-01), all but one of them as look-alikes, written as {@link #serverHotbarItems} is. {@code
     * slots}: the bits of the inventory slots that hold one at the server (0-8 the hotbar, 9-35 the main inventory), 0 once
     * something else was written there; {@code real}: the slot of the real one, -1 for none.
     */
    default void serverSpareTotems(long nanos, long slots, int real) {
    }

    /** {@link #clientOffhand}: the off hand swings (a use of its item that succeeded). */
    int OFFHAND_SWING = 0;
    /** {@link #clientOffhand}: {@code USE_ITEM} with the off hand. */
    int OFFHAND_USE = 1;
    /** {@link #clientOffhand}: {@code USE_ITEM_ON} with the off hand, on the block at x, y, z and its face. */
    int OFFHAND_USE_ON = 2;
    /** {@link #clientOffhand}: a right click with the off hand on the entity whose id is in x. */
    int OFFHAND_INTERACT = 3;
    /** {@link #clientOffhand}: the key that swaps the hands' items ({@code SWAP_ITEM_WITH_OFFHAND}). */
    int OFFHAND_SWAP = 4;

    /**
     * What a client does with its off hand on a modern server (from 2026-12-22; ViaVersion hides it from a 1.8 one). One
     * right click tries the main hand and then, unless that did something, the off hand ({@code
     * Minecraft.startUseItem}), so these are never clicks of their own and the main hand's events stay as on 1.8.
     * {@code kind} is one of the {@code OFFHAND_*}; for the two uses {@code item} is the off hand's item as in {@link
     * #traceUsedItem} and {@code use} what it does ({@code USE_*}); for a swap {@code item} is the main hand's before it
     * (from 2026-12-29, else -1); otherwise -1 and {@link #USE_NONE}.
     */
    default void clientOffhand(long nanos, int kind, int item, int use, int x, int y, int z, int face) {
    }

    /**
     * The exact point of a {@code USE_ITEM_ON} (1.11+ clients on a modern server, from 2026-12-22), written before the
     * {@link #clientBlockPlace} or {@link #clientOffhand} it belongs to: the clicked block, the face, and the hit point
     * inside the block as the floats the client sent, which {@link #placeTarget} cuts to 1/16.
     */
    default void clientClickPoint(long nanos, boolean offHand, int x, int y, int z, int face, float cursorX,
                                  float cursorY, float cursorZ) {
    }

    /**
     * The number of the client's block prediction ({@code BlockStatePredictionHandler}, 1.19+ client and server, from
     * 2026-12-22), written before the dig START or FINISH, the click on a block or the item use that carries it. The
     * client counts them up by one from 1 in every new world.
     */
    default void clientBlockSequence(long nanos, int sequence) {
    }

    /**
     * {@link #serverEntitySpawn} type of an object: this bit and its 1.8 {@code S0E} id (an end crystal: 51). A mob keeps
     * its plain 1.8 id.
     */
    int SPAWN_OBJECT = 0x100;
    int SPAWN_END_CRYSTAL = SPAWN_OBJECT | 51;
    /**
     * {@link #serverEntitySpawn} type of anything else a player can hit (a mob, an armor stand, a vehicle, a hanging):
     * the client has it, nothing more (from 2026-12-28).
     */
    int SPAWN_OTHER = 0x200;
    /** {@link #SPAWN_OTHER} for the ender dragon, which is hit on its parts: 63 is its 1.8 id. */
    int SPAWN_DRAGON = SPAWN_OTHER | 63;

    /**
     * {@link #traceUsedItem} and {@link #digTarget} ids of items newer than the numeric ids (1.8's, and 1.9-1.12's for
     * items new there: end crystal 426). Every other newer item is {@link #ITEM_MODERN}.
     */
    int ITEM_MODERN = 2000;
    int ITEM_RESPAWN_ANCHOR = 2001;
    int ITEM_SPEAR = 2002;
    int ITEM_WIND_CHARGE = 2003;
    /** {@link #traceUsedItem}: a fishing rod (1.8's id), the only item a 1.7 or 1.8 client swings for when it is used. */
    int ITEM_FISHING_ROD = 346;
    /** {@link #traceUsedItem}: a block of glowstone, which charges a respawn anchor (1.8's id). */
    int ITEM_GLOWSTONE = 89;
    /** {@link #traceUsedItem}: a totem of undying (1.11's id). */
    int ITEM_TOTEM = 449;
    int ITEM_END_CRYSTAL = 426;
    int ITEM_OBSIDIAN = 49;

    /**
     * Not a packet: the held item of a {@code C08} item use (face {@link #PLACE_FACE_USE_ITEM}) as the server saw it
     * when the packet arrived, its 1.8 item id (0 for an empty hand, -1 if not known) and damage value; written right
     * before {@link #traceItemUse} for the same packet (AutoPotC, from 2026-12-19). On a modern server also before the
     * {@link #clientBlockPlace} of a click on a block, and before a {@link #clientHeldItemChange}: the item it takes in
     * hand (from 2026-12-22), after {@link #ITEM_SPEAR} if it takes a spear out of the hand (from 2026-12-23).
     */
    default void traceUsedItem(long nanos, int itemId, int data) {
    }

    /**
     * A {@code C02} attack on an entity only this client has ({@link #serverDecoy}, and the fake players of older builds):
     * cancelled and kept from every check, but the client slowed its sprint for it as for any hit
     * ({@code attackTargetEntityWithCurrentItem}), so the movement engine counts it (from 2026-11-29). The packet-order
     * facts count it too: {@code PlayerContext.clientPackets()}, the swing before it, the slot sync before it. Target
     * {@link #STAB} (from 2026-12-23) is a 1.21.11+ client's click with a spear, whatever it aimed at ({@code
     * MultiPlayerGameMode.piercingAttack}): only the slot sync and the attack charge. {@link #STAB_AT_ONCE} (from
     * 2026-12-31) is one with a spear of a plugin or data pack that needs less than a full charge.
     */
    default void clientHiddenAttack(long nanos, int entityId) {
    }

    /** No entity's id. */
    int STAB = Integer.MIN_VALUE;
    int STAB_AT_ONCE = STAB + 1;

    /** {@link #serverDecoy}: spawned out of sight below the guard, where it waits. */
    int DECOY_WAITS = 0;
    /** {@link #serverDecoy}: as {@link #DECOY_WAITS}, for a test by staff: judged, never reported. */
    int DECOY_TEST = 1;
    /** {@link #serverDecoy}: moved up to {@code value} / 32 blocks behind the guard. */
    int DECOY_BEHIND = 2;
    /** {@link #serverDecoy}: moved back down (the guard has healed). */
    int DECOY_BELOW = 3;
    /** {@link #serverDecoy}: destroyed. */
    int DECOY_GONE = 4;
    /**
     * {@link #serverDecoy}: a lot decided whether the client is told of an invisible player ({@link #DECOY_UNSEEN}) right
     * before the next transaction (TriggerBotC, from 2026-12-29).
     */
    int DECOY_LOT = 5;
    /** {@link #serverDecoy}: it is, right under its crosshair: where that is follows from the client's own moves. */
    int DECOY_UNSEEN = 6;

    /**
     * Not a packet: what the platform does with a copy of player {@code realId} that only this client is shown, entity id
     * {@code decoyId} (KillAuraL, from 2026-12-27; TriggerBotC's stands for nobody). Where the copy stands follows from the
     * client's and the guard's positions (the check moves it), so a trace needs no more than this.
     */
    default void serverDecoy(long nanos, int action, int decoyId, int realId, int value) {
    }

    /** {@link #serverBlockBait}: the block was written. */
    int BAIT_SHOWN = 0;
    /** {@link #serverBlockBait}: as {@link #BAIT_SHOWN}, for a test by staff: its result is told, never reported. */
    int BAIT_TEST = 1;
    /** {@link #serverBlockBait}: the server's own air was written over it. */
    int BAIT_GONE = 2;
    /** {@link #serverBlockBait}: it ended in a way that makes it say nothing (the world changed there, a teleport). */
    int BAIT_VOID = 3;

    /**
     * Not a packet: what the platform did with a block of 1.8 state {@code state} ({@code id << 4 | data}) at a place
     * where the server's world has air, which only this client is shown (AutoMineA, from 2026-12-28). Written right after
     * the block change, and before the transaction that follows it.
     */
    default void serverBlockBait(long nanos, int action, int x, int y, int z, int state) {
    }

    /** {@link #serverOreBait}: one of the places, numbered from 0. */
    int ORE_PLACE = 0;
    /** {@link #serverOreBait}: after the last of them, the one that was drawn: only there the client is shown an ore. */
    int ORE_DRAWN = 1;
    /** {@link #serverOreBait}: this place is not covered any more, or its chunk was sent again. */
    int ORE_OPENED = 2;
    /** {@link #serverOreBait}: all of them end without a result. */
    int ORE_OVER = 3;

    /**
     * Not a packet: hidden places deep in the rock, of which this client alone is shown one with an ore (XRayA, from
     * 2026-12-31). Written right after the blocks themselves.
     */
    default void serverOreBait(long nanos, int action, int place, int x, int y, int z) {
    }

    /**
     * {@code S1C EntityMetadata} for the own entity with watcher index 0, the flag byte (2 sneaking, 8 sprinting, 16
     * eating/blocking): the server's echo of its own flags, which overwrites the client's sprint flag without
     * {@code setSprinting} (from 2026-12-19). {@code flags} -1 is no packet: a marker that this stream reports them,
     * written at the start of every connection and every trace.
     *
     * <p>A modern server's byte ({@code Entity.DATA_SHARED_FLAGS_ID}) has {@link #FLAG_SWIMMING} in place of the item in
     * use, which is in {@link #serverSelfUse}, and {@link #FLAG_GLIDING}.
     */
    default void serverSelfFlags(long nanos, int flags) {
    }

    /** {@link #serverSelfFlags} of a modern server: the player swims. */
    int FLAG_SWIMMING = 0x10;
    /** {@link #serverSelfFlags} of a modern server: the player glides. */
    int FLAG_GLIDING = 0x80;
    /** {@link #serverSelfUse}: an item is in use. */
    int USE_FLAG_USING = 1;
    /** {@link #serverSelfUse}: the item in use is the off hand's. */
    int USE_FLAG_OFF_HAND = 2;
    /** {@link #serverSelfUse}: the spin of a Riptide trident. */
    int USE_FLAG_SPIN = 4;

    /**
     * A modern server's {@code LivingEntity.DATA_LIVING_ENTITY_FLAGS} for the own entity, the {@code USE_FLAG} bits
     * (from 2026-12-28): the client starts or stops its use with them ({@code LocalPlayer.onSyncedDataUpdated}).
     */
    default void serverSelfUse(long nanos, int flags) {
    }

    /**
     * A modern server's firework rocket that carries the client's own glide ({@code
     * FireworkRocketEntity.DATA_ATTACHED_TO_TARGET} is the own entity), until it is destroyed (from 2026-12-29).
     */
    default void serverRocket(long nanos, int entityId) {
    }

    /**
     * Watcher index 0, the flag byte (2 sneaking, 8 sprinting, 16 eating/blocking), of another tracked player: from its
     * {@code S0C} spawn when not 0, and from each {@code S1C} that carries it (from 2026-12-20). A 1.14+ client gives a
     * sneaking player the crouching pose, 1.5 high ({@code Protocols.othersCrouch}).
     */
    default void serverEntityFlags(long nanos, int entityId, int flags) {
    }

    /**
     * Watcher index 16 of a slime or magma cube, its size (1, 2 and 4 in vanilla): right after its
     * {@link #serverSpawnMob}, and from each {@code S1C} that carries it (from 2026-12-28).
     */
    default void serverSlimeSize(long nanos, int entityId, int size) {
    }

    /**
     * Whether an animal, villager or zombie is a baby, by its watcher index 12: right after its {@link #serverSpawnMob}
     * if it is, and from each {@code S1C} that carries it (from 2026-12-28).
     */
    default void serverMobBaby(long nanos, int entityId, boolean baby) {
    }

    /**
     * Where another player close to this one looks, as the client is sent it (yaw and pitch in 1/256 turns, signed bytes),
     * after the move it came with. For the staff who watch the fight again ({@code FightClip}); no check reads it (from
     * 2026-12-28).
     */
    default void serverEntityLook(long nanos, int entityId, int yaw, int pitch) {
    }

    /** {@link #serverEntityCue}: the player swung its arm ({@code S0B}, animation 0). */
    int CUE_SWING = 0;
    /** {@link #serverEntityCue}: the player was hurt ({@code S19}, status 2). */
    int CUE_HURT = 1;

    /**
     * What a player close to this one, or this one itself, is shown to do ({@link #CUE_SWING}, {@link #CUE_HURT}). Read as
     * {@link #serverEntityLook} is (from 2026-12-28).
     */
    default void serverEntityCue(long nanos, int entityId, int cue) {
    }

    /**
     * Not a packet, a fact of the connection like {@link #clientVersion}, right after it: the translator ends each tick
     * of this (1.21.2+) client with a flying packet when the tick sent none (ViaVersion 5.13+ on this server turns
     * {@code CLIENT_TICK_END} into one), so a flying packet ends every tick as for 1.8 (from 2026-12-20).
     */
    default void clientTickEnd(long nanos) {
    }

    /**
     * Not a packet, a fact of the connection like {@link #clientTickEnd}, right after the version: the attack speed
     * ViaVersion on this server writes into every {@code S20} of this 1.9+ client's own entity (20 from ViaVersion 5.1,
     * 15.9 before with {@code minimize-cooldown: true}; from 2026-12-22). Without it the client keeps the default 4 as
     * far as the checks know ({@code AttackCharge}).
     */
    default void serverViaAttackSpeed(long nanos, float speed) {
    }

    /** {@link #socketSample}'s {@code peer}: whose machine is at the other end is not known, ... */
    int PEER_UNKNOWN = 0;
    /** ... the player's own, so what it has acknowledged has reached the client, ... */
    int PEER_PLAYER = 1;
    /** ... or a proxy's: it acknowledges for the player, and the sample is about the way to the proxy only. */
    int PEER_PROXY = 2;

    /**
     * Not a packet: what the server's kernel knew about this connection's socket at {@code readNanos} (Linux only, from
     * 2026-12-26). Sent about once a second, and often while an own transaction's answer is late.
     *
     * @param nanos         when the sample reached this thread
     * @param peer          one of the {@code PEER_*}
     * @param writtenNanos  every own transaction written at or before this time was acknowledged by the machine at the
     *                      other end, at {@code readNanos} at the latest; {@link Long#MIN_VALUE} if none is known to be
     * @param inOrderSince  no segment of any connection to this server had to wait behind a lost one from then until
     *                      {@code readNanos}; {@link Long#MAX_VALUE} if not known
     * @param rttMicros     an upper bound of the kernel's smoothed round trip ({@code latency.KernelRto}), -1 if unknown
     * @param queuedBytes   bytes written to the socket and not acknowledged, -1 if not read
     */
    default void socketSample(long nanos, long readNanos, int peer, long writtenNanos, long inOrderSince, int rttMicros,
                              int queuedBytes) {
    }

    /**
     * Not a packet: the own transaction just written waits in the server's own socket, longer than the one before it.
     * After lost packets the server's kernel lets only so many segments be on their way at a time (the congestion
     * window), and that many were (Linux only, from 2026-12-29).
     */
    default void serverTransactionWaits(long nanos) {
    }

    /** {@link #serverSlotItem}'s {@code item} for an empty slot. */
    int ITEM_EMPTY = -1;

    /**
     * Not a packet: the item of a hotbar stack (slots 36-44) the server sends in window 0, written by the platform
     * directly before the {@link #serverSetSlot} of that slot, and before a {@link #serverWindowItems} of window 0 once
     * per hotbar slot (from 2026-12-22). {@code item} is {@code id << 16 | data} of the 1.8 stack, with data 0 for an
     * item with durability, or {@link #ITEM_EMPTY}: two stacks with the same value are the same item to every client
     * ({@code ItemStack.isSameItem}, which ignores the durability), so a 1.9+ client's attack charge survives the
     * change ({@code AttackCharge}). On a modern server also the off hand's (slot 45, from 2026-12-30).
     */
    default void serverSlotItem(long nanos, int windowId, int slot, int item) {
    }

    /**
     * Not a packet: the hotbar stack (window 0's {@code slot}, 36-44) in the {@link #serverSetSlot} or {@link
     * #serverWindowItems} that follows has Knockback, no use takes it from the hand, and it is far from breaking. Written
     * by the platform for those stacks only (from 2026-12-26): a hit with one slows the client, sprinting or not.
     */
    default void serverSlotKnockback(long nanos, int slot) {
    }

    /**
     * The stack the client names in a {@code C08} with face {@link #PLACE_FACE_USE_ITEM}, as {@link #serverSlotItem}
     * names it, written before {@link #traceUsedItem} for the same packet (1.8 servers, from 2026-12-27): a client that
     * names the item of a slot packet has that packet, also before it answered the transaction behind it.
     */
    default void clientUsedStack(long nanos, int item) {
    }

    /**
     * A {@code C06} a 1.21+ client did not send: ViaVersion writes the last position with the rotation of the use-item
     * packet right before that {@code C08} ({@code BlockItemPacketRewriter1_21}, {@code fix-1_21-placement-rotation}).
     * Told apart by the C08 that follows it at once (from 2026-12-20). Not a tick: the client's own flying packet
     * of that tick follows, unless the tick sent none, in which case ViaVersion counts this one as its movement and
     * ends the tick without another. From 2026-12-22 also the {@code C06} a 1.17-1.20.6 client sends itself before
     * each use-item packet ({@code MultiPlayerGameMode.useItem}: current position, within the move threshold of the
     * last sent one), which never stands for its tick ({@code version.UseRotations}). From 2026-12-30 also the rotation
     * in the use-item packet itself, of a 1.21+ client on a 1.21+ server, with the position it last sent
     * ({@code Protocols.useNamesRotation}).
     */
    default void clientUseRotation(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {
    }

    /**
     * {@code PLAYER_INPUT} of a 1.21.2+ client, read before ViaVersion on this server drops it (it passes it on only
     * while riding, as a steer packet, and from 1.21.6 turns the shift key into the sneak {@code C0B} that follows):
     * {@code flags} is the packet's byte, the keys ({@code self.InputKeys}) of the tick whose movement packet follows,
     * sent only when they change (from 2026-12-22). With {@code InputKeys.STATE} set it is no packet: the stream
     * reports this client's keys from here on, and the key bits are the ones held (none at the start of a connection,
     * the current ones at the start of a trace).
     */
    default void clientInput(long nanos, int flags) {
    }

    /**
     * {@code CLIENT_TICK_END} of a 1.21.2+ client, as it sent it: the end of every {@code Minecraft.tick} in a world,
     * after the tick's movement packet (from 2026-12-28; {@code TickEnds}). Before ViaVersion on this server, where it
     * drops the packet, and right after the status-only {@link #clientFlying} that stands for a tick which sent no
     * movement: ViaVersion's own (5.13+), or the bridge's where nothing else ends that tick.
     */
    default void clientTickDone(long nanos) {
    }

    /**
     * Not a packet, a fact of the connection like {@link #clientVersion}, right after it: the options of ViaVersion on
     * this server that change what reaches the checks ({@code version.ViaSettings} bits), read once at startup (from
     * 2026-12-22). Absent when the server has no ViaVersion (a proxy translates, or the client is 1.8): the defaults.
     */
    default void clientViaSettings(long nanos, int settings) {
    }

    /**
     * {@code S44 WorldBorder}, 1.8 actions 0 set size ({@code newDiameter}), 1 lerp size ({@code oldDiameter},
     * {@code newDiameter}, {@code lerpMillis}), 2 set center ({@code centerX}, {@code centerZ}) and 3 initialize (all,
     * {@code worldSize} the absolute size); the warning actions are not passed. Fields an action lacks are 0.
     */
    default void serverWorldBorder(long nanos, int action, double centerX, double centerZ, double oldDiameter,
            double newDiameter, long lerpMillis, int worldSize) {
    }

    default void serverMovementSpeed(long nanos, double base, long[] uuidMost, long[] uuidLeast, double[] amounts,
                                     int[] operations) {
    }

    /**
     * Not a packet: a check flagged this player while a trace or an auto-replay was recording, so the staff viewer can
     * show it at the right moment (from 2026-12-16). Never called from the wire; the checks ignore it on replay.
     * {@code pingMillis} is -1 when unknown.
     */
    default void traceFlag(long nanos, String check, boolean confirmed, int count, float magnitude, int pingMillis,
                           String detail) {
    }
}
