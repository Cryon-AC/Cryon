package com.rajozost.anticheat.core.check.autototem;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.BaitWindows;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.DelayDraws;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/**
 * AutoTotemC: a module that brings the next totem of undying after a pop, whatever wakes it and however long and unevenly it
 * waits. In a fight the client is given all its spare totems anew before the next pop, half of the time as look-alikes:
 * another item with the totem's picture, name and size. The server holds the real ones, so the swap key brings a real
 * totem either way. A hand cannot tell which it has; a module looks for a totem, finds none and does nothing, and its player
 * comes later or not at all ({@link ConnectionEvents#serverHotbarItems}, {@link DelayDraws}).
 *
 * <p>{@link TotemBaitChecks} only sees what watches the off hand's item. While that one asks, the spare totems are real: its
 * modules have to find them. A window ends with the first totem the client reaches for after the pop. Network thread; no
 * allocation unless it reports.
 */
public final class SpareTotemChecks extends CheckFamily
        implements PlayerContext.TickListener, PlayerContext.TransactionListener, PlayerContext.WindowListener,
        PlayerContext.OffhandListener, PlayerContext.HotbarItemsListener {

    /** Nothing in so long after the client saw the pop: it left the hand empty. */
    static final long LONGEST_NANOS = 3_000_000_000L;
    /** One pop is a fight, for so long. */
    private static final long FIGHT_NANOS = 40_000_000_000L;

    private final TotemBaitChecks offhand;
    private final BaitWindows windows = new BaitWindows(1, FIGHT_NANOS);
    private final DelayDraws draws = new DelayDraws();
    /** The window has had its pop: the transaction before it, and when the client had seen it (0: not yet). */
    private boolean popped;
    private long before;
    private long seen;

    /** {@code offhand}: the other bait of the same client. */
    public SpareTotemChecks(Supplier<CheckConfig> config, ViolationSink sink, TotemBaitChecks offhand) {
        super(config, sink, CheckType.AUTOTOTEM_C);
        this.offhand = offhand;
    }

    /** Without a table (a replay) only the windows it is told of are judged. */
    public void setTable(BaitWindows.Table table) {
        windows.setTable(table);
    }

    @Override
    public void onHotbarItems(PlayerContext player, int flags, long nanos) {
        if ((flags & ConnectionEvents.HOTBAR_TOTEMS) != 0) {
            windows.given(player, flags);
            popped = false;
        }
    }

    @Override
    public void onTotemPop(PlayerContext player, long nanos) {
        windows.used(nanos);
        if (!popped && windows.waiting()) {
            popped = true;
            before = player.latency().sentSequence();
            seen = 0L;
        }
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        windows.answered(sequence, nanos);
        if (popped && seen == 0L && sequence > before) {
            seen = nanos;
        }
    }

    // ---- a totem for a hand ----------------------------------------------------------------------------------------

    @Override
    public void onOffhandSwap(PlayerContext player, int item, long nanos) {
        if (item == ConnectionEvents.ITEM_TOTEM) {
            reached(player, nanos);
        }
    }

    @Override
    public void onTotemHeld(PlayerContext player, long nanos) {
        if (seen != 0L) {
            reached(player, nanos);
        }
    }

    /** Any click: it opened the inventory for a totem, whichever way it takes it out. */
    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        reached(player, nanos);
    }

    private void reached(PlayerContext player, long nanos) {
        if (!popped) {
            return;
        }
        if (seen == 0L) {
            popped = false; // it was on its way before the client saw the pop, and there is none to bring any more
            windows.over();
        } else {
            over(player, nanos - seen);
        }
    }

    // ---- windows ---------------------------------------------------------------------------------------------------

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (popped && seen != 0L && nanos - seen > LONGEST_NANOS) {
            over(player, DelayDraws.NEVER);
        }
        if (offhand.asking()) {
            windows.pause(nanos);
        } else {
            windows.tick(nanos, draws.undecided());
        }
    }

    private void over(PlayerContext player, long nanos) {
        popped = false;
        seen = 0L;
        windows.over();
        int result = draws.window(windows.lookalike(), nanos);
        CheckSettings s = settings(CheckType.AUTOTOTEM_C);
        if (result < 0) {
            sub(CheckType.AUTOTOTEM_C).pass(s);
        } else if (result > 0 && s.enabled) {
            sub(CheckType.AUTOTOTEM_C).fail(player, s, sink, 1.0D, draws.detail("reached for a totem after a pop"));
        }
    }

    // ---- for /ac info and tests ------------------------------------------------------------------------------------

    /** Pops so far that ended with a result. */
    public long judged() {
        return draws.windows();
    }

    public double evidence() {
        return draws.evidence();
    }
}
