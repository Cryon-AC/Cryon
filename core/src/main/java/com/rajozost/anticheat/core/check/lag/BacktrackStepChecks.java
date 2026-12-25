package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.util.Stamps.NEVER;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.util.RecentTimes;

import java.util.function.Supplier;

/**
 * BacktrackG: the fast round trips rise by the same few milliseconds in fight after fight. Files answers and ticks as
 * calm or as the fight's; {@link StepFights} judges. See {@code docs/checks/backtrack-fakelag.md}.
 */
public final class BacktrackStepChecks extends CheckFamily
        implements PlayerContext.TransactionListener, PlayerContext.KeepAliveListener, PlayerContext.TickListener,
        AttackListener {

    static final int COMBAT_MS = 1000;
    static final int CALM_AFTER_ATTACK_MS = 3000;
    static final int FIGHT_GAP_MS = 3000;
    static final int SMOOTH_GAP_MS = 150;
    /** Ticks and answers of one frame are written at once. */
    static final int SAME_FRAME_MS = 15;
    /** Answers written over this long that come at once waited in a queue. */
    static final int QUEUED_MS = 100;
    /** Packets written at once. */
    static final int BURST_MS = 5;
    private static final int CLUSTER = 64;
    /** A fight is closed once its last answers can no longer be on their way. */
    private static final long FIGHT_CLOSE_NANOS = (FIGHT_GAP_MS + 2000L) * MS;

    private final SubCheck check = sub(CheckType.BACKTRACK_G);

    private long lastAttack = NEVER;
    /** An answer is filed by the attack at or before its send time: a long hold has newer ones when it arrives. */
    private final RecentTimes attacks = new RecentTimes(32);
    private long lastTick = NEVER;
    /**
     * The last sign that the client's loop ran: its last tick, and for a client that skips idle ticks
     * ({@link PlayerContext#skipsTicks}) its last answer too.
     */
    private long lastRun = NEVER;
    /** The last gap over {@link #SMOOTH_GAP_MS} between two {@link #lastRun}s: the one before it and the one after. */
    private long gapFrom = NEVER;
    private long gapTo = NEVER;
    private long droppedAnswers;

    // The answers that arrived in one burst, until the next one shows how much was written before it.
    private final long[] clusterSent = new long[CLUSTER];
    private final long[] clusterRtt = new long[CLUSTER];
    private final boolean[] clusterInGap = new boolean[CLUSTER];
    private int clusterSize;
    private long clusterAt = NEVER;
    private long clusterFirst;
    private long clusterLast;

    private final AnswerBlock calm = new AnswerBlock();
    private final AnswerBlock fighting = new AnswerBlock();
    private final TickRun run = new TickRun();
    private final CalmLine calmLine = new CalmLine();
    private final KeepAliveLine keepAlives = new KeepAliveLine();
    private final StepFights fights = new StepFights(calmLine, keepAlives);
    private boolean fight;
    private boolean fightKnown;
    /** The first answer since the last tick. */
    private long answered = NEVER;
    /** How far apart the line may bring an answer and the tick of its frame. */
    private long sameFrame;
    private boolean inBurst;

    public BacktrackStepChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.BACKTRACK_G);
    }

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
        if (calmFor(nanos, FIGHT_GAP_MS)) {
            if (fight) {
                endFight(player, nanos);
            }
            fights.settle(lastAttack + CALM_AFTER_ATTACK_MS * MS);
            fight = true;
            fighting.clear();
            calm.clear();
            keepAlives.startFight();
            sameFrame = SAME_FRAME_MS * MS + (long) (keepAlives.sigma() / 2 * MS);
            fights.current().start();
            fightKnown = calmLine.learn(fights.current(), nanos);
        }
        lastAttack = Math.max(lastAttack, nanos);
        attacks.add(nanos);
    }

    /** True if no own attack came in the {@code ms} before {@code nanos}. */
    private boolean calmFor(long nanos, int ms) {
        return lastAttack == NEVER || nanos - lastAttack > ms * MS;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        fileTick(nanos, player.skipsTicks());
        fileBurst(nanos);
        fileFrame(nanos);
        lastTick = nanos;
        ran(nanos);
        if (fight && nanos - lastAttack > FIGHT_CLOSE_NANOS) {
            endFight(player, nanos);
        }
    }

    /** The client's loop ran: a tick, or an answer of a client that skips idle ticks. */
    private void ran(long nanos) {
        if (lastRun != NEVER && nanos - lastRun > SMOOTH_GAP_MS * MS) {
            gapFrom = lastRun;
            gapTo = nanos;
        }
        lastRun = nanos;
    }

    /** Files how much the ticks' arrival spread, as calm or as the fight's. */
    private void fileTick(long nanos, boolean skipsTicks) {
        double gap = lastTick == NEVER ? Double.MAX_VALUE : (nanos - lastTick) / 1e6;
        float spread = run.tick(gap, skipsTicks);
        if (spread == TickRun.NONE) {
            return;
        }
        if (calmFor(lastTick, CALM_AFTER_ATTACK_MS)) {
            calmLine.addRun(lastTick, spread);
        } else if (fight && !calmFor(lastTick, COMBAT_MS)) {
            fights.current().addRun(spread);
        }
    }

    /**
     * Counts bursts of ticks with an answer between two of them. A frame that runs several ticks has answered everything
     * before the first: only packets held on their way, by the line or by a FakeLag, arrive like that.
     */
    private void fileBurst(long nanos) {
        boolean burst = lastTick != NEVER && nanos - lastTick <= BURST_MS * MS;
        boolean first = burst && !inBurst && answered != NEVER;
        inBurst = burst && (inBurst || first);
        if (calmFor(nanos, CALM_AFTER_ATTACK_MS)) {
            calmLine.addTick(first);
        } else if (fight && !calmFor(nanos, COMBAT_MS)) {
            fights.current().ticks++;
            fights.current().bursts += first ? 1 : 0;
        }
    }

    /** Counts the fight's answers that came in a frame before their tick's: its frames are shorter than a tick then. */
    private void fileFrame(long nanos) {
        if (answered != NEVER && fight && !calmFor(nanos, COMBAT_MS)) {
            fights.current().answeredTicks++;
            fights.current().earlierFrames += nanos - answered > sameFrame ? 1 : 0;
        }
        answered = NEVER;
    }

    @Override
    public void onKeepAliveAck(PlayerContext player, long rttNanos, long nanos) {
        long sent = nanos - rttNanos;
        if (calmFor(sent, CALM_AFTER_ATTACK_MS)) {
            keepAlives.addCalm(rttNanos / 1e6F);
        } else if (fight && fought(sent)) {
            keepAlives.addFight(rttNanos / 1e6F);
        }
    }

    /** Written at most {@link #COMBAT_MS} after an own hit. */
    private boolean fought(long sent) {
        long attack = attacks.atOrBefore(sent);
        return attack != NEVER && sent - attack <= COMBAT_MS * MS;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        long sent = nanos - rttNanos;
        boolean inGap = lastRun != NEVER && nanos - lastRun > SMOOTH_GAP_MS * MS
                || gapTo != NEVER && sent - gapTo < 0 && nanos - gapFrom >= 0;
        if (player.skipsTicks()) {
            // It sends no tick while it stands still without turning, in a fight too, but answers every frame: a
            // frozen client answers nothing.
            ran(nanos);
        }
        if (clusterAt == NEVER || nanos - clusterAt > SAME_FRAME_MS * MS) {
            closeCluster();
            clusterAt = nanos;
            clusterFirst = sent;
        }
        clusterLast = sent;
        if (answered == NEVER) {
            answered = nanos;
        }
        if (clusterSize < CLUSTER) {
            clusterSent[clusterSize] = sent;
            clusterRtt[clusterSize] = rttNanos;
            clusterInGap[clusterSize++] = inGap;
        }
    }

    private void closeCluster() {
        boolean queued = clusterLast - clusterFirst >= QUEUED_MS * MS
                && !(fight && fights.current().flushed() && !calmLine.flushed());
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
        if (calmFor(sent, CALM_AFTER_ATTACK_MS)) {
            if (calm.add(rttNanos / 1e6F)) {
                calmLine.addBlock(sent, calm);
            }
            return;
        }
        if (fight && fightKnown && fought(sent) && fighting.add(rttNanos / 1e6F)) {
            fights.current().addBlock(fighting.level, fighting.spread);
        }
    }

    private void endFight(PlayerContext player, long nanos) {
        closeCluster();
        fight = false;
        if (fightKnown && fights.current().size() > 0) {
            fights.end(player, check, nanos);
        }
    }

    /** Fights with a calm level and at least one block of answers. */
    public long judgedFights() {
        return check.judged;
    }

    /** Of those, fights whose answers stood {@value StepFights#STEP_MS} ms+ above the calm level. */
    public int steppedFights() {
        return fights.stepped;
    }

    /** Answers left out because the line or the client itself held them back. */
    public long droppedAnswers() {
        return droppedAnswers;
    }

    /** The last judged fight's lift over the calm level (ms); NaN before any. */
    public float lastStepMs() {
        return fights.lastStep;
    }
}
