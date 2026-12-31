package com.rajozost.anticheat.core.check.autototem;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.Surprises;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/**
 * AutoTotemB: a module that keeps a totem of undying in the off hand, however long and however unevenly it waits, by keys or
 * by clicks. When a totem comes into the off hand, the client is mostly given a look-alike instead: another item with
 * the totem's picture, name and size, which does nothing when used, as a totem does. The server holds the real one, so
 * it still saves the player. A player sees a totem either way; a module that reads the item finds none and puts in another
 * ({@link ConnectionEvents#serverOffhandTotem}).
 *
 * <p>Those look-alikes cost nothing: the item changes there anyway. They only say whom to ask. Whoever puts a totem over one
 * is dealt more of them, each at a moment nobody can foresee ({@link Table#deal}; the off hand dips), until it leaves one
 * alone or it is certain ({@link Surprises}). Network thread; no allocation unless the check reports.
 */
public final class TotemBaitChecks extends CheckFamily
        implements PlayerContext.TickListener, PlayerContext.TransactionListener, PlayerContext.WindowListener,
        PlayerContext.OffhandListener {

    /** Share of look-alikes among the totems that come into the off hand. */
    public static final double FAKES = 0.75D;

    /** Who writes the items. */
    public interface Table {
        /** A look-alike into the client's off hand; false if there cannot be one now. */
        boolean deal();

        /** The real totem back into the client's off hand, if the server still holds one there. */
        void putBack();
    }

    /** A look-alike that came by itself speaks for a module when it is replaced within so many ticks. */
    private static final int ANSWER = 100;
    /**
     * Ticks with the real totem before the next deal is drawn: whatever the client still sent about the look-alike came
     * before. After a click in a window nothing can be written for a while.
     */
    static final int SETTLE = 2;
    private static final int CLICKED = 12;
    /** The off hand or the hotbar has had no totem for this many tries: the fight is over. */
    private static final int PATIENCE = 40;
    /** So many deals without a report will not lead to one: then the spare totems get their turn ({@link #asking}). */
    static final int MOST = 80;
    /** Replaced look-alikes that are passed over after that, and at most after a shorter try. */
    private static final int REST = 40;
    private static final int PASSES = 7;

    /** Window 0's off-hand slot, and the button of a swap with it ({@code Inventory.SLOT_OFFHAND}). */
    private static final int OFFHAND_SLOT = 45;
    private static final int OFFHAND_BUTTON = 40;
    private static final int MODE_PICKUP = 0;
    private static final int MODE_SWAP = 2;

    private final Surprises test = new Surprises();
    private volatile Table table;

    /** What the client was last given ({@code TOTEM_*}), 0 for something else. */
    private int given;
    /** The transaction written before it, when the client had it (0: not yet), and its ticks since. */
    private long after;
    private long seen;
    private int ticks;
    /** It is a look-alike without a result. */
    private boolean open;
    /** More are dealt: ticks to settle first, ticks until the next one (-1: not drawn yet), tries in a row that failed. */
    private boolean asking;
    private int settle;
    private int wait = -1;
    private int tries;
    /** Deals since it began to ask, replaced look-alikes until it asks again, and as many after the next try in vain. */
    private int dealt;
    private int pass;
    private int passes;
    /** Staff asks. */
    private volatile TotemQuestion question;

    public TotemBaitChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.AUTOTOTEM_B);
    }

    /** Without a table (a replay) only the look-alikes it is told of are judged. */
    public void setTable(Table table) {
        this.table = table;
    }

    @Override
    public void onOffhandTotem(PlayerContext player, int flags, long nanos) {
        given = flags;
        open = is(ConnectionEvents.TOTEM_LOOKALIKE);
        after = player.latency().sentSequence();
        seen = 0L;
        ticks = 0;
        again(SETTLE);
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        if (seen == 0L && sequence > after) {
            seen = nanos;
        }
    }

    private boolean is(int flag) {
        return (given & flag) != 0;
    }

    /** The next deal is drawn anew after so many ticks. */
    private void again(int ticks) {
        settle = ticks;
        wait = -1;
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
        again(CLICKED);
    }

    private void refilled(PlayerContext player, long nanos) {
        if (!open) {
            if (wait >= 0) {
                over(player, Surprises.EARLY, 0L);
            }
            return;
        }
        if (is(ConnectionEvents.TOTEM_ASKED)) {
            // Before the client had it: on its way already.
            over(player, seen == 0L ? Surprises.EARLY : ticks, nanos - seen);
        } else if (seen != 0L) {
            open = false;
            if (ticks <= ANSWER && !asking && --pass < 0) {
                asking = true;
                tries = 0;
                dealt = 0;
            }
        } else {
            return;
        }
        putBack(); // or a module would go on for as long as it lies there
    }

    private void putBack() {
        if (table != null) {
            given = 0; // until it says that it did
            table.putBack();
        }
    }

    // ---- deals -----------------------------------------------------------------------------------------------------

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (question != null) {
            askForStaff();
        }
        if (seen == 0L) {
            return;
        }
        ticks++;
        if (open && is(ConnectionEvents.TOTEM_ASKED)) {
            if (ticks >= Surprises.LONGEST) {
                over(player, Surprises.NEVER, 0L);
                putBack();
            }
        } else if (asking && given != 0 && !open && table != null && --settle < 0) {
            if (wait < 0) {
                wait = Surprises.draw(nanos); // the nanoseconds of a packet's arrival are as good as a draw
            } else if (wait-- == 0) {
                again(SETTLE);
                tries = table.deal() ? 0 : tries + 1;
                asking = tries < PATIENCE;
            }
        }
    }

    private void over(PlayerContext player, int answer, long nanos) {
        open = false;
        again(SETTLE);
        int result = test.deal(answer, nanos);
        dealt++;
        if (result > 0) {
            passes = 0;
        }
        TotemQuestion staff = question;
        if (staff != null && staff.dealt(answer)) {
            end(staff);
        }
        if (question == null && (!test.undecided() || dealt >= MOST)) {
            asking = false;
            pass = dealt >= MOST ? REST : passes;
            passes = Math.min(PASSES, 2 * passes + 1);
        }
        CheckSettings s = settings(CheckType.AUTOTOTEM_B);
        if (result < 0) {
            sub(CheckType.AUTOTOTEM_B).pass(s);
        } else if (result > 0 && s.enabled) {
            sub(CheckType.AUTOTOTEM_B).fail(player, s, sink, 1.0D, "put a new totem over a look-alike in the off hand "
                    + test.counts() + "; no player can tell it from a real one");
        }
    }

    // ---- for staff -------------------------------------------------------------------------------------------------

    /** Deals look-alikes from the next tick on, whatever speaks for a module. Any thread; ends the one before. */
    public void ask(TotemQuestion staff) {
        question = staff;
    }

    public boolean asked() {
        return question != null;
    }

    private void askForStaff() {
        TotemQuestion staff = question;
        if (staff.late()) {
            asking = false;
            end(staff);
        } else if (!asking) {
            asking = true;
            tries = 0;
            dealt = 0;
        }
        if (open && !is(ConnectionEvents.TOTEM_ASKED)) {
            open = false; // one that came by itself, and nobody replaced
            putBack();
        }
    }

    private void end(TotemQuestion staff) {
        question = null;
        staff.over(evidence() >= Evidence.FIRST);
    }

    /** It wants more windows: for those a module needs real totems to refill from. */
    public boolean asking() {
        return asking;
    }

    // ---- for /ac info and tests ------------------------------------------------------------------------------------

    /** Look-alikes dealt that ended with a result. */
    public long judged() {
        return test.deals();
    }

    /** {@link Surprises#evidence()}. */
    public double evidence() {
        return test.evidence();
    }
}
