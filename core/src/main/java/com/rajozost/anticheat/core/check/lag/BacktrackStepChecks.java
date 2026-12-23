package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;

import java.util.function.Supplier;

/**
 * BacktrackG: the fast round trips rise by the same few milliseconds in fight after fight. See
 * {@code docs/checks/backtrack-fakelag.md}.
 */
public final class BacktrackStepChecks extends CheckFamily
        implements PlayerContext.TransactionListener, PlayerContext.TickListener,
        AttackListener {

    static final int STEP_MS = 9;
    static final int FIGHTS = 3;
    static final int BIG_STEP_MS = 60;
    static final int BIG_FIGHTS = 2;
    static final int WINDOW_SECONDS = 300;
    /** Standard errors of the calm blocks' level and the fights' together. */
    static final int SIGMAS = 5;
    /** Standard errors on top of the step itself: a lift just beyond it is no noise. */
    static final int STEP_SIGMAS = 1;
    static final int COMBAT_MS = 1000;
    static final int CALM_AFTER_ATTACK_MS = 3000;
    static final int FIGHT_GAP_MS = 3000;
    static final int SMOOTH_GAP_MS = 150;
    /** Ticks and answers of one frame are written at once. */
    static final int SAME_FRAME_MS = 15;
    static final int QUEUED_MS = 100;
    /** Packets written at once. */
    static final int BURST_MS = 5;
    /** Of a fight's ticks this share (percent) ends a burst when own packets are flushed every few ticks. */
    static final int FLUSHED_PERCENT = 14;
    static final int CALM_FLUSHED_PERCENT = 4;
    static final int MIN_FLUSHED = 8;
    /** Blocks the fights of the window must have together, and one fight for the big step. */
    static final int MIN_BLOCKS = 6;
    static final int MIN_BIG_BLOCKS = 2;
    /** The fights' own spread counts from this many blocks beyond the first of each. */
    static final int MIN_FREE_BLOCKS = 3;
    /** ... and up to this many times the calm blocks' variance: a hold that lets go within a fight spreads them more. */
    static final int WIDER = 4;
    /** A line that moved over a fight was not in the middle all through it: what is left of the move, squared. */
    static final double MOVED_LEFT = 0.2D;
    /** The fewest runs of ticks, calm and in the fights, that say something. */
    static final int MIN_RUNS = 4;
    /** One run's or block's spread strays from the next by half of it: 1.6 standard errors of their median, times √n. */
    private static final double SPREAD_NOISE = 1D;
    /** Nobody fights at under 10 fps. */
    private static final int LONGEST_FRAME_MS = 100;
    /** The answers' own spread counts beside the ticks' only where both grew to more than this many times the calm one. */
    private static final int BOTH_GREW = 2;
    private static final int CLUSTER = 64;
    /** The fight in progress and the last eight. */
    private static final int FIGHT_RING = 9;
    static final int POOL = FIGHT_RING * StepFight.BLOCKS;
    private static final long MS = 1_000_000L;
    private static final long SECOND = 1_000_000_000L;
    /** A fight is closed once its last answers can no longer be on their way. */
    private static final long FIGHT_CLOSE_NANOS = (FIGHT_GAP_MS + 2000L) * MS;

    private final SubCheck check = sub(CheckType.BACKTRACK_G);

    private long lastAttack = Long.MIN_VALUE;
    private long lastTick = Long.MIN_VALUE;
    /**
     * The last sign that the client's loop ran: its last tick, and for a client that skips idle ticks
     * ({@link PlayerContext#skipsTicks}) its last answer too.
     */
    private long lastRun = Long.MIN_VALUE;
    /** The last gap over {@link #SMOOTH_GAP_MS} between two {@link #lastRun}s: the one before it and the one after. */
    private long gapFrom = Long.MIN_VALUE;
    private long gapTo = Long.MIN_VALUE;
    private long droppedAnswers;

    // The answers that arrived in one burst, until the next one shows how much was written before it.
    private final long[] clusterSent = new long[CLUSTER];
    private final long[] clusterRtt = new long[CLUSTER];
    private final boolean[] clusterInGap = new boolean[CLUSTER];
    private int clusterSize;
    private long clusterAt = Long.MIN_VALUE;
    private long clusterFirst;
    private long clusterLast;

    private final AnswerBlock calm = new AnswerBlock();
    private final AnswerBlock fighting = new AnswerBlock();
    private final TickRun run = new TickRun();

    private final CalmLine calmLine = new CalmLine();

    /** {@link #current} is the one in progress. */
    private final StepFight[] fights = new StepFight[FIGHT_RING];
    private int current;
    private boolean fight;
    private boolean fightKnown;
    /** The last judged fight still waits for the calm play after it ({@link CalmLine#moved}). */
    private boolean unsettled;
    private boolean answeredSinceTick;
    /** Calm ticks and those of them that ended a burst; halved now and then, so they follow the line. */
    private int calmTicks;
    private int calmBursts;
    private boolean inBurst;

    private final float[] scratch = new float[POOL];
    private int judged;
    private int stepped;
    private long lastStep = Long.MIN_VALUE;
    /** Recent own attacks (arrival), so an answer is filed by the attack at or before its send time. */
    private static final int ATTACK_RING = 32;
    private final long[] attacks = new long[ATTACK_RING];
    private int attackNext;
    private int attackStored;

    public BacktrackStepChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.BACKTRACK_G);
        for (int i = 0; i < FIGHT_RING; i++) {
            fights[i] = new StepFight();
        }
    }

    /**
     * Mobs are fighting too; an attack on an id the client was never sent (the server ignores it) is not: it would keep
     * every second "fighting", so the calm level was never learnt (review 2026-12-20).
     */
    @Override
    public boolean acceptsMobs() {
        return true;
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        if (attack.status == AttackResult.Status.UNKNOWN_TARGET) {
            return;
        }
        long nanos = attack.arrivalNanos;
        if (lastAttack == Long.MIN_VALUE || nanos - lastAttack > FIGHT_GAP_MS * MS) {
            if (fight) {
                endFight(player, nanos);
            }
            settle();
            fight = true;
            fighting.clear();
            calm.clear();
            fights[current].start();
            fightKnown = calmLine.learn(fights[current], nanos);
        }
        lastAttack = Math.max(lastAttack, nanos);
        attacks[attackNext] = nanos;
        attackNext = (attackNext + 1) % ATTACK_RING;
        attackStored = Math.min(attackStored + 1, ATTACK_RING);
    }

    /** The next fight starts: the calm play since the last one tells whether the line itself had moved. */
    private void settle() {
        if (!unsettled) {
            return;
        }
        unsettled = false;
        StepFight f = fights[(current + FIGHT_RING - 1) % FIGHT_RING];
        float moved = calmLine.moved(f, lastAttack + CALM_AFTER_ATTACK_MS * MS);
        if (!Float.isNaN(moved)) {
            f.calmMoved(moved);
        }
    }

    /**
     * The latest attack at or before {@code nanos}, or {@code Long.MIN_VALUE}. A Backtrack that holds the answers longer
     * than the time between hits has newer attacks than the answer's send time by the time it arrives. O(32).
     */
    private long attackAtOrBefore(long nanos) {
        for (int k = 1; k <= attackStored; k++) {
            long t = attacks[Math.floorMod(attackNext - k, ATTACK_RING)];
            if (t - nanos <= 0) {
                return t;
            }
        }
        return Long.MIN_VALUE;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (player.skipsTicks() && player.tickStatusOnly()) {
            // ViaVersion's idle packet for a 1.9+ client: written on the translator's clock, not a tick of the client.
            return;
        }
        fileTick(nanos, player.skipsTicks());
        fileBurst(nanos);
        lastTick = nanos;
        ran(nanos);
        if (fight && nanos - lastAttack > FIGHT_CLOSE_NANOS) {
            endFight(player, nanos);
        }
    }

    /** The client's loop ran: a tick, or an answer of a client that skips idle ticks. */
    private void ran(long nanos) {
        if (lastRun != Long.MIN_VALUE && nanos - lastRun > SMOOTH_GAP_MS * MS) {
            gapFrom = lastRun;
            gapTo = nanos;
        }
        lastRun = nanos;
    }

    /** Files how much the ticks' arrival spread, as calm or as the fight's. */
    private void fileTick(long nanos, boolean skipsTicks) {
        double gap = lastTick == Long.MIN_VALUE ? Double.MAX_VALUE : (nanos - lastTick) / 1e6;
        float spread = run.tick(gap, skipsTicks);
        if (spread == TickRun.NONE) {
            return;
        }
        if (lastAttack == Long.MIN_VALUE || lastTick - lastAttack > CALM_AFTER_ATTACK_MS * MS) {
            calmLine.addRun(lastTick, spread);
        } else if (fight && lastTick - lastAttack <= COMBAT_MS * MS) {
            fights[current].addRun(spread);
        }
    }

    /**
     * Counts bursts of ticks with an answer between two of them. A frame that runs several ticks has answered everything
     * before the first: only packets held on their way, by the line or by a FakeLag, arrive like that.
     */
    private void fileBurst(long nanos) {
        boolean burst = lastTick != Long.MIN_VALUE && nanos - lastTick <= BURST_MS * MS;
        boolean first = burst && !inBurst && answeredSinceTick;
        answeredSinceTick = false;
        inBurst = burst && (inBurst || first);
        if (lastAttack == Long.MIN_VALUE || nanos - lastAttack > CALM_AFTER_ATTACK_MS * MS) {
            calmTicks++;
            calmBursts += first ? 1 : 0;
            if (calmTicks >= CalmLine.MAX_AGE_SECONDS * 20) {
                calmTicks /= 2;
                calmBursts /= 2;
            }
        } else if (fight && nanos - lastAttack <= COMBAT_MS * MS) {
            fights[current].ticks++;
            fights[current].bursts += first ? 1 : 0;
        }
    }

    /** Own packets are flushed every few ticks in this fight and are not out of it: no slow frames, and no slow line. */
    private boolean flushed(StepFight f) {
        return f.bursts >= MIN_FLUSHED && 100 * f.bursts >= FLUSHED_PERCENT * f.ticks
                && 100 * calmBursts <= CALM_FLUSHED_PERCENT * calmTicks;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        long sent = nanos - rttNanos;
        boolean inGap = lastRun != Long.MIN_VALUE && nanos - lastRun > SMOOTH_GAP_MS * MS
                || gapTo != Long.MIN_VALUE && sent - gapTo < 0 && nanos - gapFrom >= 0;
        if (player.skipsTicks()) {
            // It sends no tick while it stands still without turning, in a fight too, but answers every frame: a
            // frozen client answers nothing.
            ran(nanos);
        }
        if (clusterAt == Long.MIN_VALUE || nanos - clusterAt > SAME_FRAME_MS * MS) {
            closeCluster();
            clusterAt = nanos;
            clusterFirst = sent;
        }
        clusterLast = sent;
        answeredSinceTick = true;
        if (clusterSize < CLUSTER) {
            clusterSent[clusterSize] = sent;
            clusterRtt[clusterSize] = rttNanos;
            clusterInGap[clusterSize++] = inGap;
        }
    }

    private void closeCluster() {
        boolean queued = clusterLast - clusterFirst >= QUEUED_MS * MS && !(fight && flushed(fights[current]));
        for (int i = 0; i < clusterSize; i++) {
            if (queued || clusterInGap[i]) {
                droppedAnswers++;
            } else {
                fileAnswer(clusterSent[i], clusterRtt[i]);
            }
        }
        clusterSize = 0;
    }

    private void fileAnswer(long sent, long rttNanos) {
        if (lastAttack == Long.MIN_VALUE || sent - lastAttack > CALM_AFTER_ATTACK_MS * MS) {
            if (calm.add(rttNanos / 1e6F)) {
                calmLine.addBlock(sent, calm);
            }
            return;
        }
        long attack = attackAtOrBefore(sent);
        if (fight && fightKnown && attack != Long.MIN_VALUE && sent - attack <= COMBAT_MS * MS
                && fighting.add(rttNanos / 1e6F)) {
            fights[current].addBlock(fighting.level, fighting.spread);
        }
    }

    private boolean inWindow(StepFight f, long nanos) {
        return f.end != Long.MIN_VALUE && nanos - f.end <= WINDOW_SECONDS * SECOND;
    }

    /**
     * How long an answer's wait for the client's next frame may have grown from calm to these fights (one, or all of the
     * window for null). The ticks tell; for a client too still to send as many runs of them as it filled blocks, the
     * answers do as well.
     */
    private double frameWait(long nanos, StepFight only) {
        if (flushed(only == null ? fights[(current + FIGHT_RING - 1) % FIGHT_RING] : only)) {
            return 0;
        }
        int runs = 0;
        int blocks = 0;
        int calmRuns = 0;
        double calmRunSum = 0;
        for (StepFight f : fights) {
            if (f == only || only == null && inWindow(f, nanos)) {
                System.arraycopy(f.run, 0, scratch, runs, f.runSize());
                runs += f.runSize();
                blocks += f.size();
                calmRuns += f.calmRuns;
                calmRunSum += f.calmRuns * (double) f.calmRun;
            }
        }
        boolean ticks = runs >= MIN_RUNS && calmRuns >= MIN_RUNS;
        double tickSpread = ticks ? CalmLine.median(scratch, runs) : 0;
        double wait = ticks ? wait(tickSpread, calmRunSum / calmRuns, runs) : 0;
        int n = 0;
        double calmSum = 0;
        for (StepFight f : fights) {
            if (f == only || only == null && inWindow(f, nanos)) {
                System.arraycopy(f.spread, 0, scratch, n, f.size());
                n += f.size();
                calmSum += f.size() * (double) f.calmSpread;
            }
        }
        boolean still = !ticks || runs < 2 * blocks / 3;
        if (still) {
            return Math.max(wait, wait(CalmLine.upperQuartile(scratch, n), calmSum / n, n));
        }
        return tickSpread > BOTH_GREW * calmRunSum / calmRuns
                ? Math.max(wait, wait(CalmLine.median(scratch, n), BOTH_GREW * calmSum / n, n)) : wait;
    }

    /** Half a frame of F ms: an arrival that waits for one spreads by a variance of F²/12 more. */
    private static double wait(double spread, double calmSpread, int n) {
        double grown = spread - (1 + SPREAD_NOISE / Math.sqrt(n)) * calmSpread;
        return grown <= 0 ? 0 : Math.min(LONGEST_FRAME_MS, Math.sqrt(12 * grown)) / 2;
    }

    /** Standard error of the median of {@code blocks} blocks above the calm level of {@code fights} fights. */
    private static double standardError(double calmVariance, int blocks, int fights) {
        // Fights that follow each other share most of their calm blocks.
        return Math.sqrt(Math.PI / 2 * calmVariance * (1D / blocks + 1D / CalmLine.BLOCKS / Math.max(1, fights / 2D)));
    }

    private void endFight(PlayerContext player, long nanos) {
        closeCluster();
        fight = false;
        StepFight f = fights[current];
        int size = f.size();
        if (!fightKnown || size == 0) {
            return;
        }
        CheckSettings s = settings(CheckType.BACKTRACK_G);
        System.arraycopy(f.lift, 0, scratch, 0, size);
        f.step = CalmLine.median(scratch, size);
        f.end = nanos;
        unsettled = true;
        double bigLimit = Math.max(BIG_STEP_MS + s.margin, SIGMAS * standardError(f.calmVariance, size, 1));
        f.big = size >= MIN_BIG_BLOCKS && f.step >= bigLimit && f.step >= bigLimit + frameWait(nanos, f);
        current = (current + 1) % FIGHT_RING;
        fights[current].end = Long.MIN_VALUE;
        lastStep = Math.round(f.step * 1e6);
        judged++;
        double limit = STEP_MS + s.margin;
        if (f.step < limit) {
            check.pass(s);
            return;
        }
        stepped++;
        int recent = 0;
        int recentStepped = 0;
        int recentBig = 0;
        float min = Float.MAX_VALUE;
        float max = 0;
        int blocks = 0;
        for (StepFight g : fights) {
            if (!inWindow(g, nanos)) {
                continue;
            }
            recent++;
            recentBig += g.big ? 1 : 0;
            blocks += g.size();
            if (g.step >= limit) {
                recentStepped++;
                min = Math.min(min, g.step);
                max = Math.max(max, g.step);
            }
        }
        boolean several = recentStepped >= FIGHTS && 2 * recentStepped >= recent && blocks >= MIN_BLOCKS;
        double lift = f.step;
        if (several) {
            limit = windowLimit(nanos, limit);
            lift = windowLift(nanos);
            several = lift >= limit;
        }
        if (!s.enabled) {
            return;
        }
        // Several separate fights already: the failure is confirmed at once.
        if (several) {
            check.failWeighted(player, s, sink, s.threshold, lift, String.format(
                    "answers while fighting %.0fms above the calm %.0fms in %d of the last %d fights (%.0f-%.0fms, limit"
                            + " %.0fms)", lift, f.calmLevel, recentStepped, recent, min, max, limit));
        } else if (f.big && recentBig >= BIG_FIGHTS) {
            check.failWeighted(player, s, sink, s.threshold, f.step, String.format(
                    "answers while fighting %.0fms above the calm %.0fms, %d fights in %ds over %.0fms", f.step,
                    f.calmLevel, recentBig, WINDOW_SECONDS, bigLimit));
        }
    }

    /** The middle of all blocks of the window's fights. */
    private double windowLift(long nanos) {
        int n = 0;
        for (StepFight f : fights) {
            if (inWindow(f, nanos)) {
                System.arraycopy(f.lift, 0, scratch, n, f.size());
                n += f.size();
            }
        }
        return CalmLine.median(scratch, n);
    }

    /** The least {@link #windowLift} that neither the line nor the client's frames explain. */
    private double windowLimit(long nanos, double stepLimit) {
        int recent = 0;
        int blocks = 0;
        int settled = 0;
        double calmVariance = 0;
        double strayed = 0;
        double moved = 0;
        for (StepFight f : fights) {
            if (inWindow(f, nanos)) {
                recent++;
                blocks += f.size();
                calmVariance += f.calmVariance;
                strayed += f.strayed();
                if (!Float.isNaN(f.moved)) {
                    settled++;
                    moved += f.moved * f.moved;
                }
            }
        }
        // Frames about as long as a tick wait alike for seconds: the calm blocks may stray less than the fights' own.
        double variance = calmVariance / recent;
        if (blocks - recent >= MIN_FREE_BLOCKS) {
            variance = Math.max(variance, Math.min(strayed / (blocks - recent), WIDER * variance));
        }
        double error = standardError(variance, blocks, recent);
        if (settled > 0) {
            // Blocks of one fight move together: the error falls with the fights, not with their blocks.
            error = Math.sqrt(error * error + MOVED_LEFT * moved / settled / recent);
        }
        return Math.max(stepLimit + STEP_SIGMAS * error, SIGMAS * error) + frameWait(nanos, null);
    }

    /** Fights with a calm level and at least one block of answers. */
    public int judgedFights() {
        return judged;
    }

    /** Of those, fights whose answers stood {@value #STEP_MS} ms+ above the calm level. */
    public int steppedFights() {
        return stepped;
    }

    /** Answers left out because the line or the client itself held them back. */
    public long droppedAnswers() {
        return droppedAnswers;
    }

    /** The last judged fight's lift over the calm level (nanos); {@link Long#MIN_VALUE} before any. */
    public long lastStepNanos() {
        return lastStep;
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.BACKTRACK_G;
    }
}
