package com.rajozost.anticheat.core.check.regen;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.timer.TimerChecks;

import java.util.function.Supplier;

/**
 * RegenA: the server healed the player by one regeneration step after the client ran more ticks than its real time
 * allows within the last {@value #WINDOW_TICKS} ticks. See {@code docs/checks/regen.md}.
 *
 * <p>1.8 natural regeneration ({@code FoodStats.onUpdate}: 1 health every 80 updates at food 18+) and the Regeneration
 * effect ({@code PotionEffect.onUpdate}) both run in {@code EntityPlayer.onUpdate}, which the server runs once per
 * flying packet. So Regen on 1.8 sends extra flying packets while hurt: a timer burst. TimerA proves each extra tick and
 * timer mitigation drops it; this check names the module. A heal ({@code S06} health up by at most 1.0) fails when a
 * tick of the last 80 failed TimerA (plus {@code margin}). Needs TimerA enabled. O(1) per tick, a fixed ring of 80
 * flags.
 */
public final class RegenChecks implements PlayerContext.HealthListener, PlayerContext.TickListener {

    /** Natural regeneration needs 80 player updates per heal. */
    static final int WINDOW_TICKS = 80;
    /** Largest heal of one regeneration step (natural or the effect), with float rounding. */
    static final float STEP = 1.0F + 1e-4F;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final TimerChecks timer;
    private final SubCheck check = new SubCheck(CheckType.REGEN_A);

    private final int[] ring = new int[WINDOW_TICKS];
    private int index;
    private int excessInWindow;
    /** {@link TimerChecks#excessTicks()} already in the ring. */
    private long seenExcess;
    private float lastHealth = Float.NaN;
    private long judged;

    public RegenChecks(Supplier<CheckConfig> config, ViolationSink sink, TimerChecks timer) {
        this.config = config;
        this.sink = sink;
        this.timer = timer;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        long total = timer.excessTicks();
        int excess = (int) (total - seenExcess);
        seenExcess = total;
        excessInWindow += excess - ring[index];
        ring[index] = excess;
        index = index + 1 == WINDOW_TICKS ? 0 : index + 1;
    }

    @Override
    public void onHealth(PlayerContext player, float health, int food, long nanos) {
        float previous = lastHealth;
        lastHealth = health;
        if (Float.isNaN(previous) || previous <= 0.0F || !(health > previous) || health - previous > STEP) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.REGEN_A);
        if (!s.enabled) {
            return;
        }
        judged++;
        // Extra player ticks since the last client tick came in none of their own (a 1.9+ client's).
        long excess = excessInWindow + timer.excessTicks() - seenExcess;
        if (excess > s.margin) {
            check.fail(player, s, sink, excess, String.format(
                    "healed %.1f -> %.1f with %d of the last %d ticks beyond real time", previous, health,
                    excess, WINDOW_TICKS));
        } else {
            check.pass(s);
        }
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.REGEN_A;
    }

    /** Regeneration steps that were judged. */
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
