package com.rajozost.anticheat.core.check.packetorder;

import com.rajozost.anticheat.core.ActionOrder;
import com.rajozost.anticheat.core.KeyInput;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * PacketOrderG: a 1.21.2+ client's {@code PLAYER_INPUT}. {@code LocalPlayer.tick} sends it only when the keys changed,
 * once, after the tick's clicks and before its movement packet; and up to 1.21.5 the sneak action it sends in the same
 * tick is the shift key of these keys.
 */
final class KeyPacketRule {

    private final SubCheck check;
    /** The player has sent a sneak action since it was new: what it last said of sneaking is known. */
    private boolean sneakSent;
    private int newEntities;
    /** Ticks with a key packet, or with a sneak action to compare the shift key with. */
    long judged;
    private long packetsSeen;

    KeyPacketRule(SubCheck check) {
        this.check = check;
    }

    void onSneak() {
        sneakSent = true;
    }

    void onTick(PlayerContext player, boolean ownCamera) {
        KeyInput keys = player.keys();
        if (newEntities != player.newEntities()) {
            newEntities = player.newEntities();
            sneakSent = false;
        }
        boolean sent = keys.inputPackets() != packetsSeen;
        packetsSeen = keys.inputPackets();
        boolean compares = sneakSent && ownCamera && comparesSneak(player);
        if (!check.settings().enabled || !sent && !compares) {
            return;
        }
        judged++;
        String wrong = wrongPacket(keys.strayInput(), player.order().clickAfterKeysThisTick());
        boolean shift = (keys.inputKeys() & InputKeys.SHIFT) != 0;
        if (wrong == null && compares && player.self().sneaking() != shift) {
            wrong = shift ? "stopped sneaking with the sneak key held" : "sneaks without the sneak key";
        }
        if (wrong == null) {
            check.pass();
        } else {
            check.fail(player, 1.0D, wrong + " (keys: " + InputKeys.names(keys.inputKeys()) + ")");
        }
    }

    /** From 1.21.6 the key alone says that the player sneaks. */
    private static boolean comparesSneak(PlayerContext player) {
        int protocol = player.protocol();
        return protocol >= Protocols.V1_21_2 && protocol < Protocols.V1_21_6 && player.keys().inputReported()
                && !player.respawnPending() && !player.selfPossiblyRiding();
    }

    private static String wrongPacket(int stray, int click) {
        if ((stray & KeyInput.LATE) != 0) {
            return "sent its keys after its tick's movement packet";
        }
        if ((stray & KeyInput.SECOND) != 0) {
            return "sent its keys twice in one tick";
        }
        if (click >= 0) {
            return (click == ActionOrder.ORDER_DIG ? "a dig" : "a right click") + " after its tick's keys (a client sends"
                    + " them once the clicks are done)";
        }
        return (stray & KeyInput.REPEATED) != 0 ? "sent the same keys again" : null;
    }
}
