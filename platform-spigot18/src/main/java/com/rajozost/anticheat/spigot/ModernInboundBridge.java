package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.UserDisconnectEvent;
import com.github.retrooper.packetevents.event.UserLoginEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientAnimation;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientAttack;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientEntityAction;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientHeldItemChange;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientKeepAlive;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerInput;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPong;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientTeleportConfirm;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * {@link InboundBridge} of a modern server ({@code docs/design/multi-server-version.md}). Its own class, because the
 * packets differ in kind and layout: a 1.8.8 server never loads it, and {@link InboundBridge} has no branch for it.
 * So far the client's own state, its teleports, its answers to our pings and its hits; the rest of the wire table comes
 * with the checks.
 */
final class ModernInboundBridge implements PacketListener {

    private final SessionRegistry sessions;

    ModernInboundBridge(SessionRegistry sessions) {
        this.sessions = sessions;
    }

    @Override
    public void onUserLogin(UserLoginEvent event) {
        InboundBridge.open(sessions, event);
    }

    @Override
    public void onUserDisconnect(UserDisconnectEvent event) {
        sessions.remove(event.getUser());
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        long t0 = System.nanoTime();
        try {
            handleReceive(event, t0);
        } finally {
            Perf.record(Perf.Section.INBOUND, System.nanoTime() - t0);
        }
    }

    private void handleReceive(PacketReceiveEvent event, long now) {
        Session session = sessions.get(event.getUser());
        if (session == null) {
            return;
        }
        PacketTypeCommon type = event.getPacketType();
        ConnectionEvents sink = session.sink();
        if (type == PacketType.Play.Client.USE_ITEM) {
            session.takeUse();
        } else {
            session.flushUse();
        }
        if (type == PacketType.Play.Client.PLAYER_FLYING
                || type == PacketType.Play.Client.PLAYER_POSITION
                || type == PacketType.Play.Client.PLAYER_ROTATION
                || type == PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION) {
            joined(session, event, now);
            WrapperPlayClientPlayerFlying flying = new WrapperPlayClientPlayerFlying(event);
            Location loc = flying.getLocation();
            boolean hasPos = flying.hasPositionChanged();
            boolean hasLook = flying.hasRotationChanged();
            if (hasPos && hasLook && session.protocol() < Protocols.V1_21 && session.offerUse(now, loc.getX(),
                    loc.getY(), loc.getZ(), loc.getYaw(), loc.getPitch(), flying.isOnGround())) {
                // 1.20.5-1.20.6: maybe the client's own before a use-item packet (UseRotations): the next packet tells.
                return;
            }
            long answers = session.context().teleportAnswers();
            sink.clientFlying(now, hasPos, hasPos ? loc.getX() : 0, hasPos ? loc.getY() : 0, hasPos ? loc.getZ() : 0,
                    hasLook, hasLook ? loc.getYaw() : 0F, hasLook ? loc.getPitch() : 0F, flying.isOnGround());
            if (session.context().teleportAnswers() == answers) {
                // Not a teleport answer, which the client sends from its packet handler: this tick's movement.
                session.tickMoved(true);
            }
        } else if (type == PacketType.Play.Client.CLIENT_TICK_END) {
            // Minecraft.tick, 1.21.2+: the end of every tick in a world. A tick that sent no movement (idle, dead,
            // loading, looking through another entity) becomes the flying packet a 1.8 client would have sent.
            if (!session.tickMoved()) {
                joined(session, event, now);
                sink.clientFlying(now, false, 0, 0, 0, false, 0F, 0F, session.context().self().onGround());
            }
            session.tickMoved(false);
        } else if (type == PacketType.Play.Client.INTERACT_ENTITY) {
            WrapperPlayClientInteractEntity interact = new WrapperPlayClientInteractEntity(event);
            if (interact.getAction() == WrapperPlayClientInteractEntity.InteractAction.ATTACK) {
                sink.clientAttack(now, interact.getEntityId());
            } else if (interact.getAction() == WrapperPlayClientInteractEntity.InteractAction.INTERACT_AT) {
                Vector3d at = interact.getLocation();
                sink.clientInteractEntity(now, interact.getEntityId(), true, (float) at.getX(), (float) at.getY(),
                        (float) at.getZ());
            } else {
                sink.clientInteractEntity(now, interact.getEntityId(), false, Float.NaN, Float.NaN, Float.NaN);
            }
        } else if (type == PacketType.Play.Client.ATTACK) {
            // 26.1+: an attack is a packet of its own.
            sink.clientAttack(now, new WrapperPlayClientAttack(event).getEntityId());
        } else if (type == PacketType.Play.Client.ANIMATION) {
            if (new WrapperPlayClientAnimation(event).getHand() == InteractionHand.MAIN_HAND) {
                sink.clientSwing(now);
            }
        } else if (type == PacketType.Play.Client.ENTITY_ACTION) {
            int action = action(new WrapperPlayClientEntityAction(event).getAction());
            if (action != -1) {
                sink.clientEntityAction(now, action);
            }
        } else if (type == PacketType.Play.Client.PLAYER_INPUT) {
            input(session, new WrapperPlayClientPlayerInput(event), now);
        } else if (type == PacketType.Play.Client.HELD_ITEM_CHANGE) {
            int slot = new WrapperPlayClientHeldItemChange(event).getSlot();
            session.setHeldSlot(slot);
            sink.clientHeldItemChange(now, slot);
        } else if (type == PacketType.Play.Client.PONG) {
            int id = new WrapperPlayClientPong(event).getId();
            if (ownPing(id)) {
                sink.clientTransaction(now, 0, (short) id, true);
                event.setCancelled(true);
            }
        } else if (type == PacketType.Play.Client.TELEPORT_CONFIRM) {
            sink.clientTeleportConfirm(now, new WrapperPlayClientTeleportConfirm(event).getTeleportId());
        } else if (type == PacketType.Play.Client.CONFIGURATION_ACK) {
            // The client left the play phase, after its answers to everything before: the server takes it out of the
            // world, and joins it again (a new session) once it is configured.
            sessions.remove(event.getUser());
        } else if (type == PacketType.Play.Client.KEEP_ALIVE) {
            sink.clientKeepAlive(now, new WrapperPlayClientKeepAlive(event).getId());
        }
    }

    /** Before the client's first tick is judged: who it is, as in InboundBridge (the login's own task can run later). */
    private static void joined(Session session, PacketReceiveEvent event, long now) {
        if (session.context().selfEntityId() == -1 && event.getPlayer() instanceof org.bukkit.entity.Player) {
            session.sink().serverJoinGame(now, ((org.bukkit.entity.Player) event.getPlayer()).getEntityId());
        }
        session.markInWorld();
        session.markFlying(now);
    }

    private static int action(WrapperPlayClientEntityAction.Action action) {
        switch (action) {
            case START_SNEAKING:
                return ConnectionEvents.ACTION_START_SNEAKING;
            case STOP_SNEAKING:
                return ConnectionEvents.ACTION_STOP_SNEAKING;
            case START_SPRINTING:
                return ConnectionEvents.ACTION_START_SPRINTING;
            case STOP_SPRINTING:
                return ConnectionEvents.ACTION_STOP_SPRINTING;
            case OPEN_HORSE_INVENTORY:
                return ConnectionEvents.ACTION_OPEN_HORSE_INVENTORY;
            case START_FLYING_WITH_ELYTRA:
                return ConnectionEvents.ACTION_START_GLIDING;
            default:
                return -1;
        }
    }

    /**
     * The keys of a 1.21.2+ client's tick. On a 1.21.6+ server they alone say that it sneaks: the action packets for it
     * are gone.
     */
    private static void input(Session session, WrapperPlayClientPlayerInput input, long now) {
        int keys = (input.isForward() ? InputKeys.FORWARD : 0) | (input.isBackward() ? InputKeys.BACKWARD : 0)
                | (input.isLeft() ? InputKeys.LEFT : 0) | (input.isRight() ? InputKeys.RIGHT : 0)
                | (input.isJump() ? InputKeys.JUMP : 0) | (input.isShift() ? InputKeys.SHIFT : 0)
                | (input.isSprint() ? InputKeys.SPRINT : 0);
        session.sink().clientInput(now, keys);
        if (session.engine().protocol() >= Protocols.V1_21_6 && input.isShift() != session.context().self().sneaking()) {
            session.sink().clientEntityAction(now, input.isShift() ? ConnectionEvents.ACTION_START_SNEAKING
                    : ConnectionEvents.ACTION_STOP_SNEAKING);
        }
    }

    /** The ids of {@code ServerEngine.transaction}: -1 .. -32767. Other plugins' pings are not ours to answer for. */
    static boolean ownPing(int id) {
        return id < 0 && id >= -32767;
    }
}
