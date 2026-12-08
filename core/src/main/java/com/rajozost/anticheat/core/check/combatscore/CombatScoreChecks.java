package com.rajozost.anticheat.core.check.combatscore;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.combat.CombatEvidence;
import com.rajozost.anticheat.core.combat.CombatEvidence.Signal;

import java.util.Arrays;
import java.util.function.Supplier;

/**
 * CombatScoreA: the combat measurements together. See {@code docs/checks/combatscore.md}.
 *
 * <p>Each combat check judges one measurement against its own limit, set just past the most extreme legit player. A
 * closet cheat stays under each limit but sits on the far side of typical in several at once: aim error a little too
 * steady, clicks a little too even, too few misses. This check reads the newest value of each {@link Signal}
 * ({@link CombatEvidence}) and turns it into a level: 0 at {@link #ZERO} (a typical player), 1 at {@link #FULL} (the
 * check's own limit), linear between and capped at 1. A level is halved every {@value #HALF_LIFE_SECONDS} s after its
 * measurement, so a value from an old fight fades. The signals form independent groups ({@link #GROUP}: aim, clicks,
 * accuracy, knockback timing); a group counts with its highest level. On a new measurement it judges: it fails when at
 * least {@value #MIN_GROUPS} groups hold {@value #MIN_LEVEL} or more and together more than {@link #LIMIT} +
 * {@code margin}. One group alone never fails it, however high (that is its own check's job). A failure every
 * {@value #COOLDOWN_SECONDS} s at most.
 *
 * <p>The accuracy (attacks per click over the last {@value #ACCURACY_CLICKS} clicks in fights) is measured here; the
 * others come from AimI, AimF, AutoClickerD and VelocityG, whether those are enabled or not. O(signals) per
 * measurement, fixed arrays, no allocation except the report.
 */
public final class CombatScoreChecks implements AttackListener, PlayerContext.TickListener {

    static final int HALF_LIFE_SECONDS = 60;
    static final double MIN_LEVEL = 0.25D;
    static final int MIN_GROUPS = 2;
    /** Score (sum of the levels of {@link #MIN_GROUPS}+ groups) that fails, before {@code margin}. */
    static final double LIMIT = 1.5D;
    /**
     * Independent groups of signals (index = {@link Signal#ordinal()}): the aim signals measure the same hand, so only
     * the highest of them counts.
     */
    static final int[] GROUP = new int[Signal.ALL.length];
    static final String[] GROUP_NAME = {"aim", "clicks", "accuracy", "kb timing"};
    static final int COOLDOWN_SECONDS = 5;
    static final int ACCURACY_CLICKS = 100;
    /** Clicks between two accuracy measurements. */
    static final int ACCURACY_STEP = 10;
    /** Ticks after a hit whose clicks count as fight clicks. */
    static final int FIGHT_TICKS = 40;
    private static final long SECOND = 1_000_000_000L;
    private static final double LN2 = Math.log(2.0D);

    /** Value of each signal at level 0 (index = {@link Signal#ordinal()}). */
    static final double[] ZERO = new double[Signal.ALL.length];
    /** Value of each signal at level 1. Below {@link #ZERO} for a signal where low is suspicious. */
    static final double[] FULL = new double[Signal.ALL.length];

    static {
        set(Signal.AIM_SPREAD, 3.0D, 1.0D);
        set(Signal.AIM_OVERSHOOT, 6.0D, 1.0D);
        set(Signal.CLICK_EVEN, 0.55D, 0.83D);
        set(Signal.KB_HIT_TIMING, -2.0D, -6.0D);
        set(Signal.ACCURACY, 0.70D, 1.0D);
    }

    static {
        GROUP[Signal.AIM_SPREAD.ordinal()] = 0;
        GROUP[Signal.AIM_OVERSHOOT.ordinal()] = 0;
        GROUP[Signal.CLICK_EVEN.ordinal()] = 1;
        GROUP[Signal.ACCURACY.ordinal()] = 2;
        GROUP[Signal.KB_HIT_TIMING.ordinal()] = 3;
    }

    private static void set(Signal s, double zero, double full) {
        ZERO[s.ordinal()] = zero;
        FULL[s.ordinal()] = full;
    }

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.COMBATSCORE_A);
    private final double[] value = new double[Signal.ALL.length];
    private final double[] level = new double[Signal.ALL.length];
    private final long[] levelAt = new long[Signal.ALL.length];
    private final boolean[] measured = new boolean[Signal.ALL.length];
    private final double[] groupLevel = new double[GROUP_NAME.length];

    private final boolean[] hit = new boolean[ACCURACY_CLICKS];
    private int clickCount;
    private int clickNext;
    private int hitCount;
    private int sinceMeasure;
    private int ticksSinceAttack = Integer.MAX_VALUE;

    private long now;
    private long lastFailure = Long.MIN_VALUE;
    private double maxScore;

    public CombatScoreChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.COMBATSCORE_A;
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult a) {
        if (a.status != AttackResult.Status.OK || a.spectatorPossible
                || a.reachLimit != AttackResult.SURVIVAL_REACH) {
            return;
        }
        ticksSinceAttack = 0;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        now = nanos;
        if (ticksSinceAttack <= FIGHT_TICKS) {
            int attacks = player.attacksThisTick();
            int clicks = Math.max(player.clicksThisTick(), attacks);
            for (int i = 0; i < clicks; i++) {
                click(player, i < attacks);
            }
        }
        if (ticksSinceAttack < Integer.MAX_VALUE) {
            ticksSinceAttack++;
        }
        CombatEvidence e = player.evidence();
        boolean fresh = false;
        for (Signal s : Signal.ALL) {
            if (e.take(s)) {
                int i = s.ordinal();
                value[i] = e.value(s);
                level[i] = level(s, value[i]);
                levelAt[i] = nanos;
                measured[i] = true;
                fresh = true;
            }
        }
        if (fresh) {
            judge(player);
        }
    }

    private void click(PlayerContext player, boolean attack) {
        if (clickCount == ACCURACY_CLICKS) {
            hitCount -= hit[clickNext] ? 1 : 0;
        } else {
            clickCount++;
        }
        hit[clickNext] = attack;
        hitCount += attack ? 1 : 0;
        clickNext = (clickNext + 1) % ACCURACY_CLICKS;
        if (clickCount == ACCURACY_CLICKS && ++sinceMeasure >= ACCURACY_STEP) {
            sinceMeasure = 0;
            player.evidence().offer(Signal.ACCURACY, (double) hitCount / ACCURACY_CLICKS);
        }
    }

    /** Level 0-1 of a measured value. */
    static double level(Signal s, double value) {
        double zero = ZERO[s.ordinal()];
        double full = FULL[s.ordinal()];
        double l = (value - zero) / (full - zero);
        return l <= 0.0D ? 0.0D : Math.min(1.0D, l);
    }

    private void judge(PlayerContext player) {
        Arrays.fill(groupLevel, 0.0D);
        for (int i = 0; i < level.length; i++) {
            groupLevel[GROUP[i]] = Math.max(groupLevel[GROUP[i]], decayed(i));
        }
        double score = 0.0D;
        int groups = 0;
        for (double l : groupLevel) {
            if (l >= MIN_LEVEL) {
                score += l;
                groups++;
            }
        }
        if (groups < MIN_GROUPS) {
            return;
        }
        maxScore = Math.max(maxScore, score);
        CheckSettings s = config.get().get(CheckType.COMBATSCORE_A);
        if (!s.enabled) {
            return;
        }
        if (!(score > LIMIT + s.margin)) {
            check.pass(s);
            return;
        }
        if (lastFailure != Long.MIN_VALUE && now - lastFailure < COOLDOWN_SECONDS * SECOND) {
            return;
        }
        lastFailure = now;
        check.fail(player, s, sink, score - LIMIT - s.margin, detail(score));
    }

    private String detail(double score) {
        StringBuilder b = new StringBuilder("combat measurements together ");
        b.append(String.format("%.2f", score)).append(':');
        for (Signal s : Signal.ALL) {
            double l = decayed(s.ordinal());
            if (l >= MIN_LEVEL) {
                b.append(' ').append(name(s)).append(' ').append(format(s, value[s.ordinal()]))
                        .append(String.format(" (%.2f)", l));
            }
        }
        return b.toString();
    }

    private static String name(Signal s) {
        switch (s) {
            case AIM_SPREAD:
                return "aim spread";
            case CLICK_EVEN:
                return "even clicks";
            case AIM_OVERSHOOT:
                return "aim crossed through";
            case KB_HIT_TIMING:
                return "hits in kb tick";
            default:
                return "accuracy";
        }
    }

    private static String format(Signal s, double v) {
        switch (s) {
            case AIM_SPREAD:
                return String.format("%.2fdeg", v);
            case KB_HIT_TIMING:
                return String.format("1e%.1f", v);
            case AIM_OVERSHOOT:
                return String.format("%.0f/30", v);
            default:
                return String.format("%.0f%%", v * 100.0D);
        }
    }

    private double decayed(int i) {
        if (!measured[i] || level[i] <= 0.0D) {
            return 0.0D;
        }
        long age = now - levelAt[i];
        return age <= 0 ? level[i] : level[i] * Math.exp(-LN2 * age / (double) (HALF_LIFE_SECONDS * SECOND));
    }

    /** Score that fails with the current margin. */
    public double limit() {
        return LIMIT + config.get().get(CheckType.COMBATSCORE_A).margin;
    }

    public SubCheck check() {
        return check;
    }

    /** Highest score with at least {@value #MIN_GROUPS} groups seen (for /ac info and the trace statistics). */
    public double maxScore() {
        return maxScore;
    }
}
