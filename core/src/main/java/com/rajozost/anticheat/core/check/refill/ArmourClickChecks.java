package com.rajozost.anticheat.core.check.refill;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.PutDown;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;

import java.util.function.Supplier;

/**
 * RefillF: armour or an elytra changed with several clicks at one moment (ElytraSwapper, AutoArmor). The click that takes the
 * new piece up, the one on the armour slot and the one that puts the old piece down are each a way of the mouse apart, also
 * with the slot keys; a module sends them together, with the inventory open or not ({@link PutDown}). Clicks without a screen
 * are RefillA's, RefillB's and InventoryWalkB's as well; this one also sees a player who stands still, and a module that
 * waits until its player has the inventory open. Every such pair of clicks speaks, for a hand or against it.
 *
 * <p>Network thread. A few comparisons per click, no allocation unless it reports.
 */
public final class ArmourClickChecks extends CheckFamily implements PlayerContext.WindowListener,
        PlayerContext.TickListener, PlayerContext.TransactionListener {

    private static final int OWN_INVENTORY = 0;
    private static final int MODE_PICKUP = 0;
    private static final int MODE_SWAP = 2;

    private final SubCheck check = sub(CheckType.REFILL_F);
    private final Evidence evidence = new Evidence(1);
    private final PutDown clicks = new PutDown();
    /** The click before was on an armour slot. */
    private boolean armour;
    /** Pairs since those last spoke for a hand, and the ones at one moment. */
    private int pairs;
    private int atOnce;

    public ArmourClickChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.REFILL_F);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        clicks.tick();
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        clicks.answered(nanos);
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        boolean before = armour;
        armour = windowId == OWN_INVENTORY && slot >= RefillChecks.FIRST_ARMOR_SLOT && slot <= RefillChecks.LAST_ARMOR_SLOT;
        double says = clicks.click(player, windowId, slot, mode == MODE_PICKUP || mode == MODE_SWAP, nanos);
        if (says == 0D || !before && !armour || player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            return;
        }
        pairs++;
        atOnce += says > 0D ? 1 : 0;
        if (!evidence.add(0, says)) {
            pairs = 0;
            atOnce = 0;
        }
        int result = evidence.settle();
        CheckSettings s = settings(CheckType.REFILL_F);
        if (result < 0) {
            check.pass(s);
        } else if (result > 0 && s.enabled) {
            check.fail(player, s, sink, 1.0D, String.format("changed armour with clicks at the same moment, %d of %d times",
                    atOnce, pairs));
        }
    }

    /** Reported from {@link Evidence#FIRST} on. */
    public double evidence() {
        return evidence.value();
    }
}
