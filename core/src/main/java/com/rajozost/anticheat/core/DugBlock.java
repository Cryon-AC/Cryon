package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.movement.BreakSpeed;

/**
 * The block a client digs on a modern server and what the item in its hand does to it, in the server's own numbers
 * ({@link ConnectionEvents#digSpeed}). Valid during {@link PlayerEvents.DigListener#onDigTarget}. Network thread.
 */
public final class DugBlock {

    private int block = -1;
    private float speed;
    private float hardness;
    private boolean drops;
    private boolean dropsByHand;

    void set(int block, float speed, float hardness, boolean drops, boolean dropsByHand) {
        this.block = block;
        this.speed = speed;
        this.hardness = hardness;
        this.drops = drops;
        this.dropsByHand = dropsByHand;
    }

    /** The server's number of the block, -1 if it is not known. */
    public int block() {
        return block;
    }

    /** How fast the item is on the block before the player's attributes and effects; 1 is a hand. */
    public float speed() {
        return speed;
    }

    public float hardness() {
        return hardness;
    }

    /** The block drops something when it is broken with this item: it breaks more than three times as fast. */
    public boolean drops() {
        return drops;
    }

    /** The damage per tick, as {@link BreakSpeed#damage}: NaN if it is not known or the block cannot be broken. */
    public double damage() {
        return damage(speed, drops);
    }

    /** The item breaks the block faster than a hand. */
    public boolean tool() {
        return damage() > damage(1.0F, dropsByHand);
    }

    private double damage(float speed, boolean drops) {
        return block < 0 || hardness < 0.0F ? Double.NaN : hardness == 0.0F ? Double.POSITIVE_INFINITY
                : BreakSpeed.relativeDamage(hardness, speed, drops);
    }
}
