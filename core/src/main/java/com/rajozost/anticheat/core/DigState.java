package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.movement.BreakSpeed;
import com.rajozost.anticheat.core.movement.LegacyBlocks;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.version.Protocols;

/** The block a client is digging, as {@code PlayerControllerMP} holds it, from its {@code C07} packets. */
public final class DigState {

    private final PlayerContext player;

    /**
     * {@code PlayerControllerMP.isHittingBlock}: set by a START, cleared by ABORT and FINISH. clickBlock leaves it as
     * it was when it breaks the block at once (creative, or hardness 0: grass, flowers, torches) and sends no ABORT
     * later.
     */
    private boolean digging;
    /** A START waits for its {@link PlayerContext#digTarget}; {@link #digging} before it. */
    private boolean startPending;
    private boolean diggingBeforeStart;
    /** {@link PlayerContext#clientPackets} of the last C07 ABORT. */
    private long abortPacket = -1;
    /** Client ticks since the last digging packet; swings this close to one are block hits, not clicks. */
    private int ticksSinceDig = Integer.MAX_VALUE;
    /**
     * The last C07 START, ABORT or FINISH (any game mode, also a START that broke the block at once), or -1 while it is
     * not known: before the first one of the session (a trace or registration that began mid-game, or a new controller
     * after a join, may follow one it did not see).
     */
    private int lastDig = -1;
    private final ResumedDig resumedDig = new ResumedDig();
    /** A C07 ABORT ({@code 1}) or FINISH ({@code 2}) sent this span that no dig of the client allows, or -1. */
    private int strayDigThisTick = -1;
    /** A modern server's word on the block of the last START or FINISH, null before the first. */
    private DugBlock dug;
    private boolean dugKnown;
    /** Items in use that the client let go of. */
    private long releases;

    DigState(PlayerContext player) {
        this.player = player;
    }

    /** {@code C07}, any status. */
    void onDig(int action) {
        // Holding the button on a block swings every tick (sendClickBlockToController), also through the 5-tick
        // blockHitDelay after a break and when instant-breaking a block per tick (a new START each tick).
        ticksSinceDig = 0;
        startPending = false;
        dugKnown = false;
        if (action != ConnectionEvents.DIG_START && action != ConnectionEvents.DIG_ABORT
                && action != ConnectionEvents.DIG_FINISH) {
            releases += action == ConnectionEvents.DIG_RELEASE_USE_ITEM ? 1L : 0L;
            return;
        }
        if (strayDigThisTick < 0 && strayDig(action)) {
            strayDigThisTick = action;
        }
        lastDig = action;
        if (action == ConnectionEvents.DIG_START) {
            resumedDig.started();
            started();
            return;
        }
        if (action == ConnectionEvents.DIG_ABORT || Protocols.keepsBrokenBlock(player.protocol())) {
            resumedDig.stopped();
        } else {
            resumedDig.ended();
        }
        digging = false;
        if (action == ConnectionEvents.DIG_ABORT) {
            abortPacket = player.clientPackets();
        }
    }

    /** How often the client let go of an item in use so far: what throws it with a Riptide trident. */
    long releases() {
        return releases;
    }

    private void started() {
        // clickBlock sends ABORT for the block it was hitting right before the START and keeps isHittingBlock.
        diggingBeforeStart = digging || abortPacket == player.clientPackets() - 1;
        GameModeTracker gameMode = player.gameMode();
        if (gameMode.possibly(GameModeTracker.SURVIVAL) || gameMode.possibly(GameModeTracker.ADVENTURE)) {
            digging = true;
            startPending = true;
        } else {
            digging = diggingBeforeStart; // creative: START only
        }
    }

    /**
     * BadPacketsX: no dig of the client allows this ABORT or FINISH after {@link #lastDig}. {@code PlayerControllerMP}
     * sends ABORT ({@code clickBlock}, {@code resetBlockRemoving}) only while {@code isHittingBlock}, which only a
     * START sets and every ABORT and FINISH clears. FINISH ({@code onPlayerDamageBlock}) asks {@code isHittingPosition}
     * instead: after an ABORT (the crosshair left the block, the button stayed down) the client goes on with the same
     * block without a new START. A FINISH ends that too up to 1.13.2 ({@link Protocols#keepsBrokenBlock}), but not in
     * adventure mode, where {@code onPlayerDestroyBlock} returns before that.
     */
    private boolean strayDig(int action) {
        if (action == ConnectionEvents.DIG_ABORT) {
            return lastDig == ConnectionEvents.DIG_ABORT || lastDig == ConnectionEvents.DIG_FINISH;
        }
        return action == ConnectionEvents.DIG_FINISH && lastDig == ConnectionEvents.DIG_FINISH
                && !Protocols.keepsBrokenBlock(player.protocol())
                && !player.gameMode().possibly(GameModeTracker.ADVENTURE);
    }

    /** {@link ConnectionEvents#digSpeed}. */
    void speed(int block, float speed, float hardness, int flags) {
        if (dug == null) {
            dug = new DugBlock();
        }
        dug.set(block, speed, hardness, (flags & ConnectionEvents.DIG_DROPS) != 0,
                (flags & ConnectionEvents.DIG_DROPS_BY_HAND) != 0);
        dugKnown = true;
    }

    /**
     * On a modern server, the block of the {@code C07} just handled; null if it could not be read, and always on a 1.8.8
     * server. Valid during {@link PlayerEvents.DigListener#onDigTarget}.
     */
    public DugBlock dug() {
        return dugKnown ? dug : null;
    }

    /** The block of the {@code C07} just handled ({@link ConnectionEvents#digTarget}). */
    void target(int x, int y, int z, int blockId, int itemId, int efficiency) {
        if (!startPending) {
            return;
        }
        startPending = false;
        resumedDig.target(x, y, z);
        int id = player.legacyClient() && blockId > 0
                && blockId < 4096 ? LegacyBlocks.map(blockId << 4) >>> 4 : blockId;
        if ((dugKnown ? dug.damage() : BreakSpeed.damage(id, itemId, efficiency)) == Double.POSITIVE_INFINITY) {
            // Hardness 0 breaks at once whatever the tool and effects (getPlayerRelativeBlockHardness is infinite).
            digging = diggingBeforeStart;
        }
    }

    /**
     * On a modern server, whose blocks are not read here: the block of the last START was gone at once ({@code
     * MultiPlayerGameMode.startDestroyBlock} then does not set {@code isDestroying}), or something else broke it. A
     * client that digs swings in every tick ({@code Minecraft.continueAttack}; it cannot use an item meanwhile), and it
     * sends an ABORT in the tick it attacks an entity.
     */
    void endUnseenDig(boolean attacked) {
        digging = false;
        if (attacked) {
            resumedDig.ended();
        } else {
            // The button may be held down in the air next to the block (missTime): back on it, it goes on. A screen
            // that opened (the own inventory says nothing) keeps the dig, too.
            resumedDig.leftOpen();
        }
    }

    /** A join: the new controller is not hitting a block (isHittingBlock false); a respawn keeps the controller. */
    void newController() {
        digging = false;
        lastDig = -1;
        resumedDig.ended();
        startPending = false;
    }

    /** After the tick listeners. */
    void nextTick() {
        if (ticksSinceDig < Integer.MAX_VALUE) {
            ticksSinceDig++;
        }
        strayDigThisTick = -1;
    }

    ResumedDig resumed() {
        return resumedDig;
    }

    /**
     * The client is hitting a block ({@code PlayerControllerMP.isHittingBlock}): holding the button on it swings and
     * syncs the slot every tick without a packet until its ABORT or FINISH.
     */
    public boolean digging() {
        return digging;
    }

    /**
     * The attack button may still be down since the last dig's ABORT: the client then digs on at the same block, with a
     * swing and a slot sync every tick, without a new START ({@link ResumedDig}).
     */
    public boolean mayResumeDig() {
        return resumedDig.mayHold();
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: ticks since the last dig packet ({@code C07}), 0 for
     * this tick's.
     */
    public int ticksSinceDig() {
        return ticksSinceDig;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: a {@code C07} ABORT ({@code 1}) or FINISH ({@code 2})
     * sent this span that no dig of the client allows ({@link #strayDig}), or -1 (BadPacketsX).
     */
    public int strayDigThisTick() {
        return strayDigThisTick;
    }
}
