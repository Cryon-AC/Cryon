package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.BoxList;
import com.rajozost.anticheat.core.movement.Materials;
import com.rajozost.anticheat.geometry.Aabb;

/**
 * What a 1.7.10 client does with every mob between the server's updates: {@code moveEntityWithHeading} without input,
 * so the motion it was sent, gravity and drag, stopped by blocks ({@code Entity.moveEntity} without a step: the arenas
 * have none a mob slides against). 1.8 does this on the server only.
 */
final class MobMotion {

    private static final double STOPPED = 0.005D;
    private static final double GRAVITY = 0.08D;
    private static final double AIR_DRAG = 0.9800000190734863D;
    private static final float SIDE_DRAG = 0.91F;

    double x;
    double y;
    double z;
    private boolean onGround;
    private final BoxList blocks = new BoxList();

    /** One tick: moves {@code box}. */
    void tick(ClientWorld world, Aabb box) {
        x = Math.abs(x) < STOPPED ? 0.0D : x;
        y = Math.abs(y) < STOPPED ? 0.0D : y;
        z = Math.abs(z) < STOPPED ? 0.0D : z;
        float drag = SIDE_DRAG;
        if (onGround) {
            int below = world.state(Bot.floor((box.minX + box.maxX) / 2.0D), Bot.floor(box.minY) - 1,
                    Bot.floor((box.minZ + box.maxZ) / 2.0D));
            drag = Materials.slipperiness(below >>> 4) * SIDE_DRAG;
        }
        move(world, box);
        y = (y - GRAVITY) * AIR_DRAG;
        x *= (double) drag;
        z *= (double) drag;
    }

    /** {@code Entity.moveEntity}: y, then x, then z, each up to the first block. */
    private void move(ClientWorld world, Aabb box) {
        blocks.clear();
        double x0 = box.minX + Math.min(x, 0.0D);
        double y0 = box.minY + Math.min(y, 0.0D);
        double z0 = box.minZ + Math.min(z, 0.0D);
        double x1 = box.maxX + Math.max(x, 0.0D);
        double y1 = box.maxY + Math.max(y, 0.0D);
        double z1 = box.maxZ + Math.max(z, 0.0D);
        for (int bx = Bot.floor(x0); bx <= Bot.floor(x1); bx++) {
            for (int bz = Bot.floor(z0); bz <= Bot.floor(z1); bz++) {
                for (int by = Bot.floor(y0) - 1; by <= Bot.floor(y1); by++) {
                    BlockShapes.collect(world, bx, by, bz, x0, y0, z0, x1, y1, z1, blocks);
                }
            }
        }
        double dy = y;
        for (int i = 0; i < blocks.size(); i++) {
            if (box.maxX > blocks.minX(i) && box.minX < blocks.maxX(i) && box.maxZ > blocks.minZ(i)
                    && box.minZ < blocks.maxZ(i)) {
                dy = clip(dy, box.minY, box.maxY, blocks.minY(i), blocks.maxY(i));
            }
        }
        box.minY += dy;
        box.maxY += dy;
        double dx = x;
        for (int i = 0; i < blocks.size(); i++) {
            if (box.maxY > blocks.minY(i) && box.minY < blocks.maxY(i) && box.maxZ > blocks.minZ(i)
                    && box.minZ < blocks.maxZ(i)) {
                dx = clip(dx, box.minX, box.maxX, blocks.minX(i), blocks.maxX(i));
            }
        }
        box.minX += dx;
        box.maxX += dx;
        double dz = z;
        for (int i = 0; i < blocks.size(); i++) {
            if (box.maxY > blocks.minY(i) && box.minY < blocks.maxY(i) && box.maxX > blocks.minX(i)
                    && box.minX < blocks.maxX(i)) {
                dz = clip(dz, box.minZ, box.maxZ, blocks.minZ(i), blocks.maxZ(i));
            }
        }
        box.minZ += dz;
        box.maxZ += dz;
        onGround = dy != y && y < 0.0D;
        x = dx != x ? 0.0D : x;
        y = dy != y ? 0.0D : y;
        z = dz != z ? 0.0D : z;
    }

    private static double clip(double d, double min, double max, double blockMin, double blockMax) {
        if (d > 0.0D && max <= blockMin) {
            return Math.min(d, blockMin - max);
        }
        if (d < 0.0D && min >= blockMax) {
            return Math.max(d, blockMax - min);
        }
        return d;
    }
}
