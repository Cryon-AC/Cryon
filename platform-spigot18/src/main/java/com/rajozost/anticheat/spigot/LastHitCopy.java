package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataType;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityAnimation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityHeadLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMoveAndRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.killaura.LastHitChecks;
import com.rajozost.anticheat.core.check.killaura.LastHitVerdict;
import com.rajozost.anticheat.core.shield.MetadataSpoof;
import com.rajozost.anticheat.core.shield.ShieldSettings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * KillAuraL's copy of a guard on one client: its packets, everything the server tells that client about the guard
 * mirrored onto it, and that client's hits on it. {@link LastHitChecks} decides where it stands and judges the hits.
 * Made on the main thread; after that everything runs on the connection's network thread ({@link #run}).
 */
final class LastHitCopy implements LastHitChecks.Client {

    /** Told of every judged hit, on the network thread; {@code flags}: confirmed violations since the copy was shown. */
    interface Listener {
        void hit(LastHitVerdict verdict, int flags);
    }

    private static final int HURT = 2;
    private static final int DEAD = 3;
    private static final int FLAGS = 0;
    private static final int HEALTH = 6;
    private static final int SKIN_PARTS = 10;
    private static final long HURT_NANOS = 500_000_000L;

    private final Session session;
    private final User user;
    private final LastHitChecks check;
    private final CopyIdentity identity;
    private final int guardId;
    private final boolean test;
    private final Supplier<ShieldSettings> shield;
    private final Listener listener;
    /** How much less health it shows than the guard, and how far behind the guard it stands (1/32 block): both vary. */
    private final float weaker = ThreadLocalRandom.current().nextInt(1, 4) * 0.5F;
    private final int depth = ThreadLocalRandom.current().nextInt(13, 20);
    private final int flagsBefore;

    private boolean shown;
    private boolean behind;
    private float yaw;
    private float pitch;
    private boolean onGround = true;
    private float guardHealth;
    private long hurtNanos = System.nanoTime() - HURT_NANOS;
    /** Off the client (or never on it): {@link LastHitService} forgets it. */
    private volatile boolean gone;

    LastHitCopy(Session session, CopyIdentity identity, int guardId, float yaw, float pitch, float guardHealth, boolean test,
                Supplier<ShieldSettings> shield, Listener listener) {
        this.session = session;
        this.user = session.user();
        this.check = session.check(LastHitChecks.class);
        this.identity = identity;
        this.guardId = guardId;
        this.yaw = yaw;
        this.pitch = pitch;
        this.test = test;
        this.shield = shield;
        this.listener = listener;
        this.guardHealth = shownHealth(guardHealth);
        this.flagsBefore = check.violations();
    }

    int guardId() {
        return guardId;
    }

    boolean gone() {
        return gone;
    }

    /** Any thread: {@code task} on the connection's network thread. */
    void run(Runnable task) {
        ChannelHelper.runInEventLoop(user.getChannel(), task);
    }

    // ---- shown and hidden -------------------------------------------------------------------------------------------

    /** Shows it below the ground. Not if the client does not have the guard, or its own position is not known. */
    void spawn(byte flags, List<Equipment> gear) {
        long now = System.nanoTime();
        check.setClient(this);
        session.sink().serverDecoy(now, test ? ConnectionEvents.DECOY_TEST : ConnectionEvents.DECOY_WAITS,
                identity.entityId, guardId, 0);
        if (!check.shown()) {
            gone = true;
            return;
        }
        shown = true;
        identity.writeJoin(user);
        List<EntityData<?>> data = new ArrayList<>(3);
        data.add(new EntityData<>(FLAGS, EntityDataTypes.BYTE, flags));
        data.add(health());
        data.add(new EntityData<>(SKIN_PARTS, EntityDataTypes.BYTE, (byte) 0x7F));
        user.sendPacketSilently(new WrapperPlayServerSpawnPlayer(identity.entityId, identity.uuid, position(), yaw, pitch,
                data));
        session.sink().serverEntityFlags(now, identity.entityId, flags & 0xFF);
        for (Equipment piece : gear) {
            user.sendPacketSilently(new WrapperPlayServerEntityEquipment(identity.entityId,
                    Collections.singletonList(piece)));
        }
        user.sendPacketSilently(new WrapperPlayServerEntityHeadLook(identity.entityId, yaw));
    }

    /** Up behind the guard, or back down below it. */
    void move(boolean up) {
        if (!shown || up == behind) {
            return;
        }
        behind = up;
        session.sink().serverDecoy(System.nanoTime(), up ? ConnectionEvents.DECOY_BEHIND : ConnectionEvents.DECOY_BELOW,
                identity.entityId, guardId, up ? depth : 0);
        writeData(Collections.singletonList(health()));
    }

    void despawn() {
        gone = true;
        if (!shown) {
            return;
        }
        shown = false;
        user.sendPacketSilently(new WrapperPlayServerDestroyEntities(identity.entityId));
        identity.writeLeave(user);
        session.sink().serverDecoy(System.nanoTime(), ConnectionEvents.DECOY_GONE, identity.entityId, guardId, 0);
    }

    private Vector3d position() {
        return new Vector3d(check.copyX() / 32.0D, check.copyY() / 32.0D, check.copyZ() / 32.0D);
    }

    @Override
    public void moved(int copyId, int dx, int dy, int dz, boolean far) {
        if (far) {
            user.sendPacketSilently(new WrapperPlayServerEntityTeleport(copyId, position(), yaw, pitch, onGround));
        } else {
            user.sendPacketSilently(new WrapperPlayServerEntityRelativeMoveAndRotation(copyId, dx / 32.0D, dy / 32.0D,
                    dz / 32.0D, yaw, pitch, onGround));
        }
    }

    @Override
    public void turned(int copyId) {
        user.sendPacketSilently(new WrapperPlayServerEntityRotation(copyId, yaw, pitch, onGround));
    }

    // ---- its health -------------------------------------------------------------------------------------------------

    /** The guard's health as this client is shown it (Anti-ESP may show everybody as healthy). */
    private float shownHealth(float health) {
        Object shownAs = MetadataSpoof.replacement(HEALTH, health, shield.get());
        return shownAs instanceof Float ? (Float) shownAs : health;
    }

    /** Below, the guard's own; behind it less, so an aura that sorts by health turns to the copy only then. */
    private EntityData<?> health() {
        return new EntityData<>(HEALTH, EntityDataTypes.FLOAT, behind ? weaker(guardHealth, weaker) : guardHealth);
    }

    static float weaker(float health, float by) {
        return health > by ? health - by : health * 0.5F;
    }

    void guardHealth(float health) {
        guardHealth = health;
        writeData(Collections.singletonList(health()));
    }

    private void writeData(List<EntityData<?>> data) {
        if (shown) {
            user.sendPacketSilently(new WrapperPlayServerEntityMetadata(identity.entityId, data));
        }
    }

    // ---- what the client sends ----------------------------------------------------------------------------------------

    /**
     * A click on an entity: true if it was on the copy, and dealt with. A hit goes to the guard instead (a vanilla client
     * may hit a copy that sticks out, and never loses the hit), unless it is proven or out of reach.
     */
    boolean takes(WrapperPlayClientInteractEntity click, PacketReceiveEvent event, long now) {
        if (click.getEntityId() != identity.entityId) {
            return false;
        }
        if (click.getAction() != WrapperPlayClientInteractEntity.InteractAction.ATTACK) {
            event.setCancelled(true);
            return true;
        }
        session.sink().clientHiddenAttack(now, identity.entityId);
        if (shown && !test && !check.dropped()) {
            click.setEntityId(guardId);
            event.markForReEncode(true);
            return true;
        }
        event.setCancelled(true);
        if (shown && now - hurtNanos >= HURT_NANOS) {
            // What the server would answer a hit with.
            hurtNanos = now;
            user.sendPacketSilently(new WrapperPlayServerEntityStatus(identity.entityId, HURT));
        }
        return true;
    }

    @Override
    public void judged(LastHitVerdict verdict, boolean wasBehind, long nanos) {
        listener.hit(verdict, check.violations() - flagsBefore);
    }

    // ---- what the client is told of the guard -------------------------------------------------------------------------

    /** Before the core sees the packet: the guard's new look, which the move the core answers it with carries. */
    void before(PacketSendEvent event, PacketTypeCommon type) {
        if (!shown) {
            return;
        }
        if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE) {
            WrapperPlayServerEntityRelativeMove p = new WrapperPlayServerEntityRelativeMove(event);
            if (p.getEntityId() == guardId) {
                onGround = p.isOnGround();
            }
        } else if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE_AND_ROTATION) {
            WrapperPlayServerEntityRelativeMoveAndRotation p = new WrapperPlayServerEntityRelativeMoveAndRotation(event);
            look(p.getEntityId(), p.getYaw(), p.getPitch(), p.isOnGround());
        } else if (type == PacketType.Play.Server.ENTITY_ROTATION) {
            WrapperPlayServerEntityRotation p = new WrapperPlayServerEntityRotation(event);
            look(p.getEntityId(), p.getYaw(), p.getPitch(), p.isOnGround());
        } else if (type == PacketType.Play.Server.ENTITY_TELEPORT) {
            WrapperPlayServerEntityTeleport p = new WrapperPlayServerEntityTeleport(event);
            look(p.getEntityId(), p.getYaw(), p.getPitch(), p.isOnGround());
        }
    }

    private void look(int entityId, float toYaw, float toPitch, boolean ground) {
        if (entityId == guardId) {
            yaw = toYaw;
            pitch = toPitch;
            onGround = ground;
        }
    }

    /** After the core and Anti-ESP: the same about the copy. Its moves are {@link LastHitChecks}'s. */
    void after(PacketSendEvent event, PacketTypeCommon type) {
        if (!shown) {
            return;
        }
        int copyId = identity.entityId;
        if (type == PacketType.Play.Server.ENTITY_HEAD_LOOK) {
            WrapperPlayServerEntityHeadLook p = new WrapperPlayServerEntityHeadLook(event);
            if (p.getEntityId() == guardId) {
                user.sendPacketSilently(new WrapperPlayServerEntityHeadLook(copyId, p.getHeadYaw()));
            }
        } else if (type == PacketType.Play.Server.ENTITY_ANIMATION) {
            WrapperPlayServerEntityAnimation p = new WrapperPlayServerEntityAnimation(event);
            if (p.getEntityId() == guardId) {
                user.sendPacketSilently(new WrapperPlayServerEntityAnimation(copyId, p.getType()));
            }
        } else if (type == PacketType.Play.Server.ENTITY_STATUS) {
            WrapperPlayServerEntityStatus p = new WrapperPlayServerEntityStatus(event);
            if (p.getEntityId() == guardId) {
                status(p.getStatus());
            }
        } else if (type == PacketType.Play.Server.ENTITY_EQUIPMENT) {
            WrapperPlayServerEntityEquipment p = new WrapperPlayServerEntityEquipment(event);
            if (p.getEntityId() == guardId) {
                user.sendPacketSilently(new WrapperPlayServerEntityEquipment(copyId, equipment(p.getEquipment())));
            }
        } else if (type == PacketType.Play.Server.ENTITY_METADATA) {
            WrapperPlayServerEntityMetadata p = new WrapperPlayServerEntityMetadata(event);
            if (p.getEntityId() == guardId) {
                writeData(data(p.getEntityMetadata()));
            }
        } else if (type == PacketType.Play.Server.DESTROY_ENTITIES) {
            for (int id : new WrapperPlayServerDestroyEntities(event).getEntityIds()) {
                if (id == guardId) {
                    despawn();
                    return;
                }
            }
        } else if (type == PacketType.Play.Server.RESPAWN) {
            // The client builds a new world, without the copy.
            despawn();
        }
    }

    private void status(int status) {
        if (status == DEAD) {
            despawn();
        } else if (status == HURT) {
            hurtNanos = System.nanoTime();
            user.sendPacketSilently(new WrapperPlayServerEntityStatus(identity.entityId, HURT));
        }
    }

    private List<Equipment> equipment(List<Equipment> guards) {
        boolean strip = shield.get().equipment();
        List<Equipment> own = new ArrayList<>(guards.size());
        for (Equipment piece : guards) {
            own.add(strip ? new Equipment(piece.getSlot(), EspShield.strip(piece.getItem())) : piece);
        }
        return own;
    }

    /** The guard's data as Anti-ESP shows it, with the copy's own health. */
    private List<EntityData<?>> data(List<EntityData<?>> guards) {
        ShieldSettings shown = shield.get();
        List<EntityData<?>> own = new ArrayList<>(guards.size());
        for (EntityData<?> d : guards) {
            Object value = MetadataSpoof.replacement(d.getIndex(), d.getValue(), shown);
            if (d.getIndex() == HEALTH && value instanceof Float) {
                guardHealth = (Float) value;
                own.add(health());
                continue;
            }
            if (d.getIndex() == FLAGS && value instanceof Byte) {
                session.sink().serverEntityFlags(System.nanoTime(), identity.entityId, (Byte) value & 0xFF);
            }
            own.add(value == d.getValue() ? d : with(d, value));
        }
        return own;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static EntityData<?> with(EntityData<?> d, Object value) {
        return new EntityData(d.getIndex(), (EntityDataType) d.getType(), value);
    }
}
