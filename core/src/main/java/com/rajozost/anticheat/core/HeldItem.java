package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.PlayerEvents.FlagCause;
import com.rajozost.anticheat.core.combat.AttackCharge;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.HandProof;
import com.rajozost.anticheat.core.self.KnockbackSlots;
import com.rajozost.anticheat.core.self.SlotItems;
import com.rajozost.anticheat.core.self.StaleUse;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * The hotbar slot and the stack a client holds, as its own packets and the server's leave them, and the item it uses
 * from it. The client applies a server packet later than it is written, so most answers are "may be".
 */
public final class HeldItem {

    /** Window slots of the hotbar in the player's own inventory window (window 0). */
    private static final int HOTBAR_FIRST_SLOT = 36;
    private static final int HOTBAR_LAST_SLOT = 44;
    /** {@code C0E} mode 2: swap the hovered slot with the hotbar slot {@code button} (number keys). */
    private static final int CLICK_MODE_SWAP = 2;
    /** {@code C0E} mode 3: copy the slot's stack to the cursor (middle click in creative). */
    private static final int CLICK_MODE_CLONE = 3;
    /** {@code C0E} mode 6: collect the cursor's item from every slot (double click). */
    private static final int CLICK_MODE_COLLECT = 6;
    /** Off hand slot of a 1.9+ client's own inventory window. */
    private static final int OFFHAND_SLOT = 45;

    private final PlayerContext player;
    private final LatencyTracker latency;
    private final ContextListeners listeners;
    private final AttackCharge charge;

    /** What the next C08 item use does ({@link PlayerContext#traceItemUse}), or {@code USE_UNKNOWN}. */
    private int nextUseKind = ConnectionEvents.USE_UNKNOWN;
    private final SlotItems slotItems = new SlotItems();
    /** The item last used is the off hand's ({@link PlayerContext#clientOffhand}). */
    private boolean offhandUse;
    /** The held item of the next and the current C08 item use ({@link PlayerContext#traceUsedItem}), -1 if not known. */
    private int nextUsedItem = -1;
    private int nextUsedData;
    private int usedItem = -1;
    private int usedData;
    /** The tick of the last item that was a spear, or -1. */
    private long spearTick = -1;
    /** Hotbar slot the client holds as of the last C09/S09 in wire order, or -1 before the first one. */
    private int heldSlot = -1;
    private long dropSeq = -1;
    /** The transactions written before the last packet that may have changed the stack in hand, and before the last S09. */
    private long handSeq = -1;
    private long serverSlotSeq = -1;
    /** Sequence written before the last S01 or S07: the client's new player starts in slot 0. */
    private long newPlayerSeq = -1;
    /** {@code FoodStats.needFood}: below it. */
    private static final int FULL_FOOD = 20;
    /** The last food level written (S06), -1 for none, and the transaction before the one that made a full client hungry. */
    private int foodSent = -1;
    private long hungrySeq = -1;
    /** The slot the client reported before the one an S09 gave it, and the tick of that report. */
    private int echoFrom = -1;
    /** The slot the client held before the S09s on their way to it. */
    private int slotBefore = -1;
    /** The slot of the last S09 until the client reports it (a C09 already on its way overwrites {@link #heldSlot}). */
    private int serverSlot = -1;
    /** The slot and the sequence of the S09 before that one, while neither has certainly arrived. */
    private int olderServerSlot = -1;
    private long olderServerSlotSeq = -1;
    private long echoTick = -2L;
    /**
     * The hotbar slots of the {@code S2F}s the client has not certainly processed, oldest first, each with the
     * transaction written before it. {@code slotChangeLost}: that of the newest one the ring had no room for.
     */
    private static final int SLOT_CHANGES = 32;
    private final int[] slotChanged = new int[SLOT_CHANGES];
    private final long[] slotChangeSeq = new long[SLOT_CHANGES];
    private int slotChangeHead;
    private int slotChangeCount;
    private long slotChangeLost = -1;
    /**
     * The slot of the client's last {@code C09}, raw, as {@code PlayerControllerMP.currentPlayerItem} holds it, or -1
     * while unknown (after a join, which traces also write mid-session).
     */
    private int lastSlotPacket = -1;
    /** Valid during {@link PlayerEvents.FlagCause#HELD_ITEM} callbacks: the {@code C09} repeated the previous one. */
    private boolean slotRepeated;
    /**
     * Valid during {@link PlayerEvents.FlagCause#HELD_ITEM} callbacks: the slot of that {@code C09}, raw (may be
     * outside 0-8).
     */
    private int slotPacket = -1;
    /** {@link PlayerContext#clientPackets} of the last C09, and of the last C09 a hidden attack directly followed. */
    private long slotPacketCount = -1;
    private long hiddenSyncedSlot = -1;
    /** Item uses the server goes on with behind an attack, and its own flag for them ({@link #serverUsesItem()}). */
    private final StaleUse staleUse = new StaleUse();
    private final KnockbackSlots knockback = new KnockbackSlots();
    private final HandProof proof = new HandProof();

    HeldItem(PlayerContext player, LatencyTracker latency, ContextListeners listeners, AttackCharge charge) {
        this.player = player;
        this.latency = latency;
        this.listeners = listeners;
        this.charge = charge;
    }

    // ---- packets -----------------------------------------------------------------------------------------------

    /** {@code C09}. */
    void clientSlot(long nanos, int slot) {
        // The same slot again keeps the stack in hand, and with it the server's item use.
        // An S09 that names it too changes nothing about that while the client cannot have it yet: the report is its own.
        boolean changed = heldSlot < 0 || slot != heldSlot || latency.ackedSequence() < serverSlotSeq
                && slot != (lastSlotPacket >= 0 ? lastSlotPacket : slotBefore);
        boolean back = reported(slot, changed);
        // syncCurrentPlayItem sends C09 only when the slot differs from the last one it sent.
        slotRepeated = lastSlotPacket >= 0 && slot == lastSlotPacket;
        slotPacket = slot;
        lastSlotPacket = slot;
        slotPacketCount = player.clientPackets();
        if (slot >= 0 && slot <= 8) {
            heldSlot = slot;
            slotBefore = slot;
        }
        int item = nextUsedItem;
        nextUsedItem = -1;
        // Switching items stops an item use on the server.
        listeners.onFlagPacket(nanos, FlagCause.HELD_ITEM, -1);
        if (changed && !offhandUse) {
            useEnded(false);
            if (back) {
                listeners.onItemUseMayGoOn();
            }
        }
        if (changed && item == ConnectionEvents.ITEM_TOTEM) {
            listeners.onTotemHeld(nanos);
        }
    }

    /**
     * Notes whether a {@code C09} echoes an {@code S09}; true if it takes the client back to the slot such an echo took
     * it from: an {@code S09} took the client to another slot and a key took it back before the tick looked at the
     * stack in use. It reports both, a tick apart, and the use goes on.
     */
    private boolean reported(int slot, boolean changed) {
        long tick = player.self().tick() - player.packetAnswers();
        // Before its first report the slot it was in is not known: any may be the one it went back to.
        boolean back = (slot == echoFrom || echoFrom < 0) && tick - echoTick == 1L;
        long acked = latency.ackedSequence();
        // A report sent before the S09 can have reached the client is its own, not the echo.
        if (slot != lastSlotPacket && ((!changed || slot == serverSlot) && acked >= serverSlotSeq
                || slot == olderServerSlot && acked >= olderServerSlotSeq)) {
            echoFrom = lastSlotPacket;
            echoTick = tick;
        }
        if (acked > serverSlotSeq) {
            serverSlot = -1;
            olderServerSlot = -1;
        }
        return back;
    }

    /** A {@code C09} for {@code slot} may only answer an {@code S09}; asked before {@link #clientSlot}. */
    boolean mayAnswer(int slot) {
        return slot == serverSlot || slot == olderServerSlot || serverMayHaveChangedSlotAfter(latency.ackedSequence());
    }

    /** {@code S09}. */
    void serverSlot(int slot) {
        if (slot < 0 || slot > 8) {
            return;
        }
        if (latency.ackedSequence() > serverSlotSeq) {
            slotBefore = heldSlot;
            olderServerSlot = -1;
        } else {
            olderServerSlot = serverSlot;
            olderServerSlotSeq = serverSlotSeq;
        }
        serverSlotSeq = latency.sentSequence();
        serverSlot = slot;
        proof.changed();
        if (slot != heldSlot) {
            heldSlot = slot;
            useEnded(true);
            if (slot == slotBefore) {
                // Away and back while neither had arrived: a client that gets both before one tick never sees another
                // stack in its hand, and the use goes on.
                listeners.onItemUseMayGoOn();
            }
        }
        listeners.onServerSlot();
    }

    /** {@code S2F}. */
    void serverSetSlot(int windowId, int slot) {
        knockback.setSlot(windowId, slot, latency.sentSequence());
        proof.setSlot(windowId, slot, latency.sentSequence(), latency.ackedSequence());
        if (player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            // It makes its stacks itself.
            proof.forget();
        }
        if (windowId == -1) {
            // The stack on the cursor.
            return;
        }
        if (windowId == 0 && slot >= HOTBAR_FIRST_SLOT && slot <= HOTBAR_LAST_SLOT) {
            slotChange(slot - HOTBAR_FIRST_SLOT);
        }
        if (windowId == 0 && player.modernSelf() != null && slotItems.again(slot)
                && Protocols.followedOnModern(player.protocol())) {
            return;
        }
        if (offhandUse && slot == OFFHAND_SLOT || windowId == 0 && heldSlot >= 0
                && slot == HOTBAR_FIRST_SLOT + heldSlot) {
            proof.ended(heldSlot);
            useEnded(true);
        } else if (windowId != 0 || heldSlot < 0 && slot >= HOTBAR_FIRST_SLOT && slot <= HOTBAR_LAST_SLOT) {
            // Another window holds the hotbar at other indices: any change may replace the stack in hand.
            handSeq = latency.sentSequence();
            listeners.onItemUseMayEnd();
        }
    }

    /** {@code S30}. */
    void serverWindowItems(int windowId) {
        knockback.windowItems(windowId, latency.sentSequence());
        proof.windowItems(windowId, latency.sentSequence(), latency.ackedSequence());
        slotItems.forget();
        useEnded(true);
    }

    /** The item of {@code slot}'s stack in the next slot packet. */
    void slotItem(int windowId, int slot, int item) {
        proof.item(windowId, slot, item);
        slotItems.item(windowId, item);
    }

    /** The next slot packet's stack for {@code slot} has Knockback. */
    void knockbackItem(int slot) {
        knockback.item(slot);
    }

    /** {@code C0E}: the client moves its stacks itself. */
    void windowClicked() {
        slotItems.forget();
        knockback.forget();
        proof.forget();
    }

    private void slotChange(int slot) {
        long acked = latency.ackedSequence();
        while (slotChangeCount > 0 && acked > slotChangeSeq[slotChangeHead]) {
            slotChangeHead = (slotChangeHead + 1) % SLOT_CHANGES;
            slotChangeCount--;
        }
        if (slotChangeCount == SLOT_CHANGES) {
            slotChangeLost = slotChangeSeq[slotChangeHead];
            slotChangeHead = (slotChangeHead + 1) % SLOT_CHANGES;
            slotChangeCount--;
        }
        int i = (slotChangeHead + slotChangeCount++) % SLOT_CHANGES;
        slotChanged[i] = slot;
        slotChangeSeq[i] = latency.sentSequence();
    }

    /** The click may move the stack in the held hotbar slot (any hotbar slot while the held slot is unknown). */
    boolean movesHand(int windowId, int slot, int button, int mode) {
        if (windowId != 0 || mode == CLICK_MODE_CLONE || !Protocols.newerThan18(player.protocol())) {
            return false;
        }
        if (heldSlot < 0) {
            return mode == CLICK_MODE_SWAP || slot >= HOTBAR_FIRST_SLOT && slot <= HOTBAR_LAST_SLOT;
        }
        return slot == HOTBAR_FIRST_SLOT + heldSlot || mode == CLICK_MODE_SWAP && button == heldSlot;
    }

    /**
     * A 1.9+ client's other clicks that may take away the stack it uses: collecting its item into the cursor (food),
     * and the off hand's shield (its slot, which ViaVersion sends as a throw outside the window, and its swap key). In
     * a window the server opened any click may; a click in one it never opened moves nothing.
     */
    boolean takesUsedStack(int windowId, int slot, int button, int mode, int serverWindow) {
        if (mode == CLICK_MODE_CLONE) {
            return false;
        }
        return windowId == 0 ? mode == CLICK_MODE_COLLECT || slot < 0 || slot >= OFFHAND_SLOT
                || mode == CLICK_MODE_SWAP && (button < 0 || button > 8) : windowId == serverWindow;
    }

    /** A drop of the stack in hand or a part of it ({@code C07}). */
    void dropped() {
        dropSeq = latency.sentSequence();
        slotItems.forget();
        knockback.forget(lastSlotPacket);
        ownStackChange();
    }

    /** 1.9+: the client changed its stacks itself. */
    void ownStackChange() {
        if (Protocols.newerThan18(player.protocol())) {
            listeners.onOwnStackChange();
        }
    }

    /** {@code S06}. */
    void serverFood(int food) {
        if (foodSent >= FULL_FOOD && food < FULL_FOOD) {
            hungrySeq = latency.sentSequence();
        }
        foodSent = food;
    }

    /** {@code S01} or {@code S07}: the client's new player starts in slot 0. */
    void newPlayerWritten() {
        newPlayerSeq = latency.sentSequence();
        knockback.forget();
        proof.forget();
    }

    /**
     * A new PlayerControllerMP (currentPlayerItem 0) at a join, but traces and late registrations see a join written
     * mid-session: the controller's slot is unknown until the next C09.
     */
    void newController() {
        lastSlotPacket = -1;
    }

    /** An attack on an entity only the client has: the {@code C09} right before it was its slot sync. */
    void hiddenAttack() {
        if (player.clientPackets() == slotPacketCount + 1) {
            // attackEntity's syncCurrentPlayItem sent that C09.
            hiddenSyncedSlot = slotPacketCount;
        }
    }

    // ---- item use ----------------------------------------------------------------------------------------------

    /** {@code C08} on a block. */
    void placed() {
        usedItem = nextUsedItem;
        nextUsedItem = -1;
    }

    /** The item the {@code C08} that follows (face 255) names. */
    void clientStack(int item) {
        if (!Protocols.newerThan18(player.protocol()) && AttackCharge.keptOnUse(item)
                && !serverMayHaveChangedSlotAfter(latency.ackedSequence())) {
            proof.used(heldSlot, item);
        }
    }

    /** {@code C08} with face 255. */
    void used(long nanos) {
        int kind = nextUseKind;
        nextUseKind = ConnectionEvents.USE_UNKNOWN;
        offhandUse = false;
        usedItem = nextUsedItem;
        usedData = nextUsedData;
        nextUsedItem = -1;
        staleUse.onUse();
        listeners.onFlagPacket(nanos, FlagCause.USE_ITEM, -1);
        listeners.onItemUse(kind, nanos);
    }

    /** The off hand's use of {@code item}. */
    void usedOffhand(int item, int kind) {
        usedItem = item;
        usedData = 0;
        offhandUse = true;
        listeners.onItemUse(kind);
    }

    /** {@code C07 RELEASE_USE_ITEM}. */
    void released(long nanos) {
        staleUse.onRelease();
        listeners.onFlagPacket(nanos, FlagCause.RELEASE_ITEM, -1);
        useEnded(false);
    }

    void useEnded(boolean fromServer) {
        if (fromServer) {
            handSeq = latency.sentSequence();
        }
        listeners.onItemUseEnd(fromServer);
    }

    void nextUse(int kind) {
        nextUseKind = kind;
    }

    int nextUseKind() {
        return nextUseKind;
    }

    void nextItem(int itemId, int data) {
        nextUsedItem = itemId;
        nextUsedData = data;
        if (itemId == ConnectionEvents.ITEM_SPEAR && Protocols.picksWithItemRange(player.protocol())) {
            spearTick = player.self().tick();
        }
    }

    /** Modern servers: the last tick ({@code SelfState.tick}) in which it used a spear or took one out of the hand, or -1. */
    public long spearTick() {
        return spearTick;
    }

    /** The item last used is in the off hand: it stays there when the client takes another slot. */
    public boolean usesOffhand() {
        return offhandUse;
    }

    /**
     * During {@link PlayerEvents.ItemUseListener#onItemUse}: the 1.8 item id of the used item
     * ({@link PlayerContext#traceUsedItem}), -1 if not known (traces before 2026-12-19). On a modern server also during
     * {@link PlayerEvents.PlaceListener#onBlockPlace}.
     */
    public int usedItemId() {
        return usedItem;
    }

    /** During {@link PlayerEvents.ItemUseListener#onItemUse}: the used item's damage value (potion type). */
    public int usedItemData() {
        return usedData;
    }

    /** The server's own view (own {@code S1C}, bit 16): this player is eating, drinking, blocking or drawing a bow. */
    public boolean serverUsesItem() {
        return staleUse.serverUses();
    }

    /** The use the server goes on with although the client attacked in it; {@link StaleUse#take()} from any thread. */
    public StaleUse staleUse() {
        return staleUse;
    }

    // ---- slot and stack ----------------------------------------------------------------------------------------

    /** The hotbar slot (0-8) the client holds in wire order, or -1 before the first slot change was seen. */
    public int heldSlot() {
        return heldSlot;
    }

    /**
     * The slot of the client's last {@code C09}, or -1. The client also reports the slot an {@code S09} gave it, in the
     * next tick ({@code syncCurrentPlayItem}), and a switch of its own just before that is never reported.
     */
    public int reportedSlot() {
        return lastSlotPacket;
    }

    /**
     * Valid during {@link PlayerEvents.FlagCause#HELD_ITEM} callbacks: the {@code C09} names the slot the client's last
     * {@code C09} named. {@code PlayerControllerMP.syncCurrentPlayItem} sends one only when the slot changed (a server
     * {@code S09} changes the client's slot, not the controller's, so its echo is a change too).
     */
    public boolean slotRepeated() {
        return slotRepeated;
    }

    /** Valid during {@link PlayerEvents.FlagCause#HELD_ITEM} callbacks: the raw slot of that {@code C09}. */
    public int slotPacket() {
        return slotPacket;
    }

    /**
     * {@link PlayerContext#clientPackets()} of the last {@code C09} that a hidden attack
     * ({@link PlayerContext#clientHiddenAttack}) directly followed, i.e. that attack's slot sync; -1 for none.
     */
    public long slotSyncedByHiddenAttack() {
        return hiddenSyncedSlot;
    }

    /**
     * True if the client may have changed its slot for the server after it answered transaction {@code acked}: it had
     * not proven by then that it processed the last {@code S09}, respawn or join.
     */
    public boolean serverMayHaveChangedSlotAfter(long acked) {
        return acked <= serverSlotSeq || acked <= newPlayerSeq;
    }

    /**
     * The transaction after which the client's stack in hand may be replaced by a slot packet on its way, also one
     * written while the server took another slot for the one in hand; {@link Long#MAX_VALUE} with none on its way.
     */
    public long handChangeSeq() {
        if (proof.proven(heldSlot)) {
            return Long.MAX_VALUE;
        }
        long acked = latency.ackedSequence();
        if (acked <= slotChangeLost) {
            return acked;
        }
        for (int k = 0; k < slotChangeCount; k++) {
            int i = (slotChangeHead + k) % SLOT_CHANGES;
            if (slotChanged[i] == heldSlot && acked <= slotChangeSeq[i]) {
                return slotChangeSeq[i];
            }
        }
        return Long.MAX_VALUE;
    }

    /**
     * The client's last use named an item only the server's last change of its hand gave it ({@link HandProof}): it has
     * every one written so far, whatever it answered.
     */
    public boolean handProven() {
        return proof.proven(heldSlot);
    }

    /**
     * True if the client may hold another stack than the one the server has in the player's hand: a packet that changes
     * it is on its way, or the client dropped from it (Q). {@code EntityPlayerSP.dropOneItem} only sends the
     * {@code C07}, and the client keeps the stack until the server's {@code S2F}, written after the next transaction at
     * the latest.
     */
    public boolean handMayDiffer() {
        long acked = latency.ackedSequence();
        return acked <= handSeq && !proof.proven(heldSlot) || dropSeq >= 0 && acked < dropSeq + 2
                || handChangeSeq() != Long.MAX_VALUE;
    }

    /**
     * True if the client may hold another item than the one the server has in the player's hand: an {@code S09}, or a
     * slot packet with another item, is on its way.
     */
    public boolean handItemMayDiffer() {
        long acked = latency.ackedSequence();
        return !proof.proven(heldSlot) && (acked <= serverSlotSeq
                || acked <= (heldSlot < 0 ? handSeq : charge.otherItemSeq(heldSlot)));
    }

    /**
     * Valid as an attack arrives: the client surely made it with a Knockback item. {@code PlayerControllerMP.attackEntity}
     * reports a changed slot before the attack ({@code syncCurrentPlayItem}), so the last {@code C09} is its slot, or
     * before the first one the slot the server gave it.
     */
    public boolean surelyKnockback() {
        long acked = latency.ackedSequence();
        int slot = lastSlotPacket >= 0 ? lastSlotPacket : serverMayHaveChangedSlotAfter(acked) ? -1 : heldSlot;
        return knockback.surely(slot, acked);
    }

    /** True if the client may not be hungry ({@code FoodStats.needFood}): it has not processed an S06 that says so. */
    public boolean mayBeFull() {
        return foodSent >= FULL_FOOD || latency.ackedSequence() <= hungrySeq;
    }
}
