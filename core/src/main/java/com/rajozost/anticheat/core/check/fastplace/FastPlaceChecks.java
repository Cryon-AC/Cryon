package com.rajozost.anticheat.core.check.fastplace;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.tracking.SkipClock;

import java.util.function.Supplier;

/**
 * FastPlace: right clicks the client cannot send. It picks one block per tick and a held button clicks every 4th tick;
 * see {@code docs/checks/fastplace.md}.
 * <ul>
 *   <li>A: {@value #STREAK} click ticks in a row one tick apart</li>
 *   <li>B: two block clicks in one tick at different targets. Exact</li>
 *   <li>C: {@value #STREAK_2} in a row 2 ticks apart, or {@value #STREAK_3} in a row 3 ticks apart</li>
 * </ul>
 * A click tick has a block click, or a face-255 click of an item that does nothing
 * ({@link ConnectionEvents#USE_NONE}: air under a bridge). A second press in a tick, or a sword, bow or food, ends the
 * run: a held button does not do that. A client that skips idle ticks spends one of those it can have skipped
 * ({@link SkipClock}) on every further target. O(1) per packet; allocates only when it reports.
 */
public final class FastPlaceChecks extends CheckFamily implements PlayerContext.PlaceListener,
        PlayerContext.TickListener, PlayerContext.ItemUseListener {

    /** One-tick intervals in a row from which FastPlaceA fails (plus the setting's margin, rounded). */
    public static final int STREAK = 8;
    /** Two-tick intervals in a row from which FastPlaceC fails (plus margin). */
    public static final int STREAK_2 = 24;
    /** Three-tick intervals in a row from which FastPlaceC fails (plus margin). */
    public static final int STREAK_3 = 22;
    /** Run length at which a failure gets the full weight of 2. */
    private static final double FULL_WEIGHT_AT = 2.0D * STREAK;

    private static final int A = 0;
    private static final int B = 1;
    private static final int C = 2;

    /** Tick-ending flying packets seen; clicks before the next one belong to tick {@code ticks}. */
    private long ticks;

    // FastPlaceA/C: the cadence of click ticks.
    private long lastClickTick = Long.MIN_VALUE;
    /** True while the last C08 of this tick was a block click (its own face-255 follow-up is not a second press). */
    private boolean blockClickLast;
    /** 0: empty, 1: one placing press, 2: multiple presses or a non-placing use. */
    private int clickCount;
    private long interval;
    private int run;
    /** {@link #clickCount} before the last press. */
    private int clicksBefore;
    private long clickNanos;
    /** A client that skips ticks: those its clicks used, and how many were left at the tick's first press. */
    private final SkipClock skips = new SkipClock();
    private int skipsAtClick;
    private final int[] longestRuns = new int[4];
    private long judged;

    // FastPlaceB: the first target of this tick.
    private int pendingFace = -1;
    private long targetTick = Long.MIN_VALUE;
    private int targetX;
    private int targetY;
    private int targetZ;
    private int targetFace;
    private int targetCursor;
    private long targets;

    public FastPlaceChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.FASTPLACE_A, CheckType.FASTPLACE_B, CheckType.FASTPLACE_C);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean skipping = player.skipsTicks();
        if (player.cameraAwayThisTick()) {
            // Clicks of many ticks may have arrived without flying packets between them.
            endRun();
            lastClickTick = Long.MIN_VALUE;
            targetTick = Long.MIN_VALUE;
            clickCount = 0;
        }
        endTick(player, skipping ? skips.most(player, nanos) : 0);
        if (skipping) {
            skips.settle(player);
        }
    }

    /**
     * A tick is over: at its flying packet, or at a click that must come from a later one. The client can have skipped
     * {@code left} more ticks by then.
     */
    private void endTick(PlayerContext player, int left) {
        if (clickCount > 1) {
            endRun();
            lastClickTick = Long.MIN_VALUE;
        } else if (clickCount == 1) {
            // A second press of this tick may invalidate the evidence, so judge only the complete tick.
            click(player, Math.min(left, skipsAtClick));
        }
        ticks++;
        clickCount = 0;
        blockClickLast = false;
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        pendingFace = face;
        clickNanos = nanos;
        if (clickCount == 0 && player.skipsTicks()) {
            skipsAtClick = skips.mostAt(player, nanos);
        }
        recordClick();
        blockClickLast = true;
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        if (kind != ConnectionEvents.USE_NONE) {
            // A sword, bow or food (or an older trace that does not say): not a placing click.
            clickCount = 2;
            blockClickLast = false;
            return;
        }
        if (blockClickLast) {
            // The same rightClickMouse() call: the block click did nothing, so the item was used too.
            blockClickLast = false;
            return;
        }
        if (clickCount == 0) {
            // Its time is not known: every skipped tick up to the end of its tick may lie before it.
            skipsAtClick = Integer.MAX_VALUE;
        }
        recordClick();
        blockClickLast = false;
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
    }

    private void recordClick() {
        judged++;
        clicksBefore = clickCount;
        if (clickCount < 2) {
            clickCount++;
        }
    }

    private void click(PlayerContext player, int left) {
        if (lastClickTick == Long.MIN_VALUE) {
            lastClickTick = ticks;
            return;
        }
        long gap = ticks - lastClickTick;
        lastClickTick = ticks;
        if (gap <= 3 && left > 0) {
            // The client may have skipped a tick since the last click: the interval is not known and uses that tick up.
            if (interval >= 2 && gap <= interval && interval <= gap + left) {
                // It may fit FastPlaceC's run: that goes on, without counting it.
                skips.take(Math.max(1, (int) (interval - gap)));
            } else {
                skips.take(1);
                endRun();
            }
            return;
        }
        if (gap > 3) {
            // A gap a held vanilla button gives too: the run ends.
            endRun();
            return;
        }
        if (gap != interval) {
            endRun();
            interval = gap;
        }
        run++;
        if (run > longestRuns[(int) gap]) {
            longestRuns[(int) gap] = run;
        }
        if (gap == 1) {
            CheckSettings s = settings(CheckType.FASTPLACE_A);
            if (s.enabled && run >= STREAK + (int) Math.round(s.margin)) {
                fail(player, A, s, run, String.format("%d clicks in a row one tick apart (held: 4 ticks)", run + 1));
            }
            return;
        }
        CheckSettings s = settings(CheckType.FASTPLACE_C);
        int streak = (gap == 2 ? STREAK_2 : STREAK_3) + (int) Math.round(s.margin);
        if (s.enabled && run >= streak) {
            fail(player, C, s, run * FULL_WEIGHT_AT / streak, String.format(
                    "%d clicks in a row exactly %d ticks apart (held: 4 ticks)", run + 1, gap));
        }
    }

    private void endRun() {
        if (run > 0) {
            int i = interval == 1 ? A : C;
            pass(i, settings(i == A ? CheckType.FASTPLACE_A : CheckType.FASTPLACE_C));
        }
        run = 0;
        interval = 0;
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        int face = pendingFace;
        pendingFace = -1;
        if (face < 0) {
            return;
        }
        int cursor = (cursorX & 0xFF) << 16 | (cursorY & 0xFF) << 8 | (cursorZ & 0xFF);
        if (targetTick != ticks) {
            targetTick = ticks;
            targetX = x;
            targetY = y;
            targetZ = z;
            targetFace = face;
            targetCursor = cursor;
            return;
        }
        targets++;
        boolean same = x == targetX && y == targetY && z == targetZ && face == targetFace && cursor == targetCursor;
        if (!same && player.skipsTicks() && skips.mostAt(player, clickNanos) > 0) {
            // Another pick: the click of a later tick, the ones before it had no flying packet.
            skips.take(1);
            clickCount = clicksBefore;
            endTick(player, skips.mostAt(player, clickNanos));
            clickCount = 1;
            blockClickLast = true;
            skipsAtClick = skips.mostAt(player, clickNanos);
            targetTick = ticks;
            targetX = x;
            targetY = y;
            targetZ = z;
            targetFace = face;
            targetCursor = cursor;
            return;
        }
        CheckSettings s = settings(CheckType.FASTPLACE_B);
        if (same) {
            pass(B, s);
            return;
        }
        if (!s.enabled) {
            return;
        }
        fail(player, B, s, FULL_WEIGHT_AT, String.format("clicked %d,%d,%d face %d after %d,%d,%d face %d in one tick",
                x, y, z, face, targetX, targetY, targetZ, targetFace));
    }

    private void pass(int i, CheckSettings s) {
        checks[i].pass(s);
    }

    private void fail(PlayerContext player, int i, CheckSettings s, double magnitude, String detail) {
        checks[i].failWeighted(player, s, sink, 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT), magnitude, detail);
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.FASTPLACE_A || type == CheckType.FASTPLACE_B || type == CheckType.FASTPLACE_C;
    }

    /** Clicks judged by FastPlaceA/C (block clicks and placing-item uses). */
    public long judged() {
        return judged;
    }

    /** Block clicks FastPlaceB compared with an earlier click of the same tick. */
    public long sameTickClicks() {
        return targets;
    }

    /** Longest run of one-tick intervals seen. */
    public int longestRun() {
        return longestRuns[1];
    }

    /** Longest run of equal {@code ticks}-tick intervals seen (1-3). */
    public int longestRun(int ticks) {
        return longestRuns[ticks];
    }
}
