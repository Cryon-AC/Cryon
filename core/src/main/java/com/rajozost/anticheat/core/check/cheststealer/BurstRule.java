package com.rajozost.anticheat.core.check.cheststealer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;

/** ChestStealerB: more slots shift-clicked in one tick than a hand can. See {@code docs/checks/cheststealer.md}. */
final class BurstRule {

    /** Fewest distinct shift-clicked slots in one tick that fail ChestStealerB (before the margin). */
    static final int BURST_SLOTS = 4;
    /**
     * As many where the ticks before and after took slots too: a mouse that flicks over the window with a mod
     * that takes each slot it passes (Mouse Tweaks) is spread over ticks, a stealer without delay is not.
     */
    private static final int SWEEP_SLOTS = 8;
    /** A frame that hung reads all its presses at once: one more slot for each of these ms, {@link #HUNG_SLOTS} at most. */
    private static final long HUNG_NANOS = 50_000_000L;
    private static final int HUNG_SLOTS = 10;

    private final SubCheck burst;
    private final ViolationSink sink;
    /** Distinct slots shift-clicked in the tick before, and in the one before that. */
    private int slotsBefore;
    private int slotsEarlier;
    /** The tick before took this many over the limit and waits for the tick after it, or 0; its slots and release. */
    private int over;
    private int overSlots;
    private int overReleased;
    private long lastTickNanos = Long.MAX_VALUE;

    BurstRule(SubCheck burst, ViolationSink sink) {
        this.burst = burst;
        this.sink = sink;
    }

    /**
     * {@code count} slots of the tick beside a release of {@code released}, {@code clicked} with it;
     * {@code known}: it was one tick, seen from the player's own eyes.
     */
    void tick(PlayerContext player, CheckSettings s, int count, int released, int clicked, boolean known, long nanos) {
        int hung = (int) Math.min(HUNG_SLOTS, Math.max(0L, nanos - lastTickNanos - HUNG_NANOS) / HUNG_NANOS);
        lastTickNanos = nanos;
        if (over > 0 && slotsEarlier + clicked == 0 && s.enabled) {
            fail(player, s, over, overSlots, overReleased);
        }
        over = 0;
        slotsEarlier = slotsBefore;
        slotsBefore = clicked;
        if (!known || !s.enabled || count < 2) {
            return;
        }
        int limit = BURST_SLOTS + (int) s.margin + hung;
        int sweep = limit + SWEEP_SLOTS - BURST_SLOTS;
        if (count >= sweep) {
            fail(player, s, count - limit + 1, count, released);
        } else if (count < limit) {
            burst.pass(s);
        } else {
            over = count - limit + 1;
            overSlots = count;
            overReleased = released;
        }
    }

    private void fail(PlayerContext player, CheckSettings s, int magnitude, int count, int released) {
        burst.fail(player, s, sink, magnitude, released == 0
                ? String.format("shift-clicked %d%s different slots in one tick", count,
                        count == ChestStealerChecks.TICK_CLICKS ? "+" : "")
                : String.format("shift-clicked %d different slots in one tick besides a release of %d", count, released));
    }
}
