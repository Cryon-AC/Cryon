package com.rajozost.anticheat.core.check.autototem;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.Surprises;

/**
 * No check: staff wants to see what a player does when its totem pops ({@code /cryon probe <player> totem pop}). The client
 * is shown {@value #POPS} pops at moments nobody can foresee, while the server's own totem stays where it is; whoever has
 * the next one in its off hand sooner than any hand can, nearly every time, is a module. For every client with an off hand,
 * and also against a module that waits for the pop itself. AutoTotemA and C see them as pops too, as the client does.
 * Network thread; costs one look at a field per packet while nobody asks.
 */
public final class TotemPopTrial implements PlayerContext.TickListener, PlayerContext.TransactionListener,
        PlayerContext.WindowListener, PlayerContext.OffhandListener {

    /** Who writes the packets. */
    public interface Table {
        /** The client's totem pops and its off hand is empty; false if that cannot be shown now. */
        boolean pop();

        /** The client gets what the server has. */
        void restore();
    }

    public static final int POPS = 5;
    /** So many answers no hand can give are certain: one can be a key that was on its way. */
    static final int CERTAIN = 4;
    /** Within so many ticks and so long after the client has it: a hand needs over 150 ms from the picture. */
    private static final int FAST = AutoTotemChecks.REACTION - 1;
    private static final long FAST_NANOS = 140_000_000L;
    /** Ticks without an answer after which the client gets its totem back. */
    static final int LONGEST = AutoTotemChecks.LONGEST;
    /** Ticks between two pops, at least and at random on top; and without an action for the off hand before one. */
    private static final int APART = 60;
    private static final int RANDOM = 80;
    private static final int QUIET = AutoTotemChecks.QUIET;

    private static final int OFFHAND_SLOT = 45;
    private static final int OFFHAND_BUTTON = 40;
    private static final int MODE_PICKUP = 0;
    private static final int MODE_SWAP = 2;

    private volatile Table table;
    private volatile TotemQuestion question;
    /** The question the fields below are about. */
    private TotemQuestion current;
    private boolean popped;
    /** The transaction after the pop was written, when the client had it (0: not yet), and its ticks since. */
    private long after;
    private long seen;
    private int ticks;
    private int wait;
    private int quiet;
    private int fast;

    public void setTable(Table table) {
        this.table = table;
    }

    /** From the next tick on. Any thread. */
    public void ask(TotemQuestion staff) {
        question = staff;
    }

    public boolean asked() {
        return question != null;
    }

    // ---- the pops --------------------------------------------------------------------------------------------------

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        TotemQuestion staff = question;
        if (staff == null || table == null) {
            return;
        }
        if (staff != current) {
            current = staff;
            fast = 0;
            quiet = 0;
            next(nanos);
        }
        quiet++;
        if (staff.late()) {
            if (popped) {
                table.restore();
            }
            end(staff);
        } else if (popped) {
            if (seen != 0L && ++ticks > LONGEST) {
                over(Surprises.NEVER, nanos);
            }
        } else if (--wait <= 0 && quiet > QUIET && table.pop()) {
            popped = true;
            after = player.latency().sentSequence();
            seen = 0L;
            ticks = 0;
        }
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        if (popped && seen == 0L && sequence >= after) {
            seen = nanos;
        }
    }

    private void next(long nanos) {
        popped = false;
        wait = APART + (int) Math.floorMod(nanos / 1000L, (long) RANDOM); // when a packet arrives is as good as a draw
    }

    // ---- the answers -----------------------------------------------------------------------------------------------

    @Override
    public void onOffhandSwap(PlayerContext player, int item, long nanos) {
        if (item == ConnectionEvents.ITEM_TOTEM) {
            refilled(nanos);
        }
    }

    @Override
    public void onTotemHeld(PlayerContext player, long nanos) {
        refilled(nanos);
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        if (mode == MODE_SWAP && button == OFFHAND_BUTTON
                || mode == MODE_PICKUP && windowId == 0 && slot == OFFHAND_SLOT) {
            refilled(nanos);
        }
    }

    private void refilled(long nanos) {
        quiet = 0;
        if (popped) {
            fast += seen != 0L && ticks <= FAST && nanos - seen <= FAST_NANOS ? 1 : 0;
            over(seen == 0L ? Surprises.EARLY : ticks, nanos);
        }
    }

    private void over(int answer, long nanos) {
        table.restore();
        next(nanos);
        if (question.dealt(answer)) {
            end(question);
        }
    }

    private void end(TotemQuestion staff) {
        popped = false;
        question = null;
        staff.over(fast >= CERTAIN);
    }
}
