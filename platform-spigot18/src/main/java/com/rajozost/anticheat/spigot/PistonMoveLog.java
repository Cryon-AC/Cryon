package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.movement.PistonMove;

/**
 * The piston moves of the last moments, from the main thread (the piston events, before the move) to the netty threads
 * that write each move's {@code S24} to the players around it ({@link OutboundBridge}): the {@code S24} carries only the
 * piston, its facing and extend or retract, the client works out the blocks itself. A bounded ring, newest wins.
 */
final class PistonMoveLog {

    /** Moves kept: the busiest tick's moves are written to the players within the same tick. */
    private static final int SIZE = 128;
    /** An {@code S24} is written within this of its move (the end of the tick that made it). */
    static final long MATCH_NANOS = 1_000_000_000L;

    private final PistonMove[] moves = new PistonMove[SIZE];
    private final long[] nanos = new long[SIZE];
    private int next;

    /** Main thread: a move was made at {@code nanos}. */
    synchronized void add(PistonMove move, long nanos) {
        moves[next] = move;
        this.nanos[next] = nanos;
        next = (next + 1) % SIZE;
    }

    /**
     * The newest move of the piston at {@code x, y, z} with this facing and direction made in the last
     * {@link #MATCH_NANOS}, or {@code null}.
     */
    synchronized PistonMove find(int x, int y, int z, boolean extending, int facing, long now) {
        for (int k = 1; k <= SIZE; k++) {
            int i = (next - k + SIZE) % SIZE;
            PistonMove m = moves[i];
            if (m == null || now - nanos[i] >= MATCH_NANOS) {
                return null;
            }
            if (m.x == x && m.y == y && m.z == z && m.extending == extending && m.facing == facing) {
                return m;
            }
        }
        return null;
    }
}
