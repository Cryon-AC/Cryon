package com.rajozost.anticheat.core.check.autotool;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.fastbreak.BreakSpeed;
import com.rajozost.anticheat.core.self.GameModeTracker;

import java.util.function.Supplier;

/**
 * AutoToolA: the hotbar switched to the tool for the block in the very tick digging started, dig after dig. See
 * {@code docs/checks/autotool.md}.
 *
 * <p>The 1.8.9 client sends {@code C09} from {@code syncCurrentPlayItem} right before the {@code C07} START of a click
 * when the number key (or scroll) came in the same tick; a hand mostly picks the tool a tick or more before it clicks.
 * AutoTool hooks the dig start and switches in that tick every time. Judged are fresh starts (no {@code ABORT} in the
 * same tick: switching while holding the button on a block aborts and restarts it) that came with a slot change in the
 * last {@value #RECENT_TICKS} ticks; a start counts as "switched in the same tick" only when the item dug with breaks
 * the block faster than a hand. {@value #STREAK} such starts in a row fail, every further one too; one start whose
 * switch came earlier ends the streak. Corpus and archive: legit maximum 1 in a row (33 switched digs). O(1) per
 * packet, no allocation unless it reports.
 */
public final class AutoToolChecks implements PlayerContext.FlagListener, PlayerContext.DigListener,
        PlayerContext.TickListener {

    /** Same-tick switched digs in a row that fail (before the margin); legit traces at most 1. */
    static final int STREAK = 2;
    /** A slot change at most this many ticks before a start makes it a "switched" dig. */
    static final int RECENT_TICKS = 20;
    private static final long NEVER = Long.MIN_VALUE / 2;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck sub = new SubCheck(CheckType.AUTOTOOL_A);

    private long tick;
    private int slot = -1;
    private long switchTick = NEVER;
    private boolean switchedThisTick;
    private boolean abortThisTick;
    private boolean pendingStart;
    private int streak;
    private int longestStreak;
    private long judged;

    public AutoToolChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause != PlayerContext.FlagCause.HELD_ITEM || player.slotRepeated()) {
            return;
        }
        int s = player.slotPacket();
        if (s < 0 || s > 8 || s == slot) {
            return;
        }
        slot = s;
        switchedThisTick = true;
        switchTick = tick;
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        if (action == ConnectionEvents.DIG_ABORT) {
            abortThisTick = true;
        } else if (action == ConnectionEvents.DIG_START) {
            pendingStart = !abortThisTick;
        }
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        if (!pendingStart) {
            return;
        }
        pendingStart = false;
        if (tick - switchTick > RECENT_TICKS || blockId < 0
                || player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.AUTOTOOL_A);
        if (!s.enabled) {
            return;
        }
        boolean tool = BreakSpeed.damage(blockId, itemId, efficiency) > BreakSpeed.damage(blockId, 0, 0);
        if (!switchedThisTick || !tool) {
            // Picked a tick or more before the click, or switched to something that is no tool for this block.
            streak = 0;
            judged++;
            sub.pass(s);
            return;
        }
        judged++;
        streak++;
        longestStreak = Math.max(longestStreak, streak);
        int limit = STREAK + (int) s.margin;
        if (streak >= limit) {
            sub.fail(player, s, sink, 0.0D, String.format(
                    "switched to the tool (item %d for block %d) in the tick it started digging, %d digs in a row",
                    itemId, blockId, streak));
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        tick++;
        switchedThisTick = false;
        abortThisTick = false;
        pendingStart = false;
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    public static boolean judges(CheckType type) {
        return type == CheckType.AUTOTOOL_A;
    }

    public long judged() {
        return judged;
    }

    public int longestStreak() {
        return longestStreak;
    }

    public long failures() {
        return sub.failures();
    }

    public int violations() {
        return sub.violations();
    }

    public double buffer() {
        return sub.buffer();
    }
}
