package com.rajozost.anticheat.core.check.pingspoof;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.latency.TickRate;

/**
 * PingSpoofE and F: the fastest transaction answer of the session against a ping measured before the join, which the
 * client could not know to be the reference. O(1) per answer, no allocation unless it reports.
 */
final class ReferencePing {

    /** First judgement this long after the first answer with the reference known, then every step. */
    private static final int FIRST_SECONDS = 60;
    private static final int STEP_SECONDS = 30;
    static final int LAST_SECONDS = 180;
    private static final int MIN_ANSWERS = 600;

    private final SubCheck rule;
    private final String reference;
    private long start;
    private long fastest = Long.MAX_VALUE;
    private int answers;
    /** Seconds from the start to the last judgement (0: none yet), and what it found. */
    int judgedAt;
    long excess = Long.MIN_VALUE;

    ReferencePing(SubCheck rule, String reference) {
        this.rule = rule;
        this.reference = reference;
    }

    void onAnswer(PlayerContext player, long referenceNanos, long rttNanos, long nanos) {
        if (referenceNanos <= 0 || judgedAt >= LAST_SECONDS || rttNanos <= 0 || player.latency().hasOverflowed()) {
            return;
        }
        if (answers++ == 0) {
            start = nanos;
        }
        fastest = Math.min(fastest, rttNanos - sameFrameNanos(player));
        int elapsed = (int) ((nanos - start) / PingSpoofChecks.SECOND);
        if (elapsed < (judgedAt == 0 ? FIRST_SECONDS : judgedAt + STEP_SECONDS) || answers < MIN_ANSWERS) {
            return;
        }
        // From now: answers counted late (a slow server) give one judgement, not one per missed step.
        judgedAt = elapsed;
        excess = fastest - referenceNanos;
        CheckSettings s = rule.settings();
        double excessMs = excess / 1e6;
        if (excessMs <= s.margin) {
            rule.pass(s);
        } else if (s.enabled) {
            rule.failWeighted(player, PingSpoofChecks.weight(excessMs - s.margin), excessMs, String.format(
                    "fastest of %d answers in %d s %.0f ms, %s %.0f ms (+%.0f ms held in the client)", answers, elapsed,
                    fastest / 1e6, reference, referenceNanos / 1e6, excessMs));
        }
    }

    /**
     * An answer waits for a frame. Frames as long as the server's ticks (or a whole number of them) can make every one
     * wait the same time, up to a tick. The margin has room for ticks of 50 ms; {@code /tick rate} makes longer ones.
     */
    private static long sameFrameNanos(PlayerContext player) {
        TickRate rate = player.tickRate();
        return rate == null ? 0L : rate.serverTick() - TickRate.NORMAL_NANOS;
    }
}
