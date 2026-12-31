package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.potion.PotionType;
import com.github.retrooper.packetevents.protocol.potion.PotionTypes;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerAddEntityMotion;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityVelocity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerExplosion;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerInitializeWorldBorder;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerAbilities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRemoveEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateHealth;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWorldBorderCenter;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWorldBorderSize;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayWorldBorderLerpSize;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.self.ClientBorder;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.Translation;
import com.rajozost.anticheat.core.version.ViaSettings;

import java.util.List;

/**
 * What a modern server tells the client about its own player and what moves it: knockback, effects, attributes, health,
 * abilities, its flags and the item it uses, and the world border. Gets what {@link ModernOutboundBridge} does not read
 * itself. Network thread.
 */
final class ModernOwnPlayer {

    /** {@code Entity.DATA_SHARED_FLAGS_ID}. */
    private static final int FLAGS_INDEX = 0;
    /** {@code LivingEntity.DATA_LIVING_ENTITY_FLAGS}. */
    private static final int USE_INDEX = 8;
    /** {@code LivingEntity.DATA_HEALTH_ID}. */
    private static final int HEALTH_INDEX = 9;
    /** Effects count from 0 since 1.20.2, from 1 before and in {@link ConnectionEvents#serverEntityEffect}. */
    private static final ClientVersion EFFECT_IDS = ClientVersion.V_1_20_5;
    private static final long TICK_MILLIS = 50L;

    /** 1.21.11+ write the time of a moving border in ticks ({@code WorldBorder.MovingBorderExtent}). */
    private final boolean borderTicks;

    ModernOwnPlayer(int serverProtocol) {
        borderTicks = serverProtocol >= Protocols.V1_21_11;
    }

    static boolean reads(PacketType.Play.Server type) {
        switch (type) {
            case ENTITY_VELOCITY:
            case EXPLOSION:
            case ADD_ENTITY_MOTION:
            case ENTITY_EFFECT:
            case REMOVE_ENTITY_EFFECT:
            case UPDATE_HEALTH:
            case PLAYER_ABILITIES:
            case SET_COOLDOWN:
            case INITIALIZE_WORLD_BORDER:
            case WORLD_BORDER_CENTER:
            case WORLD_BORDER_SIZE:
            case WORLD_BORDER_LERP_SIZE:
                return true;
            default:
                return false;
        }
    }

    void sent(PacketSendEvent event, PacketType.Play.Server type, Session session, long now) {
        switch (type) {
            case ENTITY_VELOCITY:
                velocity(event, session, now);
                break;
            case EXPLOSION:
                // The server writes one to everyone near; whom the blast did not reach gets no push in it.
                push(event, session, new WrapperPlayServerExplosion(event).getKnockback(), now);
                break;
            case ADD_ENTITY_MOTION:
                added(event, session, now);
                break;
            case ENTITY_EFFECT:
            case REMOVE_ENTITY_EFFECT:
                if (mayBeOwn(event, session) || session.vehicles.mount(EspShield.peekEntityId(event))) {
                    effect(event, session, type == PacketType.Play.Server.ENTITY_EFFECT, now);
                }
                break;
            case UPDATE_HEALTH: {
                WrapperPlayServerUpdateHealth health = new WrapperPlayServerUpdateHealth(event);
                session.sink().serverHealth(now, health.getHealth(), health.getFood());
                if (health.getHealth() <= 0.0F) {
                    died(event, session, now);
                }
                break;
            }
            case PLAYER_ABILITIES: {
                WrapperPlayServerPlayerAbilities abilities = new WrapperPlayServerPlayerAbilities(event);
                int flags = (abilities.isInGodMode() ? 1 : 0) | (abilities.isFlying() ? 2 : 0)
                        | (abilities.isFlightAllowed() ? 4 : 0) | (abilities.isInCreativeMode() ? 8 : 0);
                session.sink().serverAbilities(now, flags, abilities.getFlySpeed(), abilities.getFOVModifier());
                break;
            }
            case SET_COOLDOWN:
                session.used.cooldowns.sent(event, session.context().latency().sentSequence());
                break;
            default:
                border(event, type, session.sink(), now);
                break;
        }
    }

    /** Whether the packet, which starts with an entity id, may be about the client itself. */
    private static boolean mayBeOwn(PacketSendEvent event, Session session) {
        // -1 once another listener has read the packet: then its wrapper decodes for free.
        int id = EspShield.peekEntityId(event);
        return id == -1 || id == session.context().selfEntityId();
    }

    private static void velocity(PacketSendEvent event, Session session, long now) {
        boolean flies = ModernEntities.flies(event, session);
        if (!flies && !mayBeOwn(event, session) && !session.vehicles.carries(EspShield.peekEntityId(event))) {
            return;
        }
        WrapperPlayServerEntityVelocity velocity = new WrapperPlayServerEntityVelocity(event);
        if (velocity.getEntityId() == session.context().selfEntityId()) {
            motion(event, session, false, velocity.getVelocity(), now);
        } else if (session.vehicles.carries(velocity.getEntityId())) {
            Vector3d v = velocity.getVelocity();
            session.sink().serverVehicleMotion(now, velocity.getEntityId(), v.getX(), v.getY(), v.getZ());
            OutboundBridge.schedulePostTransaction(event, session);
        } else if (flies) {
            Vector3d v = velocity.getVelocity();
            session.sink().serverFireballMotion(now, velocity.getEntityId(), false, v.getX(), v.getY(), v.getZ());
            OutboundBridge.schedulePostTransaction(event, session);
        }
    }

    /** 26.4+: an explosion's push is a packet of its own. */
    private static void added(PacketSendEvent event, Session session, long now) {
        if (!mayBeOwn(event, session)) {
            return;
        }
        WrapperPlayServerAddEntityMotion motion = new WrapperPlayServerAddEntityMotion(event);
        if (motion.getEntityId() == session.context().selfEntityId()) {
            push(event, session, motion.getImpulse(), now);
        }
    }

    private static void push(PacketSendEvent event, Session session, Vector3d push, long now) {
        if (push != null && (push.getX() != 0.0D || push.getY() != 0.0D || push.getZ() != 0.0D)) {
            motion(event, session, true, push, now);
        }
    }

    /** Between two pings, as in {@link OutboundBridge}: which tick takes it is known best then. */
    private static void motion(PacketSendEvent event, Session session, boolean adds, Vector3d v, long now) {
        session.packets.writeTransactionBeforeSend();
        session.sink().serverOwnMotion(now, adds, v.getX(), v.getY(), v.getZ());
        OutboundBridge.schedulePostTransaction(event, session);
    }

    private static void effect(PacketSendEvent event, Session session, boolean given, long now) {
        int entity;
        int amplifier = 0;
        PotionType type;
        if (given) {
            WrapperPlayServerEntityEffect effect = new WrapperPlayServerEntityEffect(event);
            entity = effect.getEntityId();
            type = effect.getPotionType();
            amplifier = effect.getEffectAmplifier();
            if (amplifier < 0 && Translation.clampsEffects(session.protocol(), session.engine().protocol())) {
                // ViaVersion takes a Jump Boost below none from it and gives an attribute instead (ViaAttributeTap).
                given = type != PotionTypes.JUMP_BOOST
                        || (session.context().viaSettings() & ViaSettings.NEGATIVE_JUMP_BOOST) == 0;
                amplifier = 0;
            }
        } else {
            WrapperPlayServerRemoveEntityEffect effect = new WrapperPlayServerRemoveEntityEffect(event);
            entity = effect.getEntityId();
            type = effect.getPotionType();
        }
        session.vehicles.effect(session.context(), session.sink(), now, entity, type, given ? amplifier + 1 : 0);
        int id = type == null ? 0 : type.getId(EFFECT_IDS) + 1;
        if (id <= 0 || entity != session.context().selfEntityId()) {
            return; // 0: newer than 1.20.5, and moves nobody
        }
        if (given) {
            session.sink().serverEntityEffect(now, entity, id, amplifier);
        } else {
            session.sink().serverRemoveEntityEffect(now, entity, id);
        }
        OutboundBridge.schedulePostTransaction(event, session);
    }

    private void border(PacketSendEvent event, PacketType.Play.Server type, ConnectionEvents sink, long now) {
        switch (type) {
            case INITIALIZE_WORLD_BORDER: {
                WrapperPlayServerInitializeWorldBorder border = new WrapperPlayServerInitializeWorldBorder(event);
                sink.serverWorldBorder(now, ClientBorder.INITIALIZE, border.getX(), border.getZ(),
                        border.getOldDiameter(), border.getNewDiameter(), millis(border.getSpeed()),
                        border.getPortalTeleportBoundary());
                break;
            }
            case WORLD_BORDER_CENTER: {
                WrapperPlayServerWorldBorderCenter border = new WrapperPlayServerWorldBorderCenter(event);
                sink.serverWorldBorder(now, ClientBorder.SET_CENTER, border.getX(), border.getZ(), 0.0D, 0.0D, 0L, 0);
                break;
            }
            case WORLD_BORDER_SIZE:
                sink.serverWorldBorder(now, ClientBorder.SET_SIZE, 0.0D, 0.0D, 0.0D,
                        new WrapperPlayServerWorldBorderSize(event).getDiameter(), 0L, 0);
                break;
            case WORLD_BORDER_LERP_SIZE: {
                WrapperPlayWorldBorderLerpSize border = new WrapperPlayWorldBorderLerpSize(event);
                sink.serverWorldBorder(now, ClientBorder.LERP_SIZE, 0.0D, 0.0D, border.getOldDiameter(),
                        border.getNewDiameter(), millis(border.getSpeed()), 0);
                break;
            }
            default:
                break;
        }
    }

    private long millis(long time) {
        return borderTicks ? time * TICK_MILLIS : time;
    }

    /** One entry of the client's own metadata that is not its pose. */
    static void metadata(PacketSendEvent event, Session session, EntityData<?> data, long now) {
        Object value = data.getValue();
        if (data.getIndex() == FLAGS_INDEX && value instanceof Byte) {
            session.sink().serverSelfFlags(now, (Byte) value & 0xFF);
        } else if (data.getIndex() == USE_INDEX && value instanceof Byte) {
            session.sink().serverSelfUse(now, (Byte) value & 0xFF);
        } else if (data.getIndex() == HEALTH_INDEX && value instanceof Float && (Float) value <= 0.0F) {
            died(event, session, now);
            return;
        } else {
            return;
        }
        OutboundBridge.schedulePostTransaction(event, session);
    }

    /** The client's own health is 0: it is dead from there on ({@code LivingEntity.isDeadOrDying}). */
    private static void died(PacketSendEvent event, Session session, long now) {
        session.sink().serverSelfDeath(now);
        OutboundBridge.schedulePostTransaction(event, session);
    }

    /** The client's own attributes in one of the server's packets. */
    static void attributes(PacketSendEvent event, Session session, List<WrapperPlayServerUpdateAttributes.Property> told,
                           long now) {
        // With the tap in the pipeline it is what ViaVersion makes of the packet that counts.
        if (session.attributeTap == null && tell(session, told, now)) {
            OutboundBridge.schedulePostTransaction(event, session);
        }
    }

    /** The same in a packet as the client gets it, just written ({@link ViaAttributeTap}). */
    static void attributes(Session session, List<WrapperPlayServerUpdateAttributes.Property> told) {
        if (tell(session, told, System.nanoTime())) {
            session.packets.sendTransactionSoon();
        }
    }

    /** Returns whether any of them matters. */
    private static boolean tell(Session session, List<WrapperPlayServerUpdateAttributes.Property> told, long now) {
        boolean any = false;
        for (WrapperPlayServerUpdateAttributes.Property p : told) {
            if (p.getAttribute() == Attributes.MOVEMENT_SPEED) {
                session.ownAttributes.speed(session.sink(), now, p);
                any = true;
                continue;
            }
            int attribute = OwnAttributes.of(p.getAttribute());
            if (attribute >= 0) {
                double value = p.calcValue();
                session.ownAttributes.set(attribute, value, p.getValue());
                session.sink().serverEntityAttribute(now, session.context().selfEntityId(), attribute, value);
                any = true;
            }
        }
        return any;
    }
}
