package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.attribute.Attribute;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemEnchantments;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.enchantment.type.EnchantmentTypes;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTInt;
import com.github.retrooper.packetevents.protocol.nbt.NBTList;
import com.github.retrooper.packetevents.protocol.nbt.NBTString;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.particle.Particle;
import com.github.retrooper.packetevents.protocol.particle.data.ParticleColorData;
import com.github.retrooper.packetevents.protocol.particle.type.ParticleTypes;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.potion.PotionTypes;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.rajozost.anticheat.core.shield.ShieldOption;
import com.rajozost.anticheat.core.shield.ShieldSettings;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a client of a modern server is told of the others, with the server's bytes sent through the bridge. */
class ModernShieldTest {

    private static final int[] SERVERS = {Protocols.V1_20, Protocols.V1_20_3, Protocols.V1_20_5, Protocols.V1_21_2,
            Protocols.V1_21_11, Protocols.V26_4};
    private static final int SELF = 1;
    private static final int OTHER = 50;
    private static final int COW = 51;

    private ModernWire wire;
    private int server;

    /** On every server, with these options on. */
    private void each(Consumer<ModernShieldTest> test, ShieldOption... on) {
        for (int release : SERVERS) {
            PacketEventsForTests.install();
            server = release;
            wire = new ModernWire(release, release, SELF, violation -> { });
            wire.shield = ShieldSettings.OFF;
            for (ShieldOption option : on) {
                wire.shield = wire.shield.with(option, true);
            }
            spawn(OTHER);
            wire.send(spawned(EntityTypes.COW, COW), 1L);
            test.accept(this);
        }
    }

    private void spawn(int id) {
        wire.send(server < Protocols.V1_20_2 ? new WrapperPlayServerSpawnPlayer(id, new UUID(1L, id),
                new Location(1.5D, 80.0D, -3.5D, 0.0F, 0.0F)) : spawned(EntityTypes.PLAYER, id), 1L);
    }

    private static PacketWrapper<?> spawned(EntityType type, int id) {
        return new WrapperPlayServerSpawnEntity(id, new UUID(1L, id), type,
                new Location(1.5D, 80.0D, -3.5D, 0.0F, 0.0F), 0.0F, 0, new Vector3d(0.0D, 0.0D, 0.0D));
    }

    // ---- metadata -------------------------------------------------------------------------------------------------

    private int absorption() {
        return server >= Protocols.V1_21_9 ? 17 : 15;
    }

    private static EntityData<?> f(int index, float value) {
        return new EntityData<>(index, EntityDataTypes.FLOAT, value);
    }

    /** What the client gets of these entries, null if nothing. */
    private String told(int id, EntityData<?>... entries) {
        WrapperPlayServerEntityMetadata out = (WrapperPlayServerEntityMetadata) wire.told(
                new WrapperPlayServerEntityMetadata(id, new ArrayList<>(Arrays.asList(entries))), 2L);
        return out == null ? null : out.getEntityMetadata().stream().map(d -> d.getIndex() + "=" + d.getValue())
                .collect(Collectors.joining(" "));
    }

    @Test
    void healthAndAbsorptionTellNothing() {
        each(t -> {
            int a = absorption();
            assertEquals("1=300 9=20.0", told(OTHER, new EntityData<>(1, EntityDataTypes.INT, 300), f(9, 7.5F),
                    f(a, 4.0F)), "no absorption, as a new player");
            assertNull(told(OTHER, f(9, 3.0F), f(a, 2.0F)), "the client holds both already");
            assertEquals("1=299", told(OTHER, new EntityData<>(1, EntityDataTypes.INT, 299), f(9, 2.0F)));
            assertEquals("9=0.0", told(OTHER, f(9, 0.0F)), "it dies for everybody");
            assertEquals("9=20.0", told(OTHER, f(9, 20.0F)));
            assertEquals("9=7.5", told(COW, f(9, 7.5F)));
            assertEquals("9=7.5 " + a + "=4.0", told(SELF, f(9, 7.5F), f(a, 4.0F)));
        }, ShieldOption.HEALTH);
    }

    @Test
    void aNewEntityStartsFromNothing() {
        each(t -> {
            assertEquals("9=20.0", told(OTHER, f(9, 7.5F)));
            wire.send(new WrapperPlayServerDestroyEntities(OTHER), 3L);
            assertEquals("9=7.5", told(OTHER, f(9, 7.5F)), "no player");
            spawn(OTHER);
            assertEquals("9=20.0", told(OTHER, f(9, 7.5F)));
        }, ShieldOption.HEALTH);
    }

    @Test
    void offChangesNothing() {
        each(t -> {
            assertEquals("9=7.5", told(OTHER, f(9, 7.5F)));
            assertEquals("9=7.5", told(OTHER, f(9, 7.5F)));
            assertEquals(Arrays.asList(Attributes.MAX_HEALTH, Attributes.MOVEMENT_SPEED), attributes(OTHER,
                    Attributes.MAX_HEALTH, Attributes.MOVEMENT_SPEED));
        });
    }

    @Test
    void effectsAreNotTold() {
        each(t -> {
            boolean list = server >= Protocols.V1_20_5;
            EntityData<?> none = list ? new EntityData<>(10, EntityDataTypes.PARTICLES, Collections.emptyList())
                    : new EntityData<>(10, EntityDataTypes.INT, 0);
            EntityData<?> speed = list ? new EntityData<>(10, EntityDataTypes.PARTICLES, Collections.singletonList(
                    new Particle<>(ParticleTypes.ENTITY_EFFECT, new ParticleColorData(0xFF33EBFF))))
                    : new EntityData<>(10, EntityDataTypes.INT, 0x33EBFF);
            EntityData<?> ambient = new EntityData<>(11, EntityDataTypes.BOOLEAN, true);
            String nothing = "10=" + (list ? "[]" : "0");
            assertNull(told(OTHER, speed, ambient), "none, as a new player");
            assertNull(told(OTHER, none));
            assertFalse(told(COW, speed).equals(nothing));
            assertEquals("9=7.5", told(OTHER, f(9, 7.5F)));

            assertNull(wire.told(effect(OTHER), 2L));
            assertTrue(wire.told(effect(COW), 2L) != null);
            assertTrue(wire.told(effect(SELF), 2L) != null);
        }, ShieldOption.EFFECTS);
    }

    private static PacketWrapper<?> effect(int id) {
        return new WrapperPlayServerEntityEffect(id, PotionTypes.SPEED, 1, 600, (byte) 0);
    }

    // ---- attributes and equipment ---------------------------------------------------------------------------------

    /** Those of them the client gets, null if no packet. */
    private List<Attribute> attributes(int id, Attribute... all) {
        List<WrapperPlayServerUpdateAttributes.Property> properties = new ArrayList<>();
        for (Attribute a : all) {
            properties.add(new WrapperPlayServerUpdateAttributes.Property(a, 1.0D, new ArrayList<>()));
        }
        WrapperPlayServerUpdateAttributes out = (WrapperPlayServerUpdateAttributes) wire.told(
                new WrapperPlayServerUpdateAttributes(id, properties), 2L);
        return out == null ? null : out.getProperties().stream()
                .map(WrapperPlayServerUpdateAttributes.Property::getAttribute).collect(Collectors.toList());
    }

    @Test
    void onlyAttributesThatShowStay() {
        each(t -> {
            assertNull(attributes(OTHER, Attributes.MAX_HEALTH));
            assertEquals(Collections.singletonList(Attributes.MOVEMENT_SPEED),
                    attributes(OTHER, Attributes.MAX_HEALTH, Attributes.MOVEMENT_SPEED));
            assertEquals(Collections.singletonList(Attributes.MAX_HEALTH), attributes(COW, Attributes.MAX_HEALTH));
            if (server >= Protocols.V1_20_5) {
                assertEquals(Collections.singletonList(Attributes.SCALE),
                        attributes(OTHER, Attributes.SCALE, Attributes.MAX_ABSORPTION));
            }
        }, ShieldOption.HEALTH);
        each(t -> assertEquals(Collections.singletonList(Attributes.ARMOR),
                attributes(OTHER, Attributes.ARMOR, Attributes.MOVEMENT_SPEED)), ShieldOption.EFFECTS);
        each(t -> assertEquals(Collections.singletonList(Attributes.MOVEMENT_SPEED),
                attributes(OTHER, Attributes.ARMOR, Attributes.MOVEMENT_SPEED)), ShieldOption.EQUIPMENT);
    }

    private ItemStack worn() {
        ItemStack.Builder sword = ItemStack.builder().type(ItemTypes.DIAMOND_SWORD).amount(1)
                .version(wire.serverVersion.toClientVersion());
        if (server >= Protocols.V1_20_5) {
            return sword.component(ComponentTypes.DAMAGE, 900).component(ComponentTypes.CUSTOM_MODEL_DATA, 7)
                    .component(ComponentTypes.ENCHANTMENTS,
                            new ItemEnchantments(Collections.singletonMap(EnchantmentTypes.SHARPNESS, 5))).build();
        }
        NBTCompound sharpness = new NBTCompound();
        sharpness.setTag("id", new NBTString("minecraft:sharpness"));
        sharpness.setTag("lvl", new NBTInt(5));
        NBTList<NBTCompound> enchantments = NBTList.createCompoundList();
        enchantments.addTag(sharpness);
        NBTCompound tag = new NBTCompound();
        tag.setTag("Damage", new NBTInt(900));
        tag.setTag("CustomModelData", new NBTInt(7));
        tag.setTag("Enchantments", enchantments);
        return sword.nbt(tag).build();
    }

    private ItemStack held(int id, ItemStack item) {
        return ((WrapperPlayServerEntityEquipment) wire.told(new WrapperPlayServerEntityEquipment(id,
                Collections.singletonList(new Equipment(EquipmentSlot.MAIN_HAND, item))), 2L)).getEquipment().get(0)
                .getItem();
    }

    @Test
    void gearShowsItsTypeAndGlintOnly() {
        each(t -> {
            ItemStack shown = held(OTHER, worn());
            assertEquals(ItemTypes.DIAMOND_SWORD, shown.getType());
            if (server >= Protocols.V1_20_5) {
                assertEquals(new HashSet<>(Arrays.asList(ComponentTypes.CUSTOM_MODEL_DATA,
                        ComponentTypes.ENCHANTMENT_GLINT_OVERRIDE)), shown.getComponents().getPatches().keySet());
                assertTrue(shown.getComponentOr(ComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, false));
            } else {
                assertEquals("[CustomModelData, Enchantments]", new TreeSet<>(shown.getNBT().getTagNames())
                        .toString());
                assertEquals(1, shown.getNBT().getCompoundListTagOrNull("Enchantments").size());
                assertTrue(shown.getNBT().getCompoundListTagOrNull("Enchantments").getTag(0).isEmpty());
            }
            ItemStack pearls = held(OTHER, ItemStack.builder().type(ItemTypes.ENDER_PEARL).amount(11)
                    .version(wire.serverVersion.toClientVersion()).build());
            assertEquals(1, pearls.getAmount());
            ItemStack mob = held(COW, worn());
            assertTrue(server >= Protocols.V1_20_5 ? mob.getComponents().getPatches().containsKey(ComponentTypes.DAMAGE)
                    : mob.getNBT().contains("Damage"), "a mob's stays as it is");
        }, ShieldOption.EQUIPMENT);
    }
}
