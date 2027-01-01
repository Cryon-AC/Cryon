package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.movement.InputRule;
import com.rajozost.anticheat.core.sim.MovementSimulation;
import com.rajozost.anticheat.core.sim.MovementSimulation.Cheat;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The movement checks end to end on a simulated 1.8.9 client ({@link MovementSimulation}): the packets go through
 * {@link PlayerContext} into PredictionA's queue and drain and the timer checks as on a server. A legit client fails nothing; each cheat is
 * flagged by the check meant for it.
 */
class MovementSimulationTest {

    private static final int TICKS = 6_000;

    @Test
    void legitFailsNothing() {
        for (long seed = 1; seed <= 16; seed++) {
            Map<CheckType, Integer> flags = run(seed, Cheat.NONE);
            assertTrue(flags.isEmpty(), "legit seed " + seed + " flagged " + flags);
        }
    }

    /** A stall lets the ticks of a meal arrive at once, and the server ends it before 32 of its own have passed (#469). */
    @Test
    void mealsThatEndEarlyFailNothing() {
        for (long seed = 1; seed <= 8; seed++) {
            Map<CheckType, Integer> flags = run(seed, Cheat.NONE, false, sim -> sim.mealsByPacket = true);
            assertTrue(flags.isEmpty(), "seed " + seed + " flagged " + flags);
        }
    }

    @Test
    void walkingWithoutFightsIsNoMoveFix() {
        // Seed 133 switched W+strafe to W while turning toward the walk often enough for 9 of 16 fitting key changes.
        Map<CheckType, Integer> flags = run(133, Cheat.NONE);
        assertTrue(!flags.containsKey(CheckType.KILLAURA_H), "seed 133 flagged " + flags);
    }

    @Test
    void cheatsAreFlagged() {
        expect(Cheat.SPEED, CheckType.PREDICTION_A);
        expect(Cheat.FLY, CheckType.PREDICTION_A);
        expect(Cheat.STEP, CheckType.PREDICTION_A);
        expect(Cheat.NOFALL, CheckType.GROUNDSPOOF_A);
        expect(Cheat.INVMOVE, InputRule.WINDOW);
        expect(Cheat.OMNI_SPRINT, InputRule.FORWARD);
        expect(Cheat.HIGHJUMP, CheckType.PREDICTION_A);
        expect(Cheat.SPIDER, CheckType.PREDICTION_A);
        expect(Cheat.JESUS, CheckType.PREDICTION_A);
        expect(Cheat.VELOCITY, CheckType.PREDICTION_A);
        expect(Cheat.TIMER, CheckType.TIMER_A);
        expect(Cheat.NOSLOW, InputRule.ITEM);
        expect(Cheat.TIMER_SLOW, CheckType.TIMER_A);
        expect(Cheat.NOWEB, CheckType.PREDICTION_A);
        expect(Cheat.GLIDE, CheckType.PREDICTION_A);
        expect(Cheat.AIRJUMP, CheckType.PREDICTION_A);
        expect(Cheat.PHASE, CheckType.PREDICTION_A);
        expect(Cheat.FASTLADDER, CheckType.PREDICTION_A);
        expect(Cheat.NO_STOP, InputRule.STOP);
    }

    /**
     * The red team's modern anti-knockback modes (#248) do what they say in a duel (a hit every 14-25 ticks, the
     * plugin's transactions around each S12) and PredictionA catches each: the transaction answers after the knockback
     * held 300 ms with 10 % cut, 3 % off the motion in each of the 5 ticks after the knockback tick, the knockback turned
     * 20 degrees towards the look, and half of it cut only in water, on the ladder, in webs, next to walls or under a
     * ceiling.
     */
    @Test
    void modernVelocityModesAreFlagged() {
        String[] modes = {"txhold", "smooth", "turn", "where"};
        for (String mode : modes) {
            int seen = 0;
            int did = 0;
            for (long seed = 11; seed <= 13; seed++) {
                MovementSimulation[] ran = new MovementSimulation[1];
                Map<CheckType, Integer> flags = run(seed, Cheat.NONE, false, sim -> {
                    ran[0] = sim;
                    sim.hitMin = 14;
                    sim.hitRange = 12;
                    sim.bracketKnockback = true;
                    switch (mode) {
                        case "txhold":
                            sim.velocityHorizontal = 0.9D;
                            sim.txHoldMs = 300.0D;
                            break;
                        case "smooth":
                            sim.velocityHorizontal = 0.97D;
                            sim.velocityDelayTicks = 1;
                            sim.velocityCutTicks = 5;
                            break;
                        case "turn":
                            sim.velocityTurn = 20.0D;
                            sim.velocityDelayTicks = 1;
                            break;
                        default:
                            sim.velocityHorizontal = 0.5D;
                            sim.velocityVertical = 0.5D;
                            sim.velocityWhere = MovementSimulation.WHERE_LIQUID | MovementSimulation.WHERE_LADDER
                                    | MovementSimulation.WHERE_WEB | MovementSimulation.WHERE_WALL
                                    | MovementSimulation.WHERE_CEILING;
                    }
                });
                MovementSimulation sim = ran[0];
                did += mode.equals("txhold") ? sim.txHeld : mode.equals("where") ? sim.whereKnockbacks
                        : sim.delayedCuts;
                seen += flags.getOrDefault(CheckType.PREDICTION_A, 0);
            }
            assertTrue(did > 0, mode + ": the mode never applied");
            assertTrue(seen > 0, mode + " not flagged by PredictionA");
        }
    }

    /**
     * A sprint jump's push along the look, without the jump, on the knockbacks that lift the client to a jump's height:
     * one small miss in the tick that takes such a knockback. The ticks between them do not take it off again
     * ({@code KnockbackMisses}): before, 10 % of these misses were confirmed at the smallest push.
     */
    @Test
    void smallMissesInKnockbackTicksAddUp() {
        for (long seed = 11; seed <= 13; seed++) {
            for (double push : new double[] {0.025D, 0.1D}) {
                MovementSimulation[] ran = new MovementSimulation[1];
                Flags flags = run(seed, Cheat.NONE, false, sim -> {
                    ran[0] = sim;
                    sim.hitMin = 14;
                    sim.hitRange = 12;
                    sim.bracketKnockback = true;
                    sim.kbFromFront = true;
                    sim.kbSprintShare = 1.0D;
                    sim.velocityPhantomJump = push;
                });
                assertTrue(ran[0].phantomCuts > 20, "the mode never applied");
                int seen = flags.getOrDefault(CheckType.PREDICTION_A, 0);
                assertTrue(seen > 20, "seed " + seed + ": " + seen);
                assertTrue(flags.confirmed >= 0.9D * seen, "seed " + seed + ": " + flags.confirmed + " of " + seen);
            }
        }
    }

    /**
     * 99 % of a few of the knockbacks, all others taken whole: the second such cut is confirmed, whatever lies between
     * the two ({@code KnockbackMisses}). Before, 1 in 50 was never confirmed.
     */
    @Test
    void aFewCutKnockbacksAreConfirmed() {
        int confirmed = 0;
        for (long seed = 11; seed <= 16; seed++) {
            MovementSimulation[] ran = new MovementSimulation[1];
            Flags flags = run(seed, Cheat.NONE, false, sim -> {
                ran[0] = sim;
                sim.hitMin = 14;
                sim.hitRange = 12;
                sim.bracketKnockback = true;
                sim.velocityHorizontal = 0.99D;
                sim.velocityVertical = 0.99D;
                sim.velocityChance = 0.03D;
            });
            assertTrue(ran[0].knockbacksCut >= 3, "seed " + seed + ": too few cuts, " + ran[0].knockbacksCut);
            assertTrue(flags.confirmed < ran[0].knockbacksCut, "seed " + seed + ": one cut alone was confirmed");
            confirmed += flags.confirmed > 0 ? 1 : 0;
        }
        assertTrue(confirmed >= 5, "confirmed on " + confirmed + " of 6");
    }

    /**
     * NoJumpDelay over head-hitters (2-block ceilings 2 wide with 6 open blocks between, the jump key held): the
     * vanilla key waits 10 ticks between jumps and is never flagged; a module that jumps at the first tick on the ground
     * (delay 0-3) is caught on every seed, its run kept over the open-ground jump between stripes. A delay of 4 or more
     * waits on the ground like a hand re-pressing late (docs/checks/jump.md).
     */
    @Test
    void noJumpDelayOverHeadHittersIsCaught() {
        for (long seed = 21; seed <= 24; seed++) {
            Flags legit = run(seed, Cheat.NONE, false, sim -> {
                headHitters(sim);
            });
            assertTrue(legit.broken(InputRule.JUMP) == 0,
                    "held key under a ceiling, seed " + seed + ": " + legit);
            // Seed 22 pauses too often for a delay of 3 to show 41 jumps without a late one.
            for (int delay = 0; delay <= (seed == 22 ? 2 : 3); delay++) {
                int d = delay;
                Flags cheat = run(seed, Cheat.NONE, false, sim -> {
                    headHitters(sim);
                    sim.noJumpDelay = d;
                });
                assertTrue(cheat.broken(InputRule.JUMP) > 0, "NoJumpDelay " + d + ", seed " + seed
                        + " not caught: " + cheat);
            }
        }
    }

    /**
     * Review of #218: a hand mashing space in short bursts (9 jumps at the first tick on the ground, under 2-block
     * ceilings) with the key up for a while between, over open ground and the simulation's teleports, must not add up
     * to a long run: a pause longer than JumpRun's gap, a teleport or an unknown tick ends it. A burst of 30 in a
     * row is flagged (the run itself still counts).
     */
    @Test
    void separatedTapBurstsAreNotOneRun() {
        for (long seed = 21; seed <= 24; seed++) {
            for (int gap : new int[]{6, 20}) {
                int g = gap;
                Flags legit = run(seed, Cheat.NONE, false, sim -> {
                    sim.ceiling = true;
                    sim.ceilingStripe = 2;
                    sim.ceilingGap = g;
                    sim.tapBurst = 9;
                    sim.tapPause = 40;
                });
                assertTrue(legit.broken(InputRule.JUMP) == 0, "bursts of 9, gap " + g + ", seed " + seed + ": "
                        + legit);
            }
            Flags legit = run(seed, Cheat.NONE, false, sim -> {
                sim.ceiling = true;
                sim.tapBurst = 9;
                sim.tapPause = 40;
            });
            assertTrue(legit.broken(InputRule.JUMP) == 0, "bursts of 9 under a ceiling, seed " + seed + ": " + legit);
            Flags burst = run(seed, Cheat.NONE, false, sim -> {
                sim.ceiling = true;
                sim.tapBurst = 30;
                sim.tapPause = 40;
            });
            assertTrue(burst.broken(InputRule.JUMP) > 0, "burst of 30, seed " + seed + ": " + burst);
        }
    }

    /**
     * A hand that taps space about as often as it lands under a 2-block ceiling (every 3rd tick), at the evenness of the
     * corpus's clicking hands: some runs of jumps at the first tick on the ground are long by luck.
     */
    @Test
    void handTappingInTimeWithTheCeilingPasses() {
        for (long seed = 1; seed <= 12; seed++) {
            long s = seed;
            Flags legit = run(seed, Cheat.NONE, false, sim -> {
                sim.ceiling = true;
                sim.tapHand(150.0D, 0.12D, s);
            });
            assertEquals(0, legit.broken(InputRule.JUMP), "seed " + seed + ": " + legit);
        }
    }

    private static void headHitters(MovementSimulation sim) {
        sim.ceiling = true;
        sim.ceilingStripe = 2;
        sim.ceilingGap = 6;
        sim.holdJump = true;
    }

    /**
     * Sprint while sneaking (red team 2026-12-20): the client keeps reporting the sprint while it sneaks and moves at
     * sprint speed with the sneak's 0.3 input. PredictionA tried the reported sprint, and the forward rule skips sneaking ticks, so
     * every movement check passed it; InputRule.SNEAK proves no input at walk speed ends there.
     */
    @Test
    void sprintWhileSneakingIsPredictionA() {
        long seen = 0;
        for (long seed = 11; seed <= 13; seed++) {
            Flags flags = run(seed, Cheat.NONE, false, sim -> sim.sneakSprint = 1.0D);
            long broken = flags.broken(InputRule.SNEAK);
            seen += broken;
            assertEquals(broken, flags.getOrDefault(CheckType.PREDICTION_A, 0).longValue(),
                    "seed " + seed + " " + flags);
        }
        assertTrue(seen > 0, "sprint while sneaking not flagged");
    }

    /**
     * The same, with the sprint reported on and off every tick and the modifier kept (each change's S20 echo leaves
     * the modifier open to either value for a moment): PredictionA still sees it.
     */
    @Test
    void sprintToggledWhileSneakingIsCaught() {
        for (long seed = 11; seed <= 13; seed++) {
            Map<CheckType, Integer> flags = run(seed, Cheat.NONE, false, sim -> sim.sneakSprintToggle = true);
            int seen = flags.getOrDefault(CheckType.PREDICTION_A, 0);
            assertTrue(seen > 0, "seed " + seed + " toggled sprint while sneaking not flagged: " + flags);
        }
    }

    /**
     * Phase after a stop against a wall: pressed into it the client leaves its positions out (under 0.03), and the
     * first position after them went through the wall. Before 2026-12-20 a tick a block clipped while the start was
     * only known to within the slack was not judged at all, so the clip passed; now no start within the slack goes
     * farther along the ground than the longest move any input wanted.
     */
    @Test
    void phaseAfterAStopIsFlagged() {
        int seen = 0;
        for (long seed = 11; seed <= 13; seed++) {
            seen += run(seed, Cheat.NONE, false, sim -> {
                sim.burstWall = true;
                sim.burst = 1.2;
            }).getOrDefault(CheckType.PREDICTION_A, 0);
        }
        assertTrue(seen > 0, "phase after a stop not flagged");
    }

    /**
     * Phase through thin and partial blocks (panes, iron bars, fences, walls, a gate, doors), and NoClip and VClip:
     * every seed that sent a clip, at every length, fails a Phase check, and a legit walk past the same blocks fails
     * none. (Without setbacks a clip right after a caught one moves from the held reference, so clips and failures are
     * not one to one.)
     */
    @Test
    void everyPhaseIsCaught() {
        for (long seed = 11; seed <= 13; seed++) {
            Map<CheckType, Integer> legit = run(seed, Cheat.NONE, false, sim -> sim.thinWalls = true);
            assertTrue(phase(legit) == 0, "legit walk past thin blocks, seed " + seed + ": " + legit);
        }
        String[] modes = {"thin", "blink", "wall", "creep", "vclip"};
        double[][] lengths = {{0.2, 0.4, 0.7, 1.0, 1.5}, {0.2, 0.4, 0.7, 1.0, 1.5}, {0.2, 0.4, 0.7, 1.0, 1.5},
                {0.001, 0.01, 0.05, 0.2}, {3.0, 3.5, 4.0}};
        for (int m = 0; m < modes.length; m++) {
            String mode = modes[m];
            int clips = 0;
            int caught = 0;
            for (double len : lengths[m]) {
                for (long seed = 11; seed <= 13; seed++) {
                    MovementSimulation[] held = new MovementSimulation[1];
                    Map<CheckType, Integer> flags = run(seed, Cheat.NONE, false, sim -> {
                        held[0] = sim;
                        sim.thinWalls = !mode.equals("vclip");
                        sim.clipThin = mode.equals("thin") || mode.equals("blink");
                        sim.clipAfterOmitted = mode.equals("blink");
                        if (mode.equals("creep")) {
                            sim.creep = len;
                        } else if (mode.equals("vclip")) {
                            sim.vclip = len;
                        } else {
                            sim.clip = len;
                        }
                    });
                    clips += held[0].clips;
                    caught += phase(flags);
                    // Without setbacks a clip right after a caught one starts from the held reference: count the
                    // seed, and the clips against the failures over every seed.
                    assertTrue(held[0].clips == 0 || phase(flags) > 0, mode + " " + len + " seed " + seed + ": "
                            + held[0].clips + " clips, flags " + flags);
                }
            }
            assertTrue(clips > 0, mode + ": no clip was ever sent");
            System.out.println("PHASE " + mode + " clips " + clips + " Phase failures " + caught);
        }
    }

    private static int phase(Map<CheckType, Integer> flags) {
        return flags.getOrDefault(CheckType.PHASE_A, 0) + flags.getOrDefault(CheckType.PHASE_B, 0)
                + flags.getOrDefault(CheckType.PHASE_C, 0) + flags.getOrDefault(CheckType.PHASE_D, 0);
    }

    /** A screen that opens and closes again within two ticks (flick opens) lets go of the keys in its first tick too. */
    @Test
    void walkingWithFlickedOpenInventoryIsPredictionA() {
        for (long seed = 1; seed <= 6; seed++) {
            Flags legit = run(seed, Cheat.NONE, false, sim -> {
                sim.screenTicks = 1;
                sim.screenGap = 3;
            });
            assertTrue(legit.broken(InputRule.WINDOW) == 0, "legit seed " + seed + " flagged " + legit);
            for (int gap : new int[] {1, 3, 10}) {
                Flags cheat = run(seed, Cheat.INVMOVE, false, sim -> {
                    sim.screenTicks = 1;
                    sim.screenGap = gap;
                });
                assertTrue(cheat.broken(InputRule.WINDOW) > 20, "gap " + gap + ": " + cheat);
            }
        }
    }

    /**
     * A lobby with a double-jump plugin (flight allowed on the ground, every double jump cancelled and launched): the
     * checks on PredictionA's prediction judge there as everywhere (before 2026-12-17 the sprint rules and
     * GroundSpoofA/B skipped every tick the server allowed flight and 5 s after).
     */
    /**
     * Legit runs that each failed PredictionA once or a few times (3,000 seeded runs, 2026-12-22): the seed and the
     * play, 0 as usual, 1 in the double-jump hub, 2 hit every 14 to 25 ticks, 3 standing still for 4 of 12 ticks.
     */
    private static final long[][] RARE = {
            {36, 1}, {51, 1}, {74, 1}, // flying or walking alike after the S39 that takes the flight away
            {354, 1}, // the same, ending in a cobweb, which catches only the one that walks
            {39, 1}, {83, 0}, {149, 2}, // a teleport out of a cobweb, and off a floor with the jump key down
            {209, 0}, {519, 1}, {554, 2}, {756, 2}, {925, 1}, // the lift of a ladder from a start not known exactly
            {104, 1}, // the climb out of the pool, the same
            {323, 1}, {418, 2}, {442, 1}, {857, 2}, // a start within 0.03 of a block's edge
            {49, 3}, {142, 3}, {144, 3}, {184, 3}, // the same after standing still
            {171, 3}, // knocked against a wall it only just reached
            {694, 1}, {841, 2}, // slime: the bounce goes on behind a position that does not show it
            {5259, 3}, {5298, 0}, {5306, 3}, // other blocks beside a start known to within 0.03
    };

    @Test
    void rareLegitStatesFailNothing() {
        List<String> failed = new ArrayList<>();
        for (long[] run : RARE) {
            Map<CheckType, Integer> flags = run(run[0], Cheat.NONE, run[1] == 1, sim -> {
                if (run[1] == 2) {
                    sim.hitMin = 14;
                    sim.hitRange = 12;
                    sim.bracketKnockback = true;
                } else if (run[1] == 3) {
                    sim.pauseEvery = 12;
                }
            });
            if (!flags.isEmpty()) {
                failed.add("seed " + run[0] + " play " + run[1] + ": " + flags);
            }
        }
        assertTrue(failed.isEmpty(), String.join("\n", failed));
    }

    @Test
    void doubleJumpHub() {
        for (long seed = 1; seed <= 8; seed++) {
            Map<CheckType, Integer> flags = run(seed, Cheat.NONE, true);
            assertTrue(flags.isEmpty(), "legit hub seed " + seed + " flagged " + flags);
        }
        expectHub(Cheat.NOFALL, CheckType.GROUNDSPOOF_A);
        expectHub(Cheat.VELOCITY, CheckType.PREDICTION_A);
        expectHub(Cheat.OMNI_SPRINT, CheckType.PREDICTION_A);
        expectHub(Cheat.HUNGRY_SPRINT, CheckType.PREDICTION_A);
        expectHub(Cheat.SPEED, CheckType.PREDICTION_A);
    }

    private static void expectHub(Cheat cheat, CheckType type) {
        int seen = 0;
        for (long seed = 12; seed <= 14; seed += 2) {
            seen += run(seed, cheat, true).getOrDefault(type, 0);
        }
        assertTrue(seen > 0, cheat + " in the hub not flagged by " + type);
    }

    private static void expect(Cheat cheat, CheckType type) {
        // Three walks: a cheat for one place (the ladder, the pool) needs the walk to get there.
        int seen = 0;
        for (long seed = 11; seed <= 13; seed++) {
            Map<CheckType, Integer> flags = run(seed, cheat);
            seen += flags.getOrDefault(type, 0);
            if (cheat == Cheat.TIMER || cheat == Cheat.TIMER_SLOW) {
                // A timer moves like a legit client, tick for tick: the movement checks have nothing to see.
                assertTrue(!flags.containsKey(CheckType.PREDICTION_A),
                        cheat + " seed " + seed + " " + flags);
            }
        }
        assertTrue(seen > 0, cheat + " not flagged by " + type);
    }

    /** PredictionA names the rule of the client's own input the cheat broke. */
    private static void expect(Cheat cheat, InputRule rule) {
        long seen = 0;
        for (long seed = 11; seed <= 13; seed++) {
            seen += run(seed, cheat).broken(rule);
        }
        assertTrue(seen > 0, cheat + " not flagged by PredictionA as " + rule.cheat);
    }

    /** Flags per check, and what PredictionA judged. */
    static final class Flags extends EnumMap<CheckType, Integer> {
        private static final long serialVersionUID = 1L;
        private transient PredictionChecks prediction;
        /** PredictionA's flags that were confirmed. */
        private int confirmed;

        Flags() {
            super(CheckType.class);
        }

        long broken(InputRule rule) {
            return prediction.broken(rule);
        }
    }

    static Flags run(long seed, Cheat cheat) {
        return run(seed, cheat, false);
    }

    static Flags run(long seed, Cheat cheat, boolean hub) {
        return run(seed, cheat, hub, sim -> { });
    }

    static Flags run(long seed, Cheat cheat, boolean hub,
                                       java.util.function.Consumer<MovementSimulation> tweak) {
        CheckConfig cfg = CheckConfig.defaults();
        Flags flags = new Flags();
        List<String> details = new ArrayList<>();
        ViolationSink sink = v -> {
            flags.merge(v.check, 1, Integer::sum);
            flags.confirmed += v.confirmed && v.check == CheckType.PREDICTION_A ? 1 : 0;
            if (details.size() < 4) {
                details.add(v.check + " " + v.detail);
            }
        };
        PredictionChecks prediction = new PredictionChecks(() -> cfg, sink);
        flags.prediction = prediction;
        // Odd seeds: the boots known, as on a server (no Depth Strider); even ones: not known, as in a trace.
        TraceWorld world = new TraceWorld();
        world.depthStrider = seed % 2 == 1 ? 0 : -1;
        PlayerContext ctx = new PlayerContext(new UUID(0, seed), "sim");
        ctx.addTickListener(new TimerChecks(() -> cfg, sink));
        ctx.addListeners(prediction);
        ctx.addTickListener((p, nanos) -> prediction.drain(world));
        // PhaseA-D on the same blocks: full cubes through WallA's view, every shape through PredictionA's world.
        PhaseChecks phase = new PhaseChecks(() -> cfg, sink);
        TraceBlockView view = new TraceBlockView(world);
        ctx.addTickListener(phase);
        prediction.setMoveOwner(phase);
        ctx.addTickListener((p, nanos) -> {
            view.at(nanos);
            phase.drain(view, world, false);
        });
        MovementSimulation sim = new MovementSimulation(seed, TICKS, cheat, hub, new ConnectionEventsTee(ctx, new NoOpConnectionEvents() {
            @Override
            public void traceBlock(long nanos, int x, int y, int z, int state) {
                world.block(x, y, z, state);
                view.written(nanos, x, y, z);
            }
        }));
        tweak.accept(sim);
        sim.run();
        System.out.println(String.format((hub ? "HUB " + sim.doubleJumps + " jumps " + sim.flyingTicks + " flying "
                + sim.allowedSprintTicks + " allowed sprint " : "") + "SIM %-12s seed %3d water %4d ladder %4d block %4d tp %2d judged %6d strict %6d failed %4d noslow %4d flags %s %s", cheat, seed,
                sim.waterTicks, sim.ladderTicks, sim.usingTicks, sim.teleports, prediction.judged(), prediction.strict(), prediction.failures(), prediction.judged(InputRule.ITEM),
                flags, details));
        return flags;
    }
}
