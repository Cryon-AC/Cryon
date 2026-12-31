package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.movement.vehicle.FreePhysics;
import com.rajozost.anticheat.core.movement.vehicle.VehiclePhysics;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.Random;
import java.util.Set;

/** The real client's player on a boat or mount of the game's own, which it steers with its keys. */
final class Ride {

    /** What it sits on, as {@code EntityType} names it. */
    enum Mount {
        BOAT, HORSE, STRIDER, PIG, CAMEL, CAMEL_HUSK, HAPPY_GHAST, NAUTILUS;

        boolean camel() {
            return this == CAMEL || this == CAMEL_HUSK;
        }

        /** What it is made with. */
        private double speed(Random r) {
            return switch (this) {
                case BOAT -> 0.0D;
                case HORSE, STRIDER, PIG -> 0.1125D + r.nextDouble() * 0.225D;
                case CAMEL, CAMEL_HUSK -> 0.09F * (0.5D + r.nextDouble());
                case HAPPY_GHAST -> 0.05D * (0.5D + r.nextDouble());
                case NAUTILUS -> 0.5D + r.nextDouble();
            };
        }
    }

    static final int ID = 7;
    private static final double BOOSTED = 2.15D;

    private final RealClient client;
    private final Reach reach;
    final Mount mount;
    final Object vehicle;
    private double speed;
    private double jump = 0.7D;
    /** Whether the bridge tells of a pig or strider that its rider made faster. */
    boolean boosted;

    Ride(RealClient client, Mount mount, Random r) throws ReflectiveOperationException {
        this.client = client;
        this.reach = client.reach;
        this.mount = mount;
        client.answers.put("Mob.isSaddled", true);
        client.answers.put("AbstractHorse.isSaddled", true);
        client.answers.put("Pig.isSaddled", true);
        client.answers.put("Strider.isSaddled", true);
        client.answers.put("Mob.isWearingBodyArmor", true);
        vehicle = make(mount);
        client.answers.put("ClientLevel.getEntity", vehicle);
        call("setId", ID);
        double x = client.number("getX");
        double y = client.number("getY");
        double z = client.number("getZ");
        call("setPos", x, y, z);
        call("setOldPosAndRot");
        speed = mount.speed(r);
        if (mount == Mount.HAPPY_GHAST) {
            attribute("FLYING_SPEED", speed);
        } else if (mount != Mount.BOAT) {
            attribute("MOVEMENT_SPEED", speed);
            if (mount == Mount.HORSE || mount.camel()) {
                jump = 0.4D + r.nextDouble() * 0.9D;
                attribute("JUMP_STRENGTH", jump);
            } else if (hasStick()) {
                client.hold(client.item(mount == Mount.PIG ? "CARROT_ON_A_STICK" : "WARPED_FUNGUS_ON_A_STICK", 0));
            }
        }
        // The server had it a little farther on when the ride began.
        glide(new double[] {x + r.nextGaussian(), y, z + r.nextGaussian()});
        int arguments = reach.method(client.player.getClass(), "startRiding", 3) != null ? 3 : 2;
        boolean sits = (Boolean) (arguments == 3 ? client.call("startRiding", vehicle, true, true)
                : client.call("startRiding", vehicle, true));
        if (!sits) {
            throw new IllegalStateException("it does not sit on " + vehicle);
        }
    }

    /** Whether this release has it, and it can be made without the server's data packs. */
    static boolean exists(RealClient client, Mount mount) {
        return switch (mount) {
            case BOAT, HORSE, STRIDER -> true;
            case CAMEL -> client.protocol >= Protocols.V1_20;
            // From 1.21.5 on a pig asks the registries which one it is.
            case PIG -> client.protocol < Protocols.V1_21_5;
            case HAPPY_GHAST -> client.protocol >= Protocols.V1_21_6;
            case CAMEL_HUSK, NAUTILUS -> client.protocol >= Protocols.V1_21_11;
        };
    }

    private Object make(Mount mount) throws ReflectiveOperationException {
        String types = reach.has("world.entity.EntityTypes") ? "world.entity.EntityTypes" : "world.entity.EntityType";
        Object type = mount == Mount.BOAT ? reach.constant(types, "OAK_BOAT", "BOAT") : reach.constant(types, mount.name());
        Object made = client.protocol < Protocols.V1_21_2 ? reach.call(type, "create", client.level)
                : reach.call(type, "create", client.level, reach.constant("world.entity.EntitySpawnReason", "LOAD"));
        if (made == null) {
            throw new IllegalStateException("no " + mount);
        }
        return made;
    }

    Object call(String method, Object... arguments) throws ReflectiveOperationException {
        return reach.call(vehicle, method, arguments);
    }

    private void attribute(String name, double value) throws ReflectiveOperationException {
        Object attribute = client.protocol < Protocols.V1_20_5 && name.equals("JUMP_STRENGTH")
                ? reach.constant("world.entity.ai.attributes.Attributes", "JUMP_STRENGTH")
                : reach.constant("world.entity.ai.attributes.Attributes", name);
        reach.call(call("getAttribute", attribute), "setBaseValue", value);
    }

    /** The next jump is a full one, however long the key was held. */
    void charge() throws ReflectiveOperationException {
        Reach.field(client.player.getClass(), "jumpRidingScale").setFloat(client.player, 1.0F);
    }

    /** What the bridge tells of it. */
    void tell(PlayerContext player, long now) throws ReflectiveOperationException {
        float width = (Float) call("getBbWidth");
        float height = (Float) call("getBbHeight");
        int kind = switch (mount) {
            case BOAT -> ConnectionEvents.VEHICLE_BOAT;
            case HORSE -> ConnectionEvents.VEHICLE_HORSE;
            case STRIDER -> ConnectionEvents.VEHICLE_STRIDER;
            case PIG -> ConnectionEvents.VEHICLE_PIG;
            case CAMEL, CAMEL_HUSK -> ConnectionEvents.VEHICLE_CAMEL;
            case HAPPY_GHAST -> ConnectionEvents.VEHICLE_GHAST;
            case NAUTILUS -> ConnectionEvents.VEHICLE_NAUTILUS;
        };
        double times = switch (mount) {
            case STRIDER -> 0.55D;
            case PIG -> 0.225D;
            default -> 1.0D;
        } * (boosted ? BOOSTED : 1.0D);
        double lift = mount == Mount.HORSE ? jump : mount.camel() ? jump * VehiclePhysics.CAMEL_LIFT
                : mount == Mount.NAUTILUS ? speed * FreePhysics.NAUTILUS_LAND_DASH : 0.0D;
        player.serverVehicle(now, ID, kind, width, height, (float) (speed * times),
                mount == Mount.BOAT ? 0.0F : mount.camel() ? 1.5F : 1.0F, (float) lift, mount == Mount.BOAT ? 0.04D : 0.08D);
    }

    /** A cheat's: so many times the speed the server gave it. */
    void speed(double times) throws ReflectiveOperationException {
        attribute(mount == Mount.HAPPY_GHAST ? "FLYING_SPEED" : "MOVEMENT_SPEED", speed * times);
    }

    /** A cheat's: so many times the jump the server gave it. */
    void jump(double times) throws ReflectiveOperationException {
        attribute("JUMP_STRENGTH", jump * times);
    }

    double[] motion() throws ReflectiveOperationException {
        return RealClient.numbers(call("getDeltaMovement"));
    }

    double[] at() throws ReflectiveOperationException {
        return RealClient.numbers(call("position"));
    }

    /** One tick of the client's level: the vehicle's, then its rider's, which sends what both did. */
    void tick() throws ReflectiveOperationException {
        begin(vehicle);
        call("tick");
        begin(client.player);
        client.call("rideTick");
        if (reach.method(client.player.getClass(), "sendChanges", 0) != null) {
            client.call("sendChanges");
        }
    }

    /** What the level does before an entity's own tick: from 26.3 on it glides there too ({@code Entity.commonTick}). */
    private void begin(Object entity) throws ReflectiveOperationException {
        reach.call(entity, reach.method(entity.getClass(), "commonTick", 0) != null ? "commonTick" : "setOldPosAndRot");
        Reach.field(entity.getClass(), "tickCount").set(entity, (Integer) Reach.get(entity, "tickCount") + 1);
    }

    boolean hasStick() {
        return mount == Mount.PIG || mount == Mount.STRIDER;
    }

    /** Its rider used the stick in its hand: for how many ticks it is faster. */
    int boost() throws ReflectiveOperationException {
        call("boost");
        Object steering = Reach.get(vehicle, "steering");
        return (Integer) (client.protocol < Protocols.V1_19_4 ? Reach.get(steering, "boostTimeTotal")
                : reach.call(steering, "boostTimeTotal"));
    }

    /** {@code ClientPacketListener.handleSetEntityMotion}: from 1.21.9 on in the precision the test sent it. */
    void push(double[] motion) throws ReflectiveOperationException {
        call("setDeltaMovement", client.vector(motion));
    }

    /** The server's {@code ClientboundMoveVehiclePacket}. */
    void back(double[] to, float yaw, float pitch) throws ReflectiveOperationException {
        Class<?> type = reach.type("network.protocol.game.ClientboundMoveVehiclePacket");
        Object packet = client.protocol < Protocols.V26_3
                ? Reach.record(type, "position", client.vector(to), "x", to[0], "y", to[1], "z", to[2], "yRot", yaw,
                        "xRot", pitch)
                : Reach.record(type, "movingTo", reach.callStatic(reach.type("core.PositionAndRotation"), "of",
                        client.vector(to), yaw, pitch));
        reach.call(client.connection, "handleMoveVehicle", packet);
    }

    /** The server's {@code ClientboundTeleportEntityPacket}, 1.21.2+: older clients drop it for one that they steer. */
    void teleport(double[] to, double[] motion, float yaw, float pitch) throws ReflectiveOperationException {
        Object change = Reach.record(reach.type("world.entity.PositionMoveRotation"), "position", client.vector(to),
                "deltaMovement", client.vector(motion), "yRot", yaw, "xRot", pitch);
        reach.call(client.connection, "handleTeleportEntity", Reach.record(
                reach.type("network.protocol.game.ClientboundTeleportEntityPacket"), "id", ID, "change", change,
                "relatives", Set.of(), "onGround", false));
    }

    /** Where the server had it last, before its client steers it. */
    private void glide(double[] to) throws ReflectiveOperationException {
        if (client.protocol >= Protocols.V1_21_5) {
            call("moveOrInterpolateTo", client.vector(to), 0.0F, 0.0F);
        } else if (reach.method(vehicle.getClass(), "lerpTo", 6) != null) {
            call("lerpTo", to[0], to[1], to[2], 0.0F, 0.0F, 3);
        } else {
            call("lerpTo", to[0], to[1], to[2], 0.0F, 0.0F, 3, false);
        }
    }
}
