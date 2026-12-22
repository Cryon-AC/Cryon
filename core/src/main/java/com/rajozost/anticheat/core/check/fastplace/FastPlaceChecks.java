package com.rajozost.anticheat.core.check.fastplace;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.tracking.SkipClock;

import java.util.function.Supplier;

/**
 * FastPlaceA, FastPlaceB and FastPlaceC: right clicks a 1.8.9 client cannot send. See {@code docs/checks/fastplace.md}.
 *
 * <p>The client handles right clicks in {@code Minecraft.runTick()}: it picks the block under the crosshair once
 * ({@code getMouseOver(1.0F)}, "pick"), then calls {@code rightClickMouse()} once per mouse press of the tick and, while
 * the button is held, once more when {@code rightClickDelayTimer} is 0. Every call sets the timer to 4 and the timer
 * counts down once per tick, so a held button clicks every 4th tick. With an item in the hand every call sends exactly
 * one {@code C08}: with a face when the pick is a block, face 255 when it is air (and a face-255 {@code C08} right
 * after the block one when the block click did nothing). The flying packet of the tick is sent after the clicks, so
 * the {@code C08}s between two tick-ending flying packets are one tick's clicks.
 *
 * <p>FastPlaceA and C count "click ticks": ticks with a block click, or with a face-255 click of an item that does
 * nothing when used (a block, a snowball: {@link ConnectionEvents#USE_NONE}). Air under the crosshair while bridging
 * therefore does not break a run. Cadence is judged after the tick ends. A second press in one tick (a second block click, or a face-255 click that does not
 * directly follow a block click) ends the run: fast clickers do that, a held button cannot. Clicks of a sword, bow or
 * food end the run too (blocking and eating are judged by other checks).
 * <ul>
 *   <li><b>FastPlaceA</b>: click ticks exactly one tick apart, {@value #STREAK} times in a row (FastPlace delay
 *       0).</li>
 *   <li><b>FastPlaceB</b>: two block clicks in one tick at different blocks, faces or cursor points. One tick's clicks
 *       all use the same pick (Scaffold/multi-place). Exact, no timing.</li>
 *   <li><b>FastPlaceC</b>: click ticks exactly 2 ticks apart {@value #STREAK_2} times in a row, or exactly 3 ticks
 *       apart {@value #STREAK_3} times in a row (FastPlace delay 1-2 with the button held, for 1-2 seconds). The
 *       longest equal runs of legit clicking in the corpus are 11 and 9; a simulated steady clicker with 25 ms
 *       jitter per press reaches 20, so the streaks keep room for a practised bridger.</li>
 * </ul>
 * Ticks are counted from flying packets, so lag and packet bursts do not change a cadence. A span in which the client
 * may have looked through another entity (S43, no flying packets) ends every run.
 *
 * <p>1.9+ clients ({@code docs/CLIENT-1.9.md}) click the same way: one pick at the start of the tick, a press per
 * {@code startUseItem()} call, the held repeat after 4 ticks, the flying packet after the clicks. ViaVersion turns the
 * main hand's {@code USE_ITEM_ON} into the block {@code C08}, drops the off hand's, and turns every {@code USE_ITEM}
 * into a face-255 {@code C08}. A client that skips idle ticks ({@link PlayerContext#tickGap}) may send the clicks of
 * several ticks between two flying packets: another target in the same span must come from another tick, so it uses one
 * of the ticks the client can have skipped ({@link SkipClock}), and fails FastPlaceB when none is left. Such a tick
 * counts for the cadence like any other. An interval that may hold another skipped tick uses that tick and does not
 * count; it ends the run unless it may have FastPlaceC's length. Judged as the clicks arrive, so a client that sends no
 * flying packets is judged too. O(1) per packet, no allocation until a report.
 */
public final class FastPlaceChecks implements PlayerContext.PlaceListener, PlayerContext.TickListener,
        PlayerContext.ItemUseListener {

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

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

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

    private final SubCheck[] checks = SubCheck.of(TYPES);

    public FastPlaceChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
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
            CheckSettings s = config.get().get(CheckType.FASTPLACE_A);
            if (s.enabled && run >= STREAK + (int) Math.round(s.margin)) {
                fail(player, A, s, run, String.format("%d clicks in a row one tick apart (held: 4 ticks)", run + 1));
            }
            return;
        }
        CheckSettings s = config.get().get(CheckType.FASTPLACE_C);
        int streak = (gap == 2 ? STREAK_2 : STREAK_3) + (int) Math.round(s.margin);
        if (s.enabled && run >= streak) {
            fail(player, C, s, run * FULL_WEIGHT_AT / streak, String.format(
                    "%d clicks in a row exactly %d ticks apart (held: 4 ticks)", run + 1, gap));
        }
    }

    private void endRun() {
        if (run > 0) {
            int i = interval == 1 ? A : C;
            pass(i, config.get().get(i == A ? CheckType.FASTPLACE_A : CheckType.FASTPLACE_C));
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
        CheckSettings s = config.get().get(CheckType.FASTPLACE_B);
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

    private static final CheckType[] TYPES = {CheckType.FASTPLACE_A, CheckType.FASTPLACE_B, CheckType.FASTPLACE_C};

    private static int index(CheckType type) {
        for (int i = 0; i < TYPES.length; i++) {
            if (TYPES[i] == type) {
                return i;
            }
        }
        throw new IllegalArgumentException(type.id() + " is not a FastPlace check");
    }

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

    public double buffer(CheckType type) {
        return checks[index(type)].buffer();
    }

    public int violations(CheckType type) {
        return checks[index(type)].violations();
    }

    public long failures(CheckType type) {
        return checks[index(type)].failures();
    }
}
