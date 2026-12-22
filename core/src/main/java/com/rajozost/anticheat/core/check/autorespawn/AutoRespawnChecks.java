package com.rajozost.anticheat.core.check.autorespawn;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.ViaSettings;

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
 *
 * <p>Every 1.9+ release's death screen enables its buttons after the same {@value #BUTTON_TICKS} ticks, but opens already
 * when the combat event names the player dead ({@link Protocols#combatEventKills}, reported as a death packet), and its
 * flying packets do not count the ticks: ViaVersion stops passing them on for a dead player and a still one sends none.
 * So those clients are judged by time ({@link #judgeByTime}): the screen was open for at most the time from writing the
 * death packet to the respawn's arrival less the fastest recent round trip, and {@value #BUTTON_TICKS} ticks take at
 * least 19 tick lengths less the length of the frame that opened it (its ticks run at once).
 */
public final class AutoRespawnChecks implements PlayerContext.HealthListener, PlayerContext.DeathListener,
        PlayerContext.TickListener, PlayerContext.StatusListener, PlayerContext.TransactionListener {

    /** {@code GuiGameOver.updateScreen} enables the buttons when its counter reaches 20. */
    public static final int BUTTON_TICKS = 20;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    /** Transaction sequence written before the first death packet ({@code S1C}, {@code S19} or {@code S06}), or -1 while alive. */
    private long deathSeq = -1;
    /** Flying packets since the client answered {@link #deathSeq}. */
    private int ticksDead;

    private static final long TICK_NANOS = 50_000_000L;
    /** The client runs at most ten ticks in a frame, however long the last one took. */
    private static final int MAX_CATCH_UP = 10;
    /** Answers written in one frame arrive at most this long apart. */
    private static final long FRAME_NANOS = 10_000_000L;
    /** Allowed for the fastest recent round trip not being the connection's fastest. */
    private static final long SLACK_NANOS = 25_000_000L;
    /** 1.9+: when the first death packet was written. */
    private long deathNanos;
    /** 1.9+: when the last answer arrived and when its transaction was written. */
    private long answerNanos;
    private long answerWritten;
    /** 1.9+: when the transaction last answered in an earlier frame than that answer was written. */
    private long earlierWritten;
    /** 1.9+: the longest time to an answer around the death from {@link #earlierWritten}, or -1. */
    private long deathFrame = -1;
    /** 1.9+: the client answered a transaction written after the death. */
    private boolean deathHandled;
    private long judged;
    private final SubCheck a = new SubCheck(CheckType.AUTORESPAWN_A);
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
            deathNanos = nanos;
            deathFrame = -1;
            deathHandled = false;
        }
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        if (!Protocols.newerThan18(player.protocol())) {
            return;
        }
        if (nanos - answerNanos > FRAME_NANOS) {
            earlierWritten = answerWritten;
        }
        answerNanos = nanos;
        answerWritten = nanos - rttNanos;
        if (deathSeq != -1 && sequence >= deathSeq && !deathHandled) {
            deathFrame = Math.max(deathFrame, nanos - earlierWritten);
            deathHandled = sequence > deathSeq;
        }
    }

    @Override
    public void onTransactionAnomaly(PlayerContext player, int skipped, short actionId, long nanos) {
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
        if (Protocols.newerThan18(player.protocol())) {
            judgeByTime(player, s, nanos);
            return;
        }
        judged++;
        fewestTicks = Math.min(fewestTicks, ticksDead);
        if (ticksDead < BUTTON_TICKS - s.margin) {
            a.failWeighted(player, s, sink, 2.0D, BUTTON_TICKS - ticksDead, String.format(
                    "respawned %d ticks after dying (the death screen's buttons work after %d)", ticksDead,
                    BUTTON_TICKS));
        } else {
            a.pass(s);
        }
    }

    /**
     * 1.9+: {@code nanos} is the respawn's arrival. The death packet took at least the way there and the respawn at least
     * the way back of the fastest recent round trip, so the rest bounds how long the screen was open. The frame that
     * opened it had begun at the earliest when the client last answered a transaction in an earlier one, so it ran at
     * most the ticks since then at once ({@link #SLACK_NANOS} besides).
     */
    private void judgeByTime(PlayerContext player, CheckSettings s, long nanos) {
        long fastest = player.latency().minRecentRttNanos();
        if (fastest < 0 || Protocols.respawnsAtOnce(player.protocol())
                && (player.viaSettings() & ViaSettings.INSTANT_RESPAWN) != 0) {
            return;
        }
        judged++;
        long open = nanos - deathNanos - fastest;
        long frame = deathHandled ? deathFrame : Math.max(deathFrame,
                nanos - (nanos - answerNanos > FRAME_NANOS ? answerWritten : earlierWritten));
        long behind = Math.max(0L, Math.min(MAX_CATCH_UP * TICK_NANOS, frame - fastest));
        int ticks = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, open) / TICK_NANOS);
        fewestTicks = Math.min(fewestTicks, ticks);
        double least = (BUTTON_TICKS - 1 - s.margin) * TICK_NANOS - behind - SLACK_NANOS;
        if (open < least) {
            a.failWeighted(player, s, sink, 2.0D, (least - open) / TICK_NANOS, String.format(
                    "respawned at most %d ms after dying (the death screen's buttons work after %d ticks)",
                    Math.max(0L, open) / 1_000_000L, BUTTON_TICKS));
        } else {
            a.pass(s);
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
        return a.failures();
    }

    public int violations() {
        return a.violations();
    }

    public double buffer() {
        return a.buffer();
    }

    /** Fewest ticks between a death and its respawn (1.9+: tick lengths of time), or -1 before the first. */
    public int fewestTicks() {
        return fewestTicks == Integer.MAX_VALUE ? -1 : fewestTicks;
    }
}
