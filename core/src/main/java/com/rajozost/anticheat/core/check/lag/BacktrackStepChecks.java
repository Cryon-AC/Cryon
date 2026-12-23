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
 * BacktrackG: the fastest round trip rises by the same few milliseconds in fight after fight. See
 * {@code docs/checks/backtrack-fakelag.md}.
 *
 * <p>A Backtrack that delays every incoming packet by a fixed amount while fighting adds that amount to every answer
 * to an own transaction, so it lifts the fastest answer of every second. A network does not: jitter, loss and Wi-Fi
 * stalls delay some answers, but between them the answers still come back at the floor, and the client's frame rate
 * cannot hold back the fastest of the ~20 answers a second either, unless a frame is longer than a tick (below). A lift of {@value #BIG_STEP_MS} ms or more is told
 * from noise in {@value #BIG_FIGHTS} fights; below that, one fight is not enough, several are.
 *
 * <p>Per second of send time: the fastest answer to a transaction written within {@value #COMBAT_MS} ms after an own
 * attack (fighting) or more than {@value #CALM_AFTER_ATTACK_MS} ms after one (calm), with at least
 * {@value #MIN_ANSWERS} answers. A frozen client delays its answers itself: an answer that arrives while no client tick
 * came for over {@value #SMOOTH_GAP_MS} ms, or that was written before such a gap ended and arrives after it began, is
 * left out (until 2026-12-20 such a gap dropped the whole second, so a short freeze once a second hid every fight).
 * A second with more answers left out than kept is not filed: a line that stalls that often (lost segments, Clumsy)
 * lifts even the kept answers while it recovers. Under 20 fps frames and server ticks beat (15 fps: every answer waits
 * one of four phases 17 ms apart, 10 fps: one of two 50 ms apart), so even the fastest answer of a second may wait up to
 * a tick. Every frame then runs a tick right after its answers, and some run two: a fighting second that shows
 * {@value #SLOW_FRAME_CATCH_UPS}+ catch-up ticks and no answer without a tick within {@value #SAME_FRAME_MS} ms counts
 * for the big step only, unless most calm seconds were as slow (2026-12-22, #323). The calm level is the median of the last {@value #CALM_SECONDS} calm
 * seconds (at least
 * {@value #MIN_CALM_SECONDS}, none older than {@value #CALM_MAX_AGE_SECONDS} s) when a fight starts; a fight ends
 * {@value #FIGHT_GAP_MS} ms after its last attack. A fight with at least {@value #MIN_FIGHT_SECONDS} fighting seconds
 * is stepped when the median of their fastest answers is {@value #STEP_MS} ms (+ {@code margin}) above the calm level.
 * Fails when a stepped fight is the {@value #FIGHTS}th of the last {@value #WINDOW_SECONDS} s and at least half of
 * that window's judged fights are stepped, or when it is the {@value #BIG_FIGHTS}nd fight of that window stepped by
 * {@value #BIG_STEP_MS} ms (+ {@code margin}) or more (BacktrackD's rule, folded in here when D was retired on
 * 2026-12-20); confirmed at once. The step must also be {@link #highFloorBand} times the
 * spread of the calm seconds' fastest answers: a jittery line spreads them, a clean one does not (until 2026-12-20
 * floors above 80 ms were not judged at all, so a constant delay that lifted the floor over 80 ms hid every Backtrack
 * from G; the band held only above 80 ms until jitter of 0-150 ms on an 80 ms floor failed a fight).
 *
 * <p>O(1) per answer and tick, O(64 log 64) per fight, no allocation.
 */
public final class BacktrackStepChecks implements PlayerContext.TransactionListener, PlayerContext.TickListener,
        AttackListener {

    static final int STEP_MS = 10;
    static final int FIGHTS = 3;
    static final int BIG_STEP_MS = 60;
    static final int BIG_FIGHTS = 2;
    static final int WINDOW_SECONDS = 300;
    /**
     * A fight's step must also be this many times the spread of the calm seconds' fastest answers (75th minus 25th
     * percentile): a jittery line spreads them, a clean one does not.
     */
    static double highFloorBand = 2.0D;
    static final int COMBAT_MS = 1000;
    static final int CALM_AFTER_ATTACK_MS = 3000;
    static final int FIGHT_GAP_MS = 3000;
    static final int MIN_ANSWERS = 5;
    static final int SMOOTH_GAP_MS = 150;
    /** Ticks and answers of one frame are written at once. */
    static final int SAME_FRAME_MS = 15;
    static final int SLOW_FRAME_CATCH_UPS = 3;
    static final int CALM_SECONDS = 20;
    static final int MIN_CALM_SECONDS = 10;
    static final int CALM_MAX_AGE_SECONDS = 180;
    static final int MIN_FIGHT_SECONDS = 3;
    private static final int FIGHT_SECONDS_CAP = 64;
    private static final int FIGHT_RING = 8;
    private static final long MS = 1_000_000L;
    private static final long SECOND = 1_000_000_000L;
    /** A fight is closed once its last fighting second can no longer be open. */
    private static final long FIGHT_CLOSE_NANOS = (FIGHT_GAP_MS + 2000L) * MS;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.BACKTRACK_G);

    private long lastAttack = Long.MIN_VALUE;
    private long lastTick = Long.MIN_VALUE;

    // The second of send time being collected: fastest fighting and calm answer, their counts.
    private long second = Long.MIN_VALUE;
    private long combatMin;
    private int combatAnswers;
    /** Fastest answer sent within {@link #COMBAT_MS} of an attack, counting attacks that arrived while it was held. */
    private long heldMin;
    private int heldAnswers;
    private long calmMin;
    private int calmAnswers;
    /** The last client tick gap over {@link #SMOOTH_GAP_MS}: the tick before it and the one that ended it. */
    private long gapFrom = Long.MIN_VALUE;
    private long gapTo = Long.MIN_VALUE;
    private long droppedAnswers;
    /** Answers of the second being collected that were left out and kept. */
    private int secondDropped;
    private int secondKept;
    /** Slow frames in that second: the last answer no tick has followed yet, answers left alone, catch-up ticks. */
    private long openAnswer = Long.MIN_VALUE;
    private int aloneAnswers;
    private int catchUps;

    // The last calm seconds' fastest answers.
    private final long[] calmSecond = new long[CALM_SECONDS];
    private final long[] calmFastest = new long[CALM_SECONDS];
    private final boolean[] calmSlowFrames = new boolean[CALM_SECONDS];
    private int calmNext;
    private final long[] scratch = new long[FIGHT_SECONDS_CAP];

    // The fight in progress.
    private boolean fight;
    private long fightCalm = -1L;
    /** The calm spread when the fight started, which {@link #highFloorBand} times its step must exceed. */
    private long fightBand;
    /** {@link #calmLevel}'s spread (75th minus 25th percentile). */
    private long calmSpread;
    /** Whether most of {@link #calmLevel}'s seconds had slow frames, now and when the fight started. */
    private boolean calmSlow;
    private boolean fightCalmSlow;
    private final long[] fightFastest = new long[FIGHT_SECONDS_CAP];
    private int fightSeconds;
    private final long[] fightHeld = new long[FIGHT_SECONDS_CAP];
    private int fightHeldSeconds;
    // Fights judged on every answer sent while fighting (the big step): when they ended and their step.
    private final long[] bigAt = new long[FIGHT_RING];
    private final long[] bigStep = new long[FIGHT_RING];
    private int bigNext;

    // Judged fights: when they ended and how far their fastest answers stood above the calm level.
    private final long[] judgedAt = new long[FIGHT_RING];
    private final long[] judgedStep = new long[FIGHT_RING];
    private int judgedNext;
    private int judged;
    private int stepped;
    private long lastStep = Long.MIN_VALUE;
    /** Recent own attacks (arrival), so an answer is filed by the attack at or before its send time. */
    private static final int ATTACK_RING = 32;
    private final long[] attacks = new long[ATTACK_RING];
    private int attackNext;
    private int attackStored;

    public BacktrackStepChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
        Arrays.fill(calmSecond, Long.MIN_VALUE);
        Arrays.fill(judgedAt, Long.MIN_VALUE);
        Arrays.fill(bigAt, Long.MIN_VALUE);
    }

    /**
     * Mobs are fighting too; an attack on an id the client was never sent (the server ignores it) is not: it would keep
     * every second "fighting", so the calm baselines were never learnt (review 2026-12-20).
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
            fightSeconds = 0;
            fightHeldSeconds = 0;
            fightCalm = calmLevel(nanos);
            fightBand = calmSpread;
            fightCalmSlow = calmSlow;
        }
        lastAttack = Math.max(lastAttack, nanos);
        attacks[attackNext] = nanos;
        attackNext = (attackNext + 1) % ATTACK_RING;
        attackStored = Math.min(attackStored + 1, ATTACK_RING);
    }

    /**
     * The latest attack at or before {@code nanos}, or {@code Long.MIN_VALUE}. A Backtrack that holds the answers longer
     * than the time between hits has newer attacks than the answer's send time by the time it arrives (until
     * 2026-12-20 only answers sent after the newest attack counted, so a hold over ~250 ms filed no fighting second at
 * all). Used for the big step only: the narrower filing above keeps the answers a short hold delays. O(32).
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
        if (lastTick != Long.MIN_VALUE && nanos - lastTick > SMOOTH_GAP_MS * MS) {
            gapFrom = lastTick;
            gapTo = nanos;
        }
        if (lastTick != Long.MIN_VALUE && nanos - lastTick <= SAME_FRAME_MS * MS) {
            catchUps++;
        }
        closeAnswer(nanos);
        openAnswer = Long.MIN_VALUE;
        lastTick = nanos;
        if (fight && nanos - lastAttack > FIGHT_CLOSE_NANOS) {
            endFight(player, nanos);
        }
    }

    /** Counts the open answer as left alone when its frame has ended without a tick. */
    private void closeAnswer(long nanos) {
        if (openAnswer != Long.MIN_VALUE && nanos - openAnswer > SAME_FRAME_MS * MS) {
            aloneAnswers++;
        }
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        closeAnswer(nanos);
        openAnswer = nanos;
        long sent = nanos - rttNanos;
        long s = Math.floorDiv(sent, SECOND);
        if (s != second) {
            if (s < second) {
                return; // answers come in send order; an older second is already closed
            }
            closeSecond();
            second = s;
            combatAnswers = 0;
            heldAnswers = 0;
            calmAnswers = 0;
            secondDropped = 0;
            secondKept = 0;
            aloneAnswers = 0;
            catchUps = 0;
        }
        long floor = player.latency().floorNanos(nanos);
        if (floor < 0) {
            return;
        }
        if ((lastTick != Long.MIN_VALUE && nanos - lastTick > SMOOTH_GAP_MS * MS
                || gapTo != Long.MIN_VALUE && sent - gapTo < 0 && nanos - gapFrom >= 0)
                && !(player.skipsTicks() && (lastAttack == Long.MIN_VALUE
                || sent - lastAttack > CALM_AFTER_ATTACK_MS * MS))) {
            // Within a tick gap, or waited behind one: the client's own freeze, not the line, may have delayed it. A
            // 1.9+ client that skips idle ticks has such gaps whenever it stands still without turning; its calm
            // answers in them are kept: a freeze among them can only lift the calm level, which hides a step.
            droppedAnswers++;
            secondDropped++;
            return;
        }
        secondKept++;
        if (lastAttack != Long.MIN_VALUE && sent >= lastAttack && sent - lastAttack <= COMBAT_MS * MS) {
            combatMin = combatAnswers == 0 ? rttNanos : Math.min(combatMin, rttNanos);
            combatAnswers++;
        } else if (lastAttack == Long.MIN_VALUE || sent - lastAttack > CALM_AFTER_ATTACK_MS * MS) {
            calmMin = calmAnswers == 0 ? rttNanos : Math.min(calmMin, rttNanos);
            calmAnswers++;
        }
        long attack = attackAtOrBefore(sent);
        if (attack != Long.MIN_VALUE && sent - attack <= COMBAT_MS * MS) {
            heldMin = heldAnswers == 0 ? rttNanos : Math.min(heldMin, rttNanos);
            heldAnswers++;
        }
    }

    /** Files the second being collected as fighting and/or calm, if it had enough answers. */
    private void closeSecond() {
        if (second == Long.MIN_VALUE || secondDropped > secondKept) {
            return;
        }
        boolean slowFrames = aloneAnswers == 0 && catchUps >= SLOW_FRAME_CATCH_UPS;
        if (calmAnswers >= MIN_ANSWERS) {
            calmSecond[calmNext] = second;
            calmSlowFrames[calmNext] = slowFrames;
            calmFastest[calmNext] = calmMin;
            calmNext = (calmNext + 1) % CALM_SECONDS;
        }
        if (heldAnswers >= MIN_ANSWERS && fight && fightCalm >= 0 && fightSeconds < FIGHT_SECONDS_CAP
                && (!slowFrames || fightCalmSlow)) {
            // The fastest of a few answers says little next to the fastest of a calm second's 20-40.
            fightFastest[fightSeconds++] = 2 * combatAnswers >= secondKept ? combatMin : heldMin;
        }
        if (heldAnswers >= MIN_ANSWERS && fight && fightCalm >= 0 && fightHeldSeconds < FIGHT_SECONDS_CAP) {
            fightHeld[fightHeldSeconds++] = heldMin;
        }
    }

    /** Median of the recent calm seconds' fastest answers; -1 with too few. */
    private long calmLevel(long nanos) {
        long now = Math.floorDiv(nanos, SECOND);
        int n = 0;
        int slow = 0;
        for (int i = 0; i < CALM_SECONDS; i++) {
            long at = calmSecond[i];
            if (at != Long.MIN_VALUE && now - at <= CALM_MAX_AGE_SECONDS) {
                scratch[n++] = calmFastest[i];
                if (calmSlowFrames[i]) {
                    slow++;
                }
            }
        }
        calmSlow = 2 * slow > n;
        if (n < MIN_CALM_SECONDS) {
            return -1L;
        }
        Arrays.sort(scratch, 0, n);
        calmSpread = scratch[(3 * n) / 4] - scratch[n / 4];
        return scratch[n / 2];
    }

    private void endFight(PlayerContext player, long nanos) {
        fight = false;
        if (fightCalm < 0) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.BACKTRACK_G);
        long limit = STEP_MS * MS + Math.round(s.margin * MS);
        limit = Math.max(limit, Math.round(highFloorBand * fightBand));
        long bigLimit = Math.max(limit, BIG_STEP_MS * MS + Math.round(s.margin * MS));
        boolean several = false;
        long step = Long.MIN_VALUE;
        int recent = 0;
        int recentStepped = 0;
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        if (fightSeconds >= MIN_FIGHT_SECONDS) {
            System.arraycopy(fightFastest, 0, scratch, 0, fightSeconds);
            Arrays.sort(scratch, 0, fightSeconds);
            step = scratch[fightSeconds / 2] - fightCalm;
            lastStep = step;
            judgedAt[judgedNext] = nanos;
            judgedStep[judgedNext] = step;
            judgedNext = (judgedNext + 1) % FIGHT_RING;
            judged++;
            if (step < limit) {
                check.pass(s);
            } else {
                stepped++;
                for (int i = 0; i < FIGHT_RING; i++) {
                    if (judgedAt[i] == Long.MIN_VALUE || nanos - judgedAt[i] > WINDOW_SECONDS * SECOND) {
                        continue;
                    }
                    recent++;
                    if (judgedStep[i] >= limit) {
                        recentStepped++;
                        min = Math.min(min, judgedStep[i]);
                        max = Math.max(max, judgedStep[i]);
                    }
                }
                several = recentStepped >= FIGHTS && 2 * recentStepped >= recent;
            }
        }
        // The big step, on every answer sent while fighting: a hold longer than the time between hits keeps the
        // answers waiting past the next attack, which the fighting seconds above leave out.
        long held = Long.MIN_VALUE;
        int recentBig = 0;
        if (fightHeldSeconds >= MIN_FIGHT_SECONDS) {
            System.arraycopy(fightHeld, 0, scratch, 0, fightHeldSeconds);
            Arrays.sort(scratch, 0, fightHeldSeconds);
            held = scratch[fightHeldSeconds / 2] - fightCalm;
            bigAt[bigNext] = nanos;
            bigStep[bigNext] = held;
            bigNext = (bigNext + 1) % FIGHT_RING;
            if (held >= bigLimit) {
                for (int i = 0; i < FIGHT_RING; i++) {
                    if (bigAt[i] != Long.MIN_VALUE && nanos - bigAt[i] <= WINDOW_SECONDS * SECOND
                            && bigStep[i] >= bigLimit) {
                        recentBig++;
                    }
                }
            }
        }
        boolean big = recentBig >= BIG_FIGHTS;
        if (!several && !big || !s.enabled) {
            return;
        }
        // Several separate fights already: the failure is confirmed at once.
        if (several) {
            check.failWeighted(player, s, sink, s.threshold, step / 1e6, String.format(
                    "fastest answer while fighting %.0fms above the calm %.0fms in %d of the last %d fights (%.0f-%.0fms)",
                    step / 1e6, fightCalm / 1e6, recentStepped, recent, min / 1e6, max / 1e6));
        } else {
            check.failWeighted(player, s, sink, s.threshold, held / 1e6, String.format(
                    "fastest answer while fighting %.0fms above the calm %.0fms, %d fights in %ds over %.0fms",
                    held / 1e6, fightCalm / 1e6, recentBig, WINDOW_SECONDS, bigLimit / 1e6));
        }
    }

    /** Fights with a calm level and enough fighting seconds. */
    public int judgedFights() {
        return judged;
    }

    /** Of those, fights whose fastest answers stood {@value #STEP_MS} ms+ above the calm level. */
    public int steppedFights() {
        return stepped;
    }

    /** Answers left out because a client tick gap may have delayed them. */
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
