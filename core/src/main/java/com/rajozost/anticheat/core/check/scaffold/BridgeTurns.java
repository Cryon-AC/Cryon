package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;

/**
 * ScaffoldD's second rule: a bridge built block after block straight backwards at walking speed, from the ground and
 * without shift, where every block's click hit its face only with the pitch the client turned to in that click's own
 * tick. No allocation.
 *
 * <p>Walking off an edge without shift leaves about 1.4 ticks before the player falls. With one look held still, the
 * face below the edge is under the crosshair for at most 0.115 blocks of that walk, and the edge comes 0.08 blocks later
 * in the stride with each block, so a held look places at most two blocks in a row this way. A module turns to each
 * block in the tick it clicks; a hand would need to turn onto every face in the one tick it can be hit.
 */
final class BridgeTurns {

    /** Blocks per tick along the clicked face's normal in the tick before the click (walking: 0.216, a fresh start 0.2 in its 5th tick). */
    static final double WALKING = 0.2D;
    /** Bridge blocks in a row, each turned onto in its click's tick, from which each such block fails. */
    static final int RUN = 8;
    /** Most ticks between two blocks of one run. */
    static final long MAX_GAP = 40L;
    /** Against ScaffoldD's threshold (2.5): the run's 8th block fails, its 9th confirms. */
    static final double WEIGHT = 1.25D;

    private final SubCheck check;
    private int run;
    private long last = Long.MIN_VALUE / 2L;
    /** Bridge blocks judged: placed from the ground without shift while walking off the edge. */
    long judged;
    /** Of those, hit only with the pitch of the click's tick; and the longest run of them. */
    long turnedBlocks;
    int longest;

    BridgeTurns(SubCheck check) {
        this.check = check;
    }

    SubCheck check() {
        return check;
    }

    void reset() {
        run = 0;
    }

    /**
     * A click on a side face of the block the feet stand level with, in tick {@code tick}. {@code walked}: placed from the
     * ground, upright, without a skipped tick, and walked at least {@link #WALKING} off the face in the tick before.
     * {@code turned}: only the pitch of the click's tick ({@code toPitch}, from {@code fromPitch}) meets the face.
     */
    void bridgeBlock(PlayerContext player, long tick, boolean walked, boolean turned, double speed, float fromPitch,
                     float toPitch) {
        if (tick == last) {
            return; // one block per tick: a second click in the tick used the same pick
        }
        if (tick - last > MAX_GAP) {
            run = 0;
        }
        last = tick;
        if (!walked) {
            run = 0;
            return;
        }
        judged++;
        CheckSettings s = check.settings();
        if (!turned || !s.enabled) {
            run = 0;
            check.pass();
            return;
        }
        turnedBlocks++;
        run++;
        longest = Math.max(longest, run);
        if (run >= RUN) {
            check.failWeighted(player, WEIGHT, run, String.format("bridged %d blocks in a row walking off their edges "
                    + "without shift, each hit only by a pitch turn in its click's tick (%.1f to %.1f, %.2f b/t)", run,
                    fromPitch, toPitch, speed));
        }
    }
}
