package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;

/**
 * A mining bot at a player's speed: it turns straight to the middle of the nearest stone its client knows, wherever
 * that is, and holds the button until the block is gone.
 */
public final class MiningBot implements Bot.Script {

    private static final double REACH = 4.4D;
    private static final int AROUND = 4;

    private final Pickaxe pickaxe = new Pickaxe();
    private final int[] target = new int[3];
    private boolean aiming;

    @Override
    public void tick(Bot b) {
        if (!aiming || b.world.state(target[0], target[1], target[2]) == 0) {
            aiming = nearest(b);
        }
        if (aiming) {
            float[] look = b.rotationTo(target[0] + 0.5D, target[1] + 0.5D, target[2] + 0.5D);
            b.yaw += Bot.wrap(look[0] - b.yaw);
            b.pitch = look[1];
        }
        pickaxe.tick(b, aiming);
    }

    private boolean nearest(Bot b) {
        double ey = b.p.y + 1.62D;
        double least = REACH;
        boolean found = false;
        for (int x = Bot.floor(b.p.x) - AROUND; x <= Bot.floor(b.p.x) + AROUND; x++) {
            for (int y = Bot.floor(b.p.y); y <= Bot.floor(ey) + AROUND; y++) {
                for (int z = Bot.floor(b.p.z) - AROUND; z <= Bot.floor(b.p.z) + AROUND; z++) {
                    if (b.world.state(x, y, z) >> 4 != Pickaxe.STONE) {
                        continue;
                    }
                    double dx = x + 0.5D - b.p.x;
                    double dy = y + 0.5D - ey;
                    double dz = z + 0.5D - b.p.z;
                    double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    if (distance < least) {
                        least = distance;
                        target[0] = x;
                        target[1] = y;
                        target[2] = z;
                        found = true;
                    }
                }
            }
        }
        return found;
    }

    public int broken() {
        return pickaxe.broken;
    }
}
