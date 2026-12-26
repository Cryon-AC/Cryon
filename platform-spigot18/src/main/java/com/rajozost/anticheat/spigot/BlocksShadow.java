package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.blocks.PlayerBlocks;
import com.rajozost.anticheat.core.movement.BlockStates;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.logging.Logger;

/**
 * {@link PlayerBlocks} beside what the checks read today ({@code BlockSync}), compared block by block. For development
 * servers: only with {@code -Dcryon.blocks.shadow=true}, and without it nothing of this runs.
 */
final class BlocksShadow {

    static final boolean ON = Boolean.getBoolean("cryon.blocks.shadow");
    private static final int REPORT_TICKS = 200;
    private static final int LINES = 40;
    private static final LongAdder SAME = new LongAdder();
    private static final LongAdder WIDER = new LongAdder();
    private static final LongAdder NARROWER = new LongAdder();
    private static final LongAdder UNKNOWN_HERE = new LongAdder();
    private static final LongAdder UNKNOWN_BEFORE = new LongAdder();
    private static final LongAdder UNKNOWN_BOTH = new LongAdder();
    private static final LongAdder WRONG = new LongAdder();
    private static final AtomicInteger PRINTED = new AtomicInteger();

    private final Logger log;
    private int ticks;
    private long harvestNanos;

    BlocksShadow(Logger log) {
        this.log = log;
    }

    /** Main thread, once a tick: {@code nanos} is what the shared copies took. */
    void tick(long nanos) {
        harvestNanos += nanos;
        if (++ticks % REPORT_TICKS == 0) {
            log.info(String.format(Locale.ROOT, "Blocks shadow: same %d, wider %d, narrower %d, unknown only here %d, only "
                            + "before %d, both %d, DIFFERENT %d; copies %.1f us a tick", SAME.sum(), WIDER.sum(),
                    NARROWER.sum(), UNKNOWN_HERE.sum(), UNKNOWN_BEFORE.sum(), UNKNOWN_BOTH.sum(), WRONG.sum(),
                    harvestNanos / 1e3 / REPORT_TICKS));
            harvestNanos = 0L;
        }
    }

    /** Any lane: what the client held at x, y, z in a tick, as {@code BlockSync} has it ({@code before}) and as here. */
    static void compare(PlayerBlocks own, String who, int x, int y, int z, int before, long acked, long nanos) {
        int here = own.state(x, y, z, acked, nanos);
        if (here == before) {
            (here == BlockStates.UNKNOWN ? UNKNOWN_BOTH : SAME).increment();
        } else if (here == BlockStates.UNKNOWN) {
            UNKNOWN_HERE.increment();
        } else if (before == BlockStates.UNKNOWN) {
            UNKNOWN_BEFORE.increment();
        } else {
            boolean first = in(BlockStates.first(here), before);
            boolean second = in(other(here), before);
            if (first && second) {
                NARROWER.increment();
            } else if (in(BlockStates.first(before), here) && in(other(before), here)) {
                WIDER.increment();
            } else {
                WRONG.increment();
                if (PRINTED.getAndIncrement() < LINES) {
                    System.out.println("[Cryon] Blocks shadow: " + who + " at " + x + "," + y + "," + z + " before "
                            + Integer.toHexString(before) + ", here " + Integer.toHexString(here) + " (answered " + acked
                            + ") " + own.describe(x, y, z));
                }
            }
        }
    }

    private static int other(int states) {
        return BlockStates.twoStates(states) ? BlockStates.second(states) : states;
    }

    private static boolean in(int state, int states) {
        return state == BlockStates.first(states) || BlockStates.twoStates(states) && state == BlockStates.second(states);
    }
}
