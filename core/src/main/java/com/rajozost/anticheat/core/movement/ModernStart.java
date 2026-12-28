package com.rajozost.anticheat.core.movement;

/** What the start of a 1.14+ tick decides, the same for every input ({@link FluidTravel#begin}). */
final class ModernStart {
    boolean uncertain;
    boolean dry;
    boolean inWater;
    boolean inLava;
    /** The mean flow times the liquid's strength. */
    double waterX;
    double waterY;
    double waterZ;
    double lavaX;
    double lavaY;
    double lavaZ;
    /** How deep the box stands in it. */
    double water;
    double lava;
    /** {@code LocalPlayer.isMovingSlowly}. */
    boolean slow;
    int body;
    /** The motion a push out of a block leaves ({@link PushOut}), NaN: none. */
    double outX = Double.NaN;
    double outZ = Double.NaN;

    void clear() {
        inWater = false;
        inLava = false;
        water = waterX = waterY = waterZ = 0.0D;
        lava = lavaX = lavaY = lavaZ = 0.0D;
    }
}
