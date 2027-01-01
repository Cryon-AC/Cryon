package com.rajozost.anticheat.core.check.autoclicker;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;

/**
 * AutoClickerH: blocks of 50 intervals in a row with the same shortest and longest interval, as delays drawn between two
 * bounds make them ({@link GapSpread}). O(1), no allocation.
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
    /**
     * A gap up to this long (ticks) belongs to the clicks, a longer one is a pause: a block whose longest gap is the
     * longest one counted ({@link ClickInterval#MAX_TICKS}) has no upper bound when such a gap was left out of it.
     */
    private static final int LEFT_OUT_TICKS = 2 * ClickInterval.MAX_TICKS;
    /** After a click at nothing the game takes none for this many ticks ({@code Minecraft.leftClickCounter}). */
    private static final int MISS_TICKS = 10;
    /** Times {@code margin} blocks in a row with {@link ClickInterval#mixed} clicks, and over a break. */
    private static final double MIXED_FACTOR = 2.0D;
    private static final double LONG_FACTOR = 3.0D;
    /**
     * Times {@code margin} blocks in a row for drawn delays whose shortest gap is 0 ticks: that is a double click, which
     * a hand has in nearly every block too, so only the longest gap says something. Not over 20 clicks a second.
     */
    private static final double DOUBLE_CLICK_FACTOR = 2.0D;
    /**
     * Blocks in a row (300 intervals) without a double click or a hesitation: no hand has them, also when they do not
     * look drawn (two fingers in turns stay between two bounds for some blocks too). The second one confirms.
     */
    private static final int BEAT_RUN = 6;
    private static final double BEAT_WEIGHT = 1.5D;
    /**
     * Blocks in a row (700 intervals) without a hesitation, whatever their shortest interval: the longest is at most
     * {@link #TAIL_TICKS}, and that of the block before or less than this many ticks above the mean. The first confirms.
     */
    private static final int CEILING_RUN = 14;
    private static final double ABOVE_MEAN = 1.4D;
    private static final double CEILING_WEIGHT = 2.5D;

    private final SubCheck rule;
    private final GapSpread spread;
    // The open block.
    private int count;
    private int sum;
    private int shortest;
    private int longest;
    private int longestCount;
    /** Bit {@code k}: an interval of {@code k} ticks; one just too long to count. */
    private int seen;
    private boolean leftOut;
    /** A gap of its shortest and one of its longest length was the clicker's own ({@link ClickInterval#read}). */
    private boolean shortestRead;
    private boolean longestRead;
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
    private int runSeen;
    /** Blocks in a row without a hesitation ({@link #CEILING_RUN}). */
    private int ceilingRun;
    int longestRun;
    /** Blocks not judged: the server paused, or an interval of unknown length may lie outside their bounds. */
    long paused;
    long unknown;

    BoundRule(SubCheck rule, GapSpread spread) {
        this.rule = rule;
        this.spread = spread;
        openBlock();
    }

    private void openBlock() {
        count = 0;
        sum = 0;
        shortest = Integer.MAX_VALUE;
        longest = 0;
        longestRead = true;
        longestCount = 0;
        seen = 0;
        leftOut = false;
        unknownFewest = Integer.MAX_VALUE;
        unknownMost = -1;
    }

    /** The server paused before this click, whatever its interval. */
    void onStall() {
        stalled = true;
    }

    /** A gap too long to count, of {@code ticks} at most. */
    void onPause(long ticks) {
        leftOut |= ticks <= LEFT_OUT_TICKS;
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
        shortestRead = i.ticks < shortest ? i.read : shortestRead || i.ticks == shortest && i.read;
        longestRead = i.ticks > longest ? i.read : longestRead || i.ticks == longest && i.read;
        shortest = Math.min(shortest, i.ticks);
        longestCount = i.ticks > longest ? 1 : i.ticks == longest ? longestCount + 1 : longestCount;
        longest = Math.max(longest, i.ticks);
        seen |= 1 << i.ticks;
        sum += i.ticks;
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
            ceilingRun = 0;
            lastShortest = -1;
            lastLongest = -1;
            return;
        }
        boolean bounded = longest - shortest >= MIN_SPREAD && (longest <= TAIL_TICKS || longestCount >= TAIL_MIN)
                && !(leftOut && longest == ClickInterval.MAX_TICKS) && shortestRead && longestRead;
        boolean ceiling = longest >= MIN_SPREAD && longest <= TAIL_TICKS && longestRead;
        boolean noHesitation = longest == lastLongest || (longest - ABOVE_MEAN) * BLOCK <= sum;
        ceilingRun = !ceiling ? 0 : noHesitation ? ceilingRun + 1 : 1;
        run = !bounded ? 0 : shortest == lastShortest && longest == lastLongest ? run + 1 : 1;
        fightRun = broken ? 0 : Math.min(run, fightRun + 1);
        cleanRun = broken || mixed ? 0 : Math.min(run, cleanRun + 1);
        runSeen = run > 1 ? runSeen | seen : seen;
        longestRun = Math.max(longestRun, run);
        lastShortest = shortest;
        lastLongest = longest;
        CheckSettings s = rule.settings();
        boolean drawn = run >= s.margin && !twoRhythms()
                && (run >= (shortest > 0 ? 1.0D : DOUBLE_CLICK_FACTOR) * s.margin && spread.drawnWide(run * BLOCK)
                || spread.fasterThanTicks(run * BLOCK));
        boolean beat = run >= BEAT_RUN && shortest > 0 && !twoRhythms();
        boolean enough = cleanRun >= s.margin || fightRun >= MIXED_FACTOR * s.margin || run >= LONG_FACTOR * s.margin;
        if (ceilingRun >= CEILING_RUN) {
            fail(player, CEILING_WEIGHT, ceilingRun, "never longer than");
        } else if (enough && (drawn || beat)) {
            fail(player, drawn ? 1.0D : BEAT_WEIGHT, run, "all between " + shortest + " and");
        } else {
            rule.pass();
        }
    }

    private void fail(PlayerContext player, double weight, int blocks, String bounds) {
        rule.failWeighted(player, weight, blocks - rule.settings().margin + 1, String.format(
                "%d blocks of %d click intervals in a row %s %d ticks", blocks, BLOCK, bounds, longest));
    }

    /**
     * No interval of the run had some length between its bounds, and the longest are long enough for a click the game
     * swallowed after a miss: they are two rhythms, a hand's beat and the same beat without those clicks. One delay drawn
     * between two bounds comes out at every length.
     */
    private boolean twoRhythms() {
        int lengths = (runSeen >> shortest) + 1;
        return longest >= MISS_TICKS && (lengths & lengths - 1) != 0;
    }
}
