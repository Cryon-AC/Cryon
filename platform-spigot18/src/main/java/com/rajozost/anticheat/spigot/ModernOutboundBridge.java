package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerAcknowledgeBlockChanges;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerCamera;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChangeGameState;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerCloseWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerHeldItemChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerKeepAlive;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerOpenHorseWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPing;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerPositionAndLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRespawn;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTickingState;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTickingStep;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

/**
 * {@link OutboundBridge} of a modern server, its own class for the same reason as {@link ModernInboundBridge}: the
 * 1.8.8 bridge reads several packets straight from their 1.8 bytes. So far our pings, teleports, the server's
 * keep-alives and {@code /tick}, the windows and slots, the game mode and the camera. What it tells of entities is
 * {@link ModernEntities}', the rest of what it tells the client about itself {@link ModernOwnPlayer}'s. What the client
 * is told of others is {@link ModernShield}'s to change.
 */
final class ModernOutboundBridge implements PacketListener {

    /** {@code EntityEvent.TALISMAN_ACTIVATE}. */
    static final int TOTEM_POP = 35;

    private final SessionRegistry sessions;
    private final FailureLog failures;
    private final ModernWindows windows;
    private final ModernOwnPlayer own;
    private final ModernEntities others;
    private final ModernShield shield;
    private final boolean blocks;
    /** The totem of undying, the end crystal and glowstone in the server's registry. */
    private final int totem;
    private final int crystal;
    private final int glowstone;

    ModernOutboundBridge(SessionRegistry sessions, int serverProtocol, ModernShield shield, FailureLog failures) {
        this.sessions = sessions;
        this.failures = failures;
        this.shield = shield;
        this.windows = new ModernWindows(serverProtocol);
        this.own = new ModernOwnPlayer(serverProtocol);
        this.others = new ModernEntities(serverProtocol, sessions.engine());
        this.blocks = sessions.engine().blocks() != null;
        this.totem = ItemTypes.TOTEM_OF_UNDYING.getId(ClientVersion.getById(serverProtocol));
        this.crystal = ItemTypes.END_CRYSTAL.getId(ClientVersion.getById(serverProtocol));
        this.glowstone = ItemTypes.GLOWSTONE.getId(ClientVersion.getById(serverProtocol));
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        long t0 = System.nanoTime();
        try {
            handleSend(event, t0);
        } catch (RuntimeException e) {
            // The packet goes on to the client all the same, as in OutboundBridge.
            failures.failed("Reading the server's " + event.getPacketType().getName(), e);
            Session session = sessions.get(event.getUser());
            if (session != null) {
                session.missed.missed(t0);
            }
        } finally {
            Perf.record(Perf.Section.OUTBOUND, System.nanoTime() - t0);
        }
    }

    private void handleSend(PacketSendEvent event, long now) {
        PacketTypeCommon common = event.getPacketType();
        if (common == PacketType.Login.Server.LOGIN_SUCCESS) {
            User user = event.getUser();
            event.getTasksAfterSend().add(() -> sessions.loggedIn(user));
        }
        if (!(common instanceof PacketType.Play.Server) || event.isCancelled()) {
            return;
        }
        PacketType.Play.Server type = (PacketType.Play.Server) common;
        boolean reads = reads(type);
        if (!reads && !HiddenPackets.names(type)) {
            return;
        }
        Session session = sessions.get(event.getUser());
        if (session == null) {
            if (type == PacketType.Play.Server.CHUNK_DATA) {
                sessions.chunkUnseen(event.getUser());
            }
            return;
        }
        if (HiddenPackets.keepsBack(event, type, session.drained.sight.hidden) || !reads) {
            return;
        }
        read(event, type, session, now);
        shield.sent(event, type, session); // last: the core has the real values
    }

    private void read(PacketSendEvent event, PacketType.Play.Server type, Session session, long now) {
        ConnectionEvents sink = session.sink();
        switch (type) {
            case PING:
                ping(new WrapperPlayServerPing(event).getId(), session, sink, now);
                break;
            case KEEP_ALIVE:
                sink.serverKeepAlive(now, new WrapperPlayServerKeepAlive(event).getId());
                break;
            case PLAYER_POSITION_AND_LOOK:
            case PLAYER_ROTATION:
            case FACE_PLAYER:
            case CAMERA:
                readView(event, type, session, now);
                break;
            case OPEN_WINDOW:
            case OPEN_HORSE_WINDOW:
            case CLOSE_WINDOW:
            case OPEN_SIGN_EDITOR:
            case OPEN_BOOK:
            case SHOW_DIALOG:
            case HELD_ITEM_CHANGE:
            case SET_SLOT:
            case SET_PLAYER_INVENTORY:
            case WINDOW_ITEMS:
                readWindow(event, type, session, now);
                break;
            case TICKING_STATE:
            case TICKING_STEP:
                ticking(event, type, sink, now);
                break;
            case RESPAWN:
                respawned(event, session, now);
                break;
            case CHANGE_GAME_STATE:
                gameState(new WrapperPlayServerChangeGameState(event), sink, now);
                break;
            case SOUND_EFFECT:
                HookSignals.sound(event, session, now);
                break;
            case ACKNOWLEDGE_BLOCK_CHANGES:
                clicksDone(event, session);
                toBlocks(event, type, session, now);
                break;
            case ENTITY_STATUS:
                status(event, session, now);
                break;
            default:
                if (ModernEntities.reads(type)) {
                    others.sent(event, type, session, now);
                    break;
                }
                own.sent(event, type, session, now);
                toBlocks(event, type, session, now); // an explosion is of both
                break;
        }
    }

    /** Where the client is, where it looks, and through whose eyes. */
    private static void readView(PacketSendEvent event, PacketType.Play.Server type, Session session, long now) {
        ConnectionEvents sink = session.sink();
        switch (type) {
            case PLAYER_POSITION_AND_LOOK: {
                WrapperPlayServerPlayerPositionAndLook to = new WrapperPlayServerPlayerPositionAndLook(event);
                SetbackTeleport.keepLook(event, session, to);
                Vector3d motion = to.getDeltaMovement();
                sink.serverTeleport(now, to.getTeleportId(), to.getX(), to.getY(), to.getZ(), motion.getX(),
                        motion.getY(), motion.getZ(), to.getYaw(), to.getPitch(), to.getRelativeFlags().getFullMask());
                if (session.context().translation().motionApart()) {
                    OutboundBridge.schedulePostTransaction(event, session); // its motion comes in a packet after it
                }
                break;
            }
            case PLAYER_ROTATION: {
                WrapperPlayServerPlayerRotation to = new WrapperPlayServerPlayerRotation(event);
                sink.serverRotation(now, to.getYaw(), to.getPitch(), (to.isRelativeYaw() ? PlayerContext.RELATIVE_YAW : 0)
                        | (to.isRelativePitch() ? PlayerContext.RELATIVE_PITCH : 0));
                OutboundBridge.schedulePostTransaction(event, session);
                break;
            }
            case FACE_PLAYER:
                sink.serverRotation(now, 0F, 0F, ConnectionEvents.ROTATION_LOOK_AT);
                OutboundBridge.schedulePostTransaction(event, session);
                break;
            case CAMERA: {
                int camera = new WrapperPlayServerCamera(event).getCameraId();
                sink.serverCamera(now, camera);
                int self = session.context().selfEntityId();
                if (self == -1 || camera != self) {
                    session.camera().cameraAway(session.context().latency().sentSequence());
                }
                break;
            }
            default:
                break;
        }
    }

    private void readWindow(PacketSendEvent event, PacketType.Play.Server type, Session session, long now) {
        ConnectionEvents sink = session.sink();
        switch (type) {
            case OPEN_WINDOW:
                windows.open(event.getByteBuf(), sink, now);
                OutboundBridge.schedulePostTransaction(event, session);
                break;
            case OPEN_HORSE_WINDOW:
                sink.serverOpenWindow(now, new WrapperPlayServerOpenHorseWindow(event).getWindowId());
                OutboundBridge.schedulePostTransaction(event, session);
                break;
            case CLOSE_WINDOW:
                sink.serverCloseWindow(now, new WrapperPlayServerCloseWindow(event).getWindowId());
                break;
            case OPEN_SIGN_EDITOR:
            case OPEN_BOOK:
            case SHOW_DIALOG:
                // The client puts it in the place of the open window without closing that one.
                sink.serverCloseWindow(now, 0);
                break;
            case HELD_ITEM_CHANGE: {
                int slot = new WrapperPlayServerHeldItemChange(event).getSlot();
                session.setHeldSlot(slot);
                sink.serverHeldItemChange(now, slot);
                break;
            }
            case SET_SLOT:
            case SET_PLAYER_INVENTORY:
                setSlot(event, session, now);
                break;
            case WINDOW_ITEMS:
                windowItems(windows.windowItems(event.getByteBuf(), sink, now), session, now);
                break;
            default:
                break;
        }
    }

    private static void ping(int id, Session session, ConnectionEvents sink, long now) {
        if (PingLog.shared(id) && session.packets.pings.written(id, true)) {
            sink.serverTransaction(now, 0, (short) id, false);
        }
    }

    private static void clicksDone(PacketSendEvent event, Session session) {
        HotbarBait crystals = session.check(CrystalBait.class);
        HotbarBait anchors = session.check(AnchorBait.class);
        if (crystals == null && anchors == null) {
            return;
        }
        int last = new WrapperPlayServerAcknowledgeBlockChanges(event).getSequence();
        if (crystals != null) {
            crystals.clicksDone(event, last);
        }
        if (anchors != null) {
            anchors.clicksDone(event, last);
        }
    }

    /** {@code /tick}: how fast the client's ticks go. */
    private static void ticking(PacketSendEvent event, PacketType.Play.Server type, ConnectionEvents sink, long now) {
        if (type == PacketType.Play.Server.TICKING_STEP) {
            sink.serverTickSteps(now, new WrapperPlayServerTickingStep(event).getTickSteps());
            return;
        }
        WrapperPlayServerTickingState state = new WrapperPlayServerTickingState(event);
        sink.serverTickRate(now, state.getTickRate(), state.isFrozen());
    }

    private static void gameState(WrapperPlayServerChangeGameState state, ConnectionEvents sink, long now) {
        if (state.getReason() == WrapperPlayServerChangeGameState.Reason.CHANGE_GAME_MODE) {
            sink.serverGameMode(now, (int) state.getValue());
        }
    }

    private static void respawned(PacketSendEvent event, Session session, long now) {
        ConnectionEvents sink = session.sink();
        session.riders.clear();
        session.bodySizes.clear();
        session.shields.clear();
        session.vehicles.clear(session.context(), sink, now);
        session.used.cooldowns.respawned(session.context().latency().sentSequence());
        if (session.blocks() != null) {
            session.blocks().newWorld();
        }
        WrapperPlayServerRespawn respawn = new WrapperPlayServerRespawn(event);
        sink.serverRespawnKeeps(now, respawn.getKeptData());
        sink.serverRespawn(now);
        sink.serverGameMode(now, respawn.getGameMode().getId());
        if (session.ownAttributes.respawn(sink, now, session.context().selfEntityId(), session.protocol(),
                (respawn.getKeptData() & ConnectionEvents.RESPAWN_KEEPS_ATTRIBUTES) != 0)) {
            OutboundBridge.schedulePostTransaction(event, session);
        }
    }

    private static void status(PacketSendEvent event, Session session, long now) {
        ConnectionEvents sink = session.sink();
        WrapperPlayServerEntityStatus status = new WrapperPlayServerEntityStatus(event);
        boolean own = status.getEntityId() == session.context().selfEntityId();
        if (own && status.getStatus() == TOTEM_POP) {
            sink.serverTotemPop(now);
            OutboundBridge.schedulePostTransaction(event, session);
        } else if (own && status.getStatus() == EntityStatuses.USE_DONE) {
            sink.serverUseDone(now);
            OutboundBridge.schedulePostTransaction(event, session);
        } else if (session.hooks.pulls(status.getEntityId(), status.getStatus())) {
            sink.serverRodPull(now);
            OutboundBridge.schedulePostTransaction(event, session);
        } else {
            session.bodySizes.status(session.context(), sink, now, status.getEntityId(), status.getStatus());
        }
    }

    private static void toBlocks(PacketSendEvent event, PacketType.Play.Server type, Session session, long now) {
        if (session.blocks() != null) {
            session.blocks().sent(event, type, session.sink(), now);
        }
    }

    private void setSlot(PacketSendEvent event, Session session, long now) {
        boolean inventory = event.getPacketType() == PacketType.Play.Server.SET_PLAYER_INVENTORY;
        Object buf = event.getByteBuf();
        int slot = inventory ? windows.setPlayerInventory(buf, session.sink(), now) : windows.setSlot(buf, session.sink(), now);
        if (slot == TotemBait.OFFHAND) {
            // All counts first: whoever rewrites the packet reads it to the end.
            boolean one = ModernWindows.amount(buf, inventory, totem) == 1;
            blockItems(event, session, buf, inventory, ServerEngine.SLOT_OFFHAND, one);
            TotemBait bait = session.check(TotemBait.class);
            if (bait != null) {
                bait.sent(event, one, now);
            }
        } else if (slot >= SpareTotems.MAIN_INVENTORY && slot < TotemBait.OFFHAND) {
            int totems = ModernWindows.amount(buf, inventory, totem);
            int own = slot % HotbarBait.HOTBAR_SLOT;
            if (slot >= HotbarBait.HOTBAR_SLOT) {
                blockItems(event, session, buf, inventory, own, totems > 0);
            }
            sent(session.check(SpareTotems.class), event, own, totems);
        }
    }

    /** The hotbar and the off hand. */
    private void blockItems(PacketSendEvent event, Session session, Object buf, boolean inventory, int slot, boolean totem) {
        int crystals = totem ? 0 : ModernWindows.amount(buf, inventory, crystal);
        int glowstones = totem || crystals > 0 ? 0 : ModernWindows.amount(buf, inventory, glowstone);
        sent(session.check(CrystalBait.class), event, slot, crystals);
        sent(session.check(AnchorBait.class), event, slot, glowstones);
    }

    private static void sent(ItemBait bait, PacketSendEvent event, int slot, int amount) {
        if (bait != null) {
            bait.sent(event, slot, amount);
        }
    }

    /** Every item of a window is written anew: the own one has the off hand too, and nearly all have the hotbar. */
    private static void windowItems(int window, Session session, long now) {
        TotemBait totem = window == 0 ? session.check(TotemBait.class) : null;
        if (totem != null) {
            totem.allSent(now);
        }
        allSent(session.check(CrystalBait.class), now);
        allSent(session.check(AnchorBait.class), now);
        allSent(session.check(SpareTotems.class), now);
    }

    private static void allSent(ItemBait bait, long now) {
        if (bait != null) {
            bait.allSent(now);
        }
    }

    /** The packets {@link #handleSend} reads: most of a server's others need no session. */
    private boolean reads(PacketType.Play.Server type) {
        switch (type) {
            case PING:
            case KEEP_ALIVE:
            case PLAYER_POSITION_AND_LOOK:
            case PLAYER_ROTATION:
            case FACE_PLAYER:
            case TICKING_STATE:
            case TICKING_STEP:
            case RESPAWN:
            case CHANGE_GAME_STATE:
            case CAMERA:
            case OPEN_WINDOW:
            case OPEN_HORSE_WINDOW:
            case CLOSE_WINDOW:
            case OPEN_SIGN_EDITOR:
            case OPEN_BOOK:
            case SHOW_DIALOG:
            case HELD_ITEM_CHANGE:
            case SET_SLOT:
            case SET_PLAYER_INVENTORY:
            case WINDOW_ITEMS:
            case ACKNOWLEDGE_BLOCK_CHANGES:
            case ENTITY_STATUS:
            case SOUND_EFFECT:
                return true;
            default:
                return ModernEntities.reads(type) || ModernOwnPlayer.reads(type) || ModernShield.reads(type)
                        || blocks && BlockFeed.reads(type);
        }
    }
}
