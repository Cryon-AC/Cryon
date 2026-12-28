package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.movement.PredictionWorld;

/** The blocks of a {@link RealClient} as the checks read them, with nobody else in the world. */
final class JudgedWorld implements PredictionWorld {

    private final SharedBlocks blocks;
    private final boolean boots;

    JudgedWorld(SharedBlocks blocks, boolean boots) {
        this.blocks = blocks;
        this.boots = boots;
    }

    @Override
    public void at(long ackedSequence) {
        // They never change.
    }

    @Override
    public int state(int x, int y, int z) {
        return blocks.state(x, y, z);
    }

    @Override
    public BlockTable table() {
        return blocks.table();
    }

    @Override
    public int protocol() {
        return blocks.protocol();
    }

    @Override
    public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return true;
    }

    @Override
    public boolean leatherBoots() {
        return boots;
    }

    @Override
    public int depthStrider() {
        return 0;
    }
}
