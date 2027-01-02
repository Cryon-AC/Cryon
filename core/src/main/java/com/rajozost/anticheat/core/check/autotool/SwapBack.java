package com.rajozost.anticheat.core.check.autotool;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.version.TickGrid;

/**
 * An item taken out for one click and put away by a macro. By hand it is a legitimate technique, as fast as the hand
 * likes. What no hand does is put the item away the same number of ticks after its click, click after click: both
 * presses are cut to ticks, so a hand whose time between them is off by 8 ms (one standard deviation) gets the same
 * number again 0.87 of the time at best, one off by 6 ms 0.90 ({@link #HAND}); a macro {@value #MODULE}.
 *
 * <p>The client ({@code Minecraft.tick}) sends a slot at the start of a tick and reads the slot keys before the clicks:
 * a slot key after the click is seen 2 ticks after it at the soonest, or with the next click. The wheel turns between
 * ticks, one slot at a time, and is seen in the very next tick. Such a fast hand loses the clicks whose tick ends too
 * late or too soon, and would look exact in those that are left, so what becomes of the others counts against a macro:
 *
 * <ul>
 *   <li>The item goes again without a click: a tick ended between its key and the click.</li>
 *   <li>The click lands with the slot next to the item, or with one the wheel passes: it turned before the click's
 *       tick. The more slots, the more often that happens ({@link #WHEEL}).</li>
 * </ul>
 *
 * <p>One hand is exact: a client can bind the item's slot to the button of the click as well (1.21.9+), and the other
 * slot's key, held down, repeats. Every click is with the item, put away 2 ticks later. Keys are read from the first
 * slot to the last, so none of these clicks is ever with a lower slot: 2 ticks only count after such a click.
 *
 * <p>One {@link Evidence}, by the item's slot. Only ticks that are certain speak for a macro ({@link TickGrid}).
 * PacketOrderC has the items put away in the tick of the click. No allocation unless it reports.
 */
final class SwapBack {

    private static final int HOTBAR = 9;
    /** Share of clicks after which the item goes in the same tick again: more than any hand's, and a macro's. */
    private static final double HAND = 0.9D;
    private static final double MODULE = 0.98D;
    /** ... in the tick after the click, by how many slots away: more than any wheel's. */
    private static final double[] WHEEL = {HAND, HAND, 0.88D, 0.78D, 0.7D};
    /** An item is taken out for a click at most so many ticks before it. */
    private static final int READY = 3;
    /** Put away later than this, it was not taken out for one click. */
    private static final int LONGEST = 20;
    /** A slot key pressed after a click is seen so many ticks after it at the soonest. */
    private static final int KEY = 2;
    private static final long TICK = 50_000_000L;
    private static final long LATE = 25_000_000L;
    /** Two ticks closer together than this ran in one frame, with the keys and clicks of both. */
    private static final long FRAME = 20_000_000L;

    private final SubCheck check;
    private final TickGrid grid;
    /** The report: the slot, the ticks, how often and of how many. */
    private final String report;
    private final Evidence evidence = Evidence.split(HOTBAR);

    // By the item's slot: the ticks from the click to the next slot (0: none yet) and that slot, and the clicks like that.
    private final int[] ticksTo = new int[HOTBAR];
    private final int[] slotTo = new int[HOTBAR];
    private final int[] same = new int[HOTBAR];
    private final int[] other = new int[HOTBAR];
    /** Slots with a click on a lower slot since their last click that counted. */
    private int lowerClicked;

    // The slot in hand: since which tick, what the client had answered by then, and its first click (0: none).
    private int slot = -1;
    private int takenFrom = -1;
    private long takenAt;
    private long takenAcked;
    private long clickedAt;
    /** It was not taken out for a click: used for something else, or taken with a click on nothing. */
    private boolean otherwise;
    private long lastClick;
    /**
     * The tick of the last click on nothing until its slot is certain, else -1: such a click sends no slot, so one its
     * key changed comes with the next tick.
     */
    private long nothingAt = -1L;

    // The last item put away, until the slot after it has stayed a tick: ticks from its click (0: none), and when.
    private int awayTicks;
    private long awayAt;
    private int awaySlot;
    private int awayTo;
    /** The ticks are certain, and neither a click nor a wheel turning on put it away: they may speak for a macro. */
    private boolean awaySure;

    private long judged;

    SwapBack(SubCheck check, TickGrid grid, String report) {
        this.check = check;
        this.grid = grid;
        this.report = report;
    }

    // ---- packets, after the grid had them --------------------------------------------------------------------------

    /** Another slot in the hand. */
    void slot(PlayerContext player, int next) {
        long now = grid.open();
        if (awayTicks != 0) {
            awaySure &= now > awayAt;
            putAway(player, clickedAt != 0L || otherwise);
        }
        if (slot >= 0 && !player.hand().serverMayHaveChangedSlotAfter(takenAcked)) {
            if (clickedAt == 0L && !otherwise && now - takenAt <= LONGEST) {
                miss(player, slot);
            } else if (clickedAt != 0L && clickedAt - takenAt <= READY && now > clickedAt
                    && now - clickedAt <= LONGEST) {
                awayTicks = (int) (now - clickedAt);
                awaySure = awayTicks > KEY || !goesOn(next);
                awaySlot = slot;
                awayTo = next;
                awayAt = now;
            }
        }
        takenFrom = slot;
        slot = next >= 0 && next < HOTBAR ? next : -1;
        takenAt = now;
        clickedAt = 0L;
        takenAcked = player.latency().ackedSequence();
        otherwise = nothingAt == now - 1L;
        nothingAt = -1L;
    }

    /** A click of the kind that is judged. */
    void click(PlayerContext player) {
        press();
        lastClick = grid.open();
        nothingAt = -1L;
        if (slot < 0) {
            return;
        }
        lowerClicked |= -2 << slot;
        for (int item = 0; item < HOTBAR; item++) {
            if (ticksTo[item] == 1 && passed(slot, item, slotTo[item])) {
                miss(player, item);
            }
        }
    }

    /** Such a click on nothing. */
    void clickOnNothing() {
        press();
        nothingAt = lastClick == grid.open() ? nothingAt : grid.open();
    }

    /** The item was used for something else. */
    void otherwise() {
        otherwise = true;
        anyClick();
    }

    private void press() {
        if (slot < 0 || clickedAt == grid.open()) {
            return;
        }
        anyClick();
        if (clickedAt == 0L) {
            clickedAt = grid.open();
        }
    }

    /** A click in the tick that put the item away: it sent the slot of that tick's key, a tick sooner than alone. */
    void anyClick() {
        awaySure &= awayTicks != 1 || awayAt != grid.open();
    }

    /** {@link TickGrid.Ticks#onTickClosed}. */
    void tickClosed(PlayerContext player, boolean idle) {
        if (nothingAt >= 0L && grid.last() - nothingAt >= READY && slot >= 0) {
            lowerClicked |= -2 << slot;
            nothingAt = -1L;
        }
        if (awayTicks == 0) {
            return;
        }
        if (grid.last() == awayAt) {
            // The button held on a block sends the slot of the tick's keys as a click does.
            boolean held = !idle && player.clicks().swungInTick();
            boolean certain = certain(awayAt - awayTicks, awayAt);
            awaySure &= !(awayTicks == 1 && held) && certain;
            if (!certain && player.skipsTicks()) {
                awayTicks = 0; // the count itself is a guess
            }
        } else if (grid.last() > awayAt) {
            putAway(player, true);
        }
    }

    /** Every tick between them is proven one tick, and they came as far apart as ticks do. */
    private boolean certain(long from, long to) {
        for (long t = from; t <= to; t++) {
            if (!grid.single(t) || t > from && grid.arrived(t) - grid.arrived(t - 1L) < FRAME) {
                return false;
            }
        }
        return grid.arrived(to) - grid.arrived(from) <= (to - from) * TICK + LATE;
    }

    // ---- judgement -------------------------------------------------------------------------------------------------

    /** {@code stayed}: the slot after the item got a click or stayed a tick, so no wheel was still on its way. */
    private void putAway(PlayerContext player, boolean stayed) {
        int item = awaySlot;
        int ticks = awayTicks;
        awayTicks = 0;
        judged++;
        if (ticksTo[item] != 0 && (!stayed || ticks != ticksTo[item] || awayTo != slotTo[item])) {
            miss(player, item);
        } else if (ticksTo[item] != 0 && awaySure && (ticks != KEY || (lowerClicked & 1 << item) != 0)) {
            lowerClicked &= ~(1 << item);
            same[item]++;
            evidence.add(item, Math.log(MODULE / hand(item)));
            settle(player, item);
        }
        if (ticksTo[item] == 0 && stayed && awaySure) {
            // From here on, these ticks: nothing speaks for others any more.
            ticksTo[item] = ticks;
            slotTo[item] = awayTo;
            same[item] = 1;
            other[item] = 0;
        }
    }

    /** What a macro does not do with {@code item}. */
    private void miss(PlayerContext player, int item) {
        if (ticksTo[item] == 0) {
            return;
        }
        other[item]++;
        if (!evidence.add(item, Math.log((1D - MODULE) / (1D - hand(item))))) {
            ticksTo[item] = 0;
        }
        settle(player, item);
    }

    /** The most a hand does what is expected of {@code item}. */
    private double hand(int item) {
        return ticksTo[item] == 1 ? WHEEL[Math.abs(turn(item, slotTo[item]))] : HAND;
    }

    /** Slots the wheel turns from one to another, the short way round. */
    private static int turn(int from, int to) {
        int by = Math.floorMod(to - from, HOTBAR);
        return by > HOTBAR / 2 ? by - HOTBAR : by;
    }

    /** The click fell on a slot in passing: the wheel turns on, the way it came. */
    private boolean goesOn(int next) {
        return takenFrom >= 0 && Integer.signum(turn(takenFrom, slot)) == Integer.signum(turn(slot, next));
    }

    /** The wheel gets to {@code slot} on its way, or it is the next one, where a click too early for it lands. */
    private static boolean passed(int slot, int from, int to) {
        int all = turn(from, to);
        int part = turn(from, slot);
        return Integer.signum(part) == Integer.signum(all) && Math.abs(part) <= Math.max(1, Math.abs(all) - 1);
    }

    private void settle(PlayerContext player, int item) {
        int result = evidence.settle();
        CheckSettings s = check.settings();
        if (result < 0) {
            check.pass(s);
        } else if (result > 0 && s.enabled) {
            check.fail(player, 1.0D, String.format(report, item + 1, ticksTo[item], same[item], same[item] + other[item]));
        }
    }

    /** Items taken out for a click and put away again (tests). */
    long judged() {
        return judged;
    }
}
