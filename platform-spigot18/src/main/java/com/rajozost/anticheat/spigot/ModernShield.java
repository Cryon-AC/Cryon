package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRemoveEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.rajozost.anticheat.core.shield.AttributeSpoof;
import com.rajozost.anticheat.core.shield.MetadataSpoof;
import com.rajozost.anticheat.core.shield.PlayerEntities;
import com.rajozost.anticheat.core.shield.ShieldSettings;
import com.rajozost.anticheat.core.shield.ShownPlayer;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

/**
 * The anti-ESP of a modern server ({@link EspShield} reads the packets of a 1.8 one): others' health, effects and what
 * their equipment is worth, by the same rules ({@code docs/checks/anti-esp.md}). Names stay. Called by {@link
 * ModernOutboundBridge} after the real values went to the core, on the viewer's network thread; no Bukkit API.
 */
final class ModernShield {

    private static final int DEATH = 3;
    /** {@code LivingEntity}'s of the server's metadata, the same from 1.17 on. */
    private static final int HEALTH = 9;
    private static final int EFFECT_PARTICLES = 10;
    private static final int EFFECTS_AMBIENT = 11;

    private final Supplier<ShieldSettings> settings;
    private final FailureLog failures;
    private final ModernGearStrip gear;
    /** {@code Player}'s own; from 1.21.9 on two of {@code Avatar} come before it. */
    private final int absorption;

    ModernShield(int serverProtocol, Supplier<ShieldSettings> settings, FailureLog failures) {
        this.settings = settings;
        this.failures = failures;
        this.gear = new ModernGearStrip(serverProtocol);
        this.absorption = serverProtocol >= Protocols.V1_21_9 ? 17 : 15;
    }

    static boolean reads(PacketType.Play.Server type) {
        switch (type) {
            case SPAWN_ENTITY:
            case SPAWN_PLAYER:
            case DESTROY_ENTITIES:
            case RESPAWN:
            case JOIN_GAME:
            case ENTITY_STATUS:
            case ENTITY_METADATA:
            case UPDATE_ATTRIBUTES:
            case ENTITY_EFFECT:
            case REMOVE_ENTITY_EFFECT:
            case ENTITY_EQUIPMENT:
                return true;
            default:
                return false;
        }
    }

    /** A packet that cannot be rewritten goes out as it is. */
    void sent(PacketSendEvent event, PacketType.Play.Server type, Session session) {
        if (!reads(type)) {
            return;
        }
        ShieldView view = session.shieldView();
        if (view == null) {
            view = new ShieldView();
            session.shieldView(view);
        }
        try {
            if (!follow(event, type, view.players)) {
                rewrite(event, type, view.players, session.context().selfEntityId(), settings.get());
            }
        } catch (RuntimeException e) {
            failures.failed("Anti-ESP: rewriting the server's " + type.getName(), e);
        }
    }

    /** Which entities are players; false if the packet tells nothing of that. */
    private static boolean follow(PacketSendEvent event, PacketType.Play.Server type, PlayerEntities players) {
        switch (type) {
            case SPAWN_PLAYER:
                players.spawnedPlain(new WrapperPlayServerSpawnPlayer(event).getEntityId());
                return true;
            case SPAWN_ENTITY: {
                WrapperPlayServerSpawnEntity spawn = new WrapperPlayServerSpawnEntity(event);
                if (spawn.getEntityType() == EntityTypes.PLAYER) {
                    players.spawnedPlain(spawn.getEntityId());
                } else {
                    players.destroyed(spawn.getEntityId());
                }
                return true;
            }
            case DESTROY_ENTITIES:
                for (int id : new WrapperPlayServerDestroyEntities(event).getEntityIds()) {
                    players.destroyed(id);
                }
                return true;
            case RESPAWN:
            case JOIN_GAME:
                players.clear();
                return true;
            default:
                return false;
        }
    }

    private void rewrite(PacketSendEvent event, PacketType.Play.Server type, PlayerEntities players, int self,
                         ShieldSettings s) {
        switch (type) {
            case ENTITY_STATUS: {
                WrapperPlayServerEntityStatus status = new WrapperPlayServerEntityStatus(event);
                ShownPlayer shown = status.getStatus() == DEATH ? players.shown(status.getEntityId()) : null;
                if (shown != null) {
                    shown.died();
                }
                break;
            }
            case ENTITY_METADATA: {
                int id = EspShield.entityId(event);
                if ((s.health() || s.effects()) && players.isOtherPlayer(id, self)) {
                    metadata(event, s, players.shown(id));
                }
                break;
            }
            case UPDATE_ATTRIBUTES:
                attributes(event, players, self, s);
                break;
            case ENTITY_EFFECT:
                if (s.effects() && players.isOtherPlayer(new WrapperPlayServerEntityEffect(event).getEntityId(), self)) {
                    event.setCancelled(true);
                }
                break;
            case REMOVE_ENTITY_EFFECT:
                if (s.effects()
                        && players.isOtherPlayer(new WrapperPlayServerRemoveEntityEffect(event).getEntityId(), self)) {
                    event.setCancelled(true);
                }
                break;
            case ENTITY_EQUIPMENT:
                if (s.equipment() && players.isOtherPlayer(EspShield.entityId(event), self)) {
                    equipment(event);
                }
                break;
            default:
                break;
        }
    }

    // ---- metadata -------------------------------------------------------------------------------------------------

    /** As {@link EspShield}: an entry the client holds already is left out, and a packet with nothing else not sent. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private void metadata(PacketSendEvent event, ShieldSettings s, ShownPlayer shown) {
        WrapperPlayServerEntityMetadata packet = new WrapperPlayServerEntityMetadata(event);
        List<EntityData<?>> entries = packet.getEntityMetadata();
        List<EntityData<?>> out = null;
        for (int i = 0; i < entries.size(); i++) {
            EntityData<?> d = entries.get(i);
            Object value = d.getValue();
            Object sent = entry(d.getIndex(), value, s, shown);
            if (sent != value && out == null) {
                out = new ArrayList<>(entries.subList(0, i));
            }
            if (sent != MetadataSpoof.OMIT && out != null) {
                out.add(sent == value ? d : new EntityData(d.getIndex(), (EntityDataType) d.getType(), sent));
            }
        }
        if (out == null) {
            return;
        }
        if (out.isEmpty()) {
            event.setCancelled(true);
        } else {
            packet.setEntityMetadata(out);
            event.markForReEncode(true);
        }
    }

    /** {@link MetadataSpoof#entry} for this server's index and type of an entry. */
    private Object entry(int index, Object value, ShieldSettings s, ShownPlayer shown) {
        if (index == HEALTH) {
            return MetadataSpoof.entry(MetadataSpoof.HEALTH, value, s, shown);
        }
        if (index == absorption) {
            return MetadataSpoof.entry(MetadataSpoof.ABSORPTION, value, s, shown);
        }
        if (index == EFFECT_PARTICLES) {
            if (!(value instanceof List)) {
                return MetadataSpoof.entry(MetadataSpoof.POTION_COLOR, value, s, shown); // a color, up to 1.20.4
            }
            Integer any = ((List<?>) value).isEmpty() ? 0 : 1;
            Object sent = MetadataSpoof.entry(MetadataSpoof.POTION_COLOR, any, s, shown);
            return sent == any ? value : sent == MetadataSpoof.OMIT ? sent : Collections.emptyList();
        }
        if (index == EFFECTS_AMBIENT && value instanceof Boolean) {
            Byte ambient = (byte) ((Boolean) value ? 1 : 0);
            Object sent = MetadataSpoof.entry(MetadataSpoof.POTION_AMBIENT, ambient, s, shown);
            return sent == ambient ? value : sent == MetadataSpoof.OMIT ? sent : Boolean.FALSE;
        }
        return value;
    }

    // ---- attributes and equipment ---------------------------------------------------------------------------------

    private static void attributes(PacketSendEvent event, PlayerEntities players, int self, ShieldSettings s) {
        if (!s.health() && !s.effects() && !s.equipment()) {
            return;
        }
        WrapperPlayServerUpdateAttributes packet = new WrapperPlayServerUpdateAttributes(event);
        if (!players.isOtherPlayer(packet.getEntityId(), self)) {
            return;
        }
        List<WrapperPlayServerUpdateAttributes.Property> all = packet.getProperties();
        List<WrapperPlayServerUpdateAttributes.Property> kept = new ArrayList<>(all.size());
        for (WrapperPlayServerUpdateAttributes.Property p : all) {
            if (!AttributeSpoof.hiddenOnModern(p.getAttribute().getName().getKey(), s)) {
                kept.add(p);
            }
        }
        if (kept.isEmpty()) {
            event.setCancelled(true);
        } else if (kept.size() < all.size()) {
            packet.setProperties(kept);
            event.markForReEncode(true);
        }
    }

    private void equipment(PacketSendEvent event) {
        WrapperPlayServerEntityEquipment packet = new WrapperPlayServerEntityEquipment(event);
        List<Equipment> out = new ArrayList<>(packet.getEquipment().size());
        boolean changed = false;
        for (Equipment e : packet.getEquipment()) {
            ItemStack stripped = gear.strip(e.getItem());
            changed |= stripped != e.getItem();
            out.add(new Equipment(e.getSlot(), stripped));
        }
        if (changed) {
            packet.setEquipment(out);
            event.markForReEncode(true);
        }
    }
}
