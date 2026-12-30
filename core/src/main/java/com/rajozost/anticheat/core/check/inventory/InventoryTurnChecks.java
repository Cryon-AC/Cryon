package com.rajozost.anticheat.core.check.inventory;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/**
 * InventoryWalkB: any turn with a window proven open on the client, which holds the mouse. After a failure the window must
 * be proven again (a portal closes it without a packet). See {@code docs/checks/inventory.md}.
 */
public final class InventoryTurnChecks extends CheckFamily implements PlayerContext.TickListener,
        PlayerContext.WindowListener {

    private final SubCheck check = sub(CheckType.INVENTORY_WALK_B);
    /** The window that was open at the last tick, or -1. */
    private int window = -1;
    private boolean armed;
    /** It failed in the window that is open. */
    private boolean failed;
    /** A client close ({@code C0D}) arrived since the previous flying packet. */
    private boolean closedThisTick;
    private boolean rotationKnown;
    private float lastYaw;
    private float lastPitch;
    private long ticksJudged;

    public InventoryTurnChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.INVENTORY_WALK_B);
    }

    /** It proves the window, which {@code WindowState} counts. */
    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        closedThisTick |= !fromServer;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean openLastTick = window >= 0;
        int open = player.window().certainlyOpen() ? player.window().openWindow() : -1;
        if (openLastTick && open < 0 && failed && player.window().closedSilently()) {
            // A portal closed the window right after its proof: what failed since was a client without a screen.
            check.forget();
        }
        if (open != window) {
            window = open;
            failed = false;
        }
        judge(player, openLastTick);
        closedThisTick = false;
        lastYaw = player.self().yaw();
        lastPitch = player.self().pitch();
        rotationKnown = true;
    }

    /** A rotation change in a tick a proven window was on screen for its whole span. */
    private void judge(PlayerContext player, boolean openLastTick) {
        if (player.window().proofsThisTick() > 0) {
            armed = true;
        }
        if (!openLastTick) {
            return;
        }
        CheckSettings s = check.settings();
        if (window < 0) {
            check.pass(s);
            return;
        }
        if (!armed || !rotationKnown || closedThisTick || player.rotationForcedThisTick()
                || player.selfPossiblyRiding()) {
            return;
        }
        ticksJudged++;
        float dYaw = Math.abs(player.self().yaw() - lastYaw);
        float dPitch = Math.abs(player.self().pitch() - lastPitch);
        if (s.enabled && (dYaw > s.margin || dPitch > s.margin)) {
            armed = false;
            failed = true;
            check.failWeighted(player, s, sink, 2.0D, Math.max(dYaw, dPitch), String.format(
                    "turned %.2f/%.2f degrees with %s open", dYaw, dPitch, window == 0 ? "the inventory"
                            : "window " + window));
        }
    }

    /** Ticks judged: a proven window on screen for the whole tick. */
    public long ticksJudged() {
        return ticksJudged;
    }
}
