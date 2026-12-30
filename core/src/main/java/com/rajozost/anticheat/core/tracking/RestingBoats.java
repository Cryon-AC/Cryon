package com.rajozost.anticheat.core.tracking;

/**
 * The boats of {@link Bodies} that rest ({@link ShownBody#rests}): the client of a modern server shows such a one
 * exactly where the server has it, and its box stops the player as a block does ({@code Entity.canBeCollidedWith}).
 */
final class RestingBoats implements SolidBoxes {

    private final Bodies bodies;
    /** How many boats there are, at rest or not. */
    int boats;

    RestingBoats(Bodies bodies) {
        this.bodies = bodies;
    }

    @Override
    public boolean any() {
        return boats > 0;
    }

    @Override
    public int next(int slot, double x, double y, double z, double reach) {
        for (int i = slot; i < bodies.size(); i++) {
            ShownBody b = bodies.at(i);
            if (bodies.rests(b) && Math.abs(x - b.x) < b.solid + reach && Math.abs(z - b.z) < b.solid + reach
                    && y > b.y - reach && y < b.y + b.height + reach) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public int id(int slot) {
        return bodies.at(slot).id;
    }

    @Override
    public boolean exact(int slot) {
        return true;
    }

    @Override
    public boolean moves(int slot) {
        return false;
    }

    @Override
    public boolean lost(int slot) {
        return false;
    }

    @Override
    public void copyBox(int slot, double[] out, int at) {
        ShownBody b = bodies.at(slot);
        out[at] = b.x - b.solid;
        out[at + 1] = b.y;
        out[at + 2] = b.z - b.solid;
        out[at + 3] = b.x + b.solid;
        out[at + 4] = b.y + b.height;
        out[at + 5] = b.z + b.solid;
    }

    @Override
    public void copyPath(int slot, double[] out, int at) {
        copyBox(slot, out, at); // no flow moves it on the client
    }
}
