package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityAnimation;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

/**
 * What only the replays need of the players close to one: where they look, their swings and when they are hurt
 * ({@link ConnectionEvents#serverEntityLook}). Players farther away are left out, so a crowd costs the replays' bounded
 * buffers next to nothing. Network thread, allocates nothing for a look.
 */
final class NearLooks {

    /** Horizontally, in blocks: well beyond every reach. */
    private static final double NEAR = 12.0D;

    private NearLooks() {
    }

    static void look(Session session, long now, int entityId, float yaw, float pitch) {
        if (near(session.context(), entityId)) {
            session.sink().serverEntityLook(now, entityId, angle(yaw), angle(pitch));
        }
    }

    /** {@code cue}: {@link ConnectionEvents#CUE_SWING} or {@link ConnectionEvents#CUE_HURT}; also of the player itself. */
    static void cue(Session session, long now, int entityId, int cue) {
        if (entityId == session.context().selfEntityId() || near(session.context(), entityId)) {
            session.sink().serverEntityCue(now, entityId, cue);
        }
    }

    /** An {@code S0B}: read further only if it is about a player close by. */
    static void animation(PacketSendEvent event, Session session, long now) {
        int id = EspShield.peekEntityId(event);
        if (near(session.context(), id) && new WrapperPlayServerEntityAnimation(event).getType()
                == WrapperPlayServerEntityAnimation.EntityAnimationType.SWING_MAIN_ARM) {
            session.sink().serverEntityCue(now, id, ConnectionEvents.CUE_SWING);
        }
    }

    private static boolean near(PlayerContext player, int entityId) {
        TrackedPlayer other = player.entities().get(entityId);
        if (other == null) {
            return false;
        }
        double dx = other.serverX() - player.self().x();
        double dz = other.serverZ() - player.self().z();
        return dx * dx + dz * dz <= NEAR * NEAR;
    }

    /** Degrees as the packet carries them: 1/256 turns in a signed byte. */
    static int angle(float degrees) {
        return (byte) Math.round(degrees * 256.0F / 360.0F);
    }
}
