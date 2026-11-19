package com.rajozost.anticheat.core.check.fastbow;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.timer.TimerChecks;

import java.util.function.Supplier;

/**
 * FastBowA: a bow released ({@code C07 RELEASE_USE_ITEM}) after the client ran more ticks while drawing than its real
 * time allows. See {@code docs/checks/fastbow.md}.
 *
 * <p>The 1.8 server takes the draw from its own use counter ({@code ItemBow.onPlayerStoppedUsing}: 72000 minus the
 * remaining count), and counts it down once per flying packet ({@code EntityPlayerMP.onUpdateEntity}). So FastBow on
 * 1.8 sends extra flying packets between {@code C08} and the release to fire a full-power arrow at once: a timer
 * burst. TimerA proves each extra tick and timer mitigation drops it; this check names the module. A release fails
 * when at least one tick of the draw failed TimerA (plus {@code margin}). Needs TimerA enabled. O(1).
 */
public final class FastBowChecks implements PlayerContext.ItemUseListener, PlayerContext.TickListener,
        PlayerContext.FlagListener {

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final TimerChecks timer;
    private final SubCheck check = new SubCheck(CheckType.FASTBOW_A);

    private boolean drawing;
    private int ticks;
    private int excess;
    private long judged;

    public FastBowChecks(Supplier<CheckConfig> config, ViolationSink sink, TimerChecks timer) {
        this.config = config;
        this.sink = sink;
        this.timer = timer;
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        drawing = kind == ConnectionEvents.USE_BOW;
        ticks = 0;
        excess = 0;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (drawing) {
            ticks++;
            if (timer.excessThisTick()) {
                excess++;
            }
        }
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause != PlayerContext.FlagCause.RELEASE_ITEM || !drawing) {
            return;
        }
        drawing = false;
        CheckSettings s = config.get().get(CheckType.FASTBOW_A);
        if (!s.enabled) {
            return;
        }
        judged++;
        if (excess > s.margin) {
            check.fail(player, s, sink, excess, String.format("%d of %d ticks while drawing beyond real time",
                    excess, ticks));
        } else {
            check.pass(s);
        }
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        // A release is judged in onFlagPacket, which runs first; any other end (slot change, stack replaced) fires
        // nothing.
        drawing = false;
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.FASTBOW_A;
    }

    /** Bow releases that were judged. */
    public long judged() {
        return judged;
    }

    public long failures() {
        return check.failures();
    }

    public int violations() {
        return check.violations();
    }

    public double buffer() {
        return check.buffer();
    }
}
