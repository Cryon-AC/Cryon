package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.sim.ChargedFightSimulation;
import com.rajozost.anticheat.core.sim.ChargedFightSimulation.Config;
import com.rajozost.anticheat.core.sim.ChargedFightSimulation.Module;
import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.core.sim.PointAim;
import com.rajozost.anticheat.core.sim.ShieldDuel;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.replay.SimScenarios.Scenario;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Five minutes of a sword fight on a modern server, where a hit needs a charged weapon, by hand, with a triggerbot and
 * with auras ({@link ChargedFightSimulation}). Part of {@link SimScenarios#all()}.
 */
final class ChargedFightScenarios {

    /** The fight is one on one on flat ground without knockback mods: aim and the moment of the hits are modelled. */
    private static final String[] SCOPE = {"Aim", "KillAura", "TriggerBot"};

    private ChargedFightScenarios() {
    }

    static List<Scenario> all() {
        List<Scenario> s = new ArrayList<>();
        s.add(fight("sim19-legit-charged-fight", "legit", "-", "1.21.11, by hand", 460, c -> { }));
        s.add(fight("sim19-legit-charged-fight-1.20.4", "legit", "-", "1.20.4 on a 1.21.11 server, by hand, 80 ms", 461,
                c -> {
                    c.protocol = Protocols.V1_20_3;
                    c.server = Protocols.V1_21_11;
                    c.aim = HumanHand.CORPUS[5];
                    c.oneWay = 40D;
                }));
        s.add(fight("sim19-legit-mace-dives", "legit", "-", "1.21.11, a mace and wind charges, by hand", 462, c -> {
            c.aim = HumanHand.CORPUS[9];
            c.dives = true;
            c.attackSpeed = 0.6D;
        }));
        s.add(fight("sim19-triggerbot-charged", "cheat", "TriggerBotB", "1.21.11, aimed by hand, a triggerbot that hits in the"
                + " first tick with a full charge", 463, c -> c.module = new Module()));
        s.add(fight("sim19-triggerbot-random", "cheat", "TriggerBotD", "1.21.11, 15 minutes, aimed by hand, a triggerbot that"
                + " waits 0 to 3 ticks more, drawn by lot", 471, c -> {
                    c.seconds = 900D;
                    c.module = new Module();
                    c.module.maxDelay = 3;
                }));
        s.add(fight("sim19-legit-shield-duel", "legit", "-", "1.21.11, 15 minutes against a shield, the axe by hand", 469,
                c -> {
                    c.seconds = 900D;
                    c.shields = true;
                }));
        s.add(fight("sim19-shield-breaker", "cheat", "KillAuraR", "1.21.11, 15 minutes against a shield, aimed by hand, a"
                + " program takes the axe out when it stops hits", 468, c -> {
                    c.seconds = 900D;
                    c.shields = true;
                    c.breaker = new ShieldDuel.Breaker();
                }));
        s.add(aura("sim19-aura-eyes", "AimQ,AimP", "1.21.11, an aura on the eyes, 0.3 degrees of noise", 464, 1.62D,
                a -> a.wobble = 0.3D));
        s.add(aura("sim19-aura-middle-smooth", "AimQ,AimP", "1.21.11, an aura on the middle, 60 to 100 % of the way"
                + " a tick", 465, 0.9D, a -> a.shareMin = 0.6D));
        s.add(aura("sim19-aura-silent", "AimQ", "1.21.11, aimed by hand, an aura turns onto the eyes for its hits alone", 466,
                1.62D, a -> a.forHits = true));
        return s;
    }

    private static Scenario aura(String name, String expected, String notes, long seed, double height,
                                 Consumer<PointAim> tweak) {
        return fight(name, "cheat", expected, notes, seed, c -> {
            c.module = new Module();
            c.module.aura = new PointAim(height);
            tweak.accept(c.module.aura);
        });
    }

    private static Scenario fight(String name, String label, String expected, String notes, long seed,
                                  Consumer<Config> tweak) {
        Config c = new Config();
        c.seed = seed;
        tweak.accept(c);
        return new Scenario(name, label, expected, "-", notes, SCOPE, c.protocol,
                sink -> new ChargedFightSimulation(c, sink).run());
    }
}
