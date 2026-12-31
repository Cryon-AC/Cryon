package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.attribute.Attribute;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.potion.PotionTypes;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRemoveEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerVehicleMove;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.replay.NoOpConnectionEvents;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What the core gets of the boat or mount a modern server's client sits on. */
class ModernVehicleTest {

    private static final int SELF = 1;
    private static final int MOUNT = 40;
    private static final int OTHER = 41;
    private static final int[] SERVERS = {Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_11, Protocols.V26_4};

    private final List<String> got = new ArrayList<>();

    @Test
    void aHorseIsToldWithItsSaddleItsAttributesAndItsEffects() {
        for (int server : SERVERS) {
            ModernWire wire = wire(server);
            spawn(wire, EntityTypes.HORSE, MOUNT);
            seat(wire, MOUNT, SELF);
            told("40 other 1.40x1.60 speed 0.2250 step 1.00 jump 0.70 fall 0.080");
            saddle(wire, true);
            told("40 horse 1.40x1.60 speed 0.2250 step 1.00 jump 0.70 fall 0.080");
            saddle(wire, true);
            told();
            attribute(wire, Attributes.MOVEMENT_SPEED, 0.3375D);
            told("40 horse 1.40x1.60 speed 0.3375 step 1.00 jump 0.70 fall 0.080");
            attribute(wire, Attributes.JUMP_STRENGTH, 1.2D);
            told("40 horse 1.40x1.60 speed 0.3375 step 1.00 jump 1.20 fall 0.080");
            attribute(wire, Attributes.SCALE, 2.0D);
            told("40 horse 2.80x3.20 speed 0.3375 step 1.00 jump 1.20 fall 0.080");
            attribute(wire, Attributes.STEP_HEIGHT, 3.0D);
            told("40 horse 2.80x3.20 speed 0.3375 step 3.00 jump 1.20 fall 0.080");
            attribute(wire, Attributes.GRAVITY, 0.02D);
            told("40 horse 2.80x3.20 speed 0.3375 step 3.00 jump 1.20 fall 0.020");
            wire.send(new WrapperPlayServerEntityEffect(MOUNT, PotionTypes.SLOW_FALLING, 0, 600, (byte) 0), 2L);
            told("40 horse 2.80x3.20 speed 0.3375 step 3.00 jump 1.20 fall NaN");
            wire.send(new WrapperPlayServerRemoveEntityEffect(MOUNT, PotionTypes.SLOW_FALLING), 2L);
            told("40 horse 2.80x3.20 speed 0.3375 step 3.00 jump 1.20 fall 0.020");
            attribute(wire, Attributes.STEP_HEIGHT, 1.0D);
            got.clear();
            wire.send(new WrapperPlayServerEntityEffect(MOUNT, PotionTypes.JUMP_BOOST, 1, 600, (byte) 0), 2L);
            told("40 horse 2.80x3.20 speed 0.3375 step 1.00 jump 1.40 fall 0.020");
            saddle(wire, false);
            told("40 other 2.80x3.20 speed 0.3375 step 1.00 jump 1.40 fall 0.020");
            seat(wire, MOUNT);
            told("-1 none 0.00x0.00 speed 0.0000 step 0.00 jump 0.00 fall 0.000");
            attribute(wire, Attributes.STEP_HEIGHT, 2.0D);
            told();
        }
    }

    @Test
    void whoSitsBehindSteersOnceTheOneInFrontIsGone() {
        for (int server : SERVERS) {
            ModernWire wire = wire(server);
            spawn(wire, server >= Protocols.V1_21_2 ? EntityTypes.OAK_BOAT : EntityTypes.BOAT, MOUNT);
            spawn(wire, EntityTypes.ZOMBIE, OTHER);
            seat(wire, MOUNT, OTHER, SELF);
            told("40 none 0.00x0.00 speed 0.0000 step 0.00 jump 0.00 fall 0.000");
            wire.send(new WrapperPlayServerDestroyEntities(OTHER), 2L);
            told("40 boat 1.38x0.56 speed 0.0000 step 0.00 jump 0.00 fall 0.040");
            // One this client may not show: who steers is not known.
            seat(wire, MOUNT, 77, SELF);
            told("40 other 0.00x0.00 speed 0.0000 step 0.00 jump 0.00 fall 0.000");
            seat(wire, MOUNT, SELF, 77);
            told("40 boat 1.38x0.56 speed 0.0000 step 0.00 jump 0.00 fall 0.040");
            wire.send(new WrapperPlayServerDestroyEntities(MOUNT), 2L);
            told("-1 none 0.00x0.00 speed 0.0000 step 0.00 jump 0.00 fall 0.000");
        }
    }

    @Test
    void theOthersAreNotSteered() {
        for (int server : SERVERS) {
            ModernWire wire = wire(server);
            spawn(wire, EntityTypes.MINECART, MOUNT);
            seat(wire, MOUNT, SELF);
            told("40 none 0.00x0.00 speed 0.0000 step 0.00 jump 0.00 fall 0.000");
            spawn(wire, EntityTypes.CAMEL, OTHER);
            seat(wire, OTHER, SELF);
            told("41 other 0.00x0.00 speed 0.0000 step 0.00 jump 0.00 fall 0.000");
            seat(wire, MOUNT);
            told();
        }
    }

    @Test
    void itsMovesMotionsAndCorrectionsAreTold() {
        for (int server : SERVERS) {
            ModernWire wire = wire(server);
            spawn(wire, EntityTypes.STRIDER, MOUNT);
            speed(wire);
            told();
            seat(wire, MOUNT, SELF);
            got.clear();
            speed(wire);
            told("motion 40 1.0 0.0 -1.0");
            wire.send(new WrapperPlayServerVehicleMove(new Vector3d(3.5D, 70.0D, 4.5D), 90.0F, 0.0F), 3L);
            told("back 3.5 70.0 4.5");
            move(wire, 3.25D);
            told("move 3.25 70.0 4.5 90.0");
            wire.receive(PacketType.Play.Client.ENTITY_ACTION, 4L, b -> {
                ByteBufHelper.writeVarInt(b, SELF);
                ByteBufHelper.writeVarInt(b, wire.serverProtocol >= Protocols.V1_21_6 ? 3 : 5);
                ByteBufHelper.writeVarInt(b, 60);
            });
            told("jump 60");
            move(wire, Double.NaN);
            told();
        }
    }

    /** Its rider's stick makes it faster for as many of the client's ticks as the server says. */
    @Test
    void aStickMakesAStriderAndAPigFasterForAWhile() {
        for (int server : SERVERS) {
            int field = server >= Protocols.V26_1 ? 18 : 17;
            boosted(wire(server), EntityTypes.STRIDER, field, 0.55D * 0.175D);
            boosted(wire(server), EntityTypes.PIG, server < Protocols.V1_21_5 ? 18 : field, 0.225D * 0.25D);
        }
    }

    private void boosted(ModernWire wire, EntityType type, int field, double speed) {
        spawn(wire, type, MOUNT);
        seat(wire, MOUNT, SELF);
        assertEquals(String.format(Locale.ROOT, "speed %.4f", (float) speed), speed(got.get(0)));
        got.clear();
        wire.send(new WrapperPlayServerEntityMetadata(MOUNT, Collections.singletonList(
                new EntityData<>(field, EntityDataTypes.INT, 3))), 1L);
        assertEquals(String.format(Locale.ROOT, "speed %.4f", (float) (speed * 2.15D)), speed(got.get(0)));
        move(wire, 1.0D); // before the client had it
        wire.session.sink().serverTransaction(4L, 0, (short) -7, false);
        wire.session.sink().clientTransaction(4L, 0, (short) -7, true);
        for (int i = 0; i < 4; i++) {
            move(wire, 1.0D);
        }
        got.removeIf(line -> line.startsWith("move"));
        // The client sees for itself that a strider is cold.
        wire.send(new WrapperPlayServerUpdateAttributes(MOUNT, Collections.singletonList(
                new WrapperPlayServerUpdateAttributes.Property(Attributes.MOVEMENT_SPEED,
                        type == EntityTypes.STRIDER ? 0.175D : 0.25D, Collections.singletonList(
                        new WrapperPlayServerUpdateAttributes.PropertyModifier(ResourceLocation.minecraft("suffocating"),
                                -0.34F, WrapperPlayServerUpdateAttributes.PropertyModifier.Operation.MULTIPLY_BASE))))), 1L);
        assertEquals(1, got.size(), got.toString());
        move(wire, 1.0D);
        assertEquals(String.format(Locale.ROOT, "speed %.4f", (float) speed), speed(got.get(got.size() - 1)));
        got.clear();
    }

    private static String speed(String told) {
        return told.substring(told.indexOf("speed"), told.indexOf(" step"));
    }

    private static void move(ModernWire wire, double x) {
        wire.receive(PacketType.Play.Client.VEHICLE_MOVE, 4L, b -> {
            b.writeDouble(x);
            b.writeDouble(70.0D);
            b.writeDouble(4.5D);
            b.writeFloat(90.0F);
            b.writeFloat(0.0F);
            b.writeBoolean(true);
        });
    }

    /** What the core got since the last call. */
    private void told(String... expected) {
        assertEquals(Arrays.asList(expected), got);
        got.clear();
    }

    private ModernWire wire(int protocol) {
        PacketEventsForTests.install();
        ModernWire wire = new ModernWire(protocol, protocol, SELF, violation -> { });
        wire.session.recorders.setTraceSink(new NoOpConnectionEvents() {
            @Override
            public void serverVehicle(long nanos, int id, int kind, float width, float height, float speed, float step,
                                      float jump, double gravity) {
                String[] kinds = {"none", "boat", "horse", "other", "strider", "pig"};
                got.add(String.format(Locale.ROOT, "%d %s %.2fx%.2f speed %.4f step %.2f jump %.2f fall %.3f", id, kinds[kind],
                        width, height, speed, step, jump, gravity));
            }

            @Override
            public void serverVehicleMotion(long nanos, int id, double x, double y, double z) {
                got.add("motion " + id + ' ' + x + ' ' + y + ' ' + z);
            }

            @Override
            public void serverVehicleMove(long nanos, double x, double y, double z, float yaw, float pitch) {
                got.add("back " + x + ' ' + y + ' ' + z);
            }

            @Override
            public void clientRidingJump(long nanos, int boost) {
                got.add("jump " + boost);
            }

            @Override
            public void clientVehicleMove(long nanos, double x, double y, double z, float yaw, float pitch) {
                got.add("move " + x + ' ' + y + ' ' + z + ' ' + yaw);
            }
        });
        return wire;
    }

    private static void spawn(ModernWire wire, EntityType type, int id) {
        wire.send(new WrapperPlayServerSpawnEntity(id, new UUID(1L, id), type,
                new Location(1.5D, 80.0D, -3.5D, 0.0F, 0.0F), 0.0F, 0, new Vector3d(0.0D, 0.0D, 0.0D)), 1L);
    }

    private static void seat(ModernWire wire, int vehicle, int... riders) {
        wire.send(new WrapperPlayServerSetPassengers(vehicle, riders), 1L);
    }

    private static void saddle(ModernWire wire, boolean on) {
        if (wire.serverProtocol >= Protocols.V1_21_5) {
            wire.send(new WrapperPlayServerEntityEquipment(MOUNT, Collections.singletonList(new Equipment(
                    EquipmentSlot.SADDLE, on ? ItemStack.builder().type(ItemTypes.SADDLE).build() : ItemStack.EMPTY))), 1L);
        } else {
            wire.send(new WrapperPlayServerEntityMetadata(MOUNT, Collections.singletonList(
                    new EntityData<>(17, EntityDataTypes.BYTE, (byte) (on ? 6 : 2)))), 1L);
        }
    }

    private static void attribute(ModernWire wire, Attribute attribute, double value) {
        wire.send(new WrapperPlayServerUpdateAttributes(MOUNT, Collections.singletonList(
                new WrapperPlayServerUpdateAttributes.Property(attribute, value, new ArrayList<>()))), 1L);
    }

    private static void speed(ModernWire wire) {
        wire.send(PacketType.Play.Server.ENTITY_VELOCITY, 3L, b -> {
            ByteBufHelper.writeVarInt(b, MOUNT);
            ModernEncoder.velocity(b, new Vector3d(1.0D, 0.0D, -1.0D), wire.serverProtocol);
        }, null);
    }
}
