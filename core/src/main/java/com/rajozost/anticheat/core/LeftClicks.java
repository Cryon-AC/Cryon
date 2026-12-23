package com.rajozost.anticheat.core;

/**
 * Every left click of a span between two flying packets, the ones on a block too (AutoClickerChecks counts them: a
 * clicker whose misses land on the ground, or who blocks between its hits, is as steady as one in the open).
 *
 * <p>{@code clickMouse} swings once for each click. The attack button makes only one other swing: the last thing a tick
 * does with the mouse is {@code sendClickBlockToController}, which swings once while the button is held on a block. The
 * tick's own packets tell whether it did (1.7.10, 1.8.9 and later releases alike):
 * <ul>
 *   <li>ABORT last: the button was up or the crosshair off the block, so it did not.</li>
 *   <li>START or FINISH last: it did if a swing followed.</li>
 *   <li>No dig packet while the client hits a block: it did, unless the tick attacked (the crosshair is on an entity
 *       then, and a client that was hitting a block sends its ABORT).</li>
 *   <li>No dig packet and no block being hit: it may have, for the {@value #HIT_DELAY} swings a break leaves
 *       ({@code blockHitDelay}, counted down only while the button is held on a block), and on the block it aborted last
 *       ({@link ResumedDig}: a new click there would send a START).</li>
 * </ul>
 *
 * <p>A client that sends no flying packet for an idle tick (1.9-1.21.1) packs several ticks into a span. Its swings
 * count unless it hits a block or its last dig packet is at most {@value #DIG_SWING_TICKS} spans old.
 *
 * <p>One per {@link PlayerContext}, network thread, no allocation.
 */
final class LeftClicks {

    /** {@code PlayerControllerMP.blockHitDelay} after a break, and after every START in creative. */
    private static final int HIT_DELAY = 5;
    /** {@link #HIT_DELAY} and one tick of packet order slack. */
    static final int DIG_SWING_TICKS = 6;
    private static final int NONE = -1;

    /** Swings of this span but for the ones of a placement, an item use or a drop; those since its last dig packet. */
    private int swings;
    private int sinceDig;
    /** This span's last START, ABORT or FINISH. */
    private int lastDig = NONE;
    /** An attack since the last START: the client hits its block no more, whether its ABORT came or not. */
    private boolean attacked;
    /** The most swings {@code blockHitDelay} may still give. */
    private int hitDelay;
    /** Spans since the last dig packet, and the swings of this one a client that skips ticks gets counted. */
    private int spansSinceDig = Integer.MAX_VALUE;
    private int loose;

    /** A swing that belongs to no placement, item use or drop. */
    void swing(boolean digging) {
        swings++;
        sinceDig++;
        if (!digging && spansSinceDig > DIG_SWING_TICKS) {
            loose++;
        }
    }

    /** A START, ABORT or FINISH; {@code creative}: the client may be in creative mode. */
    void dig(int action, boolean creative) {
        lastDig = action;
        sinceDig = 0;
        spansSinceDig = 0;
        if (action == ConnectionEvents.DIG_START) {
            attacked = false;
        }
        if (action == ConnectionEvents.DIG_FINISH || action == ConnectionEvents.DIG_START && creative) {
            hitDelay = HIT_DELAY;
        }
    }

    /** The client made a new {@code PlayerControllerMP}. */
    void newController() {
        hitDelay = 0;
        attacked = false;
        spansSinceDig = Integer.MAX_VALUE;
    }

    /**
     * At a tick-ending flying packet, before the position moves: the left clicks of the span it ends, given its attacks
     * and its look.
     */
    int end(PlayerContext player, ResumedDig resumed, int attacks, float yaw, float pitch) {
        int clicks = player.skipsTicks() ? loose - resumed.held(player, loose, attacks, yaw, pitch)
                : swings - buttonSwing(player, resumed, attacks, yaw, pitch);
        swings = 0;
        sinceDig = 0;
        loose = 0;
        lastDig = NONE;
        if (spansSinceDig < Integer.MAX_VALUE) {
            spansSinceDig++;
        }
        return clicks;
    }

    /** 1 if the button held on a block swung at the end of this tick, or may have; else 0. */
    private int buttonSwing(PlayerContext player, ResumedDig resumed, int attacks, float yaw, float pitch) {
        attacked |= attacks > 0;
        if (swings == 0 || lastDig == ConnectionEvents.DIG_ABORT) {
            return 0;
        }
        if (lastDig != NONE) {
            return sinceDig > 0 ? 1 : 0;
        }
        if (attacks > 0) {
            return 0;
        }
        boolean hitting = player.digs().digging() && !attacked;
        if (hitting || hitDelay > 0) {
            hitDelay = Math.max(0, hitDelay - 1);
            return 1;
        }
        return resumed.held(player, swings, attacks, yaw, pitch);
    }
}
