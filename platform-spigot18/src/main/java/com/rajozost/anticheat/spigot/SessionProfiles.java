package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.autopot.AutoPotChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.lag.lift.FightLiftChecks;
import com.rajozost.anticheat.core.check.velocity.JumpResetChecks;
import com.rajozost.anticheat.core.profile.CombatProfile;
import com.rajozost.anticheat.core.profile.ProfileTotals;
import com.rajozost.anticheat.core.strictness.AdaptiveStrictness;

import java.util.UUID;

/** Carries a player's combat profile, usual ping, heals and lag evidence from one session to the next. */
final class SessionProfiles {

    /** Transaction answers a session needs before its median ping goes into the profile (about a minute). */
    private static final long MIN_PING_ANSWERS = 600L;

    private final CheckService checks;

    SessionProfiles(CheckService checks) {
        this.checks = checks;
    }

    /** A session that ends adds its combat counters to the player's long-term profile ({@code /ac profile}). */
    void keep(Session session) {
        ProfileTotals totals = snapshot(session);
        if (totals != null && session.context().uuid() != null) {
            checks.history().recordProfile(session.context().uuid(), session.context().name(), totals);
        }
    }

    /**
     * The player's usual ping (lag alerts) and its heals (AutoPotC) from earlier sessions; read off the
     * network thread.
     */
    void load(Session session) {
        UUID id = session.context().uuid();
        if (id != null) {
            checks.history().profile(id, t -> {
                if (t != null) {
                    session.setNormalPingMillis(t.normalPingMillis());
                    AutoPotChecks pot = session.check(AutoPotChecks.class);
                    if (pot != null) {
                        pot.setLongTermHeals(t.heals, t.reflexHeals);
                    }
                    FightLiftChecks fights = session.check(FightLiftChecks.class);
                    if (fights != null && t.suspicion != null) {
                        fights.goOnFrom(t.suspicion.at(session.joinedMillis));
                    }
                }
                long sessions = t == null ? 0L : t.sessions;
                // Adaptive strictness (F9): the highest earlier rating, and whether the history is long and clean.
                checks.history().find(id, h -> {
                    AdaptiveStrictness adaptive = session.strictness();
                    if (adaptive == null) {
                        return;
                    }
                    boolean clean = sessions >= checks.settings().strictnessSettings().cleanSessions
                            && (h == null || h.confirmed() == 0L);
                    adaptive.setHistory(h == null ? 0 : h.peakRating(), h == null ? 0L : h.peakRatingMillis(),
                            System.currentTimeMillis(), clean);
                });
            });
        }
    }

    /** The session's combat profile so far, with the knockback it took (JumpResetChecks); null without a profile. */
    static ProfileTotals snapshot(Session session) {
        CombatProfile profile = session.check(CombatProfile.class);
        if (profile == null) {
            return null;
        }
        ProfileTotals t = profile.snapshot();
        JumpResetChecks velocity = session.check(JumpResetChecks.class);
        if (velocity != null) {
            t.knockbacks = velocity.knockbacks();
            t.knockbackTaken = velocity.knockbackTaken();
        }
        long rtt = session.context().latency().medianRttNanos();
        if (rtt >= 0 && session.context().latency().ackedSequence() >= MIN_PING_ANSWERS) {
            t.pingSessions = 1;
            t.pingMillisSum = Math.round(rtt / 1e6);
        }
        AutoPotChecks pot = session.check(AutoPotChecks.class);
        if (pot != null) {
            t.heals = pot.heals();
            t.reflexHeals = pot.reflexHeals();
        }
        KillAuraChecks aim = session.check(KillAuraChecks.class);
        if (aim != null) {
            t.reflexWindows = aim.reflexWindows();
            t.reflexScores = aim.reflexScores();
        }
        FightLiftChecks fights = session.check(FightLiftChecks.class);
        if (fights != null) {
            t.fights = fights.session(session.joinedMillis, System.currentTimeMillis());
        }
        return t;
    }
}
