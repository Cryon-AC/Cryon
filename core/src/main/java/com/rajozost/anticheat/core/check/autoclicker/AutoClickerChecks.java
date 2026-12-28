package com.rajozost.anticheat.core.check.autoclicker;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.tracking.SkippedTicks;

import java.util.function.Supplier;

/**
 * AutoClicker, judged on clicks per client tick ({@link Clicks#leftClicksThisTick()}) and the gaps between them in ticks,
 * so lag and packet bursts change nothing; {@link TickTimes} and {@link MouseReads} know the ticks a freeze or a low frame
 * rate makes. How each rule was tuned is in {@code docs/checks/autoclicker.md}.
 */
public final class AutoClickerChecks extends CheckFamily implements PlayerContext.TickListener {

    /**
     * Most skipped ticks a span of a 1.9+ client is taken to hold ({@link TickSpans#skippedBeforeTick}): it sends
     * its position at least every 20 ticks.
     */
    private static final int MAX_UNSURE_TICKS = 20;

    private final TickAnchors anchors = new TickAnchors();
    private final TickTimes times = new TickTimes();
    private final MouseReads reads = new MouseReads();
    final ClickRate rate = new ClickRate(sub(CheckType.AUTOCLICKER_A), sub(CheckType.AUTOCLICKER_C), times);
    final RhythmRule rhythm = new RhythmRule(sub(CheckType.AUTOCLICKER_B));
    final EvenRules even = new EvenRules(sub(CheckType.AUTOCLICKER_D), sub(CheckType.AUTOCLICKER_E),
            sub(CheckType.AUTOCLICKER_G), anchors);
    final BoundRule bound = new BoundRule(sub(CheckType.AUTOCLICKER_H));
    final HeldRule held = new HeldRule(sub(CheckType.AUTOCLICKER_I), times);
    final ShelfRule shelf = new ShelfRule(sub(CheckType.AUTOCLICKER_J));
    private final ClickInterval interval = new ClickInterval();

    private long ticks;
    private long clicks;
    /** Latest and earliest tick the last click may have had (they differ for a click in a span with skipped ticks). */
    private long lastClickTick = -1;
    private long lastClickEarliest = -1;
    /** Flying packets since the last click's: each is a tick of its own, so the fewest ticks between two clicks. */
    private long flyingsSinceClick;
    /** {@link TickAnchors#number} and {@link TickAnchors#floorMs} at the last click, and its arrival. */
    private long lastClickFlying;
    private int lastClickFloor;
    private long lastClickNanos;
    private boolean lastClickMixed;
    private long unsureSpans;
    private long unknownIntervals;

    public AutoClickerChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.AUTOCLICKER_A, CheckType.AUTOCLICKER_B, CheckType.AUTOCLICKER_C,
                CheckType.AUTOCLICKER_D, CheckType.AUTOCLICKER_E, CheckType.AUTOCLICKER_G, CheckType.AUTOCLICKER_H,
                CheckType.AUTOCLICKER_I, CheckType.AUTOCLICKER_J);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        anchors.arrive(nanos);
        reads.tick(nanos);
        // An attack is always a click (clickMouse), also when its swing was excluded as a dig or place swing.
        int attacks = player.clicks().attacksThisTick();
        int n = Math.max(player.clicks().leftClicksThisTick(), attacks);
        // A 1.9+ client's span since its last flying packet may hold ticks without one: its clicks may lie in any of
        // them. The rates take them spread evenly over all those ticks (never faster than they were).
        int hidden = Math.min(player.spans().skippedBeforeTick(), MAX_UNSURE_TICKS);
        long last = times.last(nanos);
        for (int k = 0; k <= hidden; k++) {
            times.add(last + (nanos - last) * (k + 1) / (hidden + 1));
            rate.tick(player, n / (hidden + 1) + (k < n % (hidden + 1) ? 1 : 0));
        }
        unsureSpans += hidden > 0 ? 1 : 0;
        ticks += hidden;
        flyingsSinceClick++;
        if (n > 0) {
            boolean mixed = n > Math.max(player.clicks().clicksThisTick(), attacks);
            clicked(player, n, ticks - hidden, mixed, nanos);
        }
        anchors.keep();
        ticks++;
    }

    /**
     * {@code n} clicks in the ticks {@code first..ticks} (one tick unless the span may hold skipped ticks). An interval
     * is measured when its length is known: as many flying packets since the last click as ticks at most. Otherwise it
     * lies between those two.
     */
    private void clicked(PlayerContext player, int n, long first, boolean mixed, long nanos) {
        clicks += n;
        boolean nextTick = false;
        ClickInterval i = interval;
        i.mixed = mixed;
        i.eitherMixed = mixed || lastClickMixed;
        i.floor = lastClickFloor;
        i.read = reads.click(flyingsSinceClick);
        int floor = anchors.floorMs();
        if (lastClickTick >= 0) {
            i.stalled = player.latency().serverPausedNanos(Math.max(lastClickNanos,
                    nanos - IntervalWindow.PAUSE_TICKS * SkippedTicks.TICK_NANOS), nanos) > 0L;
            if (i.stalled) {
                bound.onStall();
            }
            long fewest = flyingsSinceClick;
            long most = ticks - lastClickEarliest;
            if (most > fewest) {
                most = Math.min(most, fewest + anchors.skippedSince(lastClickFlying));
            }
            if (most > ClickInterval.MAX_TICKS) {
                // Taken as the longest pause it may be (a pause restarts and clears more, never less).
                pause(most);
            }
            if (fewest <= ClickInterval.MAX_TICKS) {
                feed(player, i.of((int) fewest, (int) Math.min(most, ClickInterval.MAX_TICKS + 1)));
            } else {
                rhythm.add(player, -1, true);
            }
            nextTick = fewest == 1 && most == 1 && !i.eitherMixed;
        }
        held.click(player, ticks, n, nextTick);
        // Several clicks in one tick are zero-tick intervals; in a span with skipped ticks they may lie apart.
        i.floor = floor;
        i.read = true;
        for (int k = 1; k < n; k++) {
            feed(player, i.of(0, (int) (ticks - first)));
        }
        lastClickMixed = mixed;
        lastClickTick = ticks;
        lastClickEarliest = first;
        lastClickNanos = nanos;
        lastClickFlying = anchors.number();
        lastClickFloor = floor;
        flyingsSinceClick = 0;
    }

    /** One interval within a series, for every rule that judges them. O(1), no allocation. */
    private void feed(PlayerContext player, ClickInterval i) {
        unknownIntervals += i.known() ? 0 : 1;
        bound.add(player, i);
        shelf.add(player, i);
        even.add(player, i);
        rhythm.add(player, i.known() ? i.ticks : -1, i.read);
    }

    /** A pause of {@code pause} ticks since the last click. Every window and run without a word here goes on. */
    private void pause(long pause) {
        bound.onPause(pause);
        if (pause >= IntervalWindow.BREAK_TICKS) {
            rhythm.onBreak();
            even.onBreak();
            shelf.onBreak();
            bound.onBreak();
        }
        if (pause >= IntervalWindow.PAUSE_TICKS) {
            even.onPause();
        }
    }

    /** 1.9+ spans that may have held ticks without a flying packet ({@link TickSpans#skippedBeforeTick}). */
    public long unsureSpans() {
        return unsureSpans;
    }

    /** Click intervals of unknown length (skipped ticks may lie at either end or between). */
    public long unknownIntervals() {
        return unknownIntervals;
    }

    public long clicks() {
        return clicks;
    }

    /**
     * Network thread, between two client ticks: clicks in the last second of client time, {@code current} of them in the
     * open tick. Used by the CPS cap. A client that skips idle ticks may have had up to a whole second since its last
     * flying packet, so its open clicks are never added to those before it.
     */
    public int clicksLastSecond(PlayerContext player, int current) {
        return player.skipsTicks() ? Math.max(current, rate.inEndedSecond()) : rate.inLastSecond(current);
    }

    /** Most clicks in any 20 ticks. */
    public int maxSecondClicks() {
        return rate.mostInSecond;
    }

    /** Highest average rate over 5 seconds (clicks per second). */
    public double maxWindowCps() {
        return rate.mostPerSecond;
    }
}
