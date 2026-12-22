package com.rajozost.anticheat.core;

/**
 * The container window one {@link PlayerContext}'s client has open, whether that is proven on the client, and the
 * window facts of the current tick. Single writer: the connection's network thread.
 */
final class WindowState {

    /** Window the client has open (0 = its own inventory), or -1. */
    private int openWindow = -1;
    /** The last window the server opened, until the client closed it ({@code C0D}), or -1. */
    private int serverWindow = -1;
    /** The open window is proven open on the client: it sent C16 for it or clicked in it. */
    private boolean proven;
    private int clicksThisTick;
    /** Clicks this tick that may have moved the stack in hand ({@link #click}'s {@code hand}). */
    private int handClicksThisTick;
    /** The 1.8 item id the current {@code C0E} carries (-1 empty), {@link PlayerContext#NO_ITEM} when none was sent. */
    private int clickedItem = PlayerContext.NO_ITEM;
    private int clickAction = PlayerContext.NO_ACTION;
    /** A {@code C0E} before the current one was dropped (CrasherB) after its action record: the client counted it. */
    private boolean clickDropped;
    /**
     * Acked sequence when the open window was last proven (C16 or a click), and the sequence written before the last
     * server close ({@code S2E}) or respawn. A proof sent before the client processed that close (a click already in
     * flight) does not show a window that is still open; one with {@code acked > close} does.
     */
    private long proofAcked = Long.MIN_VALUE;
    private long serverCloseSeq = Long.MIN_VALUE;
    /** World actions that arrived this tick while the window was certainly open. */
    private int worldActionsThisTick;
    private int worldAction;
    /** Window proofs (C16, clicks) that arrived this tick. */
    private int proofsThisTick;

    /**
     * A {@code C0E} for {@code windowId}: proves that window open. {@code hand}: the click may have moved the stack in
     * hand (see {@link PlayerContext#handClicksThisTick()}).
     */
    void click(int windowId, long acked, boolean hand) {
        if (hand) {
            handClicksThisTick++;
        }
        if (windowId != openWindow) {
            // A click proves the window is open on the client, also when the server never opened it (own inventory
            // without C16) or the S2D was not seen.
            openWindow = windowId;
        }
        proven = true;
        proofAcked = acked;
        proofsThisTick++;
        clicksThisTick++;
    }

    /** After the click's listeners ran: the next click carries its own item and action records. */
    void clickDispatched() {
        clickedItem = PlayerContext.NO_ITEM;
        clickAction = PlayerContext.NO_ACTION;
        clickDropped = false;
    }

    void clickedItem(int itemId) {
        clickedItem = itemId;
    }

    void clickAction(int actionNumber) {
        if (clickAction != PlayerContext.NO_ACTION) {
            clickDropped = true;
        }
        clickAction = (short) actionNumber;
    }

    /** {@code C16} open inventory: the client opens window 0. */
    void openInventory(long acked) {
        openWindow = 0;
        proven = true;
        proofAcked = acked;
        proofsThisTick++;
    }

    /** {@code C0D}. */
    void clientClose() {
        openWindow = -1;
        serverWindow = -1;
        proven = false;
    }

    /** {@code S2D}: open on the client only once it processed the packet, proven by the first click. */
    void serverOpen(int windowId) {
        openWindow = windowId;
        serverWindow = windowId;
        proven = false;
    }

    /** {@code S2E} or a respawn, written after transaction {@code seq}. */
    void serverClose(long seq) {
        openWindow = -1;
        proven = false;
        serverCloseSeq = seq;
    }

    /** The window is proven open on the client by a proof sent after it processed the last server close. */
    boolean certainlyOpen() {
        return openWindow >= 0 && proven && proofAcked > serverCloseSeq;
    }

    /** A world action ({@code PlayerContext.WORLD_*}) arrived. */
    void worldAction(int kind) {
        if (certainlyOpen()) {
            worldActionsThisTick++;
            worldAction = kind;
        }
    }

    /** After the tick listeners ran. */
    void endTick() {
        clicksThisTick = 0;
        handClicksThisTick = 0;
        worldActionsThisTick = 0;
        proofsThisTick = 0;
    }

    int openWindow() {
        return openWindow;
    }

    int serverWindow() {
        return serverWindow;
    }

    boolean proven() {
        return openWindow >= 0 && proven;
    }

    int clicksThisTick() {
        return clicksThisTick;
    }

    int handClicksThisTick() {
        return handClicksThisTick;
    }

    int clickedItem() {
        return clickedItem;
    }

    int clickAction() {
        return clickAction;
    }

    boolean clickDropped() {
        return clickDropped;
    }

    int worldActionsThisTick() {
        return worldActionsThisTick;
    }

    int worldAction() {
        return worldAction;
    }

    int proofsThisTick() {
        return proofsThisTick;
    }
}
