package com.rajozost.anticheat.core.check.packetorder;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * PacketOrderC: the slot changes. The client sends {@code C09} at the start of its tick, for the hotbar keys, or right
 * before the attack, dig or use that syncs the slot; nowhere else.
 */
final class SlotRule {

    /** The flying packets of two ticks in a row come no further apart than this: a stalled client may skip them. */
    private static final long NEXT_TICK_NANOS = 75_000_000L;
    /** onPlayerDamageBlock's blockHitDelay after a break is 5 ticks; one more for the tick of the break. */
    private static final int DIG_HOLD_TICKS = 6;
    /** {@code blockHitDelay} after a break. */
    private static final int BLOCK_HIT_DELAY = 5;

    private final SubCheck rule;
    // What the current tick held so far.
    private boolean attacked;
    private boolean used;
    private boolean finished;
    // The latest C09 that must be followed directly by its action (client packet number), else -1.
    private long loneSlotPacket = -1;
    private int loneSlot;
    private int slotChecks;
    private String slotFailure;
    /** A slot change between two clicks of the tick, whatever is being dug. */
    private String clickSlotFailure;
    /** A slot change after the tick's FINISH: no exception applies. */
    private String afterFinish;
    // Across two ticks: the click of this tick that synced the slot last, that of the last tick (null: none), when
    // that tick ended, and what the client had answered by the click.
    private String syncedBy;
    private String syncedLastTick;
    private long syncedTickEnd;
    private long syncAcked;
    /** The packet of a slot change at the start of a tick, else -1. */
    private long firstSlotPacket = -1;
    private int firstSlot;
    private long firstSlotAcked;
    /** Client ticks since the latest dig START, ABORT or FINISH. */
    private int ticksSinceDig = Integer.MAX_VALUE;
    /**
     * The most {@code blockHitDelay} may still be: it counts down only in the ticks the held button is on a block
     * ({@code onPlayerDamageBlock}), each of which syncs the slot and swings, however long ago the break. Every slot
     * change let through for it takes one.
     */
    private int hitDelayLeft;
    /** Ticks with a slot change after other actions. */
    long judgedTicks;
    /** Slot changes at the start of a tick (up to 1.12.2). */
    long judgedFirst;

    SlotRule(SubCheck rule) {
        this.rule = rule;
    }

    void onSlotChange(PlayerContext player) {
        close(player, "another slot change");
        if (finished && afterFinish == null) {
            afterFinish = String.format("switched to slot %d after finishing a block in the same tick (vanilla syncs"
                    + " the slot before it digs)", player.hand().heldSlot());
        }
        if (player.order().actionsThisTick() > 1 || attacked) {
            // Not updateController's: must be the sync of the action right after it.
            loneSlotPacket = player.clientPackets();
            loneSlot = player.hand().heldSlot();
        } else {
            firstSlotPacket = player.clientPackets();
            firstSlot = player.hand().heldSlot();
            firstSlotAcked = syncAcked;
        }
    }

    void onAttack() {
        attacked = true;
    }

    void onUse() {
        used = true;
    }

    /** A dig START, ABORT or FINISH. */
    void onDig(PlayerContext player, int action) {
        ticksSinceDig = 0;
        finished |= action == ConnectionEvents.DIG_FINISH;
        // (In creative the START breaks it and sets the delay.)
        if (action == ConnectionEvents.DIG_FINISH
                || action == ConnectionEvents.DIG_START && !player.digs().digging()) {
            hitDelayLeft = BLOCK_HIT_DELAY;
        }
    }

    /** The end of a tick; {@code clicked}: it held an action of the click handling. */
    void onTick(PlayerContext player, boolean oneTick, boolean clicked, long nanos) {
        close(player, "the tick's movement packet");
        judgeFirst(player, oneTick, clicked, nanos);
        judgeSync(player, oneTick);
    }

    /** An action that syncs the slot first: a C09 directly before it is that sync. */
    void onAction(PlayerContext player, String what, int click) {
        if (click != PacketOrderChecks.NONE) {
            synced(player, what);
        }
        if (loneSlotPacket >= 0) {
            if (player.clientPackets() == loneSlotPacket + 1) {
                slotChecks++;
                loneSlotPacket = -1;
                if (click != PacketOrderChecks.NONE && clickSlotFailure == null
                        && (used || attacked && (click == PacketOrderChecks.ATTACK
                        || player.protocol() >= Protocols.V1_21_4))) {
                    clickSlotFailure = String.format("switched to slot %d between %s and %s of one tick (the client"
                            + " reads the hotbar keys before its clicks)", loneSlot, used ? "a use" : "an attack",
                            what);
                }
            } else {
                close(player, what + " with other packets between");
            }
        }
    }

    /** The client's slot and the server's are the same now, and no key or wheel comes after this in its tick. */
    void synced(PlayerContext player, String what) {
        syncedBy = what;
        syncAcked = player.latency().ackedSequence();
    }

    /** {@code next} came where the lone slot change's own action must be. */
    void close(PlayerContext player, String next) {
        if (loneSlotPacket < 0) {
            return;
        }
        slotChecks++;
        if (slotFailure == null && player.hand().slotSyncedByHiddenAttack() != loneSlotPacket && !delayedDig(player)) {
            slotFailure = String.format("switched to slot %d after other actions of its tick, followed by %s (vanilla"
                    + " sends C09 only at the tick start or directly before its attack, dig or use)", loneSlot, next);
        }
        loneSlotPacket = -1;
    }

    /** The held button on a block with {@code blockHitDelay} left: the sync, its swing, no dig, no click before. */
    private boolean delayedDig(PlayerContext player) {
        if (hitDelayLeft == 0 || attacked || used
                || player.clicks().lastSwingPacket() != loneSlotPacket + 1L) {
            return false;
        }
        hitDelayLeft--;
        return true;
    }

    /** Across two ticks: a slot change alone in the tick after a click. */
    private void judgeFirst(PlayerContext player, boolean oneTick, boolean clicked, long nanos) {
        long packet = firstSlotPacket;
        String before = syncedLastTick;
        boolean next = nanos - syncedTickEnd <= NEXT_TICK_NANOS;
        boolean plain = oneTick && Protocols.wheelInTick(player.protocol()) && !player.camera().cameraAwayThisTick()
                && !player.rotationForcedThisTick();
        firstSlotPacket = -1;
        syncedLastTick = plain ? syncedBy : null;
        syncedTickEnd = nanos;
        syncedBy = null;
        if (packet < 0 || !plain || slotFailure != null || player.gameMode().possibly(GameModeTracker.CREATIVE)
                || player.gameMode().possibly(GameModeTracker.ADVENTURE)
                || player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            return;
        }
        if (!rule.settings().enabled) {
            return;
        }
        if (before == null) {
            judgedFirst++;
            rule.pass();
        } else if (next && !clicked && !player.clicks().swungInTick()
                && player.hand().slotSyncedByHiddenAttack() != packet
                && !player.hand().serverMayHaveChangedSlotAfter(firstSlotAcked)) {
            // (A click, dig or release behind it is what the slot was changed for; a held button syncs and swings.)
            judgedFirst++;
            rule.fail(player, 1.0D, String.format("switched to slot %d in the tick after %s, without a click of its"
                    + " own (a slot key or the wheel is sent by the next click or a tick later)", firstSlot, before));
        }
    }

    /** The tick's slot changes behind another action. */
    private void judgeSync(PlayerContext player, boolean oneTick) {
        int checks = slotChecks;
        String failure = slotFailure;
        String clickFailure = clickSlotFailure;
        String switched = afterFinish;
        slotChecks = 0;
        slotFailure = null;
        clickSlotFailure = null;
        afterFinish = null;
        finished = false;
        attacked = false;
        used = false;
        // onPlayerDamageBlock syncs without a packet while the button is held on a block; adventure mode may refuse
        // the dig after the sync (clickBlock), spectator mode has no hotbar.
        boolean holdOnBlock = player.digs().digging() || player.digs().mayResumeDig()
                || ticksSinceDig <= DIG_HOLD_TICKS;
        if (ticksSinceDig < Integer.MAX_VALUE) {
            ticksSinceDig++;
        }
        // Neither a slot change between two clicks nor one after the tick's FINISH has an exception (a held button digs
        // after every click, and syncs before it digs). A teleport or an away camera can join two ticks into one span.
        String certain = clickFailure != null ? clickFailure : switched;
        if (certain != null && !player.camera().cameraAwayThisTick() && !player.rotationForcedThisTick()) {
            failure = certain;
        } else if (checks == 0 || holdOnBlock) {
            return;
        }
        if (!oneTick || player.gameMode().possibly(GameModeTracker.ADVENTURE)
                || player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            return;
        }
        if (!rule.settings().enabled) {
            return;
        }
        judgedTicks++;
        if (failure != null) {
            rule.fail(player, 1.0D, failure);
        } else {
            rule.pass();
        }
    }
}
