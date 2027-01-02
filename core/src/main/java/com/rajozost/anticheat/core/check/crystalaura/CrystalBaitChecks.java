package com.rajozost.anticheat.core.check.crystalaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.BaitWindows;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CrystalDraws;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

import java.util.function.Supplier;

/**
 * CrystalAuraB: a module that places or hits end crystals, however long and however unevenly it waits, and whoever aims.
 * Now and then in a crystal fight the client is given its hotbar's end crystals anew, half of the time as a look-alike:
 * another item with their picture, name and size, which swings and is used up on obsidian as they are. The server holds the
 * real ones, so every click places a crystal as before. A hand sees no difference and plays on; a module looks for the item
 * and stops ({@link ConnectionEvents#serverHotbarItems}, {@link CrystalDraws}).
 *
 * <p>A window opens when the client has the item and ends a second after the first crystal it places. The first few of a
 * fight are a sample; more follow only while something speaks for a module. Network thread; no allocation unless it
 * reports.
 */
public final class CrystalBaitChecks extends CheckFamily
        implements PlayerContext.TickListener, PlayerContext.TransactionListener, PlayerContext.PlaceListener,
        PlayerContext.OffhandListener, PlayerContext.LeftClickListener, PlayerContext.HotbarItemsListener {

    /** From the first crystal placed to the hit: longer than any module's delay with the ping on top. */
    static final long HIT_NANOS = 1_000_000_000L;
    /** A window in which nothing was placed for so long is over: an aura takes the crystals into the hand itself. */
    static final long IDLE_NANOS = 5_000_000_000L;
    /** ... or once the hand that held them for so many ticks holds something else. */
    static final int HELD_TICKS = 8;
    /** This many crystals placed soon after each other are a fight. */
    private static final int FIGHT = 4;

    private final BaitWindows windows = new BaitWindows(FIGHT);
    private final CrystalDraws draws = new CrystalDraws();
    /** The window's first crystal, 0 before it. */
    private long first;
    /** Ticks with the crystals in hand before it, and the slot of the last ones used ({@link #OFF_HAND}: always in hand). */
    private int held;
    private int crystalSlot = -1;
    private static final int OFF_HAND = 40;

    public CrystalBaitChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.CRYSTALAURA_B);
    }

    /** Without a table (a replay) only the windows it is told of are judged. */
    public void setTable(BaitWindows.Table table) {
        windows.setTable(table);
    }

    @Override
    public void onHotbarItems(PlayerContext player, int flags, long nanos) {
        if ((flags & (ConnectionEvents.HOTBAR_GLOWSTONE | ConnectionEvents.HOTBAR_TOTEMS)) == 0) {
            windows.given(player, flags);
            first = 0L;
            held = 0;
        }
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        windows.answered(sequence, nanos);
    }

    // ---- places and hits -------------------------------------------------------------------------------------------

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        if (player.hand().usedItemId() == ConnectionEvents.ITEM_END_CRYSTAL) {
            placed(player, player.hand().heldSlot(), nanos);
        }
    }

    @Override
    public void onOffhandUse(PlayerContext player, int item, int x, int y, int z, long nanos) {
        if (item == ConnectionEvents.ITEM_END_CRYSTAL) {
            placed(player, OFF_HAND, nanos);
        }
    }

    private void placed(PlayerContext player, int slot, long nanos) {
        windows.used(nanos);
        crystalSlot = slot;
        if (windows.open() && first == 0L) {
            first = nanos;
            judge(player, draws.placed(windows.lookalike(), true));
        }
    }

    @Override
    public void onAttackClick(PlayerContext player, int entityId, long nanos) {
        if (windows.open() && first != 0L) {
            TrackedPlayer mob = player.mobs().get(entityId);
            if (mob != null && mob.mobType() == MobSizes.ENDER_CRYSTAL) {
                over(player, nanos - first <= HIT_NANOS);
            }
        }
    }

    private void over(PlayerContext player, boolean hit) {
        windows.over();
        judge(player, draws.followed(windows.lookalike(), hit));
    }

    /** One tick of a window in which nothing was placed so far. */
    private void idle(PlayerContext player, long nanos) {
        boolean holds = crystalSlot == OFF_HAND || player.hand().heldSlot() == crystalSlot;
        held += holds ? 1 : 0;
        if (nanos - windows.since() > IDLE_NANOS || !holds && held >= HELD_TICKS) {
            windows.over();
            judge(player, draws.placed(windows.lookalike(), false));
        }
    }

    private void judge(PlayerContext player, int result) {
        CheckSettings s = settings(CheckType.CRYSTALAURA_B);
        if (result < 0) {
            sub(CheckType.CRYSTALAURA_B).pass(s);
        } else if (result > 0 && s.enabled) {
            sub(CheckType.CRYSTALAURA_B).fail(player, s, sink, 1.0D, draws.detail());
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (windows.open() && first != 0L) {
            if (nanos - first > HIT_NANOS) {
                over(player, false);
            }
        } else if (windows.open()) {
            idle(player, nanos);
        }
        windows.tick(nanos, draws.undecided());
    }

    // ---- for /ac info and tests ------------------------------------------------------------------------------------

    /** {@link CrystalDraws#judged()}. */
    public long judged() {
        return draws.judged();
    }

    public double evidence() {
        return draws.evidence();
    }
}
