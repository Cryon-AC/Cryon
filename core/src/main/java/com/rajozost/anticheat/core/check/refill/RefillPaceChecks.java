package com.rajozost.anticheat.core.check.refill;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SlotPace;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;

import java.util.function.Supplier;

/**
 * RefillC: shift-clicks from slot to slot of the own inventory, against the way the mouse had to go ({@link SlotPace}).
 * On a 1.8 server only clients before 1.17. See {@code docs/checks/refill.md}.
 */
public final class RefillPaceChecks extends CheckFamily implements PlayerContext.WindowListener,
        PlayerContext.TransactionListener, PlayerContext.TickListener {

    private static final int OWN_INVENTORY = 0;
    /** The three rows above the hotbar. */
    private static final int FIRST_SLOT = 9;
    private static final int SLOTS = 27;

    private final SubCheck check = sub(CheckType.REFILL_C);
    private final SlotPace pace = new SlotPace(true);

    public RefillPaceChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.REFILL_C);
        nextWindow();
    }

    /** No way leads from a click before the inventory closed to one after it. */
    private void nextWindow() {
        pace.open(OWN_INVENTORY, FIRST_SLOT, SLOTS);
    }

    @Override
    public void onOpenInventory(PlayerContext player, long nanos) {
        pace.close();
        nextWindow();
    }

    @Override
    public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
        nextWindow();
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        if (!fromServer) {
            pace.close();
        }
        nextWindow();
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        if (player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            nextWindow();
            return;
        }
        int result = pace.click(player, windowId, slot, mode, player.window().clickedItem(), nanos);
        if (result == 0) {
            return;
        }
        CheckSettings s = check.settings();
        if (result < 0) {
            check.pass(s);
        } else if (s.enabled) {
            check.fail(player, s, sink, 1.0D, RefillChecks.module(player.window().clickedItem(), slot) + ": "
                    + pace.detail("the inventory"));
        }
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        pace.acked(player, sequence, nanos);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        pace.tick(player, nanos);
    }

    /** Ways from slot to slot that were judged. */
    public long waysJudged() {
        return pace.judged();
    }

    /** What speaks against a hand, reported from {@code Evidence.FIRST} on. */
    public double paceEvidence() {
        return pace.evidence();
    }
}
