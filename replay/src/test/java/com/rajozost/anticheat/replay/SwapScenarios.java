package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.sim.SwapSimulation;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.replay.SimScenarios.Scenario;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Ten minutes of a player who takes a mace (or another weapon) out for one hit, by hand and with a macro
 * ({@link SwapSimulation}). Part of {@link SimScenarios#all()}.
 */
final class SwapScenarios {

    /** Only the slots and clicks are modelled: its target is not a player the server showed. */
    private static final String[] SCOPE = {"AutoTool", "PacketOrder", "BadPackets", "AutoClicker", "CrystalAura",
            "AnchorAura", "AutoTotem", "Timer"};

    private SwapScenarios() {
    }

    static List<Scenario> all() {
        List<Scenario> s = new ArrayList<>();
        s.add(legit("sim19-legit-mace-swap", "1.21.11, slot keys, the sword again 100 ms after the hit, 6 ms off", 440,
                c -> {
                    c.back = 100D;
                    c.backSpread = 6D;
                }));
        s.add(legit("sim19-legit-mace-swap-wheel", "1.21, the wheel turned three slots 45 ms after the hit", 441, c -> {
            c.protocol = Protocols.V1_21;
            c.weapon = 3;
            c.wheelTo = 8D;
            c.wheelBack = 6D;
            c.back = 45D;
            c.backSpread = 6D;
        }));
        s.add(legit("sim19-legit-stun-slam", "1.21.11, axe and mace 75 ms apart, then the sword", 442, c -> {
            c.first = 2;
            c.back = 50D;
            c.lead = 25D;
        }));
        s.add(legit("sim19-legit-mace-attack-button", "1.21.11, the mace's slot on the attack button too, the sword's key"
                + " held down", 443, c -> {
                    c.onAttackButton = true;
                    c.heldKey = 33D;
                }));
        s.add(cheat("sim19-mace-macro", "AutoToolC", "the sword again 3 ticks after every hit with the mace", 444,
                c -> c.macroMin = c.macroMax = 3));
        s.add(cheat("sim19-mace-macro-next-tick", "AutoToolC", "1.21, the same in the next tick, three slots away", 445,
                c -> {
                    c.protocol = Protocols.V1_21;
                    c.weapon = 3;
                    c.macroMin = c.macroMax = 1;
                }));
        s.add(cheat("sim19-attribute-swap", "AutoToolC", "every hit with the weapon beside the sword, back in the next"
                + " tick", 446, c -> {
                    c.swordHits = 0D;
                    c.macroMin = c.macroMax = 1;
                }));
        s.add(cheat("sim19-stun-slam-macro", "AutoToolC", "axe, mace and sword 2 ticks apart", 447, c -> {
            c.first = 2;
            c.macroMin = c.macroMax = 2;
        }));
        s.add(cheat("sim19-mace-macro-same-tick", "PacketOrderC", "mace, hit and sword in one tick", 448,
                c -> c.macroMin = c.macroMax = 0));
        s.add(cheat("sim19-stun-slam-same-tick", "PacketOrderC", "1.21, axe, hit, mace, hit and sword in one tick", 449,
                c -> {
                    c.protocol = Protocols.V1_21;
                    c.first = 2;
                    c.macroMin = c.macroMax = 0;
                }));
        s.add(cheat("sim19-mace-kill", "PacketOrderF", "1.21.11, a fall of 22 blocks made up in the tick of every hit"
                + " with the mace", 450, c -> c.fakeFall = 5));
        s.add(cheat("sim19-mace-kill-tick-ends", "TimerA", "1.21.11, the same, each packet with a tick end of its own",
                451, c -> {
                    c.fakeFall = 5;
                    c.fakeTickEnds = true;
                }));
        s.add(cheat("sim19-mace-kill-1.21", "TimerA", "1.21, the same without tick ends, standing still", 452, c -> {
            c.protocol = Protocols.V1_21;
            c.fakeFall = 5;
            c.still = true;
        }));
        items(s);
        return s;
    }

    /** Rockets, wind charges and pearls for a right click, a spear, and macros that run when a tick has ended. */
    private static void items(List<Scenario> s) {
        s.add(legit("sim19-legit-rocket-swap", "1.21.11, a rocket out for one use, the sword again 100 ms after, 6 ms off",
                453, c -> {
                    c.uses = true;
                    c.back = 100D;
                    c.backSpread = 6D;
                }));
        s.add(legit("sim19-legit-spear-swap", "1.21.11, a spear out for one stab, by the wheel", 454, c -> {
            c.spear = true;
            c.weapon = 3;
            c.wheelTo = 8D;
            c.wheelBack = 6D;
        }));
        s.add(cheat("sim19-rocket-macro", "AutoToolD", "1.21, a rocket used and the sword again in the next tick, three"
                + " slots away", 455, c -> {
                    c.protocol = Protocols.V1_21;
                    c.uses = true;
                    c.weapon = 3;
                    c.macroMin = c.macroMax = 1;
                }));
        s.add(cheat("sim19-spear-macro", "AutoToolC", "1.21.11, a spear's stab and the sword again 3 ticks after", 456,
                c -> {
                    c.spear = true;
                    c.macroMin = c.macroMax = 3;
                }));
        s.add(cheat("sim19-spear-macro-after-tick", "BadPacketsK", "1.21.11, the same when a tick has ended, 2 to 6 ticks"
                + " after", 457, c -> {
                    c.spear = true;
                    c.afterTick = true;
                    c.macroMin = 2;
                    c.macroMax = 6;
                }));
        s.add(cheat("sim19-item-macro-after-tick", "BadPacketsK", "1.21.11, items placed when a tick has ended, 1 to 5 ticks"
                + " apart", 458, c -> {
                    c.uses = true;
                    c.onBlocks = true;
                    c.afterTick = true;
                    c.macroMin = 1;
                    c.macroMax = 5;
                }));
    }

    private static Scenario legit(String name, String notes, long seed, Consumer<SwapSimulation.Config> tweak) {
        return swap(name, "legit", "-", notes, seed, tweak);
    }

    private static Scenario cheat(String name, String expected, String notes, long seed,
                                  Consumer<SwapSimulation.Config> tweak) {
        return swap(name, "cheat", expected, notes, seed, tweak);
    }

    private static Scenario swap(String name, String label, String expected, String notes, long seed,
                                 Consumer<SwapSimulation.Config> tweak) {
        SwapSimulation.Config config = new SwapSimulation.Config();
        config.seed = seed;
        tweak.accept(config);
        return new Scenario(name, label, expected, "-", notes, SCOPE, config.protocol,
                sink -> new SwapSimulation(config, sink).run());
    }
}
