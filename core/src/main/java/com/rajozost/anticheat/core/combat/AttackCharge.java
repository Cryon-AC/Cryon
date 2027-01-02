package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.ConnectionEvents;

/**
 * Whether a 1.9+ client's attack charge ({@code Player.getAttackStrengthScale(0.5F)}) was surely above 0.9 at an
 * attack, as far as its packets prove it. From 1.9 on, the sprint knockback (and with it the 0.6 slowdown and the end
 * of the sprint) needs it. 1.8 and 1.7 clients have no charge.
 *
 * <h2>The client (decompiled 1.21.11 and 26.1; 1.9-1.20.6 by the same rules)</h2>
 * charge = clamp((ticker + 0.5) / delay, 0, 1) with delay = 20 / attack speed ticks. {@code Player.tick} adds 1 to
 * the ticker after the move. The ticker goes to 0 on every attack ({@code MultiPlayerGameMode.attack}), on a click on
 * nothing ({@code Minecraft.startAttack} MISS, which also blocks clicks for 10 ticks outside creative until the
 * button is released), on an aborted dig ({@code stopDestroyBlock}, which sends {@code ABORT}), and at the end of
 * {@code Player.tick} after the 1 is added, when the main-hand stack is another item than in the previous tick
 * ({@code ItemStack.isSameItem}: durability does not count). A tick runs its clicks before its player tick. From
 * 26.3 a teleport while digging also aborts it, from the packet handler ({@code handleMovePlayer}), so before the
 * clicks of its tick.
 *
 * <h2>The attack speed</h2>
 * The client applies only the attribute modifiers the server sends (equipment changes are server-side), and a 1.8
 * server sends no attack speed. So it is 4 (delay 5) unless ViaVersion writes one into the player's own {@code S20}:
 * 20 from ViaVersion 5.1 on, 15.9 before with {@code minimize-cooldown: true}. With either, an attack is surely above
 * 0.9 at ticker 1 or more: only a reset earlier in its own tick, or a stack change at the end of the previous tick,
 * keeps it below. With 4 (no such {@code S20} processed since the player entity was made, ViaVersion adds none, or it
 * runs on a proxy whose settings this server does not know), the ticker must be at 5: no reset in the 4 ticks before.
 * A modern server sends it with the item in the hand ({@link #attackSpeed}): 1.6 with a sword, so 11 ticks.
 *
 * <h2>What is seen</h2>
 * Attacks, swings (a miss is a swing without an attack), aborts, slot switches, window clicks, drops and item uses
 * are the client's own packets, in the tick they happened in or, for a slot switch in a tick without an action, at
 * the start of the next ({@code ensureHasSentCarriedItem}). A block placed or an item thrown leaves less in the hand
 * at once (the client predicts it). Eating and drinking complete when the client processes the server's
 * {@code S19} status 9, which no own packet shows: a use stays open until a release, a switch or the next attack (no
 * vanilla attack while using). What the server does to the hand (sets the slot, replaces the stack, respawns the
 * player) takes effect when the client processes it: after its answer to the transaction written before it and before
 * its answer to the next. The item in each hotbar slot is the 1.8 stack the server last sent for it
 * ({@link ConnectionEvents#serverSlotItem}); window clicks make them unknown, as the client moves stacks itself. A
 * tick is the span up to a flying packet that ends one: a client that skips idle ticks only makes each span longer,
 * so the windows below hold more ticks, never fewer.
 *
 * <h2>What a span of one tick proves</h2>
 * The clicks of a tick run in one order: hotbar keys, drops, attacks, uses, the held button ({@code handleKeybinds}).
 * The crosshair target is the same for every click and a miss blocks the next ones, so in one tick nothing but a drop
 * swings before an attack, no item is used before it, and no dig is aborted before it (but by a teleport from 26.3).
 * Such a packet before an attack is a cheat's (a fake miss to make the charge unknown) and resets nothing, and a stack
 * that changes in the attack's tick resets the ticker only at its end. If the span may hold more ticks, the same
 * packets may be an earlier tick's. Only the flying packet that ends the span tells ({@code PlayerContext.tickGap}), so
 * the verdict at the attack may be {@link #FULL_IF_ONE_TICK} or {@link #LOW_IF_ONE_TICK}, settled there.
 *
 * Network thread, O(1) per packet, no allocation.
 */
public final class AttackCharge {

    /** The charge was surely above 0.9. */
    public static final byte FULL = 0;
    /** The charge was surely 0.9 or less (an attack earlier in the same tick reset it). */
    public static final byte LOW = 1;
    /** Not known from the packets. */
    public static final byte UNKNOWN = 2;
    /** {@link #FULL} if the attack's span was one tick, else {@link #UNKNOWN} ({@link #settle}). */
    public static final byte FULL_IF_ONE_TICK = 3;
    /** {@link #LOW} if the attack's span was one tick, else {@link #UNKNOWN} ({@link #settle}). */
    public static final byte LOW_IF_ONE_TICK = 4;

    /** A hotbar slot whose item is not known. */
    static final int ITEM_UNKNOWN = Integer.MIN_VALUE;
    /** With attack speed 4, the ticker must be 5 (4.5 / 5 is 0.9, not above). */
    public static final int DEFAULT_SPEED_TICKS = 5;
    /** The charge an attack needs for the sprint knockback, of {@code 20 / attack speed} ticks. */
    private static final double CHARGED_TICKS = 0.9D * 20.0D;
    /** Rounding of the client's floats: the ticker that just reaches 0.9 is not above it. */
    private static final double ROUNDING = 1.0E-4D;
    private static final double SLOWEST = 1.0E-3D;
    /** Server hand changes kept as sequence intervals; more merge the oldest two (a superset). */
    static final int MAX_CHANGES = 16;
    private static final int HOTBAR = 9;
    private static final int HOTBAR_FIRST_SLOT = 36;
    /**
     * 1.8 item ids that stay in the hand when used, as a bit set: tools, swords, bow, rod, shears, flint and steel, and
     * the stick, bone and blaze rod no use changes.
     */
    private static final long[] KEPT_ON_USE = new long[8];

    static {
        for (int id : new int[]{256, 257, 258, 259, 261, 267, 268, 269, 270, 271, 272, 273, 274, 275, 276, 277, 278, 279,
            280, 283, 284, 285, 286, 290, 291, 292, 293, 294, 346, 352, 359, 369}) {
            KEPT_ON_USE[id >> 6] |= 1L << (id & 63);
        }
    }

    private float viaSpeed;
    /** The lowest ticker that is surely above 0.9 with the client's attack speed. */
    private int chargedAt = DEFAULT_SPEED_TICKS;
    /** Sequence written before the first own {@code S20} since the player entity was made; -1 for none. */
    private long speedSeq = -1L;

    private final int[] hotbar = new int[HOTBAR];
    private int held = -1;
    /** Keys of the hotbar slots from {@code serverSlotItem}, for the next {@code S2F}/{@code S30}. */
    private final int[] nextItems = new int[HOTBAR];
    private int nextItemMask;
    /** The platform names the items ({@code serverSlotItem}); traces before 2026-12-22 do not. */
    private boolean named;
    /** Per slot, the transaction written before the last packet that may have put another item there, or -1. */
    private final long[] otherItem = new long[HOTBAR];

    /** Client ticks ended so far; the tick in progress is {@code ticks + 1}. */
    private long ticks;
    private long ackedEnd1 = -1L;
    private long ackedEnd2 = -1L;

    private int attacksThisTick;
    /** The tick of the last attack, or none. */
    private long attackTick = Long.MIN_VALUE / 2;
    private byte last = UNKNOWN;
    /** From 26.3 a teleport while digging aborts the dig before the clicks of its tick. */
    private boolean teleportAborts;
    /** A swing or abort in this tick (before an attack: only of an earlier tick of the span). */
    private boolean resetThisTick;
    /** An abort before this tick's attacks that a teleport may have made (26.3+). */
    private boolean teleportAbort;
    /** Latest ended tick with an attack, swing or abort (each may reset the ticker during the clicks). */
    private long resetTick = Long.MIN_VALUE / 2;
    /** Another item in the hand in this tick by a hotbar key, which may be the previous tick's, or a window click. */
    private boolean switchThisTick;
    /** The hand's stack may change in this tick by a drop or a use: the ticker sees it at the end of the tick. */
    private boolean changeThisTick;
    /** Latest ended tick in which the client may have changed the hand's item itself. */
    private long changeTick = Long.MIN_VALUE / 2;
    /** A use that may consume the item when it completes, which no packet shows. */
    private boolean useOpen;

    private final long[] changeLo = new long[MAX_CHANGES];
    private final long[] changeHi = new long[MAX_CHANGES];
    private int changeCount;
    /** Newest server hand change and whether its processing tick is still unknown (attack speed 4). */
    private long newestChange = -1L;
    private boolean changePending;
    /** Latest tick whose player tick may have seen a server hand change (attack speed 4). */
    private long stackTick = Long.MIN_VALUE / 2;

    public AttackCharge() {
        java.util.Arrays.fill(hotbar, ITEM_UNKNOWN);
        java.util.Arrays.fill(otherItem, -1L);
    }

    /** The client's release: whether a teleport aborts its dig ({@code Protocols.abortsBetweenTicks}). */
    public void teleportAborts(boolean aborts) {
        teleportAborts = aborts;
    }

    /** On a modern server, before an attack: the lowest attack speed the client may have. */
    public void attackSpeed(double lowest) {
        chargedAt = (int) Math.floor(CHARGED_TICKS / Math.max(SLOWEST, lowest) - 0.5D + ROUNDING) + 1;
    }

    /** Ticks after a reset from which an attack is surely above 0.9 with the attack speed of the latest one. */
    public int chargedAt() {
        return chargedAt;
    }

    /**
     * The attack speed ViaVersion writes into the client's own {@code S20} ({@link ConnectionEvents#serverViaAttackSpeed}),
     * 0 for none.
     */
    public void viaAttackSpeed(float speed) {
        viaSpeed = speed;
    }

    /** The attack speed ViaVersion writes into the client's own {@code S20}, 0 for none. */
    public float viaSpeed() {
        return viaSpeed;
    }

    /** Whether the client surely plays with ViaVersion's attack speed when {@code acked} is its newest answer. */
    public boolean viaSpeedSure(long acked) {
        return viaSpeed > 0.0F && speedSeq >= 0L && acked > speedSeq;
    }

    /** An own {@code S20} written after transaction {@code seq}. */
    public void ownAttributes(long seq) {
        if (speedSeq < 0L) {
            speedSeq = seq;
        }
    }

    /** A respawn or join written after transaction {@code seq}: a new player entity with a ticker at 0. */
    public void newPlayer(long seq) {
        speedSeq = -1L;
        useOpen = false;
        java.util.Arrays.fill(hotbar, ITEM_UNKNOWN);
        serverChange(seq);
    }

    /**
     * The verdict of an attack ({@link #onAttack}) once its span is known: {@code gap} is the most ticks beyond one it
     * may hold.
     */
    public static byte settle(byte charge, int gap) {
        switch (charge) {
            case FULL_IF_ONE_TICK:
                return gap == 0 ? FULL : UNKNOWN;
            case LOW_IF_ONE_TICK:
                return gap == 0 ? LOW : UNKNOWN;
            default:
                return charge;
        }
    }

    /**
     * An attack arrived; {@code acked} is the newest answer. Returns the charge it was made with ({@link #settle}), then
     * counts its reset.
     */
    public byte onAttack(long acked) {
        last = verdict(acked);
        hidden();
        return last;
    }

    /** The verdict of the last {@link #onAttack} ({@link #settle}). */
    public byte last() {
        return last;
    }

    /** An attack that reaches no check (an entity only this client has): it resets the ticker all the same. */
    public void hidden() {
        attacksThisTick++;
        attackTick = ticks + 1L;
        if (useOpen) {
            // No attack while an item is in use: it completed (the server's S19 status 9, processed at the start of a
            // frame) before this tick's clicks at the latest, and its new stack may reset the ticker at the end of
            // this tick.
            useOpen = false;
            changeThisTick = true;
        }
    }

    /** Ticks since the last attack: the ticker is this at most, for a client that ends every tick with a packet. */
    public long ticksSinceAttack() {
        return ticks + 1L - attackTick;
    }

    private byte verdict(long acked) {
        if (attacksThisTick > 0) {
            return LOW_IF_ONE_TICK;
        }
        if (useOpen || switchThisTick || teleportAbort) {
            return UNKNOWN;
        }
        // What came before the attack in its span resets the ticker only in an earlier tick, or at the end of this one.
        byte full = resetThisTick || changeThisTick ? FULL_IF_ONE_TICK : FULL;
        long tick = ticks + 1L;
        if (viaSpeedSure(acked)) {
            if (changeTick >= tick - 1L) {
                return UNKNOWN;
            }
            for (int i = 0; i < changeCount; i++) {
                // Processed after the flying packet before the previous one, and before this attack was sent.
                if (changeHi[i] >= ackedEnd2 && changeLo[i] <= acked) {
                    return UNKNOWN;
                }
            }
            return full;
        }
        return tick - resetTick >= chargedAt && tick - changeTick > chargedAt && !changePending
                && tick - stackTick > chargedAt ? full : UNKNOWN;
    }

    /** {@code C0A}: an attack's (a 1.9+ client sends it after it), a miss's, a dig's, a use's or a drop's. */
    public void onSwing() {
        resetThisTick = true;
    }

    /** {@code C07} with its raw status. */
    public void onDigging(int action) {
        switch (action) {
            case ConnectionEvents.DIG_ABORT:
                // Released after digging, it comes after the tick's clicks (continueAttack runs last); from 26.3 a
                // teleport while digging aborts in the packet handler, before them.
                resetThisTick = true;
                teleportAbort |= teleportAborts;
                break;
            case ConnectionEvents.DIG_DROP_STACK:
            case ConnectionEvents.DIG_DROP_ITEM:
                if (held >= 0 && hotbar[held] != ConnectionEvents.ITEM_EMPTY) {
                    changeThisTick = true;
                    hotbar[held] = action == ConnectionEvents.DIG_DROP_STACK ? ConnectionEvents.ITEM_EMPTY : ITEM_UNKNOWN;
                } else if (held < 0) {
                    changeThisTick = true;
                }
                break;
            case ConnectionEvents.DIG_RELEASE_USE_ITEM:
            case ConnectionEvents.DIG_CANCEL_USE_ITEM:
                useOpen = false;
                break;
            default:
                break;
        }
    }

    /** {@code C08}; {@code kind} is the platform's {@code USE_*} for an item use, ignored for a block face. */
    public void onPlace(int face, int kind) {
        int item = held >= 0 ? hotbar[held] : ITEM_UNKNOWN;
        if (item == ConnectionEvents.ITEM_EMPTY || keptOnUse(item)) {
            return;
        }
        if (face != ConnectionEvents.PLACE_FACE_USE_ITEM) {
            // A placed block or bucket leaves less (or another item) in the hand.
            changeThisTick = true;
            return;
        }
        switch (kind) {
            case ConnectionEvents.USE_BLOCK:
            case ConnectionEvents.USE_BOW:
                // The server saw a sword or a bow: the client keeps it.
                return;
            case ConnectionEvents.USE_CONSUME:
            case ConnectionEvents.USE_UNCLEAR:
            case ConnectionEvents.USE_HELD:
                useOpen = true;
                return;
            case ConnectionEvents.USE_NONE:
                // Thrown at once (a snowball, a splash potion, a pearl).
                changeThisTick = true;
                return;
            default:
                changeThisTick = true;
                useOpen = true;
        }
    }

    /** {@code C09}. */
    public void onHeldItemChange(int slot) {
        if (slot < 0 || slot >= HOTBAR) {
            return;
        }
        int before = held >= 0 ? hotbar[held] : ITEM_UNKNOWN;
        if (slot != held) {
            int after = hotbar[slot];
            if (before == ITEM_UNKNOWN || after != before) {
                switchThisTick = true;
            }
            // Switching stops an item use before it completes.
            useOpen = false;
        }
        held = slot;
    }

    /** {@code C0E}: the client moves stacks itself, so no hotbar slot is known any more. */
    public void onWindowClick() {
        switchThisTick = true;
        java.util.Arrays.fill(hotbar, ITEM_UNKNOWN);
    }

    /** {@code S09} written after transaction {@code seq}. */
    public void onServerHeldItemChange(int slot, long seq) {
        if (slot < 0 || slot >= HOTBAR) {
            return;
        }
        int before = held >= 0 ? hotbar[held] : ITEM_UNKNOWN;
        if (slot != held && (before == ITEM_UNKNOWN || hotbar[slot] != before)) {
            serverChange(seq);
        }
        held = slot;
        useOpen = false;
    }

    /** The item the next {@code S2F}/{@code S30} puts into window 0's {@code slot} ({@code serverSlotItem}). */
    public void slotItem(int windowId, int slot, int item) {
        int h = slot - HOTBAR_FIRST_SLOT;
        named = true;
        if (windowId == 0 && h >= 0 && h < HOTBAR) {
            nextItems[h] = item;
            nextItemMask |= 1 << h;
        }
    }

    /** {@code S2F} written after transaction {@code seq}. */
    public void onSetSlot(int windowId, int slot, long seq) {
        if (windowId == -1) {
            nextItemMask = 0;
            return;
        }
        if (windowId != 0) {
            // Another window holds the hotbar at other indices.
            java.util.Arrays.fill(hotbar, ITEM_UNKNOWN);
            java.util.Arrays.fill(otherItem, seq);
            serverChange(seq);
            nextItemMask = 0;
            return;
        }
        int h = slot - HOTBAR_FIRST_SLOT;
        if (h >= 0 && h < HOTBAR) {
            setHotbar(h, (nextItemMask & (1 << h)) != 0 ? nextItems[h] : ITEM_UNKNOWN, seq);
        }
        nextItemMask = 0;
    }

    /** {@code S30} written after transaction {@code seq}. */
    public void onWindowItems(int windowId, long seq) {
        if (windowId != 0) {
            java.util.Arrays.fill(hotbar, ITEM_UNKNOWN);
            java.util.Arrays.fill(otherItem, seq);
            serverChange(seq);
        } else {
            for (int h = 0; h < HOTBAR; h++) {
                setHotbar(h, (nextItemMask & (1 << h)) != 0 ? nextItems[h] : ITEM_UNKNOWN, seq);
            }
        }
        nextItemMask = 0;
    }

    private void setHotbar(int h, int item, long seq) {
        int before = hotbar[h];
        hotbar[h] = item;
        if (item == ITEM_UNKNOWN || before == ITEM_UNKNOWN || item != before) {
            otherItem[h] = seq;
            if (h == held || held < 0) {
                serverChange(seq);
            }
        }
    }

    /** A flying packet ended a client tick; {@code acked} is the newest answer. */
    public void onTickEnd(long acked) {
        long ended = ticks + 1L;
        ticks = ended;
        ackedEnd2 = ackedEnd1;
        ackedEnd1 = acked;
        if (attacksThisTick > 0 || resetThisTick) {
            resetTick = ended;
        }
        if (switchThisTick || changeThisTick) {
            changeTick = ended;
        }
        attacksThisTick = 0;
        resetThisTick = false;
        teleportAbort = false;
        switchThisTick = false;
        changeThisTick = false;
        // A change processed before the flying packet before the previous one cannot reach a later attack.
        int keep = 0;
        for (int i = 0; i < changeCount; i++) {
            if (changeHi[i] >= ackedEnd2) {
                changeLo[keep] = changeLo[i];
                changeHi[keep] = changeHi[i];
                keep++;
            }
        }
        changeCount = keep;
        if (changePending && acked > newestChange) {
            // Processed before this tick's player tick at the latest.
            stackTick = ended;
            changePending = false;
        }
    }

    private void serverChange(long seq) {
        newestChange = Math.max(newestChange, seq);
        changePending = true;
        if (changeCount > 0 && seq <= changeHi[changeCount - 1] + 1L) {
            changeHi[changeCount - 1] = Math.max(changeHi[changeCount - 1], seq);
            changeLo[changeCount - 1] = Math.min(changeLo[changeCount - 1], seq);
            return;
        }
        if (changeCount == MAX_CHANGES) {
            changeHi[0] = changeHi[1];
            System.arraycopy(changeLo, 2, changeLo, 1, MAX_CHANGES - 2);
            System.arraycopy(changeHi, 2, changeHi, 1, MAX_CHANGES - 2);
            changeCount--;
        }
        changeLo[changeCount] = seq;
        changeHi[changeCount] = seq;
        changeCount++;
    }

    /**
     * The transaction written before the last packet that may have put another item into hotbar slot {@code h} (its use
     * is then not the one the server sees until the client has it), or -1. Not known without the items' names.
     */
    public long otherItemSeq(int h) {
        return named ? otherItem[h] : -1L;
    }

    /** {@code item} ({@code serverSlotItem}'s) stays in the hand when used. */
    public static boolean keptOnUse(int item) {
        if (item == ITEM_UNKNOWN) {
            return false;
        }
        int id = item >>> 16;
        return id < KEPT_ON_USE.length << 6 && (KEPT_ON_USE[id >> 6] >>> (id & 63) & 1L) != 0L;
    }
}
