package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * BadPacketsS: the client's container counters, which number its window clicks. Window 0 (the player's own container)
 * lives as long as the player entity; another window gets a new container at every S2D. A reset (respawn, S2D) is
 * certain once a transaction written after it is answered; until then the old container may still be clicked.
 */
final class ClickCounters {

    /** {@link #clicked}: the number the counter gives. */
    static final String RIGHT = "";
    /** A counter not known yet (first click after a join or trace start, or in a window opened unseen). */
    private static final int UNKNOWN = Integer.MIN_VALUE;

    private final ClickCounter inventoryCounter = new ClickCounter();
    private final ClickCounter windowCounter = new ClickCounter();
    private int winId = -1;
    private int seenRespawns;
    private int seenRespawnsOnly;

    /** One client container's action counter, and the one it replaces until the client has read the reset. */
    private static final class ClickCounter {
        int last = UNKNOWN;
        int old = UNKNOWN;
        long resetSeq = Long.MIN_VALUE;
        /** The replaced container has the same window id, so a click until the reset is read may be on it. */
        boolean sameId;

        void forget() {
            last = UNKNOWN;
            old = UNKNOWN;
            resetSeq = Long.MIN_VALUE;
        }

        /** A new container from 0, written after own transaction {@code seq}. */
        void reset(long seq, boolean sameId) {
            this.sameId = sameId;
            old = resetSeq == Long.MIN_VALUE ? last : UNKNOWN;
            last = 0;
            resetSeq = seq;
        }
    }

    /** {@code S2D}: a window with a new container. */
    void opened(PlayerContext player, int windowId) {
        syncRespawns(player);
        boolean sameId = windowId == winId;
        if (!sameId) {
            windowCounter.forget();
            winId = windowId;
        }
        windowCounter.reset(player.latency().sentSequence(), sameId);
    }

    /**
     * A click with the action number the client's {@code Container.getNextTransactionID} gave it: null if the counter is
     * not known, {@link #RIGHT}, or what is wrong with the number.
     */
    String clicked(PlayerContext player, int windowId, int slot, int button, int mode) {
        int action = player.window().clickAction();
        if (action == PlayerContext.NO_ACTION || !Protocols.clickCarriesCounter(player.protocol())) {
            // 1.17+: the click carries a state id; ViaVersion writes 0 as its number.
            return null;
        }
        syncRespawns(player);
        if (player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            // GuiContainerCreative clicks window 0 with the counter of its own ContainerCreative.
            inventoryCounter.forget();
            windowCounter.forget();
            return null;
        }
        if (player.window().clickDropped()) {
            // A click dropped by CrasherB moved the counter of a window not known here: this click learns it again.
            inventoryCounter.forget();
            windowCounter.forget();
        }
        if (windowId != 0 && slot == -999 && button == 2 && mode == 5
                && Protocols.translatorClicksForTrades(player.protocol())) {
            // A drag end, or ViaVersion's trade resync with a random number in its shape: the next click learns the
            // window's counter again.
            windowCounter.forget();
            return null;
        }
        ClickCounter c;
        if (windowId == 0) {
            c = inventoryCounter;
        } else {
            if (windowId != winId) {
                // A window whose S2D was not seen (trace start), or the previous one before the client read the new
                // S2D: learn its counter.
                winId = windowId;
                windowCounter.forget();
            }
            c = windowCounter;
        }
        if (c.resetSeq != Long.MIN_VALUE && player.latency().ackedSequence() > c.resetSeq) {
            c.resetSeq = Long.MIN_VALUE;
            c.old = UNKNOWN;
        }
        if (c.last == UNKNOWN) {
            if (c.resetSeq == Long.MIN_VALUE) {
                c.last = action;
            } // else the click may be on the container that is on its way out
            return null;
        }
        int expected = (short) (c.last + 1);
        if (action == expected) {
            if (c.resetSeq != Long.MIN_VALUE && c.sameId && (c.old == UNKNOWN || action == (short) (c.old + 1))) {
                // The first click on the new container or the first on the old one.
                c.last = UNKNOWN;
                return null;
            }
            c.last = action;
            c.resetSeq = Long.MIN_VALUE;
            c.old = UNKNOWN;
            return RIGHT;
        }
        if (c.resetSeq != Long.MIN_VALUE) {
            // The client may not have read the reset yet: a click on the container it replaces.
            if (c.old == UNKNOWN) {
                c.old = action;
                return null;
            }
            if (action == (short) (c.old + 1)) {
                c.old = action;
                return RIGHT;
            }
        }
        String detail = "clicked window " + windowId + " with action number " + action
                + ", but the client's counter gives " + expected
                + (c.resetSeq != Long.MIN_VALUE ? " or " + (short) (c.old + 1) : "");
        c.last = action;
        c.resetSeq = Long.MIN_VALUE;
        c.old = UNKNOWN;
        return detail;
    }

    /** A respawn gives the client a new player entity with a new window-0 container; a join, an unknown one. */
    private void syncRespawns(PlayerContext player) {
        if (player.respawns() == seenRespawns) {
            return;
        }
        int respawnsOnly = player.respawnsOnly() - seenRespawnsOnly;
        int joins = player.respawns() - seenRespawns - respawnsOnly;
        seenRespawns = player.respawns();
        seenRespawnsOnly = player.respawnsOnly();
        winId = -1;
        windowCounter.forget();
        if (joins > 0 || respawnsOnly > 1) {
            inventoryCounter.forget();
            if (respawnsOnly > 0) {
                inventoryCounter.resetSeq = player.lastRespawnSeq();
            }
        } else {
            inventoryCounter.reset(player.lastRespawnSeq(), true);
        }
    }
}
