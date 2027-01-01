package com.rajozost.anticheat.core.check.packetorder;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.self.UseTicks;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * PacketOrderH: digging and right-clicking at once. {@code rightClickMouse} returns while {@code isHittingBlock}, and
 * {@code clickMouse} and {@code sendClickBlockToController} do nothing while the player uses an item. 1.7.10 has
 * neither guard. Common mods lift them for older clients, so each half judges only the releases of {@link #dropsDigs}
 * and {@link #dropsRightClicks}.
 *
 * <p>Whether a START broke its block at once, and so left the client not hitting it, is the client's to know. Its own
 * next dig packet tells: only a block it was still hitting gets an ABORT or a FINISH. So the right clicks since a START
 * are judged there.
 */
final class TwoButtonsRule {

    private final SubCheck check;
    private final UseTicks use;
    /** The block of the last START, while no other dig packet came since. */
    private boolean open;
    private int x;
    private int y;
    private int z;
    /** That START came right after a dig packet for the same block. */
    private boolean again;
    /** Right clicks since that START, and the first one. */
    private int clicks;
    private String click;
    /** What {@link #open} and {@link #known} were before a dig whose block is still to come. */
    private boolean wasOpen;
    private boolean wasKnown;
    /** The block of the last dig packet, if the platform could read it. */
    private boolean known;
    private int lastX;
    private int lastY;
    private int lastZ;
    /** Digs started during a use in this tick, and the use. */
    private int digs;
    private String using;
    long judged;

    TwoButtonsRule(SubCheck check, int via) {
        this.check = check;
        this.use = new UseTicks(via);
    }

    void onUse(PlayerContext player, int kind) {
        use.onUse(player, kind);
    }

    void onUseEnd(PlayerContext player, boolean fromServer) {
        use.onUseEnd(player, fromServer);
    }

    void onServerSlot() {
        use.onServerSlot();
    }

    void onServerFlag(PlayerContext player, boolean usesItem) {
        use.onServerFlag(player, usesItem);
    }

    /** A right click: an item use, a click on a block or on an entity. */
    void onRightClick(String what) {
        if (open && clicks++ == 0) {
            click = what;
        }
    }

    /** A START, ABORT or FINISH. Its block follows in {@link #onTarget}, unless the platform could not read it. */
    void onDig(PlayerContext player, int action) {
        wasOpen = open;
        wasKnown = known;
        open = false;
        known = false;
        if (action == ConnectionEvents.DIG_START && dropsDigs(player) && use.surely(player) && digs++ == 0) {
            using = use.using();
        }
    }

    /** The block of the dig just handled. */
    void onTarget(PlayerContext player, int action, int bx, int by, int bz) {
        if (action == ConnectionEvents.DIG_START) {
            again = wasKnown && at(lastX, lastY, lastZ, bx, by, bz);
            open = dropsRightClicks(player);
            clicks = 0;
            x = bx;
            y = by;
            z = bz;
        } else if (wasOpen && at(x, y, z, bx, by, bz) && proves(action)) {
            judge(player, action);
        }
        known = true;
        lastX = bx;
        lastY = by;
        lastZ = bz;
    }

    /**
     * Whether the client was hitting the block all the time since its START. ABORT is only sent then. FINISH asks for the
     * last block it hit instead, which a client keeps when it breaks: one it hit before and now broke at once, but that
     * the server put back, could get one too.
     */
    private boolean proves(int action) {
        return action == ConnectionEvents.DIG_ABORT || !again;
    }

    /**
     * Whether an honest client starts no dig while it uses an item. Mods for 1.12 to 1.16 let it; those for 1.8.9 only
     * show the arm, and those for newer ones ask the server first.
     */
    private static boolean dropsDigs(PlayerContext player) {
        int protocol = player.protocol();
        return protocol == Protocols.V1_8 || protocol >= Protocols.V1_17;
    }

    /** Whether an honest client ignores the use button while it breaks a block. Common 1.8.9 mods let it work, too. */
    private static boolean dropsRightClicks(PlayerContext player) {
        return player.protocol() >= Protocols.V1_17;
    }

    private void judge(PlayerContext player, int action) {
        judged++;
        if (clicks == 0) {
            check.pass();
        } else {
            check.fail(player, 1.0D, clicks + (clicks == 1 ? " right click (" : " right clicks (first ") + click
                    + ") while breaking a block, before its " + (action == ConnectionEvents.DIG_ABORT ? "ABORT" : "FINISH")
                    + " (vanilla ignores the button meanwhile)");
        }
    }

    void onTick(PlayerContext player) {
        if (digs > 0) {
            judged++;
            check.fail(player, 1.0D, "started to dig" + using + " (vanilla drops the click)");
            digs = 0;
        }
        use.endTick(player);
    }

    private static boolean at(int ax, int ay, int az, int bx, int by, int bz) {
        return ax == bx && ay == by && az == bz;
    }
}
