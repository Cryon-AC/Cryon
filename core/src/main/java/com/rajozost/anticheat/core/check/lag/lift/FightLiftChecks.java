package com.rajozost.anticheat.core.check.lag.lift;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.lag.AnswerFrames;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.profile.Suspicion;
import com.rajozost.anticheat.core.util.RecentTimes;
import com.rajozost.anticheat.core.util.Stamps;

import java.util.function.Supplier;

/**
 * BacktrackI and FakeLagE: packets that come later in the player's fights than in the calm play around them, by however
 * little, fight after fight. Measures two kinds, for a cheat may let one of them pass:
 *
 * <ul>
 * <li><b>Keep-alives.</b> The client answers them on its network thread, so its frames have no part in it.
 * <li><b>Transactions.</b> They wait for the client's next frame, and so do its ticks: what the ticks were later by
 * ({@link OwnClock}) is taken off.
 * </ul>
 *
 * This class says when a fight starts and ends and what was measured in it, {@link FightVerdict} whether it is enough.
 * BacktrackJ goes on from the player's earlier sessions ({@link Suspicion}). See {@code docs/design/lag-evidence.md}.
 */
public final class FightLiftChecks extends CheckFamily implements PlayerContext.TransactionListener,
        PlayerContext.KeepAliveListener, PlayerContext.TickListener, AttackListener {

    private static final long MS = 1_000_000L;
    /** Sent at most this long after an own hit: in the fight. */
    private static final long FIGHTING_NANOS = 1_000L * MS;
    /** Sent this long after the last own hit: calm. */
    private static final long CALM_NANOS = 3_000L * MS;
    /**
     * One keep-alive in so long counts. There are four a second, and more while the client is silent: a line that is slow
     * then would look slower for a player whose frames take longer in a fight, and who is silent more often.
     */
    private static final long KEEP_ALIVE_NANOS = 225L * MS;
    /** The answers to what was sent in the fight are here by now. */
    private static final long OVER_NANOS = 5_000L * MS;
    /** A client that stands still sends a flying packet, and with it its hits, at least once a second. */
    private static final long REPORTED_NANOS = 1_200L * MS;
    private static final long HALF_TICK_NANOS = 25L * MS;
    /** The line may bring what one frame wrote this far apart. */
    private static final long SAME_FRAME_NANOS = 8L * MS;
    /** Keep-alives (four a second) after which the calm play after a fight is known well enough. */
    private static final int SETTLED = 60;
    /** Short fights are taken together for so long: the line may be another one after that. */
    private static final long TOGETHER_NANOS = 180_000L * MS;

    private final float[] scratch = new float[HitPhases.CAPACITY];
    private final FightLift keepAlives = new FightLift(240, 120, 1.0D, 12, FightLift.KEEP_ALIVES, scratch);
    private final FightLift answers = new FightLift(480, 240, 12.0D, 60, FightLift.ANSWERS, scratch);
    private final FightLift ticks = new FightLift(480, 240, 12.0D, 60, FightLift.ANSWERS, scratch);
    private final Moods moods = new Moods(scratch);
    private final HitPhases phases = new HitPhases(scratch);
    private final Batches batches = new Batches();
    private final FightVerdict verdict = new FightVerdict(sub(CheckType.BACKTRACK_I), sub(CheckType.FAKELAG_E),
            sub(CheckType.BACKTRACK_J), moods, batches);

    /** The last keep-alives, and how many of them are not filed yet. */
    private final RecentTimes heldSent = new RecentTimes(16);
    private final float[] heldMs = new float[16];
    private int unfiled;
    private final AnswerFrames frames = new AnswerFrames();
    private final OwnClock clock = new OwnClock();
    /** One a tick, for as long as a keep-alive waits to be filed. */
    private final RecentTimes attacks = new RecentTimes(64);
    /** The client has hit since its last flying packet. One that skips idle ticks may do so in many ticks. */
    private boolean hit;
    private long lastAttack = Stamps.NEVER;
    private boolean fighting;
    private long fightStart;
    /** The last fight waits for the calm play after it. */
    private boolean unsettled;
    /** When the last answer that counts was written: one per server tick, they are written in pairs. */
    private long answeredSent = Stamps.NEVER;
    /** When the last keep-alive that counts was written. */
    private long keptSent = Stamps.NEVER;

    public FightLiftChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.BACKTRACK_I, CheckType.FAKELAG_E, CheckType.BACKTRACK_J);
    }

    /** Any thread: what the player's earlier sessions showed. */
    public void goOnFrom(Suspicion sessions) {
        verdict.goOnFrom(sessions);
    }

    /** What the session showed, to go on from in the next one; null without fights. */
    public Suspicion.Session session(long began, long ended) {
        return verdict.session(began, ended);
    }

    @Override
    public boolean acceptsMobs() {
        return true;
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        long nanos = attack.arrivalNanos;
        if (attack.status == AttackResult.Status.UNKNOWN_TARGET || hit && nanos - lastAttack < HALF_TICK_NANOS) {
            return;
        }
        hit = true;
        // Without enough calm play in between it is the same fight.
        if (!fighting && keepAlives.knowsCalm()) {
            settle(player);
            if (!keepAlives.tooShort() || nanos - fightStart > TOGETHER_NANOS) {
                fightStart = nanos;
                moods.end(keepAlives.start());
                answers.start();
                ticks.start();
            }
        }
        fighting = true;
        unsettled = false;
        lastAttack = nanos;
        attacks.add(nanos);
        phases.hit(nanos);
    }

    private boolean calm(long sent) {
        return lastAttack == Stamps.NEVER || sent - lastAttack > CALM_NANOS;
    }

    private boolean fought(long sent) {
        long attack = attacks.atOrBefore(sent);
        return attack != Stamps.NEVER && sent - attack <= FIGHTING_NANOS;
    }

    private void file(FightLift lift, long sent, float ms) {
        if (calm(sent)) {
            lift.addCalm(ms);
        } else if (fighting && fought(sent)) {
            lift.addFight(ms);
        }
    }

    /** Filed once the client's ticks up to it are here: one that stands still reports its hits up to a second late. */
    @Override
    public void onKeepAliveAck(PlayerContext player, long rttNanos, long nanos) {
        long written = nanos - rttNanos;
        if (keptSent != Stamps.NEVER && written - keptSent < KEEP_ALIVE_NANOS) {
            return;
        }
        keptSent = written;
        phases.answer(HitPhases.KEEP_ALIVES, written, rttNanos / (float) MS);
        if (fighting) {
            batches.onAnswer(nanos);
        }
        int slot = heldSent.add(written);
        heldMs[slot] = rttNanos / (float) MS;
        unfiled = Math.min(unfiled + 1, heldSent.size());
        while (unfiled > 0 && nanos - heldSent.get(unfiled) > REPORTED_NANOS) {
            long sent = heldSent.get(unfiled);
            float ms = heldMs[heldSent.slot(unfiled)];
            file(keepAlives, sent, ms);
            if (calm(sent)) {
                moods.addCalm(ms);
            }
            unfiled--;
        }
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        long sent = nanos - rttNanos;
        frames.onAnswer(nanos);
        if (answeredSent != Stamps.NEVER && sent - answeredSent < HALF_TICK_NANOS) {
            return;
        }
        answeredSent = sent;
        // In frames of a tick or more every answer waits for the ticks, and how long shows nowhere.
        if (frames.betweenTicks(SAME_FRAME_NANOS, player.skipsTicks())) {
            file(answers, sent, rttNanos / (float) MS);
            phases.answer(HitPhases.ANSWERS, sent, rttNanos / (float) MS);
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        hit = false;
        frames.onTick(nanos);
        batches.onTick(nanos);
        boolean runs = clock.onTick(player, nanos);
        if (!runs) {
            ticks.forget();
        }
        phases.tick(nanos, clock.late(), runs, clock.sure());
        file(ticks, nanos, clock.late());
        if (fighting && nanos - lastAttack > OVER_NANOS) {
            fighting = false;
            unsettled = true;
        }
        if (unsettled && keepAlives.calmSize() >= SETTLED) {
            settle(player);
        }
        if (phases.full(nanos)) {
            phases.settle();
            if (verdict.block(player, phases)) {
                dropFight();
            }
        }
    }

    /** Adds the last fight to the evidence and judges it. */
    private void settle(PlayerContext player) {
        if (!unsettled || keepAlives.tooShort()) {
            return;
        }
        unsettled = false;
        FightLift tick = ticks.settle() ? ticks : null;
        FightLift answer = answers.settle() && tick != null ? answers : null;
        FightLift keepAlive = keepAlives.settle() ? keepAlives : null;
        if ((answer != null || keepAlive != null) && verdict.fight(player, keepAlive, answer, tick)) {
            dropFight();
        }
    }

    /** The fight that is on is reported so far: only the rest of it counts. */
    private void dropFight() {
        keepAlives.dropFight();
        answers.dropFight();
        ticks.dropFight();
    }

    /** What the fights have shown so far, for tests and diagnostics. */
    String evidence() {
        return verdict.toString();
    }
}
