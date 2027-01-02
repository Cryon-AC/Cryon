package com.rajozost.anticheat.core.check.refill;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.PutDown;
import com.rajozost.anticheat.core.check.StackRelease;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;

import java.util.function.Supplier;

/**
 * RefillF: armour or an elytra changed with several clicks at one moment (ElytraSwapper, AutoArmor). The click that takes the
 * new piece up, the one on the armour slot and the one that puts the old piece down are each a way of the mouse apart, also
 * with the slot keys; so are the shift-click or drop that takes the worn piece off and the shift-click that puts the new one
 * on. A module sends them together, with the inventory open or not ({@link PutDown}). Clicks without a screen
 * are RefillA's, RefillB's and InventoryWalkB's as well; this one also sees a player who stands still, and a module that
 * waits until its player has the inventory open. Every such pair of clicks speaks, for a hand or against it.
 *
 * <p>A client before 1.13 reads its mouse once a tick: a clicker held down while the mouse moves clicks two slots at
 * once, but only near ones. Those say nothing.
 *
 * <p>Network thread. A few comparisons per click, no allocation unless it reports.
 */
public final class ArmourClickChecks extends CheckFamily implements PlayerContext.WindowListener,
        PlayerContext.TickListener, PlayerContext.TransactionListener {

    private static final int OWN_INVENTORY = 0;
    private static final int MODE_PICKUP = 0;
    private static final int MODE_SHIFT = 1;
    private static final int MODE_SWAP = 2;
    private static final int MODE_DROP = 4;
    private static final int HOTBAR = 36;
    private static final int OFF_HAND = 45;
    /** Pixels of the window no mouse crosses between two clicks of one tick: three slots. */
    private static final int NEAR = 54;
    /** What share of such pairs is at one moment: a hand's, and that of a module that waits between two pieces. */
    private static final double HAND = 0.02D;
    private static final double MODULE = 0.50D;
    private static final double AT_ONCE = Math.log(MODULE / HAND);
    private static final double APART = Math.log((1D - MODULE) / (1D - HAND));

    private final SubCheck check = sub(CheckType.REFILL_F);
    private final Evidence evidence = new Evidence(1);
    private final PutDown clicks = new PutDown();
    private final StackRelease release = new StackRelease();
    /** The click before was on an armour slot, or put a piece of armour on; and its slot. */
    private boolean armour;
    private int from;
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
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        release.close();
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        boolean before = armour;
        int last = from;
        from = slot;
        armour = windowId == OWN_INVENTORY && (slot >= RefillChecks.FIRST_ARMOR_SLOT && slot <= RefillChecks.LAST_ARMOR_SLOT
                || mode == MODE_SHIFT && RefillChecks.isArmor(player.window().clickedItem()));
        if (mode != MODE_DROP) {
            // The drop key leaves nothing on the cursor.
            release.click(slot, mode);
        }
        double says = clicks.click(player, windowId, slot, mode <= MODE_SWAP || mode == MODE_DROP, nanos);
        if (says == 0D || !before && !armour || player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            return;
        }
        if (says > 0D && (near(last, slot) || mode == MODE_SHIFT && release.possible())) {
            return;
        }
        pairs++;
        atOnce += says > 0D ? 1 : 0;
        if (!evidence.add(0, says > 0D ? AT_ONCE : APART)) {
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

    /** In the window's pixels; also slots of the crafting grid, which no module of these uses. */
    private static boolean near(int a, int b) {
        if (a < RefillChecks.FIRST_ARMOR_SLOT || b < RefillChecks.FIRST_ARMOR_SLOT) {
            return true;
        }
        int x = x(a) - x(b);
        int y = y(a) - y(b);
        return x * x + y * y < NEAR * NEAR;
    }

    private static int x(int slot) {
        return slot <= RefillChecks.LAST_ARMOR_SLOT ? 8 : slot == OFF_HAND ? 77 : 8 + 18 * (slot % 9);
    }

    private static int y(int slot) {
        if (slot <= RefillChecks.LAST_ARMOR_SLOT) {
            return 8 + 18 * (slot - RefillChecks.FIRST_ARMOR_SLOT);
        }
        return slot == OFF_HAND ? 62 : slot >= HOTBAR ? 142 : 84 + 18 * (slot / 9 - 1);
    }

    /** Reported from {@link Evidence#FIRST} on. */
    public double evidence() {
        return evidence.value();
    }
}
