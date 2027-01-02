package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.sim.GlideFightSimulation;
import com.rajozost.anticheat.core.sim.GlideFightSimulation.Module;
import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.replay.SimScenarios.Scenario;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Five minutes of a player who flies after another one with elytra and rockets, by hand and with a module that aims
 * ({@link GlideFightSimulation}). Part of {@link SimScenarios#all()}.
 */
final class GlideScenarios {

    /** Only the flight and the looks are modelled: nobody hits anybody. */
    private static final String[] SCOPE = {"Aim", "KillAura", "AutoBlock", "TriggerBot", "BadPackets", "PacketOrder", "Timer"};

    private GlideScenarios() {
    }

    static List<Scenario> all() {
        List<Scenario> s = new ArrayList<>();
        s.add(glide("sim19-legit-glide-fight", "legit", "-", "1.21.11, after the other player by hand", 460, c -> { }));
        s.add(glide("sim19-legit-glide-fight-best", "legit", "-", "1.21.11, a fast hand that aims two ticks ahead", 461,
                c -> {
                    c.aim = HumanHand.CORPUS[1];
                    c.follows = 1D;
                    c.lead = 2D;
                }));
        s.add(glide("sim19-legit-glide-on-foot", "legit", "-", "1.21.11, round a player on foot", 462,
                c -> c.walks = true));
        s.add(glide("sim19-glide-aim", "cheat", "AimR", "turned to the other player every tick", 463,
                c -> c.module = new Module()));
        s.add(glide("sim19-glide-aim-ahead", "cheat", "AimR", "the same two ticks ahead of it, 0.2 blocks beside it at most",
                464, c -> {
                    c.module = new Module();
                    c.module.leadMin = 1.8D;
                    c.module.leadMax = 2D;
                    c.module.noise = 0.2D;
                    c.module.feet = true;
                }));
        s.add(glide("sim19-glide-aim-slow", "cheat", "AimR", "the same, at most 30 degrees a tick", 465, c -> {
            c.module = new Module();
            c.module.most = 30D;
        }));
        return s;
    }

    private static Scenario glide(String name, String label, String expected, String notes, long seed,
                                  Consumer<GlideFightSimulation.Config> tweak) {
        GlideFightSimulation.Config config = new GlideFightSimulation.Config();
        config.seed = seed;
        tweak.accept(config);
        return new Scenario(name, label, expected, "-", notes, SCOPE, config.protocol,
                sink -> new GlideFightSimulation(config, sink).run());
    }
}
