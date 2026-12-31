package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.potion.PotionType;
import com.github.retrooper.packetevents.protocol.potion.PotionTypes;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientSteerVehicle;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientVehicleMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerVehicleMove;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;
import com.rajozost.anticheat.core.movement.vehicle.FreePhysics;
import com.rajozost.anticheat.core.movement.vehicle.VehiclePhysics;
import com.rajozost.anticheat.core.util.IntObjectMap;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayList;
import java.util.List;

/**
 * The vehicles a modern server's client sees, and the one it sits on: who sits in front moves a boat and a saddled mount
 * itself. The core hears what that one is and each time that changes ({@link ConnectionEvents#serverVehicle}). One for
 * each session, network thread only.
 */
final class Vehicles {

    private static final double BOAT_GRAVITY = 0.04D;
    private static final double PLAIN_GRAVITY = 0.08D;
    private static final double JUMP_BOOST = 0.1D;
    /** {@code ItemBasedSteering.boostFactor}: the most of a pig and a strider. */
    private static final double BOOST = 2.15D;
    /** {@code Strider}: the modifier of its speed outside lava. */
    private static final double COLD = -0.34F;
    /** Of a horse's flags. */
    private static final int SADDLED = 4;
    private static final int[] NOBODY = {};

    private static final class Seen {
        final VehicleTypes.Type type;
        /** Something its rider steers it by. */
        boolean saddled;
        /** It says that it stays where it is. */
        boolean still;
        double scale = 1.0D;
        double speed;
        double step;
        double jump;
        double gravity = PLAIN_GRAVITY;
        /** Attributes that change its movement and are not modelled: a bit for each. */
        int odd;
        int jumpBoost;
        boolean slowFalling;
        boolean levitates;
        /** Ticks its rider's stick may still make it faster, counted from the client's answer to {@link #boostSeq} on. */
        int boost;
        long boostSeq;

        Seen(VehicleTypes.Type type) {
            this.type = type;
            this.speed = type.plainSpeed;
            this.step = type.plainStep;
            this.jump = type.plainJump;
        }

        double step(boolean attributes) {
            return attributes ? Math.max(VehicleTypes.RIDDEN_STEP, step) : type.plainStep;
        }

        double jump() {
            double full = jump + JUMP_BOOST * jumpBoost;
            switch (type.kind) {
                case ConnectionEvents.VEHICLE_HORSE:
                    return full;
                case ConnectionEvents.VEHICLE_CAMEL:
                    return VehiclePhysics.CAMEL_LIFT * full;
                case ConnectionEvents.VEHICLE_NAUTILUS:
                    return FreePhysics.NAUTILUS_LAND_DASH * speed;
                default:
                    return 0.0D;
            }
        }
    }

    private final IntObjectMap<Seen> seen = new IntObjectMap<>(8);

    /** What the client sits on, or -1. */
    private int ridden = -1;
    /** Who sits in front of it, and whether the client may not show somebody who does. */
    private int[] ahead = NOBODY;
    private boolean unsure;

    // As the core last heard it.
    private int toldId = -1;
    private int toldKind;
    private float toldWidth;
    private float toldHeight;
    private float toldSpeed;
    private float toldStep;
    private float toldJump;
    private double toldGravity;

    /** {@code type}: null for one that is not followed. */
    void spawned(int id, VehicleTypes.Type type) {
        if (type == null) {
            seen.remove(id);
        } else {
            seen.put(id, new Seen(type));
        }
    }

    /** Whether the client sits on it. */
    boolean carries(int id) {
        return id != -1 && id == ridden;
    }

    /** Whether it is a mount in sight, for what tells of a saddle or an effect. */
    boolean mount(int id) {
        Seen one = seen.get(id);
        return one != null && one.type.mount();
    }

    /** Everybody who sits on it from now on, the first in front. */
    void riders(PlayerContext player, ConnectionEvents sink, long now, int vehicle, int[] riders) {
        int self = player.selfEntityId();
        int seat = 0;
        while (seat < riders.length && riders[seat] != self) {
            seat++;
        }
        if (seat == riders.length) {
            if (carries(vehicle)) {
                leave(player, sink, now);
            }
            return;
        }
        ridden = vehicle;
        unsure = false;
        ahead = seat == 0 ? NOBODY : new int[seat];
        for (int i = 0; i < seat; i++) {
            // One the client does not show leaves its seat to the next.
            boolean shown = Riders.follows(player, riders[i]);
            ahead[i] = shown ? riders[i] : -1;
            unsure |= !shown;
        }
        tell(player, sink, now);
    }

    /** These are gone: one who sat in front leaves the reins to the next until the server says more. */
    void removed(PlayerContext player, ConnectionEvents sink, long now, int[] ids) {
        boolean changed = false;
        for (int id : ids) {
            seen.remove(id);
            if (carries(id)) {
                leave(player, sink, now);
            }
            for (int i = 0; i < ahead.length; i++) {
                if (ahead[i] == id) {
                    ahead[i] = -1;
                    changed = true;
                }
            }
        }
        if (changed) {
            tell(player, sink, now);
        }
    }

    /** The client's world is a new one. */
    void clear(PlayerContext player, ConnectionEvents sink, long now) {
        seen.clear();
        leave(player, sink, now);
    }

    private void leave(PlayerContext player, ConnectionEvents sink, long now) {
        ridden = -1;
        ahead = NOBODY;
        tell(player, sink, now);
    }

    /** What the server says of a mount in sight ({@link #mount}), or of where the client's vehicle is to go. */
    void sent(PacketSendEvent event, PacketType.Play.Server type, PlayerContext player, ConnectionEvents sink, long now) {
        if (type == PacketType.Play.Server.VEHICLE_MOVE) {
            WrapperPlayServerVehicleMove back = new WrapperPlayServerVehicleMove(event);
            Vector3d to = back.getPosition();
            sink.serverVehicleMove(now, to.getX(), to.getY(), to.getZ(), back.getYaw(), back.getPitch());
        } else if (type == PacketType.Play.Server.ENTITY_EQUIPMENT) {
            WrapperPlayServerEntityEquipment worn = new WrapperPlayServerEntityEquipment(event);
            wears(player, sink, now, worn.getEntityId(), worn.getEquipment());
        } else {
            WrapperPlayServerEntityMetadata told = new WrapperPlayServerEntityMetadata(event);
            metadata(player, sink, now, told.getEntityId(), told.getEntityMetadata());
        }
    }

    private void metadata(PlayerContext player, ConnectionEvents sink, long now, int id, List<EntityData<?>> fields) {
        Seen one = seen.get(id);
        if (one == null) {
            return;
        }
        for (EntityData<?> data : fields) {
            if (data.getIndex() == one.type.saddleIndex) {
                Object value = data.getValue();
                saddle(player, sink, now, id, one, value instanceof Byte ? ((Byte) value & SADDLED) != 0
                        : Boolean.TRUE.equals(value));
            } else if (data.getIndex() == one.type.stillIndex) {
                one.still = Boolean.TRUE.equals(data.getValue());
                if (carries(id)) {
                    tell(player, sink, now);
                }
            } else if (data.getIndex() == one.type.boostIndex && data.getValue() instanceof Integer) {
                // The client counts its own ticks in the saddle, and ends it in the one after.
                one.boost = (Integer) data.getValue() + 2;
                one.boostSeq = player.latency().sentSequence();
                if (carries(id)) {
                    tell(player, sink, now);
                }
            }
        }
    }

    /** The client moved what it rides, once in each of its ticks. */
    void moved(WrapperPlayClientVehicleMove move, PlayerContext player, ConnectionEvents sink, long now) {
        Vector3d to = move.getPosition();
        if (CrasherChecks.invalidNumbers(true, to.getX(), to.getY(), to.getZ(), true, move.getYaw(), move.getPitch())) {
            return;
        }
        sink.clientVehicleMove(now, to.getX(), to.getY(), to.getZ(), move.getYaw(), move.getPitch());
        Seen one = ridden == -1 ? null : seen.get(ridden);
        if (one != null && one.boost > 0 && player.latency().ackedSequence() > one.boostSeq && --one.boost == 0) {
            tell(player, sink, now);
        }
    }

    private void wears(PlayerContext player, ConnectionEvents sink, long now, int id, List<Equipment> worn) {
        Seen one = seen.get(id);
        for (Equipment piece : worn) {
            if (one != null && piece.getSlot() == one.type.reins) {
                saddle(player, sink, now, id, one, piece.getItem() != null && !piece.getItem().isEmpty());
            }
        }
    }

    private void saddle(PlayerContext player, ConnectionEvents sink, long now, int id, Seen one, boolean on) {
        one.saddled = on;
        if (carries(id)) {
            tell(player, sink, now);
        }
    }

    void attributes(PlayerContext player, ConnectionEvents sink, long now, int id,
                    List<WrapperPlayServerUpdateAttributes.Property> told) {
        Seen one = seen.get(id);
        if (one == null || !one.type.mount()) {
            return;
        }
        for (WrapperPlayServerUpdateAttributes.Property p : told) {
            if (p.getAttribute() == one.type.speedAttribute) {
                one.speed = warm(p);
            } else {
                attribute(one, OwnAttributes.of(p.getAttribute()), p.calcValue());
            }
        }
        if (carries(id)) {
            tell(player, sink, now);
        }
    }

    /** A strider's own client says when it is cold: what the server says of that comes later, and is left out. */
    private static double warm(WrapperPlayServerUpdateAttributes.Property speed) {
        List<WrapperPlayServerUpdateAttributes.PropertyModifier> kept = new ArrayList<>(speed.getModifiers());
        boolean cold = kept.removeIf(m -> m.getAmount() == COLD
                && m.getOperation() == WrapperPlayServerUpdateAttributes.PropertyModifier.Operation.MULTIPLY_BASE);
        return cold ? new WrapperPlayServerUpdateAttributes.Property(speed.getAttribute(), speed.getValue(), kept).calcValue()
                : speed.calcValue();
    }

    private static void attribute(Seen one, int attribute, double value) {
        double plain = 0.0D;
        switch (attribute) {
            case ConnectionEvents.ATTRIBUTE_SCALE:
                one.scale = value;
                return;
            case ConnectionEvents.ATTRIBUTE_STEP_HEIGHT:
                one.step = value;
                return;
            case ConnectionEvents.ATTRIBUTE_JUMP_STRENGTH:
                one.jump = value;
                return;
            case ConnectionEvents.ATTRIBUTE_GRAVITY:
                one.gravity = value;
                return;
            case ConnectionEvents.ATTRIBUTE_AIR_DRAG:
            case ConnectionEvents.ATTRIBUTE_FRICTION:
                plain = 1.0D;
                break;
            case ConnectionEvents.ATTRIBUTE_BOUNCINESS:
            case ConnectionEvents.ATTRIBUTE_WATER_EFFICIENCY:
                break;
            default:
                return;
        }
        one.odd = value == plain ? one.odd & ~(1 << attribute) : one.odd | 1 << attribute;
    }

    /** The keys of a rider before 1.21.2, which sends them in every tick of a ride. */
    static void keys(ConnectionEvents sink, WrapperPlayClientSteerVehicle steer, long now) {
        sink.clientSteerVehicle(now, steer.getSideways(), steer.getForward(), steer.isJump(), steer.isUnmount());
    }

    /** An effect of a mount: the server tells its riders ({@code LivingEntity.sendEffectToPassengers}). */
    void effect(PlayerContext player, ConnectionEvents sink, long now, int id, PotionType type, int level) {
        Seen one = seen.get(id);
        if (one == null || type == null) {
            return;
        }
        if (type == PotionTypes.JUMP_BOOST) {
            one.jumpBoost = level;
        } else if (type == PotionTypes.SLOW_FALLING) {
            one.slowFalling = level > 0;
        } else if (type == PotionTypes.LEVITATION) {
            one.levitates = level > 0;
        } else {
            return;
        }
        if (carries(id)) {
            tell(player, sink, now);
        }
    }

    private void tell(PlayerContext player, ConnectionEvents sink, long now) {
        Seen one = ridden == -1 ? null : seen.get(ridden);
        int kind = kind(one);
        float width = 0.0F;
        float height = 0.0F;
        float speed = 0.0F;
        float step = 0.0F;
        float jump = 0.0F;
        double gravity = 0.0D;
        if (kind == ConnectionEvents.VEHICLE_BOAT) {
            width = one.type.width;
            height = one.type.height;
            gravity = BOAT_GRAVITY;
        } else if (one != null && one.type.mount()) {
            boolean attributes = player.protocol() >= Protocols.V1_20_5;
            double scale = attributes ? one.scale : 1.0D;
            width = (float) (one.type.width * scale);
            height = (float) (one.type.height * scale);
            speed = (float) (one.speed * one.type.times * (one.boost > 0 ? BOOST : 1.0D));
            step = (float) one.step(attributes);
            jump = (float) one.jump();
            gravity = one.slowFalling || one.levitates ? Double.NaN : attributes ? one.gravity : PLAIN_GRAVITY;
        }
        if (ridden == toldId && kind == toldKind && width == toldWidth && height == toldHeight && speed == toldSpeed
                && step == toldStep && jump == toldJump && Double.compare(gravity, toldGravity) == 0) {
            return;
        }
        toldId = ridden;
        toldKind = kind;
        toldWidth = width;
        toldHeight = height;
        toldSpeed = speed;
        toldStep = step;
        toldJump = jump;
        toldGravity = gravity;
        sink.serverVehicle(now, ridden, kind, width, height, speed, step, jump, gravity);
    }

    private int kind(Seen one) {
        if (ridden == -1 || one != null && one.type.kind == ConnectionEvents.VEHICLE_NONE) {
            return ConnectionEvents.VEHICLE_NONE;
        }
        for (int rider : ahead) {
            if (rider != -1) {
                return ConnectionEvents.VEHICLE_NONE;
            }
        }
        boolean known = one != null && !unsure && (!one.type.mount() || one.saddled && !one.still && one.odd == 0);
        return known ? one.type.kind : ConnectionEvents.VEHICLE_OTHER;
    }
}
