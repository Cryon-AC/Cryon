package com.rajozost.anticheat.core.check;

/**
 * A check that reports some moves under its own, more exact name (Phase: into or through a block). PredictionA
 * fails such a move quietly ({@link SubCheck#failQuietly}): one cheat, one alert; the owner's setback stands.
 */
public interface MoveOwner {
    /** Main thread: true if the owner failed the sent position {@code x, y, z} (already judged). */
    boolean owns(double x, double y, double z);
}
