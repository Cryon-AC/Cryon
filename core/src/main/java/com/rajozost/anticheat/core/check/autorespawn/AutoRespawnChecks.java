package com.rajozost.anticheat.core.check.autorespawn;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/**
 * AutoRespawnA: a respawn ({@code C16 PERFORM_RESPAWN}) before the death screen's buttons work. See
 * {@code docs/checks/autorespawn.md}.
 *
 * <p>The 1.8.9 client respawns only from {@code GuiGameOver}'s respawn button ({@code respawnPlayer()}). The screen
 * opens in the first {@code runTick} after the first death packet that set the health to 0 (the tracker's own {@code S1C}
 * with health 0, since {@code getHealth()} reads the data watcher, or {@code S19} status 3; the {@code S06} health 0
 * comes at the next health sync, up to a server tick later) ({@code Minecraft.runTick}: no
 * screen and health &lt;= 0 opens it); {@code initGui} disables every button and {@code updateScreen} enables them when
 * its counter reaches {@value #BUTTON_TICKS}. {@code runTick} handles the screen (input, then {@code updateScreen})
 * before the world tick that sends the flying packet, so the earliest click comes in the {@value #BUTTON_TICKS}st tick
 * after the screen opened, after {@value #BUTTON_TICKS} flying packets (the dead player keeps ticking until
 * {@code onDeathUpdate} removes it at {@code deathTime == 20}, the same tick).
 *
 * <p>Flying packets are counted from the client's answer to the transaction written before the first death packet: it
 * processed that packet after the answer, so the count can only be too high. A respawn with fewer than
 * {@value #BUTTON_TICKS} (minus {@code margin}) fails: AutoRespawn modules respawn in the first tick. Exact. One failure
 * per death; each adds 2 (threshold 2.5), so the second death respawned early is confirmed. O(1) per packet.
 */
public final class AutoRespawnChecks implements PlayerContext.HealthListener, PlayerContext.DeathListener,
        PlayerContext.TickListener, PlayerContext.StatusListener {

    /** {@code GuiGameOver.updateScreen} enables the buttons when its counter reaches 20. */
    public static final int BUTTON_TICKS = 20;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    /** Transaction sequence written before the first death packet ({@code S1C}, {@code S19} or {@code S06}), or -1 while alive. */
    private long deathSeq = -1;
    /** Flying packets since the client answered {@link #deathSeq}. */
    private int ticksDead;

    private long judged;
    private long failures;
    private int violations;
    private double buffer;
    private int fewestTicks = Integer.MAX_VALUE;

    public AutoRespawnChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onHealth(PlayerContext player, float health, int food, long nanos) {
        if (health > 0.0F) {
            deathSeq = -1;
        }
    }

    @Override
    public void onSelfDeath(PlayerContext player, long nanos) {
        if (deathSeq == -1) {
            deathSeq = player.latency().sentSequence();
            ticksDead = 0;
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (deathSeq != -1 && player.latency().ackedSequence() >= deathSeq && ticksDead < Integer.MAX_VALUE) {
            ticksDead++;
        }
    }

    @Override
    public void onClientStatus(PlayerContext player, long nanos, int action) {
        if (action != ConnectionEvents.STATUS_PERFORM_RESPAWN || deathSeq == -1
                || player.latency().ackedSequence() < deathSeq) {
            return;
        }
        // One judgement per death: the server's respawn S06 (health 20) arms the next.
        long seq = deathSeq;
        deathSeq = -1;
        CheckSettings s = config.get().get(CheckType.AUTORESPAWN_A);
        if (!s.enabled || seq < 0) {
            return;
        }
        judged++;
        fewestTicks = Math.min(fewestTicks, ticksDead);
        if (ticksDead < BUTTON_TICKS - s.margin) {
            failures++;
            buffer = Math.min(2.0D * s.threshold, buffer + 2.0D);
            boolean confirmed = buffer >= s.threshold;
            if (confirmed) {
                violations++;
            }
            sink.onViolation(new Violation(CheckType.AUTORESPAWN_A, player.uuid(), player.name(), (int) failures,
                    confirmed, buffer, (double) (BUTTON_TICKS - ticksDead), String.format(
                    "respawned %d ticks after dying (the death screen's buttons work after %d)", ticksDead,
                    BUTTON_TICKS), player.latency().medianRttNanos()));
        } else {
            buffer = Math.max(0.0D, buffer - s.decay);
        }
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.AUTORESPAWN_A;
    }

    /** Respawns judged (the death and the answer before it were seen). */
    public long judged() {
        return judged;
    }

    public long failures() {
        return failures;
    }

    public int violations() {
        return violations;
    }

    public double buffer() {
        return buffer;
    }

    /** Fewest ticks between a death and its respawn, or -1 before the first. */
    public int fewestTicks() {
        return fewestTicks == Integer.MAX_VALUE ? -1 : fewestTicks;
    }
}
