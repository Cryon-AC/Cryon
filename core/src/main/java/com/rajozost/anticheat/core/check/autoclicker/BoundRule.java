package com.rajozost.anticheat.core.check.autoclicker;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;

/**
 * AutoClickerH: blocks of 50 intervals in a row with the same shortest and longest interval, as delays drawn between two
 * bounds make them. O(1), no allocation.
 */
final class BoundRule {

    /** Intervals per block, and the fewest ticks between its shortest and longest interval (less is D and E's case). */
    static final int BLOCK = 50;
    private static final int MIN_SPREAD = 2;
    /**
     * A longest gap above {@link #TAIL_TICKS} ticks is a bound only when the block reaches it at least {@link #TAIL_MIN}
     * times; fewer, it is a hand's hesitation (the thin tail of a smooth distribution). A drawn delay reaches its upper
     * bound again and again.
     */
    private static final int TAIL_TICKS = 4;
    private static final int TAIL_MIN = 3;
    /** Times {@code margin} blocks in a row with {@link ClickInterval#mixed} clicks, and over a break. */
    private static final double MIXED_FACTOR = 2.0D;
    private static final double LONG_FACTOR = 3.0D;

    private final SubCheck rule;
    // The open block.
    private int count;
    private int shortest;
    private int longest;
    private int longestCount;
    private boolean mixed;
    private boolean broken;
    private boolean stalled;
    /** Fewest and most ticks its intervals of unknown length may have. */
    private int unknownFewest;
    private int unknownMost;
    // The last closed one, and the blocks in a row like it: all, since a break, and since a break or a mixed click.
    private int lastShortest = -1;
    private int lastLongest = -1;
    private int run;
    private int fightRun;
    private int cleanRun;
    int longestRun;
    /** Blocks not judged: the server paused, or an interval of unknown length may lie outside their bounds. */
    long paused;
    long unknown;

    BoundRule(SubCheck rule) {
        this.rule = rule;
        openBlock();
    }

    private void openBlock() {
        count = 0;
        shortest = Integer.MAX_VALUE;
        longest = 0;
        longestCount = 0;
        unknownFewest = Integer.MAX_VALUE;
        unknownMost = -1;
    }

    /** The server paused before this click, whatever its interval. */
    void onStall() {
        stalled = true;
    }

    void onBreak() {
        cleanRun = 0;
        fightRun = 0;
        broken = true;
    }

    void add(PlayerContext player, ClickInterval i) {
        if (!i.known()) {
            unknownFewest = Math.min(unknownFewest, i.ticks);
            unknownMost = Math.max(unknownMost, i.most);
            return;
        }
        if (count == 0) {
            stalled = i.stalled;
            mixed = false;
            broken = false;
        }
        mixed |= i.eitherMixed;
        shortest = Math.min(shortest, i.ticks);
        longestCount = i.ticks > longest ? 1 : i.ticks == longest ? longestCount + 1 : longestCount;
        longest = Math.max(longest, i.ticks);
        if (++count == BLOCK) {
            closeBlock(player);
            openBlock();
        }
    }

    private void closeBlock(PlayerContext player) {
        if (unknownMost >= 0 && (unknownFewest < shortest || unknownMost > longest)) {
            // The bounds may not be the block's own. The run goes on with the next one.
            unknown++;
            return;
        }
        if (stalled) {
            // The server stood still during the block (GC, a slow tick): the target froze and jumped on the client and
            // the clicks around it are no rhythm of their own. The run starts over.
            paused++;
            run = 0;
            lastShortest = -1;
            lastLongest = -1;
            return;
        }
        boolean bounded = longest - shortest >= MIN_SPREAD && (longest <= TAIL_TICKS || longestCount >= TAIL_MIN);
        run = !bounded ? 0 : shortest == lastShortest && longest == lastLongest ? run + 1 : 1;
        fightRun = broken ? 0 : Math.min(run, fightRun + 1);
        cleanRun = broken || mixed ? 0 : Math.min(run, cleanRun + 1);
        longestRun = Math.max(longestRun, run);
        lastShortest = shortest;
        lastLongest = longest;
        CheckSettings s = rule.settings();
        if (cleanRun >= s.margin || fightRun >= MIXED_FACTOR * s.margin || run >= LONG_FACTOR * s.margin) {
            rule.failWeighted(player, 1.0D, run - s.margin + 1, String.format(
                    "%d blocks of %d click intervals in a row all between %d and %d ticks, both reached in each", run,
                    BLOCK, shortest, longest));
        } else if (run < s.margin) {
            rule.pass();
        }
    }
}
