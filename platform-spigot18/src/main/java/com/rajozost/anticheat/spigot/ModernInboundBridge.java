package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.UserDisconnectEvent;
import com.github.retrooper.packetevents.event.UserLoginEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.DiggingAction;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientAnimation;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientAttack;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientClientStatus;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientCloseWindow;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientEntityAction;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientHeldItemChange;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientKeepAlive;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerAbilities;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerBlockPlacement;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPluginMessage;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerInput;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPong;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientSteerVehicle;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientTeleportConfirm;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientUseItem;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientVehicleMove;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import java.util.function.BiConsumer;
import org.bukkit.entity.Player;

/**
 * {@link InboundBridge} of a modern server ({@code docs/design/multi-server-version.md}). Its own class, because the
 * packets differ in kind and layout: a 1.8.8 server never loads it, and {@link InboundBridge} has no branch for it.
 * So far the client's own state, its teleports, its answers to our pings, its hits, clicks, digs and windows; the rest of
 * the wire table comes with the checks.
 */
final class ModernInboundBridge implements PacketListener {

    private final SessionRegistry sessions;
    private final FailureLog failures;
    private final HitMitigation hits;
    private final ModernWindows windows;
    private final ClientVersions versions;
    private final ClientMessages messages;

    ModernInboundBridge(SessionRegistry sessions, ClientVersions versions, int serverProtocol, FailureLog failures,
                        HitMitigation hits, BiConsumer<String, String> clientLog) {
        this.sessions = sessions;
        this.hits = hits;
        this.versions = versions;
        this.failures = failures;
        this.windows = new ModernWindows(serverProtocol);
        this.messages = new ClientMessages(clientLog, (session, details) -> { }); // proxy() keeps those
    }

    @Override
    public void onUserLogin(UserLoginEvent event) {
        InboundBridge.open(sessions, event);
    }

    @Override
    public void onUserDisconnect(UserDisconnectEvent event) {
        messages.forget(event.getUser());
        sessions.remove(event.getUser());
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        long t0 = System.nanoTime();
        try {
            handleReceive(event, t0);
        } catch (RuntimeException e) {
            // Goes on to the server. No MissedPackets: the client may have caused it.
            failures.failed("Reading a client's " + event.getPacketType().getName(), e);
        } finally {
            Perf.record(Perf.Section.INBOUND, System.nanoTime() - t0);
        }
    }

    /** The proxy's word on the client's release ({@link ClientVersions}); {@code session} null: not begun yet. */
    private void proxy(PacketReceiveEvent event, Session session) {
        if (session != null) {
            versions.beforePacket(session);
        }
        if (event.getPacketType() != PacketType.Play.Client.PLUGIN_MESSAGE) {
            return;
        }
        WrapperPlayClientPluginMessage message = new WrapperPlayClientPluginMessage(event);
        if (!ClientVersions.VIA_DETAILS.equals(message.getChannelName())) {
            return;
        }
        if (session == null) {
            versions.beforeSession(event.getUser(), message.getData());
        } else {
            versions.onViaDetails(session, message.getData());
        }
    }

    private void handleReceive(PacketReceiveEvent event, long now) {
        Session session = sessions.get(event.getUser());
        PacketTypeCommon type = event.getPacketType();
        if (versions != null && (session == null || session.versionPending())) {
            proxy(event, session);
        }
        if (session == null) {
            messages.read(event, type, null);
            return;
        }
        messages.handOver(session);
        ConnectionEvents sink = session.sink();
        if (type == PacketType.Play.Client.USE_ITEM) {
            session.held.takeUse();
        } else {
            session.held.flushUse();
        }
        OwnMove move = session.inputTap == null ? null : session.inputTap.move();
        if (type != PacketType.Play.Client.TELEPORT_CONFIRM || move != null) {
            session.held.flushAnswer();
        }
        if (move != null) {
            // ViaBackwards may have made a rotation or a confirmation of it.
            moved(session, now, true, move.x, move.y, move.z, true, move.yaw, move.pitch, move.onGround);
        } else if (type == PacketType.Play.Client.PLAYER_FLYING
                || type == PacketType.Play.Client.PLAYER_POSITION
                || type == PacketType.Play.Client.PLAYER_ROTATION
                || type == PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION) {
            flying(event, session, now);
            ModProbe.ask(session);
        } else if (type == PacketType.Play.Client.CLIENT_TICK_END) {
            // Minecraft.tick, 1.21.2+: the end of every tick in a world. For an older client ViaBackwards makes them up,
            // on a timer of its own (PlayerPacketsTickTask).
            if (Protocols.sendsTickEnd(session.protocol())) {
                session.clientTicks.clientTickDone(now);
                ModProbe.ask(session);
            }
        } else if (type == PacketType.Play.Client.INTERACT_ENTITY) {
            interact(session, new WrapperPlayClientInteractEntity(event), event, now);
        } else if (type == PacketType.Play.Client.ATTACK) {
            // 26.1+: an attack is a packet of its own.
            int target = new WrapperPlayClientAttack(event).getEntityId();
            if (!session.triggerBait.takes(target, true, event, now)) {
                hits.attack(session, target, event, now);
            }
        } else if (type == PacketType.Play.Client.ANIMATION) {
            if (new WrapperPlayClientAnimation(event).getHand() == InteractionHand.MAIN_HAND) {
                sink.clientSwing(now);
            } else {
                sink.clientOffhand(now, ConnectionEvents.OFFHAND_SWING, -1, ConnectionEvents.USE_NONE, 0, 0, 0, 0);
            }
        } else if (type == PacketType.Play.Client.PUNCH) {
            // 26.3+: the main hand's swing after an attack, a miss and in a tick that digs. Using something tells none.
            sink.clientSwing(now);
        } else if (type == PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT) {
            useOn(session, ActionNumbers.useOn(session, event), event.getPlayer(), now);
        } else if (type == PacketType.Play.Client.USE_ITEM) {
            use(session, ActionNumbers.use(session, event), event.getPlayer(), now);
        } else if (type == PacketType.Play.Client.PLAYER_DIGGING) {
            dig(session, ActionNumbers.dig(session, event), event.getPlayer(), now);
        } else if (type == PacketType.Play.Client.CLICK_WINDOW) {
            windows.click(event.getByteBuf(), session.protocol(), sink, now);
        } else if (type == PacketType.Play.Client.CLOSE_WINDOW) {
            sink.clientCloseWindow(now, new WrapperPlayClientCloseWindow(event).getWindowId());
        } else if (type == PacketType.Play.Client.CLIENT_STATUS) {
            if (new WrapperPlayClientClientStatus(event).getAction()
                    == WrapperPlayClientClientStatus.Action.PERFORM_RESPAWN) {
                sink.clientStatus(now, ConnectionEvents.STATUS_PERFORM_RESPAWN);
            }
        } else if (type == PacketType.Play.Client.ENTITY_ACTION) {
            entityAction(sink, new WrapperPlayClientEntityAction(event), now);
        } else if (type == PacketType.Play.Client.PLAYER_INPUT) {
            input(session, new WrapperPlayClientPlayerInput(event), now);
        } else if (type == PacketType.Play.Client.STEER_VEHICLE) {
            Vehicles.keys(sink, new WrapperPlayClientSteerVehicle(event), now);
        } else if (type == PacketType.Play.Client.HELD_ITEM_CHANGE) {
            heldSlot(session, new WrapperPlayClientHeldItemChange(event).getSlot(), event.getPlayer(), now);
        } else if (type == PacketType.Play.Client.SPECTATE || type == PacketType.Play.Client.SPECTATE_ENTITY) {
            // BadPacketsW: the spectator menu, and from 26.1 a spectator's click.
            sink.clientRawFields(now, ConnectionEvents.RAW_SPECTATE, 0, 0, 0, 0, 0);
        } else if (type == PacketType.Play.Client.PLAYER_ABILITIES) {
            // Only whether it flies (from 1.16 on the packet says nothing else).
            sink.clientAbilities(now, new WrapperPlayClientPlayerAbilities(event).isFlying() ? 2 : 0);
        } else if (type == PacketType.Play.Client.PONG) {
            int id = new WrapperPlayClientPong(event).getId();
            int whose = session.packets.pings.answered(id);
            if (whose != PingLog.OTHER) {
                sink.clientTransaction(now, 0, (short) id, true);
                event.setCancelled(whose == PingLog.OWN || event.isCancelled());
            }
        } else if (type == PacketType.Play.Client.TELEPORT_CONFIRM) {
            if (session.inputTap != null && Protocols.answersApart(session.protocol(), session.engine().protocol())) {
                return; // told as it came (ClientTicks.clientAccepted)
            }
            WrapperPlayClientTeleportConfirm confirm = new WrapperPlayClientTeleportConfirm(event);
            if (session.held.confirmed(confirm.getTeleportId())) {
                return;
            }
            if (Protocols.confirmsWithPosition(session.engine().protocol())) {
                answered(session, confirm, event, now);
            } else {
                sink.clientTeleportConfirm(now, confirm.getTeleportId());
            }
        } else if (type == PacketType.Play.Client.CONFIGURATION_ACK) {
            // The client left the play phase, after its answers to everything before: the server takes it out of the
            // world, and joins it again (a new session) once it is configured. What is held goes before it.
            session.hitHold().release(event.getUser().getChannel(), null, false);
            sessions.remove(event.getUser());
        } else {
            others(event, type, session, now);
        }
    }

    private void others(PacketReceiveEvent event, PacketTypeCommon type, Session session, long now) {
        if (type == PacketType.Play.Client.KEEP_ALIVE) {
            keepAlive(event, session, now);
        } else if (type == PacketType.Play.Client.VEHICLE_MOVE) {
            session.vehicles.moved(new WrapperPlayClientVehicleMove(event), session.context(), session.sink(), now);
        } else {
            messages.read(event, type, session);
        }
    }

    private static void keepAlive(PacketReceiveEvent event, Session session, long now) {
        long id = new WrapperPlayClientKeepAlive(event).getId();
        session.sink().clientKeepAlive(now, id);
        if (session.packets.takeProbe(id)) {
            event.setCancelled(true); // our own: the server kicks for an answer to what it did not ask
        }
    }

    private static void flying(PacketReceiveEvent event, Session session, long now) {
        WrapperPlayClientPlayerFlying flying = new WrapperPlayClientPlayerFlying(event);
        Location loc = flying.getLocation();
        moved(session, now, flying.hasPositionChanged(), loc.getX(), loc.getY(), loc.getZ(), flying.hasRotationChanged(),
                loc.getYaw(), loc.getPitch(), flying.isOnGround());
    }

    /** One of the four movement packets: a tick's, the answer to a teleport, or one that belongs to what comes next. */
    private static void moved(Session session, long now, boolean hasPos, double x, double y, double z, boolean hasLook,
                              float yaw, float pitch, boolean onGround) {
        joined(session, now);
        if (CrasherChecks.invalidNumbers(hasPos, x, y, z, hasLook, yaw, pitch)) {
            return; // CrasherD: not a number or outside the world: kept out of the checks' models
        }
        boolean answer = session.held.takeConfirmed();
        if (!answer && session.held.offerAnswer(now, hasPos, x, y, z, hasLook, yaw, pitch, onGround)) {
            return;
        }
        if (hasPos && hasLook && !answer
                && (session.protocol() < Protocols.V1_21 || session.engine().protocol() < Protocols.V1_21)
                && session.held.offerUse(now, x, y, z, yaw, pitch, onGround)) {
            // Maybe one before a use-item packet (UseRotations): a 1.20.5-1.20.6 client's own, or ViaVersion's for
            // a 1.21+ client on such a server. The next packet tells.
            if (session.blocks() != null) {
                session.blocks().aimed(yaw, pitch);
            }
            return;
        }
        if (!answer) {
            session.held.ticked();
        }
        session.sink().clientFlying(now, hasPos, hasPos ? x : 0, hasPos ? y : 0, hasPos ? z : 0, hasLook,
                hasLook ? yaw : 0F, hasLook ? pitch : 0F, onGround);
        session.setback.noteTeleportAnswers();
    }

    /** A teleport's answer in one packet ({@link Protocols#confirmsWithPosition}): the two of before. */
    private static void answered(Session session, WrapperPlayClientTeleportConfirm confirm, PacketReceiveEvent event,
                                 long now) {
        joined(session, now);
        if (CrasherChecks.invalidNumbers(true, confirm.getX(), confirm.getY(), confirm.getZ(), true, confirm.getYaw(),
                confirm.getPitch())) {
            return; // the server kicks for it
        }
        ConnectionEvents sink = session.sink();
        sink.clientTeleportConfirm(now, confirm.getTeleportId());
        session.held.takeConfirmed();
        sink.clientFlying(now, true, confirm.getX(), confirm.getY(), confirm.getZ(), true, confirm.getYaw(),
                confirm.getPitch(), false);
        session.setback.noteTeleportAnswers();
    }

    /** Before the client's first tick is judged: who it is, as in InboundBridge (the login's own task can run later). */
    private static void joined(Session session, long now) {
        session.joinFirst(now);
        session.packets.markInWorld();
        session.packets.markFlying(now);
    }

    private void interact(Session session, WrapperPlayClientInteractEntity interact, PacketReceiveEvent event, long now) {
        if (session.triggerBait.takes(interact, event, now)) {
            return;
        }
        ConnectionEvents sink = session.sink();
        int target = interact.getEntityId();
        if (interact.getAction() == WrapperPlayClientInteractEntity.InteractAction.ATTACK) {
            hits.attack(session, target, event, now);
        } else if (interact.getHand() == InteractionHand.OFF_HAND) {
            sink.clientOffhand(now, ConnectionEvents.OFFHAND_INTERACT, -1, ConnectionEvents.USE_NONE, target, 0, 0, 0);
        } else if (interact.getAction() == WrapperPlayClientInteractEntity.InteractAction.INTERACT_AT) {
            Vector3d at = interact.getLocation();
            spear(session, event.getPlayer(), now);
            sink.clientInteractEntity(now, target, true, (float) at.getX(), (float) at.getY(), (float) at.getZ());
        } else {
            sink.clientInteractEntity(now, target, false, Float.NaN, Float.NaN, Float.NaN);
        }
    }

    /**
     * {@code USE_ITEM_ON}, the right click on a block. The item and what it does come first, as before a 1.8 {@code
     * C08}; the cursor in 1/16 block, as every client before 1.11 sent it.
     */
    private static void useOn(Session session, WrapperPlayClientPlayerBlockPlacement use, Object player, long now) {
        ConnectionEvents sink = session.sink();
        Vector3i at = use.getBlockPosition();
        int face = use.getFaceId();
        boolean offHand = use.getHand() == InteractionHand.OFF_HAND;
        Vector3f cursor = use.getCursorPosition();
        session.used.onBlock(session.engine(), player, slot(session, use.getHand()), now);
        sequence(session, use.getSequence(), now);
        if (session.protocol() >= Protocols.V1_11 && !use.getWorldBorderHit().orElse(false)) {
            sink.clientClickPoint(now, offHand, at.getX(), at.getY(), at.getZ(), face, cursor.getX(), cursor.getY(),
                    cursor.getZ());
        }
        if (session.blocks() != null) {
            session.blocks().usedOn(player, slot(session, use.getHand()), at, face, use.getSequence(), now);
        }
        if (offHand) {
            sink.clientOffhand(now, ConnectionEvents.OFFHAND_USE_ON,
                    session.engine().heldItemId(player, ServerEngine.SLOT_OFFHAND), ConnectionEvents.USE_NONE,
                    at.getX(), at.getY(), at.getZ(), face);
            return;
        }
        sink.traceUsedItem(now, session.engine().heldItemId(player, session.heldSlot()), 0);
        sink.clientBlockPlace(now, face);
        sink.placeTarget(now, at.getX(), at.getY(), at.getZ(), sixteenths(cursor.getX()), sixteenths(cursor.getY()),
                sixteenths(cursor.getZ()));
    }

    /** {@code USE_ITEM}: the held item itself, once no entity or block took the click. */
    private static void use(Session session, WrapperPlayClientUseItem use, Object player, long now) {
        ConnectionEvents sink = session.sink();
        InteractionHand hand = use.getHand();
        if (Protocols.useNamesRotation(session.protocol(), session.engine().protocol())
                && !CrasherChecks.invalidNumbers(false, 0.0D, 0.0D, 0.0D, true, use.getYaw(), use.getPitch())) {
            SelfState self = session.context().self();
            sink.clientUseRotation(now, self.x(), self.y(), self.z(), use.getYaw(), use.getPitch(), self.onGround());
        }
        sequence(session, use.getSequence(), now);
        int slot = slot(session, hand);
        if (session.blocks() != null) {
            session.blocks().used(player, slot, use.getYaw(), use.getPitch(), use.getSequence(), now);
        }
        session.used.use(session.engine(), player, slot, now);
        int item = session.used.item();
        int kind = session.used.kind(session.context().latency().ackedSequence());
        if (hand == InteractionHand.OFF_HAND) {
            sink.clientOffhand(now, ConnectionEvents.OFFHAND_USE, item >> 16, kind, 0, 0, 0, 0);
            return;
        }
        sink.traceUsedItem(now, item >> 16, item < 0 ? 0 : item & 0xFFFF);
        sink.traceItemUse(now, kind);
        sink.clientBlockPlace(now, ConnectionEvents.PLACE_FACE_USE_ITEM);
    }

    /** 1.19+ client and server; ViaVersion makes the number up for an older client. */
    private static void sequence(Session session, int sequence, long now) {
        if (Math.min(session.protocol(), session.engine().protocol()) >= Protocols.V1_19) {
            session.sink().clientBlockSequence(now, sequence);
        }
    }

    private static int slot(Session session, InteractionHand hand) {
        return hand == InteractionHand.OFF_HAND ? ServerEngine.SLOT_OFFHAND : session.heldSlot();
    }

    private static int sixteenths(float cursor) {
        return (int) (cursor * 16.0F) & 0xFF;
    }

    private static void dig(Session session, WrapperPlayClientPlayerDigging dig, Object player, long now) {
        ConnectionEvents sink = session.sink();
        DiggingAction action = dig.getAction();
        if (action == DiggingAction.SWAP_ITEM_WITH_OFFHAND) {
            sink.clientOffhand(now, ConnectionEvents.OFFHAND_SWAP, session.engine().heldItemId(player, session.heldSlot()),
                    ConnectionEvents.USE_NONE, 0, 0, 0, 0);
            return;
        }
        if (action == DiggingAction.CHANGE_DESTROY_DIRECTION) {
            return; // 26.3+: the same block through another face, which has no packet before
        }
        if (action == DiggingAction.STAB) {
            sink.clientHiddenAttack(now, session.engine().fullCharge(player, session.heldSlot()) ? ConnectionEvents.STAB
                    : ConnectionEvents.STAB_AT_ONCE);
            return;
        }
        if (action == DiggingAction.CANCEL_USE_ITEM) {
            sink.clientDigging(now, ConnectionEvents.DIG_CANCEL_USE_ITEM);
            return;
        }
        int id = action.getId(ServerVersion.V_1_8_8);
        if (id < ConnectionEvents.DIG_START || id > ConnectionEvents.DIG_RELEASE_USE_ITEM) {
            return;
        }
        Vector3i at = dig.getBlockPosition();
        if (ActionNumbers.breaks(action)) {
            sequence(session, dig.getSequence(), now);
        }
        sink.clientRawFields(now, ConnectionEvents.RAW_DIG, id, at.getX(), at.getY(), at.getZ(), dig.getBlockFaceId());
        sink.clientDigging(now, id);
        if (ActionNumbers.breaks(action) && player instanceof Player) {
            boolean sure = session.blocks() != null && session.blocks().dug(player, at,
                    action == DiggingAction.FINISHED_DIGGING, dig.getSequence(), now);
            session.engine().digTarget(sink, now, (Player) player, session.protocol(), session.heldSlot(), at, sure);
        }
    }

    /** Before what a client aimed with the item in its hand: a spear has a range of its own ({@code attack_range}). */
    private static void spear(Session session, Object player, long now) {
        if (session.engine().heldItemId(player, session.heldSlot()) == ConnectionEvents.ITEM_SPEAR) {
            session.sink().traceUsedItem(now, ConnectionEvents.ITEM_SPEAR, 0);
        }
    }

    private static void heldSlot(Session session, int slot, Object player, long now) {
        ConnectionEvents sink = session.sink();
        if (slot < 0 || slot > 8) {
            sink.clientHeldItemChange(now, slot); // BadPacketsC; the server keeps the slot it had
            return;
        }
        spear(session, player, now);
        session.setHeldSlot(slot);
        sink.traceUsedItem(now, session.engine().heldItemId(player, slot), 0);
        sink.clientHeldItemChange(now, slot);
    }

    private static void entityAction(ConnectionEvents sink, WrapperPlayClientEntityAction packet, long now) {
        sink.clientRawFields(now, ConnectionEvents.RAW_ENTITY_ACTION, InboundBridge.legacyActionId(packet.getAction()),
                packet.getEntityId(), packet.getJumpBoost(), 0, 0);
        int action = action(packet.getAction());
        if (action != -1) {
            sink.clientEntityAction(now, action);
        } else if (packet.getAction() == WrapperPlayClientEntityAction.Action.START_JUMPING_WITH_HORSE) {
            sink.clientRidingJump(now, packet.getJumpBoost());
        }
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
     * are gone. An older client's come late then, so {@link ViaInputTap} tells when it sneaks.
     */
    private static void input(Session session, WrapperPlayClientPlayerInput input, long now) {
        int keys = (input.isForward() ? InputKeys.FORWARD : 0) | (input.isBackward() ? InputKeys.BACKWARD : 0)
                | (input.isLeft() ? InputKeys.LEFT : 0) | (input.isRight() ? InputKeys.RIGHT : 0)
                | (input.isJump() ? InputKeys.JUMP : 0) | (input.isShift() ? InputKeys.SHIFT : 0)
                | (input.isSprint() ? InputKeys.SPRINT : 0);
        boolean sneaks = session.context().self().sneaking();
        if (Protocols.sendsTickEnd(session.protocol())) {
            session.sink().clientInput(now, keys); // an older client's are ViaBackwards' guess from its movement
        }
        boolean tapped = session.inputTap != null && Protocols.sneakPacketId(session.protocol()) >= 0;
        if (session.engine().protocol() >= Protocols.V1_21_6 && !tapped && input.isShift() != sneaks) {
            session.sink().clientEntityAction(now, input.isShift() ? ConnectionEvents.ACTION_START_SNEAKING
                    : ConnectionEvents.ACTION_STOP_SNEAKING);
        }
    }
}
