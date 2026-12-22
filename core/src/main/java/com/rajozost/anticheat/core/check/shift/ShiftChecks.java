package com.rajozost.anticheat.core.check.shift;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

import java.util.function.Supplier;

/**
 * ShiftA (F5): a cheat switched on mid-session. See {@code docs/checks/shift.md}.
 *
 * <p>Four measurements, each a stream of samples over non-overlapping blocks of play: aim error (logarithm of the mean yaw error of {@value #HITS} hits on a moving
 * player at 1.5-6 blocks), accuracy (attacks per left click over {@value #CLICKS} fight clicks), click rate (over {@value #FIGHT_TICKS}
 * fight ticks) and ping floor (fastest of the last 64 transaction round trips, every {@value #PING_TICKS} ticks).
 * Each stream learns the player's own level (an exponential mean and variance over the last ~{@value #MEMORY}
 * samples, each learned {@value #DELAY} samples late and never if a shift followed it) and runs a one-sided CUSUM in the direction a cheat moves it (accuracy, clicks
 * and ping up, aim error down): {@code S = max(0, S + z - K)} with {@code z} the sample in standard deviations
 * from the learned level. {@code S} above {@code H + margin} is a shift of that stream.
 *
 * <p>One stream shifting is a player changing style (a new opponent, a tryhard minute). A cheat moves several at once:
 * ShiftA fails when 2+ streams shifted within {@value #WINDOW_SECONDS} s, at most every
 * {@value #COOLDOWN_SECONDS} s, magnitude = shifted streams - 1.
 *
 * <p>Reach is not a stream: the mean distance of a block of hits follows the range the fight is at (0.8 to 2.1 blocks
 * in one legit fight), so it shifted with every change of style; ReachA/HitboxA judge every hit beyond 3.0 exactly.
 *
 * <p>A stream judges only after {@value #WARMUP} samples of its own (minutes of play),
 * so the player is always compared with itself minutes before. After 3 shifts in a row without settling back the
 * stream relearns (the new level is the player's now).
 *
 * <p>It compares the player with itself, so the version does not matter. A 1.9+ client that skips idle ticks sends
 * fewer packets than it runs ticks: the click rate and the target's speed are measured only over spans proven to be one
 * tick ({@link PlayerContext#likelyGap} 0), or a player who stands more would seem to click faster. Network thread,
 * O(1) per packet, fixed arrays, no allocation except the report.
 */
public final class ShiftChecks implements AttackListener, PlayerContext.TickListener {

    static final int AIM = 0;
    static final int ACCURACY = 1;
    static final int CLICKS = 2;
    static final int PING = 3;
    static final int STREAMS = 4;
    static final String[] NAME = {"aim error", "accuracy", "cps", "ping floor"};
    /** +1: a cheat raises the stream; -1: lowers it. */
    static final double[] DIRECTION = {-1.0D, 1.0D, 1.0D, 1.0D};
    /** Smallest standard deviation used (unit of the stream), so a steady stream does not turn noise into a shift. */
    static final double[] SIGMA_MIN = {0.12D, 0.08D, 0.6D, 5.0D};
    static final String[] FORMAT = {"%.1fdeg", "%.0f%%", "%.1f", "%.0fms"};
    static final double[] SHOW = {1.0D, 100.0D, 1.0D, 1.0D};

    /**
     * Smallest standard deviation of the ping floor as a share of the line's own spread at its floor ({@link
     * com.rajozost.anticheat.core.latency.LatencyTracker#recentFloorSpreadNanos}), the learned one or this block's if it
     * is larger: with jitter and packet loss the fastest of 64 round trips moves by tens of ms by itself, and a stall
     * over most of a block spreads that block. A FakeLag that delays everything spreads nothing.
     */
    static final double SPREAD_SHARE = 0.35D;

    /** CUSUM slack per sample (standard deviations): shifts of 1.5+ sd are detected, a steady player alarms about once
     * in 10,000 samples per stream (and two streams must alarm within a minute). */
    static final double K = 0.75D;
    /** CUSUM limit before {@code margin} (standard deviations, summed). */
    static final double H = 5.0D;
    /** In-control samples a stream learns before it judges. */
    static final int WARMUP = 8;
    /** Samples the learned level and spread remember (exponential weight 1/MEMORY). */
    static final int MEMORY = 30;
    /**
     * Samples a judged sample waits before it is learned: one that turns out to be the start of a shift (an alarm
     * within this many samples) is never learned. Learning only samples with the CUSUM at 0 would learn only those on
     * the far side of the level and drift away from the cheat direction.
     */
    static final int DELAY = 4;
    /** Shifts in a row (without settling back) after which a stream relearns. */
    static final int RELEARN = 3;
    static final int WINDOW_SECONDS = 60;
    static final int COOLDOWN_SECONDS = 10;

    static final int HITS = 10;
    static final int CLICKS_PER_SAMPLE = 50;
    static final int FIGHT_TICKS = 100;
    /** Ticks after a hit on a player whose clicks count as fight clicks. */
    static final int FIGHT_WINDOW = 40;
    static final int PING_TICKS = 200;
    /** Horizontal distance band in which a hit's aim error is measured (closer, a small turn sweeps many degrees). */
    static final double AIM_MIN = 1.5D;
    static final double AIM_MAX = 6.0D;
    /** Target speed (blocks per tick, horizontal) from which a target counts as moving. */
    static final double MOVING = 0.1D;
    private static final long SECOND = 1_000_000_000L;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.SHIFT_A);

    // Per stream: learned level, CUSUM, last shift.
    private final double[] mean = new double[STREAMS];
    private final double[] var = new double[STREAMS];
    private final int[] learned = new int[STREAMS];
    private final double[] cusum = new double[STREAMS];
    private final int[] streak = new int[STREAMS];
    private final long[] shiftAt = new long[STREAMS];
    private final double[] shiftFrom = new double[STREAMS];
    private final double[] shiftTo = new double[STREAMS];
    private final double[] shiftSd = new double[STREAMS];
    private final long[] samples = new long[STREAMS];
    private final double[][] pending = new double[STREAMS][DELAY];
    private final int[] pendingCount = new int[STREAMS];
    private final int[] pendingHead = new int[STREAMS];
    private final double[] maxCusum = new double[STREAMS];

    // Sample accumulators.
    private double aimSum;
    private int aimCount;
    private int fightClicks;
    private int fightAttacks;
    private int fightTicks;
    private int fightTickClicks;
    private int pingTicks;
    /** The line's spread at the ping floor, ms: learned, and of the block in judgement. */
    private double pingSpread;
    private double blockSpread;

    private int ticksSinceHit = Integer.MAX_VALUE;
    private int target = Integer.MIN_VALUE;
    private double targetX = Double.NaN;
    private double targetZ = Double.NaN;
    private double targetSpeed;
    private long now;
    private long lastFailure = Long.MIN_VALUE;
    private int maxGroups;

    public ShiftChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
        java.util.Arrays.fill(shiftAt, Long.MIN_VALUE);
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.SHIFT_A;
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult a) {
        if (a.status != AttackResult.Status.OK || a.spectatorPossible || a.mob
                || a.reachLimit != AttackResult.SURVIVAL_REACH) {
            return;
        }
        ticksSinceHit = 0;
        if (a.targetId != target) {
            target = a.targetId;
            targetX = Double.NaN;
            targetSpeed = 0.0D;
        }
        aim(player, a);
    }

    private void aim(PlayerContext player, AttackResult a) {
        if (targetSpeed < MOVING || !player.self().hasPosition()) {
            return;
        }
        TrackedPlayer t = player.entities().get(a.targetId);
        if (t == null || t.branchCount() == 0 || t.degraded()) {
            return;
        }
        double dx = t.branchX(0) - player.self().x();
        double dz = t.branchZ(0) - player.self().z();
        double d = Math.sqrt(dx * dx + dz * dz);
        if (d < AIM_MIN || d > AIM_MAX) {
            return;
        }
        double want = Math.toDegrees(Math.atan2(dz, dx)) - 90.0D;
        aimSum += Math.abs(Math.IEEEremainder(a.curYaw - want, 360.0D));
        if (++aimCount == HITS) {
            // Logarithm: aim error shrinks by a factor (4 to 1.5 deg, 1 to 0.3 deg), whatever the player's level.
            sample(player, AIM, Math.log(Math.max(0.05D, aimSum / HITS)));
            aimSum = 0.0D;
            aimCount = 0;
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        now = nanos;
        boolean oneTick = player.likelyGap() == 0;
        trackTarget(player, oneTick);
        if (ticksSinceHit <= FIGHT_WINDOW) {
            int attacks = player.attacksThisTick();
            int clicks = Math.max(player.clicksThisTick(), attacks);
            fightClicks += clicks;
            fightAttacks += attacks;
            if (fightClicks >= CLICKS_PER_SAMPLE) {
                sample(player, ACCURACY, Math.min(1.0D, (double) fightAttacks / fightClicks));
                fightClicks = 0;
                fightAttacks = 0;
            }
            if (oneTick) {
                fightTickClicks += clicks;
                if (++fightTicks == FIGHT_TICKS) {
                    sample(player, CLICKS, 20.0D * fightTickClicks / FIGHT_TICKS);
                    fightTicks = 0;
                    fightTickClicks = 0;
                }
            }
        }
        if (player.skipsTicks() && player.tickStatusOnly()) {
            // The translator's idle packet, no tick of the client.
            return;
        }
        if (ticksSinceHit < Integer.MAX_VALUE) {
            ticksSinceHit++;
        }
        if (++pingTicks >= PING_TICKS) {
            pingTicks = 0;
            long floor = player.latency().minRecentRttNanos();
            if (floor >= 0) {
                ping(player, floor / 1e6, player.latency().recentFloorSpreadNanos() / 1e6);
            }
        }
    }

    /** Horizontal speed of the current opponent (client's view), for the aim stream's moving-target rule. */
    private void trackTarget(PlayerContext player, boolean oneTick) {
        if (ticksSinceHit > FIGHT_WINDOW || target == Integer.MIN_VALUE) {
            return;
        }
        TrackedPlayer t = player.entities().get(target);
        if (t == null || t.branchCount() == 0) {
            targetX = Double.NaN;
            targetSpeed = 0.0D;
            return;
        }
        double x = t.branchX(0);
        double z = t.branchZ(0);
        if (targetX == targetX && oneTick) {
            double dx = x - targetX;
            double dz = z - targetZ;
            targetSpeed = Math.sqrt(dx * dx + dz * dz);
        }
        targetX = x;
        targetZ = z;
    }

    /** A ping floor with the line's spread at it, learned while no shift builds up. */
    void ping(PlayerContext player, double floor, double spread) {
        blockSpread = spread;
        sample(player, PING, floor);
        if (cusum[PING] == 0.0D) {
            pingSpread += (spread - pingSpread) / Math.min(Math.max(1, learned[PING]), MEMORY);
        }
    }

    /** One sample of a stream: CUSUM against the learned level, then learn it if nothing is shifting. */
    void sample(PlayerContext player, int s, double x) {
        if (Double.isNaN(x) || Double.isInfinite(x)) {
            return;
        }
        samples[s]++;
        if (learned[s] < WARMUP) {
            learn(s, x);
            return;
        }
        CheckSettings settings = config.get().get(CheckType.SHIFT_A);
        double sd = Math.max(Math.sqrt(var[s]), SIGMA_MIN[s]);
        if (s == PING) {
            sd = Math.max(sd, SPREAD_SHARE * Math.max(pingSpread, blockSpread));
        }
        double z = DIRECTION[s] * (x - mean[s]) / sd;
        cusum[s] = Math.max(0.0D, cusum[s] + z - K);
        maxCusum[s] = Math.max(maxCusum[s], cusum[s]);
        if (cusum[s] == 0.0D) {
            streak[s] = 0;
        }
        if (cusum[s] <= H + settings.margin) {
            delay(s, x);
            return;
        }
        pendingCount[s] = 0;
        shiftAt[s] = now;
        shiftFrom[s] = mean[s];
        shiftTo[s] = x;
        shiftSd[s] = cusum[s];
        cusum[s] = 0.0D;
        if (++streak[s] >= RELEARN) {
            streak[s] = 0;
            learned[s] = 0;
            cusum[s] = 0.0D;
        }
        if (settings.enabled) {
            judge(player, settings);
        }
    }

    /** Queues a judged sample; the one leaving the queue is learned. */
    private void delay(int s, double x) {
        int head = pendingHead[s];
        if (pendingCount[s] == DELAY) {
            learn(s, pending[s][head]);
        } else {
            pendingCount[s]++;
        }
        pending[s][head] = x;
        pendingHead[s] = (head + 1) % DELAY;
    }

    private void learn(int s, double x) {
        int n = learned[s];
        if (n == 0) {
            mean[s] = x;
            var[s] = 0.0D;
        } else {
            double alpha = 1.0D / Math.min(n + 1, MEMORY);
            double d = x - mean[s];
            mean[s] += alpha * d;
            var[s] = (1.0D - alpha) * (var[s] + alpha * d * d);
        }
        learned[s] = n + 1;
    }

    private void judge(PlayerContext player, CheckSettings settings) {
        int groups = 0;
        for (int s = 0; s < STREAMS; s++) {
            if (recent(s)) {
                groups++;
            }
        }
        maxGroups = Math.max(maxGroups, groups);
        if (groups < 2) {
            check.pass(settings);
            return;
        }
        if (lastFailure != Long.MIN_VALUE && now - lastFailure < COOLDOWN_SECONDS * SECOND) {
            return;
        }
        check.fail(player, settings, sink, groups - 1, detail(groups));
        lastFailure = now;
    }

    /** Shifted within the window, and since the last failure: one shift counts for one failure only. */
    private boolean recent(int s) {
        return shiftAt[s] != Long.MIN_VALUE && now - shiftAt[s] <= WINDOW_SECONDS * SECOND && shiftAt[s] > lastFailure;
    }

    private String detail(int groups) {
        StringBuilder b = new StringBuilder(96);
        b.append(groups).append(" measurements shifted within ").append(WINDOW_SECONDS).append(" s:");
        for (int s = 0; s < STREAMS; s++) {
            if (recent(s)) {
                b.append(' ').append(NAME[s]).append(' ')
                        .append(String.format(FORMAT[s], shown(s, shiftFrom[s]))).append("->")
                        .append(String.format(FORMAT[s], shown(s, shiftTo[s])))
                        .append(String.format(" (cusum %.1f)", shiftSd[s]));
            }
        }
        return b.toString();
    }

    /** A stream's value in its display unit (aim is learned as a logarithm). */
    private static double shown(int s, double v) {
        return s == AIM ? Math.exp(v) : v * SHOW[s];
    }

    public SubCheck check() {
        return check;
    }

    /** Most streams shifted within one window so far (for {@code /ac info} and the trace statistics). */
    public int maxGroups() {
        return maxGroups;
    }

    /** Samples of a stream so far. */
    public long samples(int stream) {
        return samples[stream];
    }

    /** Learned level of a stream in its display unit (NaN while it learns). */
    public double level(int stream) {
        return learned[stream] < WARMUP ? Double.NaN : shown(stream, mean[stream]) / SHOW[stream];
    }

    /** Highest CUSUM a stream reached (standard deviations). */
    public double maxCusum(int stream) {
        return maxCusum[stream];
    }

    /** Streams with a shift so far, by name, for {@code /ac info}. */
    public String summary() {
        StringBuilder b = new StringBuilder();
        for (int s = 0; s < STREAMS; s++) {
            b.append(s == 0 ? "" : ", ").append(NAME[s]).append(' ').append(samples[s]);
            if (learned[s] >= WARMUP) {
                b.append(String.format(" @" + FORMAT[s], shown(s, mean[s])))
                        .append(String.format(" max %.1f", maxCusum[s]));
            }
        }
        return b.toString();
    }
}
