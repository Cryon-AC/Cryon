package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerAttachEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChangeGameState;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMoveAndRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerJoinGame;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerKeepAlive;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerPositionAndLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRespawn;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowConfirmation;
import com.rajozost.anticheat.core.ConnectionEvents;

/**
 * Server-to-client packets into the core. Registered at monitor priority so it sees the final packet after every
 * other plugin, and skips cancelled ones (they never reach the client). Runs on the connection's network thread.
 *
 * <p>After every burst of entity packets it schedules one transaction on the connection's event loop, so updates are
 * bracketed tightly: the client can then only disagree with us about an update when a frame boundary falls between
 * the update and that transaction.
 */
final class OutboundBridge implements PacketListener {

    private final SessionRegistry sessions;

    OutboundBridge(SessionRegistry sessions) {
        this.sessions = sessions;
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (event.isCancelled()) {
            return;
        }
        Session session = sessions.get(event.getUser());
        if (session == null) {
            return;
        }
        long now = System.nanoTime();
        ConnectionEvents sink = session.sink();
        PacketTypeCommon type = event.getPacketType();

        if (type == PacketType.Play.Server.WINDOW_CONFIRMATION) {
            WrapperPlayServerWindowConfirmation tx = new WrapperPlayServerWindowConfirmation(event);
            sink.serverTransaction(now, tx.getWindowId(), tx.getActionId(), tx.isAccepted());
        } else if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE) {
            WrapperPlayServerEntityRelativeMove move = new WrapperPlayServerEntityRelativeMove(event);
            sink.serverEntityRelativeMove(now, move.getEntityId(), fixed(move.getDeltaX()), fixed(move.getDeltaY()),
                    fixed(move.getDeltaZ()), move.isOnGround());
            schedulePostTransaction(event, session);
        } else if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE_AND_ROTATION) {
            WrapperPlayServerEntityRelativeMoveAndRotation move = new WrapperPlayServerEntityRelativeMoveAndRotation(event);
            sink.serverEntityRelativeMove(now, move.getEntityId(), fixed(move.getDeltaX()), fixed(move.getDeltaY()),
                    fixed(move.getDeltaZ()), move.isOnGround());
            schedulePostTransaction(event, session);
        } else if (type == PacketType.Play.Server.ENTITY_ROTATION) {
            // Look-only packets also restart the client's interpolation (NetHandlerPlayClient.handleEntityMovement).
            WrapperPlayServerEntityRotation rotation = new WrapperPlayServerEntityRotation(event);
            sink.serverEntityRelativeMove(now, rotation.getEntityId(), 0, 0, 0, rotation.isOnGround());
            schedulePostTransaction(event, session);
        } else if (type == PacketType.Play.Server.ENTITY_TELEPORT) {
            WrapperPlayServerEntityTeleport teleport = new WrapperPlayServerEntityTeleport(event);
            Vector3d pos = teleport.getPosition();
            sink.serverEntityTeleport(now, teleport.getEntityId(), fixed(pos.getX()), fixed(pos.getY()),
                    fixed(pos.getZ()), teleport.isOnGround());
            schedulePostTransaction(event, session);
        } else if (type == PacketType.Play.Server.SPAWN_PLAYER) {
            WrapperPlayServerSpawnPlayer spawn = new WrapperPlayServerSpawnPlayer(event);
            Vector3d pos = spawn.getPosition();
            sink.serverSpawnPlayer(now, spawn.getEntityId(), fixed(pos.getX()), fixed(pos.getY()), fixed(pos.getZ()));
            schedulePostTransaction(event, session);
        } else if (type == PacketType.Play.Server.DESTROY_ENTITIES) {
            sink.serverDestroyEntities(now, new WrapperPlayServerDestroyEntities(event).getEntityIds());
            schedulePostTransaction(event, session);
        } else if (type == PacketType.Play.Server.PLAYER_POSITION_AND_LOOK) {
            WrapperPlayServerPlayerPositionAndLook look = new WrapperPlayServerPlayerPositionAndLook(event);
            sink.serverPlayerPosLook(now, look.getX(), look.getY(), look.getZ(), look.getYaw(), look.getPitch(),
                    look.getRelativeFlags().getMask());
        } else if (type == PacketType.Play.Server.RESPAWN) {
            sink.serverRespawn(now);
            sink.serverGameMode(now, new WrapperPlayServerRespawn(event).getGameMode().getId());
        } else if (type == PacketType.Play.Server.JOIN_GAME) {
            WrapperPlayServerJoinGame join = new WrapperPlayServerJoinGame(event);
            sink.serverJoinGame(now, join.getEntityId());
            sink.serverGameMode(now, join.getGameMode().getId());
        } else if (type == PacketType.Play.Server.ATTACH_ENTITY) {
            WrapperPlayServerAttachEntity attach = new WrapperPlayServerAttachEntity(event);
            if (!attach.isLeash()) {
                sink.serverAttachEntity(now, attach.getAttachedId(), attach.getHoldingId());
                schedulePostTransaction(event, session);
            }
        } else if (type == PacketType.Play.Server.CHANGE_GAME_STATE) {
            WrapperPlayServerChangeGameState state = new WrapperPlayServerChangeGameState(event);
            if (state.getReason() == WrapperPlayServerChangeGameState.Reason.CHANGE_GAME_MODE) {
                sink.serverGameMode(now, (int) state.getValue());
            }
        } else if (type == PacketType.Play.Server.KEEP_ALIVE) {
            sink.serverKeepAlive(now, new WrapperPlayServerKeepAlive(event).getId());
        }
    }

    private static void schedulePostTransaction(PacketSendEvent event, Session session) {
        if (!session.claimPostTransaction()) {
            return;
        }
        Object channel = event.getChannel();
        event.getTasksAfterSend().add(() -> ChannelHelper.runInEventLoop(channel, () -> {
            session.releasePostTransaction();
            session.sendTransaction();
        }));
    }

    /**
     * 1.8 encodes entity positions as integers in 1/32 block and PacketEvents divides by 32; multiplying back is
     * exact, rounding only guards against representation noise.
     */
    private static int fixed(double blocks) {
        return (int) Math.round(blocks * 32.0D);
    }
}
