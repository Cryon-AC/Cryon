package com.rajozost.anticheat.core.check.autotool;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.version.TickGrid;

import java.util.function.Supplier;

/**
 * Items taken out for one click and put away by a macro ({@link SwapBack}; 1.9+ clients on a modern server).
 *
 * <ul>
 *   <li>AutoToolC: a weapon for one hit (mace, breach swap, attribute swap, stun slam).</li>
 *   <li>AutoToolD: anything for one right click (a rocket, a wind charge, a pearl, a potion).</li>
 * </ul>
 *
 * <p>Network thread only; no allocation unless it reports.
 */
public final class WeaponSwapChecks extends CheckFamily implements PlayerContext.TickListener,
        PlayerContext.LeftClickListener, PlayerContext.PlaceListener, PlayerContext.FlagListener,
        PlayerContext.TransactionListener, TickGrid.Ticks {

    private final TickGrid grid = new TickGrid(this);
    private final SwapBack hits = new SwapBack(sub(CheckType.AUTOTOOL_C), grid,
            "put the weapon in slot %d away exactly %d ticks after its hit, %d of %d times");
    private final SwapBack uses = new SwapBack(sub(CheckType.AUTOTOOL_D), grid,
            "put the item in slot %d away exactly %d ticks after its use, %d of %d times");

    public WeaponSwapChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.AUTOTOOL_C, CheckType.AUTOTOOL_D);
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.USE_ITEM) {
            grid.arrive(player, player.flagNanos());
            hits.otherwise();
            uses.click(player);
        } else if (cause == PlayerContext.FlagCause.HELD_ITEM && !player.hand().slotRepeated()) {
            grid.arrive(player, player.flagNanos());
            int slot = player.hand().slotPacket();
            hits.slot(player, slot);
            uses.slot(player, slot);
        }
    }

    @Override
    public void onAttackClick(PlayerContext player, int entityId, long nanos) {
        grid.arrive(player, nanos);
        hits.click(player);
        uses.otherwise();
    }

    @Override
    public void onStab(PlayerContext player, boolean full, long nanos) {
        onAttackClick(player, ConnectionEvents.STAB, nanos);
    }

    @Override
    public void onSwingClick(PlayerContext player, long nanos) {
        grid.arrive(player, nanos);
        hits.clickOnNothing();
        uses.anyClick();
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        grid.arrive(player, nanos);
        hits.anyClick();
        uses.anyClick();
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        grid.acked(player, sequence, nanos);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        grid.tick(player, nanos);
    }

    @Override
    public void onTickClosed(PlayerContext player, boolean idle) {
        hits.tickClosed(player, idle);
        uses.tickClosed(player, idle);
    }

    /** Weapons taken out for a hit and put away again (tests). */
    public long judged() {
        return hits.judged();
    }

    /** Items taken out for a right click and put away again (tests). */
    public long judgedUses() {
        return uses.judged();
    }
}
