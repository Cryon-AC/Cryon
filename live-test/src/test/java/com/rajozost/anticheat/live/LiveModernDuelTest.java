package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.LagProxy;

import org.junit.jupiter.api.Test;

/**
 * The timing of a fight with swords on a real modern server ({@code docs/checks/criticals.md}, {@code wtap.md}, {@code
 * hitselect.md}, {@code knockback-displace.md}, {@code knockback-delay.md}, {@code velocity.md}): pairs of players that
 * move as the game does ({@link ModernDuelist}), one of each with a module. No rule at all may flag the other. {@code
 * -Dlive.scenario=modern}; report {@code live-test/build/live/live-modern-duel-report.md}.
 */
class LiveModernDuelTest {

    /** In so many of 100 ticks they hold the jump key: who jumps for each hit, and others. */
    private static final int ALWAYS = 60;
    private static final int NOW_AND_THEN = 5;
    /** Who jumps for each push jumps seldom besides: a jump in the tick before a push may be a hand that aims. */
    private static final int SELDOM = 2;
    /** So often does it: the rule wants 20 on the ground, and some more for each jump that came a tick early. */
    private static final int RESETS = 40;

    private static ModernDuels.Player player(long seed, ModernDuelist.Module module, int jumps, LineModule line,
                                             LagProxy.Profile profile, String... flags) {
        ModernDuelist d = new ModernDuelist(LiveModernPhaseTest.DIG_SPEED, seed, module, jumps);
        return new ModernDuels.Player(d, d::hits, line, profile, flags);
    }

    private static ModernDuels.Player legit(long seed, int jumps, LagProxy.Profile profile) {
        return player(seed, ModernDuelist.Module.NONE, jumps, null, profile);
    }

    @Test
    void whenItHits() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        ModernDuels.Plan plan = new ModernDuels.Plan();
        plan.name = "duel";
        plan.title = "Dueller med sværd på en moderne server";
        plan.item = "diamond_sword";
        plan.seconds = Long.getLong("live.duel.seconds", 120L);
        plan.hits = (int) plan.seconds / 8;
        long seed = Long.getLong("live.duel.seed", 1L);
        LagProxy.Profile near = new LagProxy.Profile("near", 25, 8, 0.0D);
        ModernDuels.Player resets = player(seed + 10, ModernDuelist.Module.JUMP_RESET, SELDOM, null, near, "Velocity");
        plan.enough = () -> ((ModernDuelist) resets.fighter).resets() >= RESETS;
        ModernDuels duels = new ModernDuels(plan);
        duels.add("WTap", player(seed, ModernDuelist.Module.WTAP, NOW_AND_THEN, null, near, "WTap"));
        duels.add("LegitNear", legit(seed + 1, NOW_AND_THEN, near));
        duels.add("HitFlick", player(seed + 2, ModernDuelist.Module.HIT_FLICK, NOW_AND_THEN, null, near,
                "KnockbackDisplace"));
        duels.add("LegitFar", legit(seed + 3, NOW_AND_THEN, new LagProxy.Profile("far", 90, 30, 0.0D)));
        duels.add("LagCrits", player(seed + 4, ModernDuelist.Module.NONE, ALWAYS,
                new LineModule(LineModule.Way.CRITICALS, seed), near, "Criticals"));
        duels.add("LegitJumps", legit(seed + 5, ALWAYS, near));
        duels.add("LegitLoss", legit(seed + 6, ALWAYS, new LagProxy.Profile("loss", 25, 10, 1.0D).fastRetransmit()));
        duels.add("LegitLocal", legit(seed + 7, ALWAYS, null));
        duels.add("KbDelay", player(seed + 8, ModernDuelist.Module.NONE, NOW_AND_THEN,
                new LineModule(LineModule.Way.KNOCKBACK, seed), near, "KnockbackDelay"));
        duels.add("LegitHit", legit(seed + 9, NOW_AND_THEN, near));
        duels.add("JumpReset", resets);
        duels.add("LegitReset", legit(seed + 11, NOW_AND_THEN, near));
        duels.run();
    }
}
