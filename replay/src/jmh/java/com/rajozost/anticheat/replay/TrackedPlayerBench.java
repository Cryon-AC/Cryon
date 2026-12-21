package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.tracking.TrackedPlayer;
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

import java.util.concurrent.TimeUnit;

/**
 * One viewer's client tick of one visible player (the N-squared part of a crowded server): the entity moves every
 * tick and the acknowledgement lags one transaction behind, so every move is uncertain for a tick and the branches
 * stay at {@link TrackedPlayer#MAX_BRANCHES} ({@code lag=1}); {@code lag=0} is a viewer that acknowledged everything
 * (one branch). {@code coarse} is the far-player merge (more than 24 blocks away).
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class TrackedPlayerBench {

    @Param({"0", "1"})
    public int lag;

    @Param({"false", "true"})
    public boolean coarse;

    private TrackedPlayer player;
    private long seq;
    private int step;

    @Setup(Level.Iteration)
    public void setUp() {
        player = new TrackedPlayer(1, 0, 0, 0, 0);
        seq = 0;
        step = 0;
        for (int i = 0; i < 200; i++) {
            tick();
        }
    }

    @Benchmark
    public int tick() {
        // A walking player: a different relative move most ticks (fixed-point 1/32 block).
        int s = step++;
        player.onRelativeMove(5 + (s & 3), (s & 7) == 0 ? 1 : 0, 3 - (s & 1), seq);
        seq++;
        player.tick(Math.max(0, seq - lag), coarse);
        if (seq > 1_000_000) {
            // Keep the coordinates small (the fixed-point sum stays exact either way; only for realism).
            setUp();
        }
        return player.branchCount();
    }
}
