package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The fights of the legit corpus traces as {@link KillAuraSimulation.Track}s: how the player and the opponent they were
 * hitting really moved, for a simulated aim to be played on ({@code docs/HUMAN-MODEL.md}, "Moving opponents").
 */
final class FightTracks {

    /** Ticks after the last hit that still belong to a fight. */
    private static final int AFTER_HIT = 40;
    /** Shortest fight played. */
    private static final int MIN_FIGHT = 40;
    /** Ticks walked between two fights, and before the first. */
    private static final int BETWEEN = 50;
    private static final int LEAD_IN = 80;

    private static final Map<String, Meter> METERS = new ConcurrentHashMap<>();
    private static final Map<String, KillAuraSimulation.Track> CACHE = new ConcurrentHashMap<>();

    private FightTracks() {
    }

    /** The fights of a hand's own trace, back to back; its simulated time is {@link KillAuraSimulation.Track#durationMs}. */
    static KillAuraSimulation.Track of(HumanHand.Skill hand) {
        return CACHE.computeIfAbsent(hand.trace, FightTracks::load);
    }

    /** The fights of every fitted hand's trace, starting with trace {@code first}'s: some 20 minutes. */
    static KillAuraSimulation.Track all(int first) {
        int n = HumanHand.CORPUS.length;
        Meter m = new Meter();
        for (int i = 0; i < n; i++) {
            m.fights.addAll(meter(HumanHand.CORPUS[(first + i) % n].trace).fights);
        }
        return m.track();
    }

    /** Fights of trace {@code first} and the ones after it, until they last at least {@code minTicks} ticks. */
    static KillAuraSimulation.Track session(int first, int minTicks) {
        return CACHE.computeIfAbsent(first + "/" + minTicks, key -> {
            int n = HumanHand.CORPUS.length;
            Meter m = new Meter();
            int ticks = 0;
            for (int i = 0; i < n && ticks < minTicks; i++) {
                for (List<double[]> f : meter(HumanHand.CORPUS[(first + i) % n].trace).fights) {
                    if (ticks < minTicks) {
                        m.fights.add(f);
                        ticks += f.size() + BETWEEN;
                    }
                }
            }
            return m.track();
        });
    }

    private static KillAuraSimulation.Track load(String trace) {
        return meter(trace).track();
    }

    private static Meter meter(String trace) {
        return METERS.computeIfAbsent(trace, FightTracks::read);
    }

    private static Meter read(String trace) {
        Meter m = new Meter();
        CheckConfig cfg = CorpusTest.withDisplace(CheckConfig.defaults());
        String resource = HumanModelTest.resource(trace);
        try {
            CorpusTest.run("", trace, () -> CorpusTest.class.getResourceAsStream(resource), "legit", "-", () -> cfg,
                    new CorpusTest.Probe() {
                        @Override
                        public void onViolation(Violation v) {
                        }

                        @Override
                        public ConnectionEvents tap() {
                            return new NoOpConnectionEvents();
                        }

                        @Override
                        public void attach(PlayerContext ctx) {
                            ctx.addAttackListener(m);
                            ctx.addTickListener(m);
                        }

                        @Override
                        public void summary(String line) {
                        }
                    });
        } catch (IOException e) {
            throw new IllegalStateException(trace, e);
        }
        m.end();
        return m;
    }

    /** Runs of consecutive ticks on one opponent: own x, y, z and the opponent's as the client saw it. */
    private static final class Meter implements AttackListener, PlayerContext.TickListener {
        private final List<List<double[]>> fights = new ArrayList<>();
        private List<double[]> run = new ArrayList<>();
        private int target = Integer.MIN_VALUE;
        private int since = Integer.MAX_VALUE;

        @Override
        public void onAttack(PlayerContext p, AttackResult a) {
            if (a.status == AttackResult.Status.OK && !a.mob) {
                if (a.targetId != target) {
                    end();
                    target = a.targetId;
                }
                since = 0;
            }
        }

        @Override
        public void onClientTick(PlayerContext p, long nanos) {
            TrackedPlayer t = since <= AFTER_HIT && p.self().hasPosition() ? p.entities().get(target) : null;
            if (t == null || t.branchCount() == 0) {
                end();
            } else {
                run.add(new double[]{p.self().x(), p.self().y(), p.self().z(), t.branchX(0), t.branchY(0),
                        t.branchZ(0)});
            }
            if (since < Integer.MAX_VALUE) {
                since++;
            }
        }

        void end() {
            if (run.size() >= MIN_FIGHT) {
                fights.add(run);
            }
            run = new ArrayList<>();
        }

        /** The fights moved so that each starts where the last one ended, with a walk between them. */
        KillAuraSimulation.Track track() {
            int ticks = LEAD_IN;
            for (List<double[]> f : fights) {
                ticks += f.size() + BETWEEN;
            }
            KillAuraSimulation.Track out = new KillAuraSimulation.Track(ticks);
            double[] own = {0.0D, 64.0D, 0.0D};
            int i = 0;
            double[] seen = null;
            for (List<double[]> f : fights) {
                double[] first = f.get(0);
                double[] shift = {own[0] - first[0], own[1] - first[1], own[2] - first[2]};
                double[] start = {first[3] + shift[0], first[4] + shift[1], first[5] + shift[2]};
                if (seen == null) {
                    seen = start;
                }
                int walk = i == 0 ? LEAD_IN : BETWEEN;
                for (int k = 0; k < walk; k++) {
                    double w = (k + 1.0D) / walk;
                    put(out, i++, own, new double[]{seen[0] + (start[0] - seen[0]) * w,
                            seen[1] + (start[1] - seen[1]) * w, seen[2] + (start[2] - seen[2]) * w}, false);
                }
                for (double[] r : f) {
                    own = new double[]{r[0] + shift[0], r[1] + shift[1], r[2] + shift[2]};
                    seen = new double[]{r[3] + shift[0], r[4] + shift[1], r[5] + shift[2]};
                    put(out, i++, own, seen, true);
                }
            }
            while (i < ticks) {
                put(out, i++, own, seen, false);
            }
            return out;
        }

        private static void put(KillAuraSimulation.Track t, int i, double[] own, double[] seen, boolean fight) {
            t.x[i] = own[0];
            t.y[i] = own[1];
            t.z[i] = own[2];
            t.targetX[i] = seen[0];
            t.targetY[i] = seen[1];
            t.targetZ[i] = seen[2];
            t.fight[i] = fight;
        }
    }
}
