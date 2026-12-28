package com.rajozost.anticheat.core.check.lag.lift;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.profile.Suspicion;

/**
 * What the fights have shown so far, in each way that {@link FightLiftChecks} looks at them, and whether it is enough.
 * Each way is judged by itself and none is added to another, for they are of the same fights: once one of them has
 * failed, all of them start over.
 */
final class FightVerdict {

    /** What honest fights may add (ms): a computer and a line that have more to do. */
    static final double HONEST_MS = 4.0D;
    /** What honest hits may add: what the line and the computer do in the same seconds is taken off already. */
    static final double HONEST_HIT_MS = 2.0D;
    /** One honest fight in a billion. */
    static final double SIGMAS = 6.0D;
    /**
     * BacktrackJ: one honest player in a billion, its earlier sessions counted. They say 10^6 at most ({@link Suspicion}),
     * so this session has to show it as well.
     */
    private static final double SESSIONS_LOG10 = 9.0D;
    /** The player's own ticks came later by this share of a hold too: it holds its own packets. */
    private static final double OWN_SHARE = 0.5D;

    private final SubCheck backtrack;
    private final SubCheck fakeLag;
    private final SubCheck sessions;
    /** What the player's earlier sessions showed, once read. */
    private volatile Suspicion earlier = Suspicion.NONE;
    /** A check has failed for the fights so far: what earlier sessions showed is used up. */
    private boolean reported;

    private final BandEvidence fast;
    private final BandEvidence middle;
    private final FightOdds odds;
    private final PhaseEvidence after;
    private final PhaseEvidence before;
    private final PhaseEvidence during;

    private final Batches batches;

    FightVerdict(SubCheck backtrack, SubCheck fakeLag, SubCheck sessions, Moods moods, Batches batches) {
        this.backtrack = backtrack;
        this.fakeLag = fakeLag;
        this.sessions = sessions;
        this.batches = batches;
        fast = new BandEvidence(Samples.FAST, moods);
        middle = new BandEvidence(Samples.MIDDLE, moods);
        odds = new FightOdds(moods);
        after = new PhaseEvidence(HitPhases.AFTER, moods);
        before = new PhaseEvidence(HitPhases.BEFORE, moods);
        during = new PhaseEvidence(HitPhases.DURING, moods);
    }

    /** Any thread: what the player's earlier sessions showed. */
    void goOnFrom(Suspicion sessions) {
        earlier = sessions;
    }

    /** Adds a fight, as in {@link BandEvidence#add}: true if a check failed for the fights. */
    boolean fight(PlayerContext player, FightLift keepAlive, FightLift answer, FightLift tick) {
        fast.add(keepAlive, answer, tick);
        middle.add(keepAlive, answer, tick);
        if (keepAlive != null) {
            double later = Math.min(keepAlive.lift[Samples.FAST], keepAlive.lift[Samples.MIDDLE]);
            double frames = answer == null ? 0.0D
                    : Math.max(0.0D, answer.lift[Samples.MIDDLE] - keepAlive.lift[Samples.MIDDLE]);
            double own = tick == null ? Double.NaN : tick.lift[Samples.MIDDLE] - frames;
            odds.add(later, own / later >= OWN_SHARE && !sure(answer != null) ? Double.NaN : own);
        }
        if (judge(player, middle) || judge(player, fast) || judgeEach(player)) {
            return true;
        }
        backtrack.pass();
        fakeLag.pass();
        judgeSessions(player);
        fast.startAgain(HONEST_MS);
        middle.startAgain(HONEST_MS);
        return false;
    }

    /** Adds the last seconds with hits, as {@link HitPhases#settle} read them: true if a check failed for them. */
    boolean block(PlayerContext player, HitPhases block) {
        // The phases are of the same seconds: once one has failed for them the others have nothing new.
        return judge(player, block, after, HONEST_HIT_MS) || judge(player, block, before, HONEST_HIT_MS)
                || judge(player, block, during, HONEST_MS);
    }

    private boolean judge(PlayerContext player, BandEvidence band) {
        LiftEvidence evidence = band.best(HONEST_MS);
        return judge(player, evidence, HONEST_MS, share(band.ownShare(evidence), band.framesKnown()), band.name(evidence),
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
    Suspicion.Session session(long began, long ended) {
        return odds.session.most().fights == 0 && !reported ? null
                : new Suspicion.Session(odds.session.log10(), reported, began, ended);
    }

    private boolean judge(PlayerContext player, HitPhases block, PhaseEvidence phase, double honest) {
        if (!phase.add(block)) {
            return false;
        }
        LiftEvidence evidence = phase.best(honest);
        double ownShare = share(phase.ownShare(evidence), phase.framesKnown());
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

    /** The player's own ticks came late for its own hold, not only for frames as long as a tick. */
    private boolean sure(boolean framesKnown) {
        return framesKnown || batches.together();
    }

    /** NaN if so large a share may be the frames'. */
    private double share(double ownShare, boolean framesKnown) {
        return ownShare >= OWN_SHARE && !sure(framesKnown) ? Double.NaN : ownShare;
    }

    /** FakeLag if its own packets came later by enough of it too. If that is not known, only the server's surely did. */
    private SubCheck holding(double ownShare) {
        return ownShare >= OWN_SHARE ? fakeLag : backtrack;
    }

    private static String known(double ownShare) {
        return Double.isNaN(ownShare) ? ", own ticks not known: may be FakeLag" : "";
    }

    /** All of it is of the same fights. */
    private void startOver() {
        // Nor does it count in the sessions to come.
        reported = true;
        odds.clear();
        fast.clear();
        middle.clear();
        after.clear();
        before.clear();
        during.clear();
        batches.clear();
    }

    @Override
    public String toString() {
        return fast + "; " + middle + "; " + after + "; " + before + "; " + during;
    }
}
