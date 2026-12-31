package com.rajozost.anticheat.core.check.autototem;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.BlindTest;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/**
 * AutoTotemB: a module that keeps a totem of undying in the off hand, however long and however unevenly it waits, by keys or
 * by clicks. When a totem comes into the off hand, the client is mostly given a look-alike instead: another item with
 * the totem's picture, name and size, which does nothing when used, as a totem does. The server holds the real one, so
 * it still saves the player. A player sees a totem either way; a module that reads the item finds none and puts in another
 * ({@link ConnectionEvents#serverOffhandTotem}, {@link BlindTest}).
 *
 * <p>The first windows cost nothing: the item changes there anyway. Once a look-alike was replaced, more windows follow at
 * once ({@link Table#deal}), each with a new item in the off hand (it dips), until the client leaves look-alikes alone or it
 * is certain ({@link BlindTest#undecided}). Network thread; no allocation unless the check reports.
 */
public final class TotemBaitChecks extends CheckFamily
        implements PlayerContext.TickListener, PlayerContext.TransactionListener, PlayerContext.WindowListener,
        PlayerContext.OffhandListener {

    /** Who writes the items. */
    public interface Table {
        /** A new window: a real totem or a look-alike, drawn at random; false if there cannot be one now. */
        boolean deal();

        /** The real totem back into the client's off hand, if the server still holds one there. */
        void putBack();
    }

    /** A window ends without a refill after this long: one in the server's own packet, and one that follows a refill. */
    static final long LONG_NANOS = 5_000_000_000L;
    static final long SHORT_NANOS = 600_000_000L;
    /**
     * From a window's end, or a try that could not be, to the next, drawn anew: no refill may be under way, and a hand that
     * a mod warns must not get into the rhythm.
     */
    static final long GAP_NANOS = 700_000_000L;
    private static final long SPREAD_NANOS = 2_300_000_000L;
    /** The off hand or the hotbar has had no totem for this many tries: the fight is over. */
    static final int PATIENCE = 40;

    /** Window 0's off-hand slot, and the button of a swap with it ({@code Inventory.SLOT_OFFHAND}). */
    private static final int OFFHAND_SLOT = 45;
    private static final int OFFHAND_BUTTON = 40;
    private static final int MODE_PICKUP = 0;
    private static final int MODE_SWAP = 2;

    private final BlindTest test = new BlindTest();
    private volatile Table table;

    /** What the client was last given ({@code TOTEM_*}), 0 for something else. */
    private int given;
    /** The transaction written before it, and when the client had it (0: not yet). */
    private long after;
    private long seen;
    /** The window has no result yet. */
    private boolean open;
    /** More windows follow: when the next one may, and how many tries in a row there could be none. */
    private boolean asking;
    private long next;
    private int tries;

    public TotemBaitChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.AUTOTOTEM_B);
    }

    /** Without a table (a replay) only the windows it is told of are judged. */
    public void setTable(Table table) {
        this.table = table;
    }

    @Override
    public void onOffhandTotem(PlayerContext player, int flags, long nanos) {
        given = flags;
        open = flags != 0;
        after = player.latency().sentSequence();
        seen = 0L;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        if (seen == 0L && given != 0 && sequence > after) {
            seen = nanos;
        }
    }

    // ---- a refill of an off hand that shows a totem ----------------------------------------------------------------

    @Override
    public void onOffhandSwap(PlayerContext player, int item, long nanos) {
        if (item == ConnectionEvents.ITEM_TOTEM) {
            refilled(player, nanos);
        }
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        if (mode == MODE_SWAP && button == OFFHAND_BUTTON
                || mode == MODE_PICKUP && windowId == 0 && slot == OFFHAND_SLOT) {
            refilled(player, nanos);
        }
    }

    private void refilled(PlayerContext player, long nanos) {
        if (seen == 0L) {
            return; // on its way before the client had what it was given
        }
        if (open) {
            over(player, true, nanos);
        }
        if (is(ConnectionEvents.TOTEM_LOOKALIKE) && table != null) {
            given = 0;
            table.putBack(); // or a module would go on for as long as it lies there
        }
    }

    private boolean is(int flag) {
        return (given & flag) != 0;
    }

    // ---- windows ---------------------------------------------------------------------------------------------------

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (open && seen != 0L && is(ConnectionEvents.TOTEM_MORE)
                && nanos - seen > (is(ConnectionEvents.TOTEM_ASKED) ? SHORT_NANOS : LONG_NANOS)) {
            over(player, false, nanos);
        }
        // One nobody could answer yet, as the hotbar had no totem, gives way to one that can be.
        if (asking && (!open || !is(ConnectionEvents.TOTEM_MORE)) && nanos - next >= 0L && table != null) {
            next = nanos + gap(nanos);
            tries = table.deal() ? 0 : tries + 1;
            asking = tries < PATIENCE;
        }
    }

    /** The nanoseconds of a packet's arrival are as good as a draw. */
    private static long gap(long nanos) {
        return GAP_NANOS + (nanos * 0x9E3779B97F4A7C15L >>> 1) % SPREAD_NANOS;
    }

    private void over(PlayerContext player, boolean refilled, long nanos) {
        open = false;
        next = nanos + gap(nanos);
        int result = test.window(is(ConnectionEvents.TOTEM_LOOKALIKE), refilled,
                refilled ? nanos - seen <= SHORT_NANOS : is(ConnectionEvents.TOTEM_ASKED));
        asking = test.undecided();
        CheckSettings s = settings(CheckType.AUTOTOTEM_B);
        if (result < 0) {
            sub(CheckType.AUTOTOTEM_B).pass(s);
        } else if (result > 0 && s.enabled) {
            sub(CheckType.AUTOTOTEM_B).fail(player, s, sink, 1.0D, "put a new totem over " + test.counts()
                    + " in the off hand; no player can tell them apart");
        }
    }

    /** It wants more windows: for those a module needs real totems to refill from. */
    boolean asking() {
        return asking;
    }

    // ---- for /ac info and tests ------------------------------------------------------------------------------------

    /** Windows that ended with a result. */
    public long judged() {
        return test.windows();
    }

    /** {@link BlindTest#evidence()}. */
    public double evidence() {
        return test.evidence();
    }
}
