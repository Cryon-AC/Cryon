package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.tracking.Boats;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.ObjectTypes;
import com.rajozost.anticheat.core.util.IntObjectMap;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * What a 1.8 server and its client last told each other, kept for a connection that is only recorded so that a trace can
 * start at any moment ({@link SeenKeyframe}). It works nothing out: a packet costs a map lookup and the memory has a fixed
 * size per entity, also when the client answers nothing. (The player's context follows every way its client may show the
 * others, which grows until something tells how far the client is.) Not thread-safe.
 */
public final class SeenState extends NoOpConnectionEvents {

    /** Client ticks after an answer in which it has walked to every position from before the question. */
    private static final int WALK_TICKS = 5;

    private final IntObjectMap<SeenEntity> entities = new IntObjectMap<>(64);
    private int protocol = Protocols.V1_8;
    private boolean tickEnd;
    private int viaSettings = -1;
    private float viaAttackSpeed;
    private boolean selfFlags;

    private int self = -1;
    private boolean hasPosition;
    private boolean hasLook;
    private double x;
    private double y;
    private double z;
    private float yaw;
    private float pitch;
    private boolean onGround;
    private boolean sneaking;
    private boolean sprinting;
    private boolean rides;
    private int heldSlot = -1;
    private int camera = -1;
    private int gameMode = -1;

    /** Goes up once the client has certainly walked to every position from before the present one began. */
    private long epoch;
    /** The first transaction and keep-alive since then: an answer to either comes after the client has read them all. */
    private boolean asked;
    private short question;
    private boolean alive;
    private long aliveId;
    private boolean answered;
    private int ticksSince;

    public int selfEntityId() {
        return self;
    }

    public int protocol() {
        return protocol;
    }

    /** The game mode last told, -1 before. */
    public int gameMode() {
        return gameMode;
    }

    /** What stands around the player with this id, or null. */
    public SeenEntity entity(int id) {
        return entities.get(id);
    }

    /** Horizontally, from where the client last said it is. */
    public double distanceSq(SeenEntity entity) {
        return entity.distanceSq(x, z);
    }

    long epoch() {
        return epoch;
    }

    // ---- the start of a trace ----------------------------------------------------------------------------------

    void writeClient(ConnectionEvents w, long now) {
        if (protocol != Protocols.V1_8) {
            w.clientVersion(now, protocol);
        }
        if (tickEnd) {
            w.clientTickEnd(now);
        }
        if (viaSettings != -1) {
            w.clientViaSettings(now, viaSettings);
        }
        if (viaAttackSpeed > 0.0F) {
            w.serverViaAttackSpeed(now, viaAttackSpeed);
        }
        if (selfFlags) {
            w.serverSelfFlags(now, -1);
        }
        if (hasPosition && hasLook) {
            w.traceSelfState(now, x, y, z, yaw, pitch, onGround);
        }
        if (sneaking) {
            w.clientEntityAction(now, ACTION_START_SNEAKING);
        }
        if (sprinting) {
            w.clientEntityAction(now, ACTION_START_SPRINTING);
        }
        if (heldSlot >= 0) {
            w.serverHeldItemChange(now, heldSlot);
        }
    }

    void writeSeat(ConnectionEvents w, long now) {
        if (rides) {
            w.serverAttachEntity(now, self, 0);
        }
    }

    void writeEntities(ConnectionEvents w, long now) {
        for (int s = entities.next(0); s >= 0; s = entities.next(s + 1)) {
            entities.valueAt(s).write(w, now, epoch);
        }
    }

    void writeView(ConnectionEvents w, long now) {
        if (camera != -1 && camera != self) {
            w.serverCamera(now, camera);
        }
        if (gameMode != -1) {
            w.serverGameMode(now, gameMode);
        }
    }

    // ---- the client --------------------------------------------------------------------------------------------

    @Override
    public void clientVersion(long nanos, int version) {
        protocol = version;
    }

    @Override
    public void clientTickEnd(long nanos) {
        tickEnd = true;
    }

    @Override
    public void clientViaSettings(long nanos, int settings) {
        viaSettings = settings;
    }

    @Override
    public void serverViaAttackSpeed(long nanos, float speed) {
        viaAttackSpeed = speed;
    }

    @Override
    public void clientFlying(long nanos, boolean hasPos, double toX, double toY, double toZ, boolean looks, float toYaw,
                             float toPitch, boolean ground) {
        if (hasPos) {
            hasPosition = true;
            x = toX;
            y = toY;
            z = toZ;
        }
        if (looks) {
            hasLook = true;
            yaw = toYaw;
            pitch = toPitch;
        }
        onGround = ground;
        if (answered && ++ticksSince >= WALK_TICKS) {
            epoch++;
            asked = alive = answered = false;
        }
    }

    @Override
    public void clientEntityAction(long nanos, int action) {
        if (action == ACTION_START_SNEAKING || action == ACTION_STOP_SNEAKING) {
            sneaking = action == ACTION_START_SNEAKING;
        } else if (action == ACTION_START_SPRINTING || action == ACTION_STOP_SPRINTING) {
            sprinting = action == ACTION_START_SPRINTING;
        }
    }

    @Override
    public void clientHeldItemChange(long nanos, int slot) {
        heldSlot = slot;
    }

    @Override
    public void clientTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        if (asked && actionId == question && windowId == 0) {
            answer();
        }
    }

    @Override
    public void clientKeepAlive(long nanos, long id) {
        if (alive && id == aliveId) {
            answer();
        }
    }

    private void answer() {
        if (!answered) {
            answered = true;
            ticksSince = 0;
        }
    }

    // ---- the server --------------------------------------------------------------------------------------------

    @Override
    public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        // The client answers only one that is not accepted; window 0 is always there.
        if (!asked && windowId == 0 && !accepted) {
            asked = true;
            question = actionId;
        }
    }

    @Override
    public void serverKeepAlive(long nanos, long id) {
        if (!alive) {
            alive = true;
            aliveId = id;
        }
    }

    @Override
    public void serverSelfFlags(long nanos, int flags) {
        selfFlags = true;
    }

    @Override
    public void serverJoinGame(long nanos, int selfEntityId) {
        self = selfEntityId;
        camera = -1;
        newWorld();
    }

    @Override
    public void serverRespawn(long nanos) {
        newWorld();
        if (!Protocols.respawnKeepsKeys(protocol, 0)) {
            sneaking = false;
            sprinting = false;
        }
    }

    private void newWorld() {
        entities.clear();
        rides = false;
    }

    @Override
    public void serverGameMode(long nanos, int mode) {
        gameMode = mode;
    }

    @Override
    public void serverHeldItemChange(long nanos, int slot) {
        heldSlot = slot;
    }

    @Override
    public void serverCamera(long nanos, int entityId) {
        camera = entityId;
    }

    @Override
    public void serverSpawnPlayer(long nanos, int id, int fixedX, int fixedY, int fixedZ) {
        entities.put(id, new SeenEntity(id, SeenEntity.PLAYER, fixedX, fixedY, fixedZ, epoch));
    }

    @Override
    public void serverSpawnMob(long nanos, int id, int type, int fixedX, int fixedY, int fixedZ) {
        entities.remove(id);
        if (MobSizes.slime(type) || MobSizes.tracked(type, protocol)) {
            entities.put(id, new SeenEntity(id, type, fixedX, fixedY, fixedZ, epoch));
        }
    }

    @Override
    public void serverSpawnObject(long nanos, int id, int type, int fixedX, int fixedY, int fixedZ, int speedX, int speedY,
                                  int speedZ) {
        entities.remove(id);
        if (type == Boats.TYPE || ObjectTypes.isFireball(type)) {
            entities.put(id, new SeenEntity(id, type == Boats.TYPE ? SeenEntity.BOAT : SeenEntity.FIREBALL, fixedX, fixedY,
                    fixedZ, epoch));
        }
    }

    @Override
    public void serverSpawnHanging(long nanos, int id, int width, int height, int blockX, int blockY, int blockZ,
                                   int facing) {
        SeenEntity e = new SeenEntity(id, SeenEntity.HANGING, blockX, blockY, blockZ, epoch);
        e.width = width;
        e.height = height;
        e.facing = facing;
        entities.put(id, e);
    }

    @Override
    public void serverSlimeSize(long nanos, int id, int size) {
        SeenEntity e = entities.get(id);
        if (e != null) {
            e.slimeSize(size);
        }
    }

    @Override
    public void serverMobBaby(long nanos, int id, boolean baby) {
        SeenEntity e = entities.get(id);
        if (e != null) {
            e.baby(baby);
        }
    }

    @Override
    public void serverEntityFlags(long nanos, int id, int flags) {
        SeenEntity e = entities.get(id);
        if (e != null) {
            e.flags = flags;
        }
    }

    @Override
    public void serverEntityRelativeMove(long nanos, int id, int deltaX, int deltaY, int deltaZ, boolean ground) {
        SeenEntity e = movable(id);
        if (e != null) {
            e.moved(e.x + deltaX, e.y + deltaY, e.z + deltaZ, false, epoch);
        }
    }

    @Override
    public void serverEntityTeleport(long nanos, int id, int fixedX, int fixedY, int fixedZ, boolean ground) {
        SeenEntity e = movable(id);
        if (e != null) {
            e.moved(fixedX, fixedY, fixedZ, true, epoch);
        }
    }

    /** A picture a plugin moves hangs nowhere a replay knows. */
    private SeenEntity movable(int id) {
        SeenEntity e = entities.get(id);
        if (e != null && e.kind == SeenEntity.HANGING) {
            entities.remove(id);
            return null;
        }
        return e;
    }

    @Override
    public void serverDestroyEntities(long nanos, int[] ids) {
        for (int id : ids) {
            entities.remove(id);
        }
    }

    @Override
    public void serverAttachEntity(long nanos, int id, int vehicleId) {
        SeenEntity e = entities.get(id);
        if (id == self) {
            rides = vehicleId != -1;
        } else if (e != null) {
            e.rides = vehicleId != -1;
        }
    }
}
