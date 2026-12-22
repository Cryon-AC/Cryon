package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.movement.ModernBlocks;
import com.rajozost.anticheat.core.movement.MovementPredictor;
import com.rajozost.anticheat.core.sim.ModernClientSimulation;
import com.rajozost.anticheat.core.sim.ModernClientSimulation.Cheat;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * PredictionA's main-thread tick for a 1.9+ client (the version branches in {@code PlayerPhysics} through
 * {@link ModernBlocks}): one op is one sent packet run through {@link MovementPredictor}, so the report is ns and bytes
 * per processed tick. The packets come from {@link ModernClientSimulation} (4 seeds x 2,500 client ticks, each seed
 * started by an {@code unknown} tick that forgets the state), replayed in a loop by one reused predictor:
 * <ul>
 *   <li>{@code client=legit}: ordinary movement with idle spells, skipped ticks and knockback;</li>
 *   <li>{@code client=speed}: the same with 1 % extra ground speed, so most ground ticks miss and are searched again
 *       from the skipped ticks the timing allows;</li>
 *   <li>{@code client=worst}: as {@code speed}, with the timing bound at {@link MovementPredictor#MAX_GHOSTS} on every
 *       packet (a client that makes every miss pay the longest idle-run search).</li>
 * </ul>
 * {@code protocol}: 340 (1.12.2, the 1.9-1.13 collision) and 767 (1.21, the 1.14+ collision and candidate step); 47 is
 * the same client and arena under the 1.8.9 code, for comparison (a 1.8 client never has skipped ticks, so its
 * {@code speed} and {@code worst} only show what the search would cost there).
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class ModernMovementBench {

    static final int SEEDS = 4;
    static final int TICKS = 2500;

    @Param({"47", "340", "767"})
    public int protocol;

    @Param({"legit", "speed", "worst"})
    public String client;

    private MovementPredictor.Tick[] ticks;
    private ModernBlocks[] worlds;
    private MovementPredictor predictor;
    private int next;

    @Setup(Level.Trial)
    public void setUp() {
        List<MovementPredictor.Tick> t = new ArrayList<>();
        List<ModernBlocks> w = new ArrayList<>();
        stream(protocol, client, t, w);
        ticks = t.toArray(new MovementPredictor.Tick[0]);
        worlds = w.toArray(new ModernBlocks[0]);
        predictor = new MovementPredictor();
        next = 0;
    }

    @Benchmark
    public double tick() {
        int i = next;
        predictor.tick(worlds[i], ticks[i]);
        next = i + 1 == ticks.length ? 0 : i + 1;
        return predictor.offset();
    }

    /** One-tick simulations per packet over the whole stream ({@link BenchMain}'s budget): exact, no timing in it. */
    static double work(int protocol, String client) {
        List<MovementPredictor.Tick> t = new ArrayList<>();
        List<ModernBlocks> w = new ArrayList<>();
        stream(protocol, client, t, w);
        MovementPredictor predictor = new MovementPredictor();
        for (int i = 0; i < t.size(); i++) {
            predictor.tick(w.get(i), t.get(i));
        }
        return (double) predictor.simulations() / t.size();
    }

    /** The packets of {@code client} for {@code protocol}, each with its world (the arena of its seed). */
    static void stream(int protocol, String client, List<MovementPredictor.Tick> ticks, List<ModernBlocks> worlds) {
        Cheat cheat = client.equals("legit") ? Cheat.NONE : Cheat.SPEED_TINY;
        boolean worst = client.equals("worst");
        for (long seed = 1; seed <= SEEDS; seed++) {
            int start = ticks.size();
            ModernClientSimulation.run(protocol, seed, TICKS, cheat, false, (n, t, world, player) -> {
                MovementPredictor.Tick c = ModernClientSimulation.copy(t);
                if (worst) {
                    c.ghosts = MovementPredictor.MAX_GHOSTS;
                }
                if (ticks.size() == start) {
                    MovementPredictor.Tick forget = new MovementPredictor.Tick();
                    forget.protocol = protocol;
                    forget.unknown = true;
                    ticks.add(forget);
                    worlds.add(world);
                }
                ticks.add(c);
                worlds.add(world);
            });
        }
    }
}
