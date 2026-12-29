package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.movement.PredictionWorld;

/** The blocks of a {@link RealClient} as the checks read them, with nobody else in the world. */
final class JudgedWorld implements PredictionWorld {

    private final SharedBlocks blocks;
    private final Scene scene;
    private final boolean rain;

    JudgedWorld(SharedBlocks blocks, Scene scene, boolean rain) {
        this.blocks = blocks;
        this.scene = scene;
        this.rain = rain;
    }

    @Override
    public boolean glider() {
        return scene.glider;
    }

    @Override
    public int riptide() {
        return scene.riptide;
    }

    @Override
    public boolean rain(double x, double y, double z) {
        return rain;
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
        return scene.boots;
    }

    @Override
    public int depthStrider() {
        return 0;
    }
}
