package com.rajozost.anticheat.core.check.refill;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SameTimes;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;

import java.util.function.Supplier;

/**
 * RefillD: refills that all take the same time ({@link SameTimes}), from the inventory key on. Clients that send {@code
 * C16} and a packet every tick. See {@code docs/checks/refill.md}.
 */
public final class RefillPatternChecks extends CheckFamily implements PlayerContext.WindowListener,
        PlayerContext.TickListener {

    private static final int OWN_INVENTORY = 0;
    private static final int FIRST_SLOT = 9;
    private static final int LAST_SLOT = 35;
    private static final int MODE_SHIFT = 1;
    private static final int MODE_NUMBER_KEY = 2;

    private final SubCheck check = sub(CheckType.REFILL_D);
    private final SameTimes times = new SameTimes();

    public RefillPatternChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.REFILL_D);
    }

    @Override
    public void onOpenInventory(PlayerContext player, long nanos) {
        if (player.skipsTicks() || player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            times.drop();
        } else {
            times.open();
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
        if (mode != MODE_SHIFT && mode != MODE_NUMBER_KEY || slot < FIRST_SLOT || slot > LAST_SLOT) {
            // Something else than a refill.
            times.drop();
            return;
        }
        times.click();
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        if (fromServer) {
            times.drop();
            return;
        }
        int result = times.close();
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
