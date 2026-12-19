package com.rajozost.anticheat.core.check.combatscore;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.Violation;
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
 * <p>The accuracy (attacks per click over the last {@value #ACCURACY_CLICKS} clicks in fights) and the hit-select
 * share (landed hits followed by silence until the damage pause ended) are measured here; the others come from AimI,
 * AimF, AutoClickerD and VelocityG, whether those are enabled or not. O(signals) per measurement, fixed arrays, no
 * allocation except the report.
 *
 * <p>Near misses: a failure of a combat check ({@link #counts}) that its buffer did not confirm is a sub-threshold
 * signal too. It gives the check's group (Reach/Hitbox their own, Aim/KillAura aim, AutoClicker clicks, HitSelect hit
 * select, Velocity/KeepSprint/WTap/Knockback knockback) the level buffer / threshold, decayed like the measurements;
 * a group counts with its highest level of any kind. Fed the session's violations ({@link #onViolation}) from any
 * thread; judged on the next client tick.
 */
public final class CombatScoreChecks implements AttackListener, PlayerContext.TickListener, ViolationSink {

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
    static final String[] GROUP_NAME = {"aim", "clicks", "accuracy", "kb timing", "hit select", "reach", "knockback"};
    static final int AIM = 0;
    static final int CLICKS = 1;
    static final int HIT_SELECT = 4;
    static final int REACH = 5;
    static final int KNOCKBACK = 6;
    /** Group of each check type's near misses (index = {@link CheckType#ordinal()}), -1 if it does not count. */
    private static final int[] NEAR_GROUP = nearGroups();
    static final int COOLDOWN_SECONDS = 5;
    static final int ACCURACY_CLICKS = 100;
    /** Clicks between two accuracy measurements. */
    static final int ACCURACY_STEP = 10;
    /** Ticks after a hit whose clicks count as fight clicks. */
    static final int FIGHT_TICKS = 40;
    /** Landed-hit cycles the hit-select share is measured over. */
    static final int CYCLES = 20;
    /** {@code hurtResistantTime} 20, damage again at 10: client ticks after a landed hit until the next one lands. */
    static final int DAMAGE_PAUSE = 10;
    /** Last tick of the window a hit-select module clicks in (HitSelectA's window). */
    static final int SELECT_LATE = 12;
    private static final long SECOND = 1_000_000_000L;
    private static final double LN2 = Math.log(2.0D);

    /** Value of each signal at level 0 (index = {@link Signal#ordinal()}). */
    static final double[] ZERO = new double[Signal.ALL.length];
    /** Value of each signal at level 1. Below {@link #ZERO} for a signal where low is suspicious. */
    static final double[] FULL = new double[Signal.ALL.length];

    static {
        set(Signal.AIM_SPREAD, 3.0D, 1.0D);
        set(Signal.AIM_OVERSHOOT, 22.0D, 4.0D);
        set(Signal.CLICK_EVEN, 0.55D, 0.83D);
        set(Signal.KB_HIT_TIMING, -2.0D, -6.0D);
        set(Signal.ACCURACY, 0.70D, 1.0D);
        set(Signal.HIT_SELECT, 0.25D, 0.90D);
    }

    static {
        GROUP[Signal.AIM_SPREAD.ordinal()] = 0;
        GROUP[Signal.AIM_OVERSHOOT.ordinal()] = 0;
        GROUP[Signal.CLICK_EVEN.ordinal()] = 1;
        GROUP[Signal.ACCURACY.ordinal()] = 2;
        GROUP[Signal.KB_HIT_TIMING.ordinal()] = 3;
        GROUP[Signal.HIT_SELECT.ordinal()] = HIT_SELECT;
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

    private final boolean[] selected = new boolean[CYCLES];
    private int cycleCount;
    private int cycleNext;
    private int selectedCount;
    /** Client ticks seen: the tick being built while an attack arrives. */
    private long tick;
    private int lastTarget = Integer.MIN_VALUE;
    private long landedTick;
    /** True while the latest landed hit waits for its first click. */
    private boolean cycleOpen;

    /** Near misses per group: level at the failure, when, and which check (guarded by {@code this}). */
    private final double[] nearLevel = new double[GROUP_NAME.length];
    private final long[] nearAt = new long[GROUP_NAME.length];
    private final CheckType[] nearCheck = new CheckType[GROUP_NAME.length];
    private final double[] pendingNear = new double[GROUP_NAME.length];
    private final CheckType[] pendingCheck = new CheckType[GROUP_NAME.length];
    private volatile boolean nearPending;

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
        if (a.targetId != lastTarget || tick - landedTick >= DAMAGE_PAUSE) {
            lastTarget = a.targetId;
            landedTick = tick;
            cycleOpen = true;
        }
    }

    /** True for the checks whose unconfirmed failures count as near misses. */
    public static boolean counts(CheckType type) {
        return NEAR_GROUP[type.ordinal()] >= 0;
    }

    /** A combat check's failure ({@link #counts}; others are ignored), from any thread. Judged on the next tick. */
    @Override
    public void onViolation(Violation v) {
        int g = NEAR_GROUP[v.check.ordinal()];
        if (g < 0) {
            return;
        }
        double threshold = config.get().get(v.check).threshold;
        double l = v.confirmed || threshold <= 0.0D ? 1.0D : Math.min(1.0D, Math.max(0.0D, v.buffer / threshold));
        synchronized (this) {
            if (l >= pendingNear[g]) {
                pendingNear[g] = l;
                pendingCheck[g] = v.check;
            }
        }
        nearPending = true;
    }

    private synchronized void takeNearMisses(long nanos) {
        nearPending = false;
        for (int g = 0; g < pendingNear.length; g++) {
            CheckType c = pendingCheck[g];
            if (c == null) {
                continue;
            }
            if (pendingNear[g] >= decayedNear(g)) {
                nearLevel[g] = pendingNear[g];
                nearAt[g] = nanos;
                nearCheck[g] = c;
            }
            pendingNear[g] = 0.0D;
            pendingCheck[g] = null;
        }
    }

    /** Judges the open landed-hit cycle with this tick's clicks: the first click after the hit decides it. */
    private void cycle(PlayerContext player, int clicks) {
        long d = tick - landedTick;
        if (!cycleOpen || d <= 0 || (clicks == 0 && d <= SELECT_LATE)) {
            return;
        }
        cycleOpen = false;
        boolean sel = clicks > 0 && d >= DAMAGE_PAUSE;
        if (cycleCount == CYCLES) {
            selectedCount -= selected[cycleNext] ? 1 : 0;
        } else {
            cycleCount++;
        }
        selected[cycleNext] = sel;
        selectedCount += sel ? 1 : 0;
        cycleNext = (cycleNext + 1) % CYCLES;
        if (cycleCount == CYCLES) {
            player.evidence().offer(Signal.HIT_SELECT, (double) selectedCount / CYCLES);
        }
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
        cycle(player, Math.max(player.clicksThisTick(), player.attacksThisTick()));
        tick++;
        CombatEvidence e = player.evidence();
        boolean fresh = false;
        if (nearPending) {
            takeNearMisses(nanos);
            fresh = true;
        }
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
        synchronized (this) {
            for (int g = 0; g < groupLevel.length; g++) {
                groupLevel[g] = Math.max(groupLevel[g], decayedNear(g));
            }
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
        synchronized (this) {
            for (int g = 0; g < nearLevel.length; g++) {
                double l = decayedNear(g);
                if (l >= MIN_LEVEL) {
                    b.append(' ').append(nearCheck[g].id()).append(String.format(" near miss (%.2f)", l));
                }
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
            case HIT_SELECT:
                return "silent until damage";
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
                return String.format("%.0f/150", v);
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

    private double decayedNear(int g) {
        if (nearCheck[g] == null || nearLevel[g] <= 0.0D) {
            return 0.0D;
        }
        long age = now - nearAt[g];
        return age <= 0 ? nearLevel[g] : nearLevel[g] * Math.exp(-LN2 * age / (double) (HALF_LIFE_SECONDS * SECOND));
    }

    private static int[] nearGroups() {
        CheckType[] types = CheckType.values();
        int[] groups = new int[types.length];
        for (int i = 0; i < types.length; i++) {
            groups[i] = nearGroup(types[i].family());
        }
        return groups;
    }

    private static int nearGroup(String family) {
        switch (family) {
            case "Aim":
            case "KillAura":
                return AIM;
            case "AutoClicker":
                return CLICKS;
            case "HitSelect":
                return HIT_SELECT;
            case "Reach":
            case "Hitbox":
                return REACH;
            case "Velocity":
            case "KeepSprint":
            case "WTap":
            case "KnockbackDelay":
            case "KnockbackDisplace":
                return KNOCKBACK;
            default:
                return -1;
        }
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
