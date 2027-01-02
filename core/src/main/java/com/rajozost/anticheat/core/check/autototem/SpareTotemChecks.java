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
 * waits. In a fight the client is given its spare totems anew before the next pop, all but one of them as look-alikes:
 * another item with the totem's picture, name and size. The server holds real ones everywhere, so the swap key brings a real
 * totem either way. Which one the client has a real one of is drawn anew each time: a slot of the hotbar, each as often as
 * the main inventory; none at all half of the time if there is a single spare one. A hand takes the one it always takes. A
 * module looks for a totem and takes the real one, or none if it does not look there, and its player comes later or not at
 * all ({@link ConnectionEvents#serverSpareTotems}, {@link DelayDraws}).
 *
 * <p>{@link TotemBaitChecks} only sees what watches the off hand's item. While that one asks, the spare totems are real: its
 * modules have to find them. A window ends with the first totem the client reaches for after the pop. Network thread; no
 * allocation unless it reports.
 */
public final class SpareTotemChecks extends CheckFamily
        implements PlayerContext.TickListener, PlayerContext.TransactionListener, PlayerContext.WindowListener,
        PlayerContext.OffhandListener {

    /** Nothing in so long after the client saw the pop: it left the hand empty. */
    static final long LONGEST_NANOS = 3_000_000_000L;
    /** One pop is a fight, for so long. */
    private static final long FIGHT_NANOS = 40_000_000_000L;
    /** {@code real} for none. */
    public static final int NONE = -1;
    private static final int HOTBAR = 9;
    private static final int INVENTORY = 36;
    private static final long IN_HOTBAR = (1L << HOTBAR) - 1L;
    /** The mode of a click with a slot key, whose button is that slot or the off hand's. */
    private static final int MODE_SWAP = 2;

    private final TotemBaitChecks offhand;
    private final BaitWindows windows = new BaitWindows(1, FIGHT_NANOS);
    private final DelayDraws draws = new DelayDraws();
    /** The slots with spare totems, and which of them the client has a real one in ({@link #NONE}). */
    private long slots;
    private int real;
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
    public void onSpareTotems(PlayerContext player, long slots, int real, long nanos) {
        this.slots = slots;
        this.real = real;
        windows.given(player, slots == 0L ? 0 : ConnectionEvents.HOTBAR_SHOWN);
        popped = false;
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

    // ---- the draw --------------------------------------------------------------------------------------------------

    /** Which of {@code slots} holds the real one; {@code random}: 0 to 1, without it. */
    public static int draw(long slots, double random) {
        int ways = ways(slots);
        double way = random * ways;
        int hotbar = Long.bitCount(slots & IN_HOTBAR);
        if (way < hotbar) {
            return nth(slots, (int) way);
        }
        int rest = Long.bitCount(slots) - hotbar;
        return way >= hotbar + 1D || rest == 0 ? NONE : nth(slots, hotbar + (int) ((way - hotbar) * rest));
    }

    /** The slots of the hotbar, the main inventory as one, and none at all if there is only one totem. */
    private static int ways(long slots) {
        return Long.bitCount(slots & IN_HOTBAR) + ((slots & ~IN_HOTBAR) != 0L ? 1 : 0) + (Long.bitCount(slots) == 1 ? 1 : 0);
    }

    private static int nth(long slots, int n) {
        long left = slots;
        for (int i = 0; i < n; i++) {
            left &= left - 1L;
        }
        return Long.numberOfTrailingZeros(left);
    }

    /** How often the draw makes this slot the real one. */
    private double odds(int slot) {
        return 1D / ways(slots) / (slot < HOTBAR ? 1 : Long.bitCount(slots & ~IN_HOTBAR));
    }

    // ---- a totem for a hand ----------------------------------------------------------------------------------------

    @Override
    public void onOffhandSwap(PlayerContext player, int item, long nanos) {
        if (item == ConnectionEvents.ITEM_TOTEM) {
            reached(player, player.hand().heldSlot(), nanos);
        }
    }

    @Override
    public void onTotemHeld(PlayerContext player, long nanos) {
        if (seen != 0L) {
            reached(player, player.hand().heldSlot(), nanos);
        }
    }

    /** It takes the totem under the mouse, or with a slot key the one of that slot. */
    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        int from = windowId != 0 ? NONE : slot >= INVENTORY && slot < INVENTORY + HOTBAR ? slot - INVENTORY
                : slot >= HOTBAR && slot < INVENTORY ? slot : NONE;
        if (!spare(from) && windowId == 0 && mode == MODE_SWAP && button < HOTBAR) {
            from = button;
        }
        reached(player, from, nanos);
    }

    private boolean spare(int slot) {
        return slot >= 0 && slot < INVENTORY && (slots >>> slot & 1L) != 0L;
    }

    private void reached(PlayerContext player, int slot, long nanos) {
        if (!popped || !spare(slot)) {
            return;
        }
        if (seen == 0L) {
            popped = false; // it was on its way before the client saw the pop, and there is none to bring any more
            windows.over();
        } else {
            over(player, slot, nanos - seen);
        }
    }

    // ---- windows ---------------------------------------------------------------------------------------------------

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (popped && seen != 0L && nanos - seen > LONGEST_NANOS) {
            over(player, NONE, DelayDraws.NEVER);
        }
        if (offhand.asking()) {
            windows.pause(nanos);
        } else {
            windows.tick(nanos, draws.undecided());
        }
    }

    private void over(PlayerContext player, int slot, long nanos) {
        popped = false;
        seen = 0L;
        windows.over();
        // A module that only looks in the hotbar finds none when the real one is in the main inventory.
        boolean single = Long.bitCount(slots) == 1;
        boolean out = (slots & IN_HOTBAR) != 0L && (slots & ~IN_HOTBAR) != 0L;
        int result = draws.window(slot >= 0 && slot == real, slot < 0 ? 0D : odds(slot),
                real == NONE || out && real >= HOTBAR, single || out ? 1D / ways(slots) : 0D, single, nanos);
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
