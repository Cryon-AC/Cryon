package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;

/**
 * Legit: places dirt around itself. It looks at the top of a nearby column (the ground or a block it placed, at most
 * two high) like a hand, and right-clicks once the 1.8.9 pick lands on that face; the client places the block itself
 * as the real client does. After a few blocks it walks on to a new spot.
 */
public class Builder implements Bot.Script {

    private static final int DIRT = 3;
    private final double homeX;
    private final double homeZ;
    private Aim aim;
    private int tx = Integer.MIN_VALUE;
    private int ty;
    private int tz;
    private double jx;
    private double jz;
    private int targetTicks;
    private int cooldown;
    private int placed;
    private int walkTicks;
    private double walkX;
    private double walkZ;
    public int placements;

    public Builder(double homeX, double homeZ) {
        this.homeX = homeX;
        this.homeZ = homeZ;
    }

    @Override
    public void start(Bot b) {
        aim = new Aim(b.random);
        aim.maxTurn = 10.0F;
    }

    @Override
    public void tick(Bot b) {
        int slot = b.hotbarSlotOf(DIRT);
        if (slot >= 0 && slot != b.heldSlot) {
            b.selectSlot(slot);
        }
        b.sprintKey = false;
        b.jump = b.p.collidedHorizontally;
        if (walkTicks > 0) {
            walkTicks--;
            double dx = walkX - b.p.x;
            double dz = walkZ - b.p.z;
            float want = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0D);
            aim.toward(b, want, 20.0F);
            b.forward = dx * dx + dz * dz > 1.0D ? 1 : 0;
            return;
        }
        b.forward = 0;
        b.strafe = 0;
        if (cooldown > 0) {
            cooldown--;
        }
        if (tx == Integer.MIN_VALUE || --targetTicks <= 0) {
            if (placed >= 8) {
                placed = 0;
                double a = b.random.nextDouble() * Math.PI * 2.0D;
                walkX = homeX + Math.cos(a) * 6.0D;
                walkZ = homeZ + Math.sin(a) * 6.0D;
                walkTicks = 40 + b.random.nextInt(30);
                tx = Integer.MIN_VALUE;
                return;
            }
            choose(b);
            if (tx == Integer.MIN_VALUE) {
                return;
            }
        }
        aim.toward(b, tx + jx, ty + 1.0D, tz + jz);
        if (cooldown == 0 && b.hitBlock[0] == tx && b.hitBlock[1] == ty && b.hitBlock[2] == tz && b.hitBlock[3] == 1
                && aim.error < 1.5F && b.countItem(DIRT) > 0) {
            // Clicks once the aim has settled on its point, not the moment the ray first touches the face (that
            // would always be the nearest edge cell: ScaffoldE).
            b.usePresses = 1;
            placed++;
            placements++;
            tx = Integer.MIN_VALUE;
            cooldown = 4 + b.random.nextInt(12);
        }
    }

    private void choose(Bot b) {
        tx = Integer.MIN_VALUE;
        for (int attempt = 0; attempt < 20; attempt++) {
            int x = Bot.floor(b.p.x) + b.random.nextInt(7) - 3;
            int z = Bot.floor(b.p.z) + b.random.nextInt(7) - 3;
            double cx = x + 0.5D - b.p.x;
            double cz = z + 0.5D - b.p.z;
            double d = Math.sqrt(cx * cx + cz * cz);
            if (d < 1.6D || d > 3.2D) {
                continue;
            }
            int top = -1;
            for (int y = 8; y >= 0; y--) {
                if (b.world.state(x, y, z) != 0) {
                    top = y;
                    break;
                }
            }
            if (top < 3 || top > 5) {
                continue;
            }
            tx = x;
            ty = top;
            tz = z;
            jx = 0.25D + b.random.nextDouble() * 0.5D;
            jz = 0.25D + b.random.nextDouble() * 0.5D;
            targetTicks = 40;
            return;
        }
    }
}
