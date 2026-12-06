package com.rajozost.anticheat.core.check.lagscore;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/**
 * LagScoreA: the lag checks (Backtrack, FakeLag, Blink, PingSpoof) together. See {@code docs/checks/lagscore.md}.
 *
 * <p>Each lag check fails on its own evidence and needs its buffer to reach its threshold before it confirms. A lag
 * cheat tuned to stay just under each of them still leaves failures in several: holds in fights (BacktrackA), hits on
 * positions the target had left (BacktrackE), keep-alives passing held answers (FakeLagC, PingSpoofG). This check
 * keeps, per lag check, how far its buffer got toward its threshold (0-1) at its latest failure, halved every
 * {@value #HALF_LIFE_SECONDS} s. A failure of a lag check makes it judge: it fails when at least
 * {@value #MIN_CHECKS} different checks hold {@value #MIN_LEVEL} or more and together more than 1 + {@code margin}.
 * One check alone never fails it, however high, so a legit line that trips one check (bad wifi and BacktrackA) adds
 * nothing. A failure every {@value #COOLDOWN_SECONDS} s at most adds 1 + (score - 1, at most 1) to its buffer, which
 * is halved like the levels.
 *
 * <p>Fed the session's lag violations ({@link #counts}) after they were reported, so it costs nothing until a lag check
 * fails: O(lag checks) per such failure, a few arrays, no allocation except the report. Its own failures go to
 * {@code sink}.
 */
public final class LagScoreChecks implements ViolationSink, PlayerContext.TickListener {

    static final int HALF_LIFE_SECONDS = 60;
    static final double MIN_LEVEL = 0.25D;
    static final int MIN_CHECKS = 2;
    static final int COOLDOWN_SECONDS = 5;
    private static final long SECOND = 1_000_000_000L;
    private static final double LN2 = Math.log(2.0D);

    /** The checks whose failures count, in a fixed order. */
    static final CheckType[] INPUTS = inputs();

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final PlayerContext player;
    private final double[] level = new double[INPUTS.length];
    private final long[] levelAt = new long[INPUTS.length];
    private static final int[] SLOT = slots();

    private volatile long now = Long.MIN_VALUE;
    private long lastFailure = Long.MIN_VALUE;
    private double buffer;
    private long bufferAt;
    private long failures;
    private int violations;
    private double maxScore;

    public LagScoreChecks(Supplier<CheckConfig> config, ViolationSink sink, PlayerContext player) {
        this.config = config;
        this.sink = sink;
        this.player = player;
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.LAGSCORE_A;
    }

    /** True for the checks this one adds up. */
    public static boolean counts(CheckType type) {
        return SLOT[type.ordinal()] >= 0;
    }

    @Override
    public void onClientTick(PlayerContext p, long nanos) {
        now = nanos;
    }

    /** Adds {@code v} to the score if it is a lag check's (others are ignored); may report a LagScoreA failure. */
    @Override
    public synchronized void onViolation(Violation v) {
        int slot = SLOT[v.check.ordinal()];
        if (slot < 0 || now == Long.MIN_VALUE) {
            return;
        }
        CheckConfig cfg = config.get();
        double threshold = cfg.get(v.check).threshold;
        double fresh = threshold > 0 ? Math.min(1.0D, Math.max(0.0D, v.buffer / threshold)) : 1.0D;
        level[slot] = Math.max(decayed(level[slot], levelAt[slot]), fresh);
        levelAt[slot] = now;
        CheckSettings s = cfg.get(CheckType.LAGSCORE_A);
        if (!s.enabled) {
            return;
        }
        double score = 0.0D;
        int checks = 0;
        for (int i = 0; i < INPUTS.length; i++) {
            double l = decayed(level[i], levelAt[i]);
            if (l >= MIN_LEVEL) {
                score += l;
                checks++;
            }
        }
        if (checks < MIN_CHECKS) {
            return;
        }
        maxScore = Math.max(maxScore, score);
        if (!(score > 1.0D + s.margin)
                || (lastFailure != Long.MIN_VALUE && now - lastFailure < COOLDOWN_SECONDS * SECOND)) {
            return;
        }
        lastFailure = now;
        failures++;
        buffer = Math.min(2.0D * s.threshold, decayed(buffer, bufferAt) + 1.0D + Math.min(1.0D, score - 1.0D));
        bufferAt = now;
        boolean confirmed = buffer >= s.threshold;
        if (confirmed) {
            violations++;
        }
        sink.onViolation(new Violation(CheckType.LAGSCORE_A, player.uuid(), player.name(), (int) failures, confirmed,
                buffer, score - 1.0D, detail(score), player.latency().medianRttNanos()));
    }

    private String detail(double score) {
        StringBuilder b = new StringBuilder("lag checks together ");
        b.append(String.format("%.2f", score)).append(':');
        for (int i = 0; i < INPUTS.length; i++) {
            double l = decayed(level[i], levelAt[i]);
            if (l >= MIN_LEVEL) {
                b.append(' ').append(INPUTS[i].id()).append(' ').append(String.format("%.2f", l));
            }
        }
        return b.toString();
    }

    private double decayed(double value, long at) {
        if (value <= 0.0D || now <= at) {
            return value;
        }
        return value * Math.exp(-LN2 * (now - at) / (double) (HALF_LIFE_SECONDS * SECOND));
    }

    public long failures() {
        return failures;
    }

    public int violations() {
        return violations;
    }

    /** Highest score with at least {@value #MIN_CHECKS} checks seen (for the trace statistics). */
    public double maxScore() {
        return maxScore;
    }

    private static CheckType[] inputs() {
        java.util.List<CheckType> list = new java.util.ArrayList<>();
        for (CheckType t : CheckType.values()) {
            String f = t.family();
            if (f.equals("Backtrack") || f.equals("FakeLag") || f.equals("Blink") || f.equals("PingSpoof")) {
                list.add(t);
            }
        }
        return list.toArray(new CheckType[0]);
    }

    private static int[] slots() {
        int[] slots = new int[CheckType.values().length];
        java.util.Arrays.fill(slots, -1);
        for (int i = 0; i < INPUTS.length; i++) {
            slots[INPUTS[i].ordinal()] = i;
        }
        return slots;
    }
}
