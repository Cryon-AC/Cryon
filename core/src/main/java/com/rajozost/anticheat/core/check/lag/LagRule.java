package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/** One rule of the lag checks: its buffer, and how often what it looks for was seen. */
final class LagRule {

    final SubCheck check;
    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    /** Holds or stalls seen that are of the rule's kind, failed or not. */
    long seen;

    LagRule(SubCheck check, Supplier<CheckConfig> config, ViolationSink sink) {
        this.check = check;
        this.config = config;
        this.sink = sink;
    }

    CheckSettings settings() {
        return config.get().get(check.type);
    }

    void fail(PlayerContext player, CheckSettings s, double weight, double magnitude, String detail) {
        check.failWeighted(player, s, sink, weight, magnitude, detail);
    }

    /** A failure that is not reported yet ({@link #report}). */
    Violation failDeferred(PlayerContext player, CheckSettings s, double weight, double magnitude, String detail) {
        return check.failDeferred(player, s, weight, magnitude, detail);
    }

    void report(Violation violation) {
        check.report(sink, violation);
    }

    /** True if the rule is on and its buffer is at or above the threshold. */
    boolean confirmed() {
        CheckSettings s = settings();
        return s.enabled && check.buffer() >= s.threshold;
    }
}
