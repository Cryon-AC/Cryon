package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.util.Vector3i;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.tracking.DugCell;

/** What one client was sent about blocks, for the one it digs ({@link DugCell}). Network thread. */
final class DugCells {

    private final DugCell cell;
    private final LatencyTracker latency;

    /** {@code air}: the number for no block, among those that are given here. */
    DugCells(int air, LatencyTracker latency) {
        this.cell = new DugCell(air);
        this.latency = latency;
    }

    void newWorld() {
        cell.newWorld();
    }

    void sent(int x, int y, int z, int block) {
        cell.sent(x, y, z, block, latency.sentSequence());
    }

    void chunk(int chunkX, int chunkZ) {
        cell.chunk(chunkX, chunkZ, latency.sentSequence());
    }

    /** A START, on what the server's world holds as {@code block}: {@link DugCell#start}. */
    boolean start(int x, int y, int z, int block, boolean unsent) {
        return cell.start(x, y, z, block, unsent, latency.ackedSequence(), latency.sentSequence());
    }

    /**
     * On a 1.8.8 server: false at a FINISH of what the client may have dug as another block. What it hits at a START is
     * taken for the server's block.
     */
    boolean dug(Vector3i at, int block, boolean finished) {
        if (finished) {
            return finish(at.getX(), at.getY(), at.getZ(), block);
        }
        start(at.getX(), at.getY(), at.getZ(), block, false);
        return true;
    }

    /** A FINISH: {@link DugCell#finish}. */
    boolean finish(int x, int y, int z, int block) {
        return cell.finish(x, y, z, block, latency.ackedSequence());
    }
}
