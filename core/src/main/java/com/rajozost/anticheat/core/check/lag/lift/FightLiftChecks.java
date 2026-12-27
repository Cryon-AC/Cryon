package com.rajozost.anticheat.core.check.lag.lift;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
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
 * {@link LiftEvidence} adds the fights up, {@link FightOdds} takes them one by one, and BacktrackJ goes on from the
 * player's earlier sessions ({@link Suspicion}). See {@code docs/design/lag-evidence.md}.
 */
public final class FightLiftChecks extends CheckFamily implements PlayerContext.TransactionListener,
        PlayerContext.KeepAliveListener, PlayerContext.TickListener, AttackListener {

    /** What honest fights may add (ms): a computer and a line that have more to do. */
    static final double HONEST_MS = 4.0D;
    /** What honest hits may add: what the line and the computer do in the same seconds is taken off already. */
    static final double HONEST_HIT_MS = 2.0D;
    /** One honest fight in a billion. */
    static final double SIGMAS = 6.0D;
    private static final long MS = 1_000_000L;
    /** Sent at most this long after an own hit: in the fight. */
    private static final long FIGHTING_NANOS = 1_000L * MS;
    /** Sent this long after the last own hit: calm. */
    private static final long CALM_NANOS = 3_000L * MS;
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
    /**
     * BacktrackJ: one honest player in a billion, its earlier sessions counted. They say 10^6 at most ({@link Suspicion}),
     * so this session has to show it as well.
     */
    private static final double SESSIONS_LOG10 = 9.0D;
    /** The player's own ticks came later by this share of a hold too: it holds its own packets. */
    private static final double OWN_SHARE = 0.5D;

    private final SubCheck backtrack = sub(CheckType.BACKTRACK_I);
    private final SubCheck fakeLag = sub(CheckType.FAKELAG_E);
    private final SubCheck sessions = sub(CheckType.BACKTRACK_J);
    /** What the player's earlier sessions showed, once read. */
    private volatile Suspicion earlier = Suspicion.NONE;
    /** A check has failed for the fights so far: what earlier sessions showed is used up. */
    private boolean reported;

    private final float[] scratch = new float[HitPhases.CAPACITY];
    private final FightLift keepAlives = new FightLift(240, 120, 1.0D, 12, FightLift.KEEP_ALIVES, scratch);
    private final FightLift answers = new FightLift(480, 240, 12.0D, 60, FightLift.ANSWERS, scratch);
    private final FightLift ticks = new FightLift(480, 240, 12.0D, 60, FightLift.ANSWERS, scratch);
    private final Moods moods = new Moods(scratch);
    private final BandEvidence fast = new BandEvidence(Samples.FAST, moods);
    private final BandEvidence middle = new BandEvidence(Samples.MIDDLE, moods);
    private final FightOdds odds = new FightOdds(moods);
    private final HitPhases phases = new HitPhases(scratch);
    private final PhaseEvidence after = new PhaseEvidence(HitPhases.AFTER, moods);
    private final PhaseEvidence before = new PhaseEvidence(HitPhases.BEFORE, moods);
    private final PhaseEvidence during = new PhaseEvidence(HitPhases.DURING, moods);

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

    public FightLiftChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.BACKTRACK_I, CheckType.FAKELAG_E, CheckType.BACKTRACK_J);
    }

    /** Any thread: what the player's earlier sessions showed. */
    public void goOnFrom(Suspicion sessions) {
        earlier = sessions;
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
        phases.answer(HitPhases.KEEP_ALIVES, nanos - rttNanos, rttNanos / (float) MS);
        int slot = heldSent.add(nanos - rttNanos);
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
        boolean runs = clock.onTick(player, nanos);
        if (!runs) {
            ticks.forget();
        }
        phases.tick(nanos, clock.late(), runs);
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
            // The phases are of the same seconds: once one has failed for them the others have nothing new.
            if (!settle(player, after, HONEST_HIT_MS) && !settle(player, before, HONEST_HIT_MS)) {
                settle(player, during, HONEST_MS);
            }
        }
    }

    /** Adds the last fight to the evidence and judges it. */
    private void settle(PlayerContext player) {
        if (!unsettled || keepAlives.tooShort()) {
            return;
        }
        unsettled = false;
        FightLift answer = ticks.settle() & answers.settle() ? answers : null;
        FightLift keepAlive = keepAlives.settle() ? keepAlives : null;
        if (answer == null && keepAlive == null) {
            return;
        }
        fast.add(keepAlive, answer, ticks);
        middle.add(keepAlive, answer, ticks);
        if (keepAlive != null) {
            double frames = answer == null ? 0.0D
                    : Math.max(0.0D, answer.lift[Samples.MIDDLE] - keepAlive.lift[Samples.MIDDLE]);
            odds.add(Math.min(keepAlive.lift[Samples.FAST], keepAlive.lift[Samples.MIDDLE]),
                    answer == null ? Double.NaN : ticks.lift[Samples.MIDDLE] - frames);
        }
        if (!judge(player, middle) && !judge(player, fast) && !judgeEach(player)) {
            backtrack.pass();
            fakeLag.pass();
            judgeSessions(player);
        }
        fast.startAgain(HONEST_MS);
        middle.startAgain(HONEST_MS);
    }

    private boolean judge(PlayerContext player, BandEvidence band) {
        LiftEvidence evidence = band.best(HONEST_MS);
        return judge(player, evidence, HONEST_MS, band.ownShare(evidence), band.name(evidence),
                "in %.0f fights than in the calm play around them");
    }

    /** Judges the fights one by one, for a hold that is on in some of them only. */
    private boolean judgeEach(PlayerContext player) {
        FightOdds.Row row = odds.enough();
        if (row == null) {
            return false;
        }
        SubCheck check = holding(row.ownShare());
        if (!check.settings().enabled || row.ms() <= HONEST_MS + check.settings().margin) {
            return false;
        }
        check.failWeighted(player, check.settings().threshold, row.ms(), String.format(
                "keep-alives %.1fms later in %d of %d fights than in the calm play around them (one in 10^%.0f)%s",
                row.ms(), row.late, row.fights, row.log10, known(row.ownShare())));
        startOver();
        return true;
    }

    /** Judges the fights of this session on top of what earlier ones showed. */
    private void judgeSessions(PlayerContext player) {
        Suspicion before = reported ? Suspicion.NONE : earlier;
        double session = before.last + odds.session.log10();
        FightOdds.Row row = odds.session.most();
        if (before.earlier + session < SESSIONS_LOG10 || !sessions.settings().enabled
                || row.ms() <= HONEST_MS + sessions.settings().margin) {
            sessions.pass();
            return;
        }
        sessions.failWeighted(player, sessions.settings().threshold, row.ms(), String.format(
                "%s %.1fms later in %d of %d fights than in the calm play around them (one in 10^%.0f, with earlier "
                        + "sessions 10^%.0f)", row.ownShare() >= OWN_SHARE ? "own packets" : "keep-alives", row.ms(),
                row.late, row.fights, session, before.earlier + session));
        odds.session.clear();
        reported = true;
    }

    /** What the session showed, to go on from in the next one; null without fights. */
    public Suspicion.Session session(long began, long ended) {
        return odds.session.most().fights == 0 && !reported ? null
                : new Suspicion.Session(odds.session.log10(), reported, began, ended);
    }

    /** Adds the last seconds with hits to the evidence of one phase and judges it: true if a check failed. */
    private boolean settle(PlayerContext player, PhaseEvidence phase, double honest) {
        if (!phase.add(phases)) {
            return false;
        }
        LiftEvidence evidence = phase.best(honest);
        double ownShare = phase.ownShare(evidence);
        if (judge(player, evidence, honest, ownShare, phase.name(evidence), phase.when() + " in %.0f stretches")) {
            return true;
        }
        holding(ownShare).pass();
        phase.startAgain(honest);
        return false;
    }

    /** True if the evidence is enough. It is reported once: a player that stopped must not fail for it again. */
    private boolean judge(PlayerContext player, LiftEvidence evidence, double honest, double ownShare,
                          String what, String where) {
        SubCheck check = holding(ownShare);
        double limit = honest + check.settings().margin;
        check.judged++;
        double sigmas = evidence.sigmasAbove(limit);
        if (sigmas < SIGMAS || !check.settings().enabled) {
            return false;
        }
        check.failWeighted(player, check.settings().threshold, evidence.mean(), String.format(
                "%s %.1fms later " + where + " (error %.1fms, %.0f sigma above %.0fms)%s", what,
                evidence.mean(), evidence.fights(), evidence.error(), sigmas, limit, known(ownShare)));
        startOver();
        return true;
    }

    /** FakeLag if its own packets came later by enough of it too. If that is not known, only the server's surely did. */
    private SubCheck holding(double ownShare) {
        return ownShare >= OWN_SHARE ? fakeLag : backtrack;
    }

    private static String known(double ownShare) {
        return Double.isNaN(ownShare) ? ", own ticks not known" : "";
    }

    /** All of it is of the same fights, the one that is still on included. */
    private void startOver() {
        // Nor does it count in the sessions to come.
        reported = true;
        odds.clear();
        fast.clear();
        middle.clear();
        after.clear();
        before.clear();
        during.clear();
        keepAlives.dropFight();
        answers.dropFight();
        ticks.dropFight();
    }

    /** What the fights have shown so far, for tests and diagnostics. */
    String evidence() {
        return fast + "; " + middle + "; " + after + "; " + before + "; " + during;
    }
}
