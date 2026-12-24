package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.version.Protocols;

/** The raw fields of digs, clicks and actions: BadPacketsT, values the client never writes, and W, a spectate. */
final class FieldRules {

    private final PacketRule fields;
    private final PacketRule spectate;
    /**
     * Face of the last {@code C07} ABORT that named one other than DOWN (-1: none pending), and the
     * {@link PlayerContext#clientPackets()} count before it. {@code clickBlock} sends that ABORT right before the
     * START of the new block with the same face; {@code resetBlockRemoving} aborts with DOWN.
     */
    private int abortFace = -1;
    private long abortPacket;

    FieldRules(PacketRule fields, PacketRule spectate) {
        this.fields = fields;
        this.spectate = spectate;
    }

    /** A dig, a click, a spectate or an entity action as it was written. */
    void onFields(PlayerContext player, int kind, int a, int b, int c, int d, int e) {
        switch (kind) {
            case ConnectionEvents.RAW_DIG:
                String order = abortOrder(player, a, e);
                if (order != null) {
                    fields.judge(player, order);
                }
                fields.judge(player, wrongDig(a, b, c, d, e));
                break;
            case ConnectionEvents.RAW_PLACE:
                fields.judge(player, wrongClick(player, a, b, c, d, e));
                break;
            case ConnectionEvents.RAW_SPECTATE:
                judgeSpectate(player);
                break;
            case ConnectionEvents.RAW_ENTITY_ACTION:
                fields.judge(player, wrongAction(player.selfEntityId(), a, b, c));
                break;
            default:
                break;
        }
    }

    private static String wrongDig(int action, int x, int y, int z, int face) {
        if (action <= 2) {
            return face >= 0 && face <= 5 ? null : "dug with face " + face + " (C07; 1.8.9 sends 0-5)";
        }
        // Drop, drop all and release: EntityPlayerSP.dropOneItem / PlayerControllerMP.onStoppedUsingItem.
        return action > 5 || x == 0 && y == 0 && z == 0 && face == 0 ? null
                : String.format("sent %s at %d, %d, %d face %d (1.8.9: 0, 0, 0 face DOWN)",
                        action == 5 ? "release use item (C07)" : "item drop (C07)", x, y, z, face);
    }

    private static String wrongClick(PlayerContext player, int face, int x, int y, int z, int packed) {
        int cx = packed >> 16 & 0xFF;
        int cy = packed >> 8 & 0xFF;
        int cz = packed & 0xFF;
        if (face == ConnectionEvents.PLACE_FACE_USE_ITEM) {
            if (x != -1 || y != -1 || z != -1 || (packed & 0xFFFFFF) != 0) {
                return String.format("used an item (C08) at %d, %d, %d cursor %06x (1.8.9: -1, -1, -1 cursor 0)",
                        x, y, z, packed & 0xFFFFFF);
            }
            // rightClickMouse sends the item use only with a stack in hand (sendUseItem(currentItem)). A 1.9+ client
            // also uses its off hand, which ViaVersion sends with the main hand's item.
            return (packed & ConnectionEvents.RAW_PLACE_NO_ITEM) != 0 && player.protocol() <= Protocols.V1_8
                    ? "used an item (C08) without an item in the packet (1.8.9 sends the held stack)" : null;
        }
        if (face < 0 || face > 5) {
            return "clicked a block with face " + face + " (C08; 1.8.9 sends 0-5 or 255)";
        }
        return cx <= 16 && cy <= 16 && cz <= 16 ? null
                : String.format("clicked a block with cursor %d, %d, %d sixteenths (C08; at most 16)", cx, cy, cz);
    }

    private static String wrongAction(int self, int action, int entity, int boost) {
        if (self != -1 && entity != self) {
            return "sent entity action " + action + " (C0B) for entity " + entity + ", not its own " + self;
        }
        return action == 5 || boost == 0 ? null
                : "sent entity action " + action + " (C0B) with jump boost " + boost + " (1.8.9 sends 0)";
    }

    /**
     * W: the 1.8.9 client sends {@code C18} only from the spectator menu ({@code GuiSpectator}: teleport to a player or
     * team), which takes input only while the player is a spectator. A game-mode change in flight keeps spectator
     * possible ({@link GameModeTracker#possibly}); an unknown game mode is not judged.
     */
    private void judgeSpectate(PlayerContext player) {
        GameModeTracker mode = player.gameMode();
        if (mode.known()) {
            spectate.judge(player, mode.possibly(GameModeTracker.SPECTATOR) ? null : "spectated (C18) in game mode "
                    + mode.latest() + " (1.8.9 sends it only from the spectator menu)");
        }
    }

    /**
     * {@code PlayerControllerMP.clickBlock} aborts the old block with the new block's face and sends the new START
     * with that face right after it, from the same method; {@code resetBlockRemoving} aborts with DOWN. So an ABORT
     * with any other face is followed by a START with that face as the very next main-thread packet (only a keep-alive
     * answer, sent from the network thread, can come between; it is not counted). Returns a failure or null.
     */
    private String abortOrder(PlayerContext player, int action, int face) {
        String bad = null;
        if (abortFace >= 0) {
            if (action != ConnectionEvents.DIG_START || face != abortFace
                    || player.clientPackets() != abortPacket + 1) {
                bad = String.format("aborted digging with face %d without starting the next block on that face right "
                        + "after it (then %s face %d; 1.8.9 aborts with DOWN or right before that START)", abortFace,
                        action == ConnectionEvents.DIG_START ? "START" : "action " + action, face);
            }
            abortFace = -1;
        }
        if (action == ConnectionEvents.DIG_ABORT && face >= 1 && face <= 5) {
            abortFace = face;
            abortPacket = player.clientPackets();
        }
        return bad;
    }

    /** An ABORT with a face still waiting for its START when the tick ends (the START never came). */
    void onTick(PlayerContext player) {
        if (abortFace >= 0) {
            fields.judge(player, "aborted digging with face " + abortFace + " and sent no START on that face after it "
                    + "(1.8.9 aborts with DOWN or right before that START)");
            abortFace = -1;
        }
    }
}
