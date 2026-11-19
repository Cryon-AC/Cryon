package com.rajozost.anticheat.core.check.fasteat;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.timer.TimerChecks;

import java.util.UUID;

/**
 * A client at 20 ticks per second with 30 ms ping that answers a transaction every tick, and can send a burst of extra
 * flying packets (a 1.8 FastEat/FastBow/Regen). Shared by the timer-exploit check tests.
 */
public final class TimerBurstHarness {

    private static final long MS = 1_000_000L;

    public final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    public final TimerChecks timer = new TimerChecks(CheckConfig::defaults, v -> { });
    private long t = 1000 * MS;
    private short id = -1;

    public TimerBurstHarness() {
        ctx.addTickListener(timer);
        ctx.serverJoinGame(0, 1);
        for (int i = 0; i < 100; i++) {
            tick();
        }
    }

    /** One normal tick: the server writes a transaction, the client answers it 30 ms later and then ticks. */
    public void tick() {
        ctx.serverTransaction(t, 0, id, false);
        ctx.clientTransaction(t + 30 * MS, 0, id--, true);
        ctx.clientFlying(t + 31 * MS, true, 0.5, 64, 0.5, true, 0F, 0F, true);
        t += 50 * MS;
    }

    /** {@code n} extra flying packets at once, right after the last tick. */
    public void burst(int n) {
        for (int i = 0; i < n; i++) {
            ctx.clientFlying(t - 18 * MS, true, 0.5, 64, 0.5, true, 0F, 0F, true);
        }
    }

    public long now() {
        return t;
    }
}
