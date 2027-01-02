package com.rajozost.anticheat.core;

/**
 * The container window one {@link PlayerContext}'s client has open, whether that is proven on the client, and the
 * window facts of the current tick. Single writer: the connection's network thread.
 */
public final class WindowState {

    /** Window the client has open (0 = its own inventory), or -1. */
    private int openWindow = -1;
    /** The last window the server opened, until the client closed it ({@code C0D}), or -1. */
    private int serverWindow = -1;
    /** The open window is proven open on the client: it sent C16 for it or clicked in it. */
    private boolean proven;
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
    private long lastOpenSeq = -1L;
    /** The window the last {@code C0D} named. */
    private int closing = -1;
    /** Slots of the chest the {@code S2D} being dispatched opens, 0 for another window. */
    private int chestSlots;
    /** The plugins' windows are told from the server's own; the kind told for the next window; the last one is a menu. */
    private boolean kindsKnown;
    private boolean nextIsServers;
    private boolean menu;
    /** Ticks that ended since the client proved the window, all with it open. */
    private int ticksOpen;
    /** World actions that arrived this tick while the window was certainly open. */
    private int worldActionsThisTick;
    private int worldAction;
    /** The two above before the last arm swing. */
    private int actionsBeforeSwing;
    private int actionBeforeSwing;
    /** Window proofs (C16, clicks) that arrived this tick. */
    private int proofsThisTick;
    /** Window proofs so far, and through which of them the client closed the screen again without a packet. */
    private long proofs;
    private volatile long closedProof;

    /**
     * A {@code C0E} for {@code windowId}: proves that window open. {@code hand}: the click may have moved the stack in
     * hand (see {@link #handClicksThisTick()}).
     */
    void click(int windowId, long acked, boolean hand) {
        if (hand) {
            handClicksThisTick++;
        }
        if (windowId != openWindow) {
            // A click proves the window is open on the client, also when the server never opened it (own inventory
            // without C16) or the S2D was not seen.
            openWindow = windowId;
            ticksOpen = 0;
        }
        proven = true;
        proved(acked);
    }

    private void proved(long acked) {
        proofAcked = acked;
        proofsThisTick++;
        proofs++;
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
        proved(acked);
    }

    /** {@code C0D}. */
    void clientClose(int windowId) {
        closing = windowId;
        openWindow = -1;
        serverWindow = -1;
        closed();
    }

    private void closed() {
        proven = false;
        ticksOpen = 0;
    }

    void chestSlots(int slots) {
        chestSlots = slots;
    }

    void kind(boolean pluginMenu) {
        kindsKnown = true;
        nextIsServers = !pluginMenu;
    }

    /**
     * {@code S2D}, written after transaction {@code seq}: open on the client only once it processed the packet, proven by
     * the first click.
     */
    void serverOpen(int windowId, long seq) {
        lastOpenSeq = seq;
        menu = kindsKnown && !nextIsServers;
        nextIsServers = false;
        openWindow = windowId;
        serverWindow = windowId;
        closed();
    }

    /** The own transaction before the last {@code S2D}, -1 without any. The first screen of its kind takes a client long. */
    long lastOpenSeq() {
        return lastOpenSeq;
    }

    /** {@code S2E} or a respawn, written after transaction {@code seq}. */
    void serverClose(long seq) {
        openWindow = -1;
        closed();
        serverCloseSeq = seq;
    }

    /**
     * The window is proven open on the client by a proof sent after it processed the last server close, and no portal is
     * known to have closed it since.
     */
    public boolean certainlyOpen() {
        return openWindow >= 0 && proven && proofAcked > serverCloseSeq && proofs > closedProof;
    }

    /** Window proofs (C16, clicks) so far. */
    public long proofs() {
        return proofs;
    }

    /** The client closed the screen it last proved without a packet ({@link #closedByPortal}). */
    public boolean closedSilently() {
        return openWindow >= 0 && proven && proofs <= closedProof;
    }

    /**
     * Main thread: the client stood in a nether portal behind the screen it proved with {@code proof} ({@link
     * #proofs()}), which closes it without a packet ({@code EntityPlayerSP.onLivingUpdate}).
     */
    public void closedByPortal(long proof) {
        closedProof = proof;
    }

    /** A world action ({@code PlayerEvents.WORLD_*}) arrived. */
    void worldAction(int kind) {
        if (certainlyOpen()) {
            worldActionsThisTick++;
            worldAction = kind;
        }
    }

    void beforeSwing() {
        actionsBeforeSwing = worldActionsThisTick;
        actionBeforeSwing = worldAction;
    }

    /** The last swings were those of items thrown out of the window. */
    void dropSwings() {
        worldActionsThisTick = actionsBeforeSwing;
        worldAction = actionBeforeSwing;
    }

    /**
     * A 1.21.2+ client told of a hotbar slot no packet of the server's gave it. The game does so at the start of the tick
     * after the key or the wheel, which may be the first one behind a screen ({@code MultiPlayerGameMode.tick}).
     */
    void slotAction() {
        if (ticksOpen > 0) {
            worldAction(PlayerEvents.WORLD_SLOT);
        }
    }

    /** After the tick listeners ran. */
    void endTick() {
        ticksOpen = certainlyOpen() ? ticksOpen + 1 : 0;
        handClicksThisTick = 0;
        worldActionsThisTick = 0;
        proofsThisTick = 0;
    }

    /** Window the client claims to have open (0 = its own inventory), or -1 when none is. */
    public int openWindow() {
        return openWindow;
    }

    /** The window the {@code C0D} being dispatched names; only valid inside {@link PlayerEvents.WindowListener#onWindowClose}. */
    public int closing() {
        return closing;
    }

    int serverWindow() {
        return serverWindow;
    }

    /**
     * Window clicks this tick that may have moved a sword or bow in hand, which ends its use on the client without a
     * packet (AutoBlockC/J, AutoBlockA, BadPacketsG). Always 0 up to 1.8.9: the inventory key lets every key go
     * ({@code setIngameNotInFocus}) and {@code runTick}, which reads the use key behind that screen too
     * ({@code GuiInventory.allowUserInput}), releases the item in that same tick, so a click in window 0 comes after a
     * {@code C07} release; until 2026-12-22 one click without effect (mode 3 in survival) hid a whole block. From 1.9:
     * only clicks in the own inventory (window 0) on the hotbar slot in hand, or a number-key swap ({@code mode} 2)
     * with that slot, can: a sword or bow is a stack of one, so no shift click, drag or double click elsewhere can
     * merge into it or collect it, and any other window was opened with an {@code S30} that already ended the use on
     * the client before it could click there. A middle click ({@code mode} 3) copies the stack in creative and does
     * nothing else. A click on any other slot or in a window the server never opened (which it ignores) moved nothing;
     * until 2026-12-20 (review) every click counted, so one ignored click per block made the use invisible to these
     * checks.
     */
    public int handClicksThisTick() {
        return handClicksThisTick;
    }

    /**
     * The 1.8 item id the {@code C0E} being dispatched carries (-1 for an empty slot), or
     * {@link PlayerContext#NO_ITEM}; only valid inside {@link PlayerEvents.WindowListener#onWindowClick}.
     */
    public int clickedItem() {
        return clickedItem;
    }

    /**
     * Slots of the chest (9 in a row) the {@code S2D} being dispatched opens, or 0 for any other window; only valid
     * inside {@link PlayerEvents.WindowListener#onServerOpenWindow}.
     */
    public int chestSlots() {
        return chestSlots;
    }

    /** The window the server opened last is a plugin's menu, not a block's or an entity's; false when nothing tells. */
    public boolean menu() {
        return menu;
    }

    /**
     * The action number of the {@code C0E} being dispatched, or {@link PlayerContext#NO_ACTION}; only valid inside
     * {@link PlayerEvents.WindowListener#onWindowClick}.
     */
    public int clickAction() {
        return clickAction;
    }

    /**
     * A {@code C0E} before the one being dispatched was dropped after its action record (CrasherB), so the client's
     * counter of some window moved without a dispatched click; only valid inside
     * {@link PlayerEvents.WindowListener#onWindowClick}.
     */
    public boolean clickDropped() {
        return clickDropped;
    }

    /**
     * World actions (attack, arm swing, dig start, block or item click, from 1.21.2 also a drop or another hotbar slot)
     * that arrived this tick while a window was certainly open on the client. {@code displayGuiScreen} releases every key binding and mouse input goes to the
     * screen, so a 1.8.9 client sends none of them until it closed the window (C0D) or the server closed it.
     */
    public int worldActionsThisTick() {
        return worldActionsThisTick;
    }

    /**
     * The last of {@link #worldActionsThisTick()}: one of {@code PlayerEvents.WORLD_*}.
     */
    public int worldAction() {
        return worldAction;
    }

    /** C16 and window clicks that arrived this tick. */
    public int proofsThisTick() {
        return proofsThisTick;
    }
}
