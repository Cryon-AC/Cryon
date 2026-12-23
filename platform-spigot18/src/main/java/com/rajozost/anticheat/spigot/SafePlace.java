package com.rajozost.anticheat.spigot;

/**
 * Where a setback puts a player: the last place it stood on the ground that no movement check failed at, or where the
 * server put it. PredictionA and GroundSpoofA judge a client tick a few ticks after it came, so a place the client
 * claims to stand on first waits as a candidate and becomes the safe one once the prediction has judged past its tick
 * without a movement failure since. No Bukkit: {@code world} is any object, compared by identity. Main thread only.
 */
final class SafePlace {

    private Object world;
    private double x;
    private double y;
    private double z;

    private boolean waiting;
    private long waitTick;
    private Object nextWorld;
    private double nextX;
    private double nextY;
    private double nextZ;

    /** The server put the player here: safe at once. */
    void put(Object world, double x, double y, double z) {
        this.world = world;
        this.x = x;
        this.y = y;
        this.z = z;
        drop();
    }

    /** A movement check failed: the candidate may be what it failed at. */
    void drop() {
        waiting = false;
        nextWorld = null;
    }

    /** The prediction has judged every client tick before {@code tick} and nothing failed since the candidate. */
    void judged(long tick) {
        if (waiting && tick > waitTick) {
            put(nextWorld, nextX, nextY, nextZ);
        }
    }

    boolean waiting() {
        return waiting;
    }

    /** The player claims to stand here; {@code tick}: client ticks received so far, so its own tick is before it. */
    void stand(Object world, double x, double y, double z, long tick) {
        waiting = true;
        waitTick = tick;
        nextWorld = world;
        nextX = x;
        nextY = y;
        nextZ = z;
    }

    /** Whether there is a safe place in {@code world}. */
    boolean in(Object world) {
        return this.world != null && this.world == world;
    }

    double x() {
        return x;
    }

    double y() {
        return y;
    }

    double z() {
        return z;
    }
}
