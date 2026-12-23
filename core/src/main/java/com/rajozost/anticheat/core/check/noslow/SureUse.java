package com.rajozost.anticheat.core.check.noslow;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.UsableItems;
import com.rajozost.anticheat.core.check.autoblock.AutoBlockChecks;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwordBlocking;

/**
 * The item the client surely uses in a tick (PredictionA; KillAuraE and KillAuraJ of 1.9+ clients): a use it
 * sent ({@code C08}) that no packet of either side may have ended. Network thread, fed by the check's own
 * {@link PlayerContext.ItemUseListener} calls.
 *
 * <p>1.9+: ViaVersion turns bit 0x10 of the player's own flag byte into the hand state
 * ({@code EntityPacketRewriter1_9.handleEntityData}), and the client starts or stops its item use by it
 * ({@code LocalPlayer.onSyncedDataUpdated}). The flag byte of a release reaches a client that already draws again, ends
 * that draw, and the one for the new draw starts it again: only the latter makes the use sure. A sword block of a client
 * whose sword does not block (1.9-1.21.3: ViaVersion's shield in the off hand, if any) is sure from that byte on too: a
 * client that uses nothing then starts to use the sword itself, with the same slowdown.
 *
 * <p>1.7/1.8: a server packet that ends the use does so when the client processes it, after it answered the transaction
 * written before that packet: until that answer the use surely goes on, also one the client started meanwhile.
 */
public final class SureUse {

    /** Server ends under way that are told apart; a use sent behind more of them is not sure. */
    private static final int MAX_ENDS = 16;
    /**
     * Transactions past the one written before a food/potion {@code C08} that the client may answer while it surely
     * still uses it: the server handles the packet in the tick that wrote that transaction at the earliest, finishes
     * 32 ticks later and only then writes {@code S19}, after the 31st transaction (one per tick, often more).
     */
    static final int CONSUME_TRANSACTIONS = 30;
    /** A pick block click (middle button) right after the use click of its tick is taken once in this many ticks. */
    static final int PICK_TICKS = 40;

    /** {@link SwordBlocking} feature bits of this server's ViaVersion (0: none or unknown). */
    private final int via;
    private int kind = ConnectionEvents.USE_NONE;
    /** The client's release as known when its last use began: a proxy names it up to 2 s after the join. */
    private int protocol;
    private long useSeq;
    /** Transaction written before the last server packet that may end the client's item use. */
    private long serverEndSeq = Long.MIN_VALUE;
    /** The kind of the last {@code C08}, until the client ends it or the server changes the item. */
    private int sent = ConnectionEvents.USE_NONE;
    /** The last own flag byte written had the use bit. */
    private boolean flagged;
    /** Transaction written before the flag byte that starts {@link #sent} again on the client, or -1. */
    private long restartSeq = -1;
    /** Transactions written before the server ends the client has not certainly processed, oldest first. */
    private final long[] ends = new long[MAX_ENDS];
    private int endCount;
    private boolean endsLost;
    /** The server end that stops the current use, or -1: sure only before the client answered this transaction. */
    private long untilSeq = -1;
    /** {@code SelfState.tick} at the last {@code C08}, and at the last pick block click taken after one. */
    private long startTick = -2;
    private long pickTick = -PICK_TICKS;
    /** 1.9+: a sure use that a server packet under way ends, its {@link #useSeq} and the transaction before that packet, or -1. */
    private int endingKind;
    private long endingUse;
    private long endingSeq = -1;

    public SureUse(int via) {
        this.via = via;
    }

    /** A {@code C08} item use. False if a server packet under way may end it as it starts. */
    public boolean start(PlayerContext player, int itemKind) {
        if (judged(itemKind) && !Protocols.newerThan18(player.protocol()) && (player.hand().handItemMayDiffer()
                || UsableItems.needsHunger(player.hand().usedItemId()) && player.hand().mayBeFull())) {
            // The kind is that of the server's item and hunger: the client still holds another item, or is full.
            itemKind = ConnectionEvents.USE_UNCLEAR;
        }
        // Also one written before the client switched to this slot, which no end of the use in hand then told.
        long handEnd = player.hand().handChangeSeq();
        boolean raced = judged(itemKind) && (player.latency().ackedSequence() <= serverEndSeq
                || handEnd != Long.MAX_VALUE);
        sent = judged(itemKind) ? itemKind : ConnectionEvents.USE_NONE;
        restartSeq = -1;
        protocol = player.protocol();
        startTick = player.self().tick();
        untilSeq = -1;
        if (raced && !Protocols.newerThan18(protocol)) {
            settleEnds(player.latency().ackedSequence());
            long first = Math.min(endCount == 0 ? Long.MAX_VALUE : ends[0], handEnd);
            untilSeq = endsLost || first == Long.MAX_VALUE ? -1 : first;
            raced = untilSeq < 0;
            kind = raced ? ConnectionEvents.USE_UNCLEAR : itemKind;
            useSeq = player.latency().sentSequence();
            return false;
        }
        kind = raced || itemKind == ConnectionEvents.USE_BLOCK && !blocks(protocol)
                ? ConnectionEvents.USE_UNCLEAR : itemKind;
        // A new use of a consumable starts its 32 ticks again on the server.
        useSeq = player.latency().sentSequence();
        return !raced;
    }

    /** The sword itself blocks, in the main hand: 1.7, 1.8 and 1.21.4+ with ViaVersion 5.2.1+. */
    private boolean blocks(int protocol) {
        int sword = SwordBlocking.of(protocol, via);
        return sword == SwordBlocking.VANILLA || sword == SwordBlocking.VIA_SWORD;
    }

    public void end(PlayerContext player, boolean fromServer) {
        if (fromServer && !Protocols.newerThan18(player.protocol())) {
            serverEndSeq = player.latency().sentSequence();
            settleEnds(player.latency().ackedSequence());
            if (endCount == MAX_ENDS) {
                endsLost = true;
            } else if (endCount == 0 || ends[endCount - 1] != serverEndSeq) {
                ends[endCount++] = serverEndSeq;
            }
            if (judged(kind) && untilSeq < 0) {
                untilSeq = serverEndSeq;
            }
            return;
        }
        if (fromServer) {
            ending(player);
        } else {
            endingSeq = -1;
        }
        untilSeq = -1;
        kind = ConnectionEvents.USE_NONE;
        sent = ConnectionEvents.USE_NONE;
        restartSeq = -1;
        if (fromServer) {
            serverEndSeq = player.latency().sentSequence();
        }
    }

    /** {@link PlayerContext.ItemUseListener#onServerSlot}: nothing is sure until the client uses its item again. */
    public void slotSet() {
        kind = judged(kind) ? ConnectionEvents.USE_UNCLEAR : kind;
        untilSeq = -1;
    }

    /** Drops the ends the client has processed: it answered a transaction written after them. */
    private void settleEnds(long acked) {
        int done = 0;
        while (done < endCount && acked > ends[done]) {
            done++;
        }
        if (done > 0) {
            System.arraycopy(ends, done, ends, 0, endCount - done);
            endCount -= done;
        }
        endsLost &= acked <= serverEndSeq;
    }

    /**
     * A {@code C09} to another slot came right after a flying packet: true if the client may have switched, and stopped
     * its use, before that tick's move. {@code runTick} handles the wheel and the number keys before the use click, so
     * in the tick of the {@code C08} itself only a pick block click can still change the slot.
     */
    public boolean switchedBeforeMove(PlayerContext player) {
        long tick = player.self().tick();
        if (tick - startTick != 1 || Protocols.newerThan18(player.protocol())) {
            return true;
        }
        if (tick - pickTick < PICK_TICKS) {
            return false;
        }
        pickTick = tick;
        return true;
    }

    /** The player's own flag byte to a 1.9+ client. */
    public void flag(PlayerContext player, boolean using) {
        if (!using) {
            ending(player);
            kind = ConnectionEvents.USE_NONE;
            restartSeq = -1;
            serverEndSeq = player.latency().sentSequence();
        } else if (!flagged && judged(sent) && !judged(kind)) {
            // ViaVersion's shield packet for the C08 may come after the byte and end a block with the shield before it.
            restartSeq = player.latency().sentSequence()
                    + (sent == ConnectionEvents.USE_BLOCK ? AutoBlockChecks.VIA_MARGIN - 1 : 0);
        }
        flagged = using;
    }

    /** The client surely uses its item in the tick that just ended ({@code acked}: answered before it). */
    public boolean surely(PlayerContext player, long acked) {
        if (kind == ConnectionEvents.USE_BLOCK && player.protocol() != protocol) {
            // Taken for a 1.8 client's sword block before the proxy named the release: its sword may not block.
            kind = ConnectionEvents.USE_UNCLEAR;
        }
        if (restartSeq >= 0 && acked > restartSeq) {
            restartSeq = -1;
            kind = sent;
        }
        if (untilSeq >= 0 && acked >= untilSeq) {
            untilSeq = -1;
            kind = ConnectionEvents.USE_NONE;
        }
        if (kind == ConnectionEvents.USE_CONSUME) {
            return acked <= useSeq + CONSUME_TRANSACTIONS;
        }
        return kind == ConnectionEvents.USE_BLOCK || kind == ConnectionEvents.USE_BOW;
    }

    /** The server wrote a packet that ends the use: it goes on until the client processes it. */
    private void ending(PlayerContext player) {
        long acked = player.latency().ackedSequence();
        if (surely(player, acked) && (endingSeq < 0 || acked >= endingSeq)) {
            endingKind = kind;
            endingUse = useSeq;
            endingSeq = player.latency().sentSequence();
        }
    }

    /**
     * As {@link #surely}, also while the server packet that ends the use is still under way ({@code acked}: answered
     * before the packet that is judged). The kind is {@link #sureKind}.
     */
    public boolean goesOn(PlayerContext player, long acked) {
        return surely(player, acked) || endingSeq >= 0 && acked < endingSeq
                && (endingKind != ConnectionEvents.USE_CONSUME
                || acked <= endingUse + CONSUME_TRANSACTIONS);
    }

    /** What the client uses while {@link #goesOn}. */
    public int sureKind() {
        return judged(kind) ? kind : endingKind;
    }

    /** One of {@link ConnectionEvents}' {@code USE_*} kinds; {@code USE_NONE} when no use goes on. */
    public int kind() {
        return kind;
    }

    static boolean judged(int kind) {
        return kind == ConnectionEvents.USE_BLOCK || kind == ConnectionEvents.USE_BOW
                || kind == ConnectionEvents.USE_CONSUME;
    }
}
