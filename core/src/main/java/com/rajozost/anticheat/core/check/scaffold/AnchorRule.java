package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.ClickedBlocks;
import com.rajozost.anticheat.core.check.SubCheck;

/**
 * ScaffoldE: the same point of every new block. Compares a click with the previous one on the same face: if the previous
 * look, cast from this click's eye, misses this click's 1/16 cell by {@link #SHIFT} or more, the aim had to move to hit
 * the point it hit. A human lands on another point; aim computed to a fixed point of the block (centre, corner, edge)
 * lands on the same, to {@link #EXACT} (the hit point of the candidate ray ScaffoldB found, on the face's plane; from
 * 1.11 on the one the click names, {@link PointClicks}). The
 * cell alone is not enough: a hand aiming at a face's centre (a cell corner) or held in a narrow band by the sneak edge
 * and a steep pitch lands on a few cells only. O(1), no allocation.
 */
final class AnchorRule {

    /** The previous click's look from this eye misses this click's 1/16 cell by at least this (blocks). */
    static final double SHIFT = 3.0D / 16.0D;
    /** Two hit points (block-relative, on the face) are the same point within this (blocks, per axis). */
    private static final double EXACT = 0.002D;
    /** Clicks further apart than this (ticks) start a new chain. */
    private static final int GAP = 20;
    /** Judged repeats in a row before a repeat is evidence (the third click on the same cell). */
    private static final int RUN = 2;

    private final SubCheck rule;
    // The last click with a known look.
    private boolean valid;
    private int face;
    private long tick;
    private final double[] look = new double[3];
    private final double[] point = new double[3];
    /** Judged clicks in a row (aim moved) that landed on the previous click's point. */
    private int run;
    long judged;

    AnchorRule(SubCheck rule) {
        this.rule = rule;
    }

    /** A click whose look, eye or face is not certain, or a turn that may not be the player's: no chain across it. */
    void reset() {
        valid = false;
        run = 0;
    }

    /** A click with {@link FaceClick#point} found, in the client's tick {@code now}. */
    void click(PlayerContext player, FaceClick click, long now) {
        CheckSettings s = rule.settings();
        boolean chained = valid && face == click.face && now - tick <= GAP;
        boolean same = chained && samePoint(click);
        double shift = chained ? click.miss(look) - click.slack - s.margin : 0.0D;
        keep(click, now);
        if (!chained || !s.enabled) {
            run = 0;
            return;
        }
        if (!same) {
            run = 0;
        }
        if (shift < SHIFT) {
            return; // the old look still lands in or next to this cell: no aim was needed
        }
        judged++;
        if (!same) {
            rule.pass();
            return;
        }
        if (++run < RUN) {
            return; // one repeat of a point after moving the aim is chance
        }
        rule.failWeighted(player, 1.0D, shift, String.format("hit point %.3f,%.3f of %s face again at %d,%d,%d "
                        + "(%d clicks in a row); the last look lands %.2f away from here",
                point[click.axis() == 2 ? 1 : 2], point[click.axis() == 0 ? 1 : 0], ClickedBlocks.faceName(face),
                click.block[2], click.block[0], click.block[1], run + 1, shift + click.slack + s.margin));
    }

    /** The click hit the last one's point: along the two axes of the face. */
    private boolean samePoint(FaceClick click) {
        for (int axis = 0; axis < 3; axis++) {
            if (axis != click.axis() && !(Math.abs(click.point[axis] - point[axis]) <= EXACT)) {
                return false;
            }
        }
        return true;
    }

    private void keep(FaceClick click, long now) {
        valid = true;
        tick = now;
        face = click.face;
        System.arraycopy(click.look, 0, look, 0, 3);
        System.arraycopy(click.point, 0, point, 0, 3);
    }
}
