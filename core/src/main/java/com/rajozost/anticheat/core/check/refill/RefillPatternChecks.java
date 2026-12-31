package com.rajozost.anticheat.core.check.refill;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CursorStart;
import com.rajozost.anticheat.core.check.SameTimes;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;

import java.util.function.Supplier;

/**
 * RefillD: visits to the own inventory that all take the same time ({@link SameTimes}), from the inventory key on: to
 * refill, to put armour on, to throw things out. Clients that send {@code C16}, up to 1.11.2. See {@code docs/checks/refill.md}.
 */
public final class RefillPatternChecks extends CheckFamily implements PlayerContext.WindowListener,
        PlayerContext.TickListener {

    private static final int OWN_INVENTORY = 0;
    /** The armour slots, the three rows and the hotbar. */
    private static final int FIRST_SLOT = 5;
    private static final int LAST_SLOT = 44;
    private static final int MODE_DROP = 4;

    /** Clicks from which on the mouse had to go somewhere. */
    private static final int A_WAY = 3;

    private final SubCheck check = sub(CheckType.REFILL_D);
    private final SameTimes times = new SameTimes(1);
    private int clicks;
    /** The first click was where the cursor starts: key, click and key again are three taps, as even as a drummer's. */
    private boolean tapped;

    public RefillPatternChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.REFILL_D);
    }

    @Override
    public void onOpenInventory(PlayerContext player, long nanos) {
        if (player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            times.drop();
        } else {
            times.open(player, nanos);
            clicks = 0;
        }
    }

    @Override
    public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
        times.drop();
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        if (!times.judging() || windowId != OWN_INVENTORY) {
            return;
        }
        if (mode > MODE_DROP || slot >= 0 && slot < FIRST_SLOT || slot > LAST_SLOT) {
            // Crafting, a drag or a double click: no module's work.
            times.drop();
            return;
        }
        if (++clicks == 1) {
            tapped = CursorStart.inventory(slot) < CursorStart.NEAR;
        }
        times.click(player, nanos);
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        if (fromServer) {
            times.drop();
        }
    }

    @Override
    public void onClientClose(PlayerContext player, long nanos) {
        if (tapped && clicks < A_WAY) {
            times.drop();
        }
        int result = times.close(player, nanos);
        CheckSettings s = check.settings();
        if (result < 0) {
            check.pass(s);
        } else if (result > 0 && s.enabled) {
            check.fail(player, s, sink, 1.0D, times.detail("refills"));
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        times.tick();
    }

    /** What speaks against a hand, reported from {@code Evidence.FIRST} on. */
    public double patternEvidence() {
        return times.evidence();
    }
}
