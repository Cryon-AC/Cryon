package com.rajozost.anticheat.core.check.fasteat;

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
 * FastEatA: food, a potion or milk finished by the server after the client ran more ticks during the use than its real
 * time allows. See {@code docs/checks/fasteat.md}.
 *
 * <p>A 1.8 server counts an item use down in {@code EntityPlayer.onUpdate}, which {@code PlayerConnection} runs once
 * per flying packet ({@code EntityPlayerMP.onUpdateEntity}), not once per server tick. So 32 ticks of eating are 32
 * flying packets, and FastEat on 1.8 is sending extra flying packets while eating: a timer burst. TimerA proves each
 * such extra tick against the client's clock (transactions) and timer mitigation drops them before the server counts
 * them; this check names the module. A use fails when at least one of its ticks failed TimerA (plus {@code margin}).
 * Needs TimerA enabled. Uses ended by the client (release, slot change) gain nothing and are not judged. O(1).
 */
public final class FastEatChecks implements PlayerContext.ItemUseListener, PlayerContext.TickListener {

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final TimerChecks timer;
    private final SubCheck check = new SubCheck(CheckType.FASTEAT_A);

    private boolean eating;
    private int ticks;
    /** {@link TimerChecks#excessTicks()} when the use began. */
    private long excessBefore;
    private long judged;

    public FastEatChecks(Supplier<CheckConfig> config, ViolationSink sink, TimerChecks timer) {
        this.config = config;
        this.sink = sink;
        this.timer = timer;
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        boolean eats = kind == ConnectionEvents.USE_CONSUME || kind == ConnectionEvents.USE_UNCLEAR;
        if (!eats || !eating) {
            ticks = 0;
            excessBefore = timer.excessTicks();
        }
        // Another use of the item in use restarts nothing on the server (EntityHuman.a): the count goes on.
        eating = eats;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (eating) {
            ticks++;
        }
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        if (!eating) {
            return;
        }
        eating = false;
        if (!fromServer) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.FASTEAT_A);
        if (!s.enabled) {
            return;
        }
        judged++;
        long excess = timer.excessTicks() - excessBefore;
        if (excess > s.margin) {
            check.fail(player, s, sink, excess, String.format("%d of %d ticks while eating beyond real time",
                    excess, ticks));
        } else {
            check.pass(s);
        }
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.FASTEAT_A;
    }

    /** Uses the server finished that were judged. */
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
