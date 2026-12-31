package com.rajozost.anticheat.core.check.refill;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;

import java.util.function.Supplier;

/**
 * RefillD: refills that all take the same time, from the inventory key to the first click, from click to click and from the
 * last click to the close. A hand's way in and way out differ from refill to refill, however even its clicks are, or
 * those of a clicker it holds. Clients that send {@code C16} and a packet every tick. See {@code docs/checks/refill.md}.
 */
public final class RefillPatternChecks extends CheckFamily implements PlayerContext.WindowListener,
        PlayerContext.TickListener {

    private static final int OWN_INVENTORY = 0;
    private static final int FIRST_SLOT = 9;
    private static final int LAST_SLOT = 35;
    private static final int MODE_SHIFT = 1;
    private static final int MODE_NUMBER_KEY = 2;
    private static final int EMPTY = -1;
    /** Fewer clicks say little about their beat. */
    private static final int CLICKS = 3;
    /** A first click sooner than this many ticks may be two fingers one after the other: as even as a module's. */
    private static final int LOOKED = 4;
    /** A refill that took longer from one step to the next was no refill in one go. */
    private static final int LONGEST = 40;

    private static final int EXACT = 0;
    private static final int NEAR = 1;
    /** Shares of refills as the one before: a module's, and more than any hand's. */
    private static final double MODULE = 0.95D;
    private static final double HAND_EXACT = 0.35D;
    private static final double HAND_NEAR = 0.60D;

    private final SubCheck check = sub(CheckType.REFILL_D);
    private final Evidence evidence = new Evidence(2);
    /** Ticks to the first click and from click to click, equal every time; or all three steps within two ticks. */
    private final Band exactFirst = new Band(0);
    private final Band exactGap = new Band(0);
    private final Band nearFirst = new Band(1);
    private final Band nearGap = new Band(1);
    private final Band nearClose = new Band(1);

    private int tick;
    /** The tick the inventory opened in, or -1 when none is open or it is not judged. */
    private int opened = -1;
    private int first;
    private int last;
    private int lastSlot;
    private int clicks;
    private int shortest;
    private int longest;
    /** A click moved nothing or hit one slot twice: no module's. */
    private boolean wasted;
    private int alike;

    public RefillPatternChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.REFILL_D);
    }

    @Override
    public void onOpenInventory(PlayerContext player, long nanos) {
        opened = player.skipsTicks() || player.gameMode().possibly(GameModeTracker.CREATIVE) ? -1 : tick;
        clicks = 0;
        lastSlot = -1;
        shortest = Integer.MAX_VALUE;
        longest = 0;
        wasted = false;
    }

    @Override
    public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
        opened = -1;
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        if (opened < 0 || windowId != OWN_INVENTORY) {
            return;
        }
        if (mode != MODE_SHIFT && mode != MODE_NUMBER_KEY || slot < FIRST_SLOT || slot > LAST_SLOT) {
            // Something else than a refill.
            opened = -1;
            return;
        }
        wasted |= slot == lastSlot || mode == MODE_SHIFT && player.window().clickedItem() == EMPTY;
        if (clicks++ == 0) {
            first = tick - opened;
        } else {
            shortest = Math.min(shortest, tick - last);
            longest = Math.max(longest, tick - last);
        }
        last = tick;
        lastSlot = slot;
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        int close = tick - last;
        if (opened >= 0 && !fromServer && clicks >= CLICKS && first >= LOOKED && first <= LONGEST && longest <= LONGEST
                && close <= LONGEST) {
            judge(player, close);
        }
        opened = -1;
    }

    private void judge(PlayerContext player, int close) {
        CheckSettings s = check.settings();
        // Every band takes the refill, also where another one already tells it apart.
        boolean exact = exactFirst.takes(first, first) & exactGap.takes(shortest, longest) & !wasted;
        boolean near = nearFirst.takes(first, first) & nearGap.takes(shortest, longest) & nearClose.takes(close, close)
                & !wasted;
        alike = near || exact ? alike + 1 : 0;
        evidence.add(EXACT, exact ? Math.log(MODULE / HAND_EXACT) : Math.log((1D - MODULE) / (1D - HAND_EXACT)));
        evidence.add(NEAR, near ? Math.log(MODULE / HAND_NEAR) : Math.log((1D - MODULE) / (1D - HAND_NEAR)));
        int result = evidence.settle();
        if (result < 0) {
            check.pass(s);
        } else if (result > 0 && s.enabled) {
            check.fail(player, s, sink, 1.0D, String.format("%d refills in a row with the same times: first click after"
                    + " %d ticks, then one every %d-%d, closed after %d", alike, first, shortest, longest, close));
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        tick++;
    }

    /** What speaks against a hand, reported from {@code Evidence.FIRST} on. */
    public double patternEvidence() {
        return evidence.value();
    }

    /** The values all refills since the last one apart had, never more than {@link #width} ticks from each other. */
    private static final class Band {

        private final int width;
        private int low = Integer.MAX_VALUE;
        private int high = Integer.MIN_VALUE;

        private Band(int width) {
            this.width = width;
        }

        /** False when {@code from} to {@code to} does not fit, and the band starts over with them. */
        private boolean takes(int from, int to) {
            int least = Math.min(low, from);
            int most = Math.max(high, to);
            boolean fits = high >= low && most - least <= width;
            low = fits ? least : from;
            high = fits ? most : to;
            return fits;
        }
    }
}
