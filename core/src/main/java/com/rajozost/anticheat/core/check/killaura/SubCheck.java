package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.UUID;

/**
 * Buffer and counters of one KillAura sub-check for one player, with the same rules as the other checks
 * ({@link CheckSettings}): a failure adds {@code 1 + min(1, magnitude / 0.25)}, a pass removes {@code decay}, every
 * failure is reported and it is confirmed once the buffer reaches the threshold. Not thread-safe; each instance is
 * used by one thread.
 */
final class SubCheck {

    /** Magnitude at which a failure gets the full weight of 2. */
    static final double FULL_WEIGHT_AT = 0.25D;

    final CheckType type;
    private double buffer;
    private int violations;
    private long failures;

    SubCheck(CheckType type) {
        this.type = type;
    }

    void pass(CheckSettings s) {
        buffer = Math.max(0.0D, buffer - s.decay);
    }

    void fail(PlayerContext player, CheckSettings s, ViolationSink sink, double magnitude, String detail) {
        fail(player.uuid(), player.name(), player.latency().medianRttNanos(), s, sink, magnitude, detail);
    }

    /** As above, for a thread that must not read the player's context: identity and ping captured beforehand. */
    void fail(UUID player, String name, long pingNanos, CheckSettings s, ViolationSink sink, double magnitude,
              String detail) {
        failures++;
        double weight = 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT);
        buffer = Math.min(2.0D * s.threshold, buffer + weight);
        boolean confirmed = buffer >= s.threshold;
        if (confirmed) {
            violations++;
        }
        sink.onViolation(new Violation(type, player, name, (int) failures, confirmed, buffer, magnitude, detail,
                pingNanos));
    }

    double buffer() {
        return buffer;
    }

    int violations() {
        return violations;
    }

    long failures() {
        return failures;
    }
}
