package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.teleport.RelativeFlag;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerPositionAndLook;
import com.rajozost.anticheat.core.punish.SetbackRotation;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;

/**
 * The teleport of a setback ({@link Setbacks}). Another plugin may cancel it (nothing went out: not counted, no
 * safe position recorded) or redirect it in {@code PlayerTeleportEvent} (the player stands where that plugin put it,
 * which is then the position to record). Main thread, but for {@link #keepLook}.
 */
final class SetbackTeleport {

    private SetbackTeleport() {
    }

    /**
     * Teleports {@code player} to {@code to}; true if the server did, with where the player now stands written into
     * {@code landed}. False (and {@code landed} untouched) if a listener cancelled it. With {@code rotation} not null,
     * the teleport's {@code S08} goes out with relative yaw/pitch of 0 (the client keeps its look).
     */
    static boolean send(Player player, Location to, Location landed, SetbackRotation rotation) {
        if (rotation != null) {
            rotation.expect(to.getX(), to.getY(), to.getZ());
        }
        if (!player.teleport(to, PlayerTeleportEvent.TeleportCause.UNKNOWN)) {
            if (rotation != null) {
                rotation.clear();
            }
            return false;
        }
        player.getLocation(landed);
        return true;
    }

    /** Network thread, as an own setback goes out: the client keeps its look ({@link SetbackRotation}); recorded as sent. */
    static void keepLook(PacketSendEvent event, Session session, WrapperPlayServerPlayerPositionAndLook look) {
        if ((look.getRelativeFlags().getMask() & 0x07) == 0
                && session.setback.rotation.take(look.getX(), look.getY(), look.getZ())) {
            look.setYaw(0.0F);
            look.setPitch(0.0F);
            look.setRelativeFlags(look.getRelativeFlags().or(RelativeFlag.YAW).or(RelativeFlag.PITCH));
            event.markForReEncode(true);
        }
    }
}
