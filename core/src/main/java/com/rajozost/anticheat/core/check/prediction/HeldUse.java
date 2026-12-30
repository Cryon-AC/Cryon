package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.UsableItems;
import com.rajozost.anticheat.core.self.SureUse;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * Network thread: whether the client may use an item in a tick, whether it surely does ({@link TickQueue#ITEM_SURE}) and
 * whether a window is surely on its screen ({@link TickQueue#WINDOW_SURE}).
 */
final class HeldUse {

    private final GivenState given;
    /** The use the client surely holds. */
    private final SureUse use;
    private boolean possible;
    private boolean ended;
    private long endSeq = -1;
    /** Slot held when the last tick was queued: a C09 to another one before the next tick ended the use before it. */
    private int sureSlot = -2;
    /** A window was open at the end of the last tick, and is proven. */
    private boolean windowOpenLast;
    private boolean windowArmed;

    /** {@code swords}: the {@code SwordBlocking} feature bits of this server's ViaVersion. */
    HeldUse(GivenState given, int swords) {
        this.given = given;
        use = new SureUse(swords);
    }

    boolean possible() {
        return possible;
    }

    void start(PlayerContext player, int kind) {
        if (!use.start(player, kind)) {
            // Sent before the client processed a server end (the durability S2F after a hit): it may stop at once.
            kind = ConnectionEvents.USE_UNCLEAR;
        }
        given.settleFood(player.latency().ackedSequence());
        // NONE can be food the server just filled to 20: after a Q-drop the server eats its first use on (the drop
        // split the same stack) and finishes it while the client already eats again. Until the client has processed
        // that finish (S19 + S2F, a server end in flight) or the S06 (sent from the next flying packet), it eats at
        // its old food level. Or the server's hand is another item, or empty, and the client does not know it yet.
        if (kind != ConnectionEvents.USE_NONE || given.foodUnsure() || player.hand().handMayDiffer()
                || UsableItems.dependsOnClient(player.hand().usedItemId())) {
            // A use after an end starts again; a server end still in flight may or may not cancel it (the client
            // may have processed it before the click): kept possible either way.
            mayGoOn();
        }
    }

    void end(PlayerContext player, boolean fromServer) {
        use.end(player, fromServer);
        if (fromServer) {
            // The client stops when it processes the packet: possible until it answered the next transaction.
            endSeq = Math.max(endSeq, player.latency().sentSequence());
        } else {
            // The client stopped before it sent this: possible for the tick of the end, then cleared.
            ended = true;
        }
    }

    /** Not sure any more, but still possible: with the item's slowdown or without, both are tried. */
    void mayEnd(PlayerContext player) {
        use.end(player, true);
    }

    void mayGoOn() {
        possible = true;
        ended = false;
        endSeq = -1;
    }

    /** Only the sure use: whether a 1.9+ client uses anything is always open (both are tried). */
    void serverFlag(PlayerContext player, boolean using) {
        use.flag(player, using);
    }

    void ownStackChanged(PlayerContext player) {
        use.end(player, false);
    }

    void slotSet() {
        use.slotSet();
    }

    /** A held-item packet: true if the use of the last queued tick had ended before its move. */
    boolean switched(PlayerContext player) {
        if (player.hand().reportedSlot() == sureSlot || player.hand().usesOffhand()) {
            return false;
        }
        // A number key or the wheel stopped the use before the last tick's move; its C09 follows that flying packet.
        boolean before = use.switchedBeforeMove(player);
        use.end(player, false);
        return before;
    }

    /**
     * At a tick, once: {@link TickQueue#ITEM_SURE}, or 0. {@code oneTick}: no tick of the client may be missing between
     * the last one and this one.
     */
    int tick(PlayerContext player, int protocol, long acked, boolean oneTick) {
        boolean modern = Protocols.newerThan18(protocol);
        int flags = 0;
        if ((possible && !modern || modern && oneTick) && use.surely(player, acked)
                && player.window().openWindow() == -1) {
            flags = TickQueue.ITEM_SURE;
        }
        sureSlot = player.hand().reportedSlot();
        if (endSeq >= 0 && acked > endSeq) {
            endSeq = -1;
            ended = true;
        }
        if (ended && endSeq < 0) {
            possible = false;
            ended = false;
        }
        return flags;
    }

    /** At a tick, once: {@link TickQueue#WINDOW_SURE}, or 0. */
    int windowFlags(PlayerContext player) {
        int flags = 0;
        // Open at the end of the last tick and of this one, proven (C16 or a click) since it opened; or
        // proven in this tick and not closed: runTick opens and clicks screens before the move, with the keys released.
        boolean windowOpen = player.window().certainlyOpen();
        boolean windowProof = player.window().proofsThisTick() > 0;
        if (windowProof) {
            windowArmed = true;
        }
        if (windowOpen && (windowOpenLast && windowArmed || windowProof)) {
            flags |= TickQueue.WINDOW_SURE;
        }
        if (!windowOpen) {
            windowArmed = false;
        }
        windowOpenLast = windowOpen;
        return flags;
    }
}
