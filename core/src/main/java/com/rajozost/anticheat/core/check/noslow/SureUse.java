package com.rajozost.anticheat.core.check.noslow;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.autoblock.AutoBlockChecks;
import com.rajozost.anticheat.core.version.SwordBlocking;

/**
 * The item the client surely uses in a tick (NoSlowA, NoSlowB; KillAuraE and KillAuraJ of 1.9+ clients): a use it
 * sent ({@code C08}) that no packet of either side may have ended. Network thread, fed by the check's own
 * {@link PlayerContext.ItemUseListener} calls.
 *
 * <p>1.9+: ViaVersion turns bit 0x10 of the player's own flag byte into the hand state
 * ({@code EntityPacketRewriter1_9.handleEntityData}), and the client starts or stops its item use by it
 * ({@code LocalPlayer.onSyncedDataUpdated}). The flag byte of a release reaches a client that already draws again, ends
 * that draw, and the one for the new draw starts it again: only the latter makes the use sure. A sword block of a client
 * whose sword does not block (1.9-1.21.3: ViaVersion's shield in the off hand, if any) is sure from that byte on too: a
 * client that uses nothing then starts to use the sword itself, with the same slowdown.
 */
public final class SureUse {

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
    /** A sure use that a server packet under way ends, its {@link #useSeq} and the transaction before that packet, or -1. */
    private int endingKind;
    private long endingUse;
    private long endingSeq = -1;

    public SureUse(int via) {
        this.via = via;
    }

    /** A {@code C08} item use. False if a server packet under way may end it as it starts: not sure then. */
    public boolean start(PlayerContext player, int itemKind) {
        boolean raced = judged(itemKind) && player.latency().ackedSequence() <= serverEndSeq;
        sent = judged(itemKind) ? itemKind : ConnectionEvents.USE_NONE;
        restartSeq = -1;
        protocol = player.protocol();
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
        if (fromServer) {
            ending(player);
        } else {
            endingSeq = -1;
        }
        kind = ConnectionEvents.USE_NONE;
        sent = ConnectionEvents.USE_NONE;
        restartSeq = -1;
        if (fromServer) {
            serverEndSeq = player.latency().sentSequence();
        }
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
        if (kind == ConnectionEvents.USE_CONSUME) {
            return acked <= useSeq + NoSlowChecks.CONSUME_TRANSACTIONS;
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
                || acked <= endingUse + NoSlowChecks.CONSUME_TRANSACTIONS);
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
