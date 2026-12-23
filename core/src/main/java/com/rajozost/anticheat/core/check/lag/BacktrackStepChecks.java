package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;

import java.util.Arrays;
import java.util.function.Supplier;

/**
 * BacktrackG: the fast round trips rise by the same few milliseconds in fight after fight. See
 * {@code docs/checks/backtrack-fakelag.md}.
 *
 * <p>A Backtrack that delays every incoming packet by a fixed amount while fighting adds that amount to every answer to
 * an own transaction. A network does not: jitter, loss and Wi-Fi stalls delay some answers, but between them the
 * answers still come back as fast as before the fight.
 *
 * <p>Answers are read in blocks of {@value #BLOCK}, so a fight's few answers a second are compared to equally many calm
 * ones (until 2026-12-22 the fastest of a second's, however many it had: on a line that loses packets a fight's fastest
 * of five stood above a calm second's fastest of forty). A block's level is the mean of its {@value #LOW}th and
 * {@value #HIGH}th fastest answer, which spreads less than the fastest alone. A fighting block holds answers to
 * transactions written within {@value #COMBAT_MS} ms after an own attack, a calm one answers written more than
 * {@value #CALM_AFTER_ATTACK_MS} ms after one. The calm level is the median of the last {@value #CALM_BLOCKS} calm
 * blocks (at least {@value #MIN_CALM_BLOCKS}, none older than {@value #CALM_MAX_AGE_SECONDS} s) when a fight starts; a
 * fight ends {@value #FIGHT_GAP_MS} ms after its last attack.
 *
 * <p>Left out are the answers the line or the client itself held back: those that arrive in one burst though they were
 * written over {@value #QUEUED_MS} ms (a lost segment holds everything behind it), and those that arrive while the
 * client showed no sign of running for over {@value #SMOOTH_GAP_MS} ms, or were written before such a gap ended and
 * arrive after it began. The sign is a tick; for a client that skips idle ticks (1.9-1.21.1) an answer is one too.
 *
 * <p>An answer also waits for the client's next frame, so a frame rate that drops in fights lifts them all. The
 * client's ticks wait for the same frames, but not for a Backtrack: their arrival spreads by the frame's length
 * ({@link #frameWait}), and half of the frame it shows is added to the limit. The answers' own spread is read too: as
 * the ticks' for a client too still to send them, otherwise only where both more than doubled (a Backtrack that lets
 * everything pass now and then spreads the answers, never the ticks). A client that flushes its own packets every few
 * ticks while fighting (FakeLag, {@link #flushed}) spreads them itself, so it gets neither that allowance nor the one
 * for a lost segment.
 *
 * <p>Fails when a fight stands {@value #STEP_MS} ms (+ {@code margin}) above its calm level, as the {@value #FIGHTS}rd
 * or later and at least half of the fights of the last {@value #WINDOW_SECONDS} s, and all their blocks together stand
 * as much and {@value #STEP_SIGMAS} standard error above theirs, and no less than {@value #SIGMAS} standard errors; or
 * when it is the {@value #BIG_FIGHTS}nd fight of that window {@value #BIG_STEP_MS} ms (+ {@code margin}) above it.
 * Confirmed at once: several separate fights already.
 *
 * <p>O(1) per answer and tick, O({@value #BLOCK}) per block, O(n log n) in at most {@value #POOL} blocks per fight, no
 * allocation.
 */
public final class BacktrackStepChecks implements PlayerContext.TransactionListener, PlayerContext.TickListener,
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
    static final int BLOCK = 24;
    static final int LOW = 3;
    static final int HIGH = 5;
    static final int UNSTALLED = 16;
    static final int CALM_BLOCKS = 32;
    static final int MIN_CALM_BLOCKS = 10;
    static final int CALM_MAX_AGE_SECONDS = 180;
    /** Blocks the fights of the window must have together, and one fight for the big step. */
    static final int MIN_BLOCKS = 6;
    static final int MIN_BIG_BLOCKS = 2;
    /** Ticks in a row whose arrivals are compared to a steady 20 a second, and the fewest that say something. */
    static final int TICK_RUN = 10;
    static final int MIN_TICK_RUN = 8;
    static final int MIN_RUNS = 4;
    private static final int CALM_RUNS = 40;
    /** One run's or block's spread strays from the next by half of it: 1.6 standard errors of their median, times √n. */
    private static final double SPREAD_NOISE = 1D;
    /** How much wider than its lower half the calm levels' spread is read at most. */
    private static final float SKEW = 1.5F;
    /** Frames about as long as a tick drift against the ticks for seconds, so the blocks of a short fight wait alike. */
    private static final int LONG_FRAME_MS = 40;
    private static final float LONG_FRAMES = 1.4F;
    /** Nobody fights at under 10 fps. */
    private static final int LONGEST_FRAME_MS = 100;
    /** The answers' own spread counts beside the ticks' only where both grew to more than this many times the calm one. */
    private static final int BOTH_GREW = 2;
    private static final int CLUSTER = 64;
    /** The fight in progress and the last eight. */
    private static final int FIGHT_RING = 9;
    /** A fight's last blocks and tick runs that count. */
    private static final int FIGHT_BLOCKS = 16;
    static final int POOL = FIGHT_RING * FIGHT_BLOCKS;
    private static final long MS = 1_000_000L;
    private static final long SECOND = 1_000_000_000L;
    /** A fight is closed once its last answers can no longer be on their way. */
    private static final long FIGHT_CLOSE_NANOS = (FIGHT_GAP_MS + 2000L) * MS;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.BACKTRACK_G);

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

    private final Block calm = new Block();
    private final Block fighting = new Block();
    private final TickRun run = new TickRun();

    private final long[] calmAt = new long[CALM_BLOCKS];
    private final float[] calmLevel = new float[CALM_BLOCKS];
    private final float[] calmSpread = new float[CALM_BLOCKS];
    private int calmNext;
    private final long[] calmRunAt = new long[CALM_RUNS];
    private final float[] calmRun = new float[CALM_RUNS];
    private int calmRunNext;

    /** {@link #current} is the one in progress. */
    private final Fight[] fights = new Fight[FIGHT_RING];
    private int current;
    private boolean fight;
    private boolean fightKnown;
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

    /** Equally many answers, calm or fighting. */
    private static final class Block {
        final float[] ms = new float[BLOCK];
        int size;
        float level;
        float spread;

        /** True when this answer fills the block: its level and how far its answers spread are read. */
        boolean add(float answerMs) {
            ms[size++] = answerMs;
            if (size < BLOCK) {
                return false;
            }
            size = 0;
            Arrays.sort(ms);
            level = (ms[LOW - 1] + ms[HIGH - 1]) / 2;
            // The variance without the slowest third, which stalls delay. Evenly spread over F ms it is F²/12.
            float width = ms[UNSTALLED - 1] - ms[LOW - 1];
            float share = (UNSTALLED - LOW) / (float) BLOCK;
            spread = width * width / (12 * share * share);
            return true;
        }
    }

    /** Ticks in a row, each a tick (50 ms) after the one before but for the frame it waited on and the line. */
    private static final class TickRun {
        int size;
        double late;
        double mean;
        double squares;
        /** Behind a stall the ticks that waited in it arrive at once. */
        boolean draining;
        /** A gap of two ticks from a client that skips idle ones: a long frame or a tick left out, the next one tells. */
        double pending;

        void start() {
            size = 1;
            late = 0;
            mean = 0;
            squares = 0;
        }

        void add(double gapMs) {
            late += gapMs - 50;
            size++;
            double d = late - mean;
            mean += d / size;
            squares += d * (late - mean);
        }
    }

    /** One fight: how far its blocks stand above the calm level it started from. */
    private static final class Fight {
        long end = Long.MIN_VALUE;
        final float[] lift = new float[FIGHT_BLOCKS];
        final float[] spread = new float[FIGHT_BLOCKS];
        int blocks;
        final float[] run = new float[FIGHT_BLOCKS];
        int runs;
        float calmLevel;
        /** Variance of a calm block's level, of its answers and of the calm ticks' arrival. */
        float calmVariance;
        float calmSpread;
        float calmRun;
        int calmRuns;
        float step;
        boolean big;
        int ticks;
        int bursts;

        int size() {
            return Math.min(blocks, FIGHT_BLOCKS);
        }

        int runSize() {
            return Math.min(runs, FIGHT_BLOCKS);
        }
    }

    public BacktrackStepChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
        Arrays.fill(calmAt, Long.MIN_VALUE);
        Arrays.fill(calmRunAt, Long.MIN_VALUE);
        for (int i = 0; i < FIGHT_RING; i++) {
            fights[i] = new Fight();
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
            fight = true;
            fighting.size = 0;
            calm.size = 0;
            learnCalm(nanos);
        }
        lastAttack = Math.max(lastAttack, nanos);
        attacks[attackNext] = nanos;
        attackNext = (attackNext + 1) % ATTACK_RING;
        attackStored = Math.min(attackStored + 1, ATTACK_RING);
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

    private void fileTick(long nanos, boolean skipsTicks) {
        double gap = lastTick == Long.MIN_VALUE ? Double.MAX_VALUE : (nanos - lastTick) / 1e6;
        if (run.pending > 0) {
            // Under 10 fps a frame runs the ticks that came due in it at once; after a skipped tick the next is due later.
            double pending = run.pending;
            run.pending = 0;
            if (gap < 25) {
                run.add(pending);
            } else {
                closeRun();
                run.start();
            }
        }
        if (gap >= SMOOTH_GAP_MS) {
            closeRun();
            run.draining = true;
            return;
        }
        if (run.draining) {
            if (gap < 25) {
                return;
            }
            run.draining = false;
        }
        if (run.size == 0) {
            run.start();
            return;
        }
        if (skipsTicks && gap >= 2 * 50 - 25) {
            run.pending = gap;
            return;
        }
        run.add(gap);
        if (run.size >= TICK_RUN) {
            closeRun();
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
            if (calmTicks >= CALM_MAX_AGE_SECONDS * 20) {
                calmTicks /= 2;
                calmBursts /= 2;
            }
        } else if (fight && nanos - lastAttack <= COMBAT_MS * MS) {
            fights[current].ticks++;
            fights[current].bursts += first ? 1 : 0;
        }
    }

    /** Own packets are flushed every few ticks in this fight and are not out of it: no slow frames, and no slow line. */
    private boolean flushed(Fight f) {
        return f.bursts >= MIN_FLUSHED && 100 * f.bursts >= FLUSHED_PERCENT * f.ticks
                && 100 * calmBursts <= CALM_FLUSHED_PERCENT * calmTicks;
    }

    /** Files how much the ticks' arrival spread, as calm or as the fight's. */
    private void closeRun() {
        int size = run.size;
        run.size = 0;
        if (size < MIN_TICK_RUN) {
            return;
        }
        float spread = (float) (run.squares / (size - 1));
        if (lastAttack == Long.MIN_VALUE || lastTick - lastAttack > CALM_AFTER_ATTACK_MS * MS) {
            calmRunAt[calmRunNext] = lastTick;
            calmRun[calmRunNext] = spread;
            calmRunNext = (calmRunNext + 1) % CALM_RUNS;
        } else if (fight && lastTick - lastAttack <= COMBAT_MS * MS) {
            Fight f = fights[current];
            f.run[f.runs++ % FIGHT_BLOCKS] = spread;
        }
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
                calmAt[calmNext] = sent;
                calmLevel[calmNext] = calm.level;
                calmSpread[calmNext] = calm.spread;
                calmNext = (calmNext + 1) % CALM_BLOCKS;
            }
            return;
        }
        long attack = attackAtOrBefore(sent);
        if (fight && fightKnown && attack != Long.MIN_VALUE && sent - attack <= COMBAT_MS * MS
                && fighting.add(rttNanos / 1e6F)) {
            Fight f = fights[current];
            int i = f.blocks++ % FIGHT_BLOCKS;
            f.lift[i] = fighting.level - f.calmLevel;
            f.spread[i] = fighting.spread;
        }
    }

    /** Reads the calm blocks for the fight that starts now. */
    private void learnCalm(long nanos) {
        Fight f = fights[current];
        f.blocks = 0;
        f.runs = 0;
        f.ticks = 0;
        f.bursts = 0;
        int n = recent(calmLevel, calmAt, nanos);
        fightKnown = n >= MIN_CALM_BLOCKS;
        if (!fightKnown) {
            return;
        }
        f.calmLevel = median(n);
        // A Backtrack that holds on between two hits far apart lifts some calm blocks too, so the upper half alone
        // cannot widen the spread much.
        float sigma = Math.min((scratch[3 * n / 4] - scratch[n / 4]) / 1.35F,
                SKEW * (f.calmLevel - scratch[n / 4]) / 0.675F);
        f.calmSpread = upperQuartile(recent(calmSpread, calmAt, nanos));
        f.calmRuns = recent(calmRun, calmRunAt, nanos);
        f.calmRun = f.calmRuns == 0 ? 0 : median(f.calmRuns);
        if (12 * f.calmRun >= LONG_FRAME_MS * LONG_FRAME_MS) {
            sigma *= LONG_FRAMES;
        }
        f.calmVariance = sigma * sigma;
    }

    /** Copies the values not older than {@link #CALM_MAX_AGE_SECONDS} to {@link #scratch}. */
    private int recent(float[] values, long[] at, long nanos) {
        int n = 0;
        for (int i = 0; i < values.length; i++) {
            if (at[i] != Long.MIN_VALUE && nanos - at[i] <= CALM_MAX_AGE_SECONDS * SECOND) {
                scratch[n++] = values[i];
            }
        }
        return n;
    }

    /** Sorts the first {@code n} of {@link #scratch}. */
    private float median(int n) {
        Arrays.sort(scratch, 0, n);
        return n % 2 == 1 ? scratch[n / 2] : (scratch[n / 2 - 1] + scratch[n / 2]) / 2;
    }

    /** Sorts the first {@code n} of {@link #scratch}. At a steady frame rate only some blocks show the frames. */
    private float upperQuartile(int n) {
        Arrays.sort(scratch, 0, n);
        return scratch[3 * n / 4];
    }

    private boolean inWindow(Fight f, long nanos) {
        return f.end != Long.MIN_VALUE && nanos - f.end <= WINDOW_SECONDS * SECOND;
    }

    /**
     * How long an answer's wait for the client's next frame may have grown from calm to these fights (one, or all of the
     * window for null). The ticks tell; for a client too still to send as many runs of them as it filled blocks, the
     * answers do as well.
     */
    private double frameWait(long nanos, Fight only) {
        if (flushed(only == null ? fights[(current + FIGHT_RING - 1) % FIGHT_RING] : only)) {
            return 0;
        }
        int runs = 0;
        int blocks = 0;
        int calmRuns = 0;
        double calmRunSum = 0;
        for (Fight f : fights) {
            if (f == only || only == null && inWindow(f, nanos)) {
                System.arraycopy(f.run, 0, scratch, runs, f.runSize());
                runs += f.runSize();
                blocks += f.size();
                calmRuns += f.calmRuns;
                calmRunSum += f.calmRuns * (double) f.calmRun;
            }
        }
        boolean ticks = runs >= MIN_RUNS && calmRuns >= MIN_RUNS;
        double tickSpread = ticks ? median(runs) : 0;
        double wait = ticks ? wait(tickSpread, calmRunSum / calmRuns, runs) : 0;
        int n = 0;
        double calmSum = 0;
        for (Fight f : fights) {
            if (f == only || only == null && inWindow(f, nanos)) {
                System.arraycopy(f.spread, 0, scratch, n, f.size());
                n += f.size();
                calmSum += f.size() * (double) f.calmSpread;
            }
        }
        boolean still = !ticks || runs < 2 * blocks / 3;
        if (still) {
            return Math.max(wait, wait(upperQuartile(n), calmSum / n, n));
        }
        return tickSpread > BOTH_GREW * calmRunSum / calmRuns
                ? Math.max(wait, wait(median(n), BOTH_GREW * calmSum / n, n)) : wait;
    }

    /** Half a frame of F ms: an arrival that waits for one spreads by a variance of F²/12 more. */
    private static double wait(double spread, double calmSpread, int n) {
        double grown = spread - (1 + SPREAD_NOISE / Math.sqrt(n)) * calmSpread;
        return grown <= 0 ? 0 : Math.min(LONGEST_FRAME_MS, Math.sqrt(12 * grown)) / 2;
    }

    /** Standard error of the median of {@code blocks} blocks above the calm level of {@code fights} fights. */
    private static double standardError(double calmVariance, int blocks, int fights) {
        // Fights that follow each other share most of their calm blocks.
        return Math.sqrt(Math.PI / 2 * calmVariance * (1D / blocks + 1D / CALM_BLOCKS / Math.max(1, fights / 2D)));
    }

    private void endFight(PlayerContext player, long nanos) {
        closeCluster();
        fight = false;
        Fight f = fights[current];
        int size = f.size();
        if (!fightKnown || size == 0) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.BACKTRACK_G);
        System.arraycopy(f.lift, 0, scratch, 0, size);
        f.step = median(size);
        f.end = nanos;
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
        double variance = 0;
        int n = 0;
        for (Fight g : fights) {
            if (!inWindow(g, nanos)) {
                continue;
            }
            recent++;
            recentBig += g.big ? 1 : 0;
            variance += g.calmVariance;
            n += g.size();
            if (g.step >= limit) {
                recentStepped++;
                min = Math.min(min, g.step);
                max = Math.max(max, g.step);
            }
        }
        boolean several = recentStepped >= FIGHTS && 2 * recentStepped >= recent && n >= MIN_BLOCKS;
        double lift = f.step;
        if (several) {
            double error = standardError(variance / recent, n, recent);
            limit = Math.max(limit + STEP_SIGMAS * error, SIGMAS * error) + frameWait(nanos, null);
            n = 0;
            for (Fight g : fights) {
                if (inWindow(g, nanos)) {
                    System.arraycopy(g.lift, 0, scratch, n, g.size());
                    n += g.size();
                }
            }
            lift = median(n);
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

    public long failures() {
        return check.failures();
    }

    public int violations() {
        return check.violations();
    }

    public double buffer() {
        return check.buffer();
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.BACKTRACK_G;
    }
}
