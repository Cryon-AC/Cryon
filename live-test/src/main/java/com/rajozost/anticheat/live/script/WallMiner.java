package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;

/**
 * A player who mines the stone wall in front of them (towards positive z) by hand: the button stays down, and the mouse
 * goes to somewhere on the next block they see.
 */
public final class WallMiner implements Bot.Script {

    /** Blocks to each side and up that the player bothers with. */
    private static final int SIDE = 2;
    private static final int HEIGHT = 3;
    private static final int DEPTH = 4;

    private final Pickaxe pickaxe = new Pickaxe();
    private Aim aim;
    private boolean aiming;
    private int x;
    private int y;
    private int z;
    private double onX;
    private double onY;

    @Override
    public void start(Bot b) {
        aim = new Aim(b.random);
    }

    @Override
    public void tick(Bot b) {
        if (!aiming || b.world.state(x, y, z) == 0) {
            aiming = next(b);
        }
        if (aiming) {
            aim.toward(b, x + onX, y + onY, z);
        }
        pickaxe.tick(b, aiming);
    }

    /** Any of the wall's front blocks: a person has no rule for which. */
    private boolean next(Bot b) {
        int columns = 2 * SIDE + 1;
        int first = b.random.nextInt(columns * HEIGHT);
        for (int i = 0; i < columns * HEIGHT; i++) {
            int cell = (first + i) % (columns * HEIGHT);
            int cx = Bot.floor(b.p.x) - SIDE + cell % columns;
            int cy = Bot.floor(b.p.y) + cell / columns;
            for (int cz = Bot.floor(b.p.z) + 1; cz <= Bot.floor(b.p.z) + DEPTH; cz++) {
                if (b.world.state(cx, cy, cz) >> 4 == Pickaxe.STONE) {
                    x = cx;
                    y = cy;
                    z = cz;
                    onX = 0.2D + 0.6D * b.random.nextDouble();
                    onY = 0.2D + 0.6D * b.random.nextDouble();
                    return true;
                }
            }
        }
        return false;
    }

    public int broken() {
        return pickaxe.broken;
    }
}
