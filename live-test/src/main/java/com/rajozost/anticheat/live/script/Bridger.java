package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;

/**
 * Legit: sneak bridging along +x from a platform. The player faces back (-x), walks backwards and holds sneak near the
 * edge, so the 1.8.9 edge rule keeps it on the last block; it looks steeply down at that block's east face and
 * right-clicks once the pick lands on it (the client places the new block under its overhanging half). In the middle
 * of a block it lets go of sneak (faster), and now and then it stops for a look around or settles its pitch again
 * when the ray keeps landing on the top face. At the end of the lane it stands still. Holds dirt ({@code give}).
 */
public final class Bridger implements Bot.Script {

    private static final int DIRT = 3;
    /** Facing -x. */
    private static final float BACK = 90.0F;
    private final int blockY;
    private final int laneZ;
    private final int endX;
    private Aim aim;
    private float pitch;
    private int cooldown;
    private int pauseTicks;
    private int lookTicks;
    private float lookYaw;
    private int stuck;
    /** Blocks placed. */
    public int placed;
    /** Fell off the bridge (it then stands still). */
    public boolean fell;

    /**
     * @param blockY y of the bridge's blocks (the bot stands on {@code blockY + 1})
     * @param laneZ the lane's block z (the bot walks at {@code laneZ + 0.5})
     * @param endX last x of the lane
     */
    public Bridger(int blockY, int laneZ, int endX) {
        this.blockY = blockY;
        this.laneZ = laneZ;
        this.endX = endX;
    }

    @Override
    public void start(Bot b) {
        aim = new Aim(b.random);
        aim.maxTurn = 14.0F;
        newPitch(b);
    }

    private void newPitch(Bot b) {
        lookAtFace(b, 0.29D);
    }

    /**
     * Looks at the middle of the east face with the eye {@code past} the edge (at most 0.3, the edge rule). Too flat
     * meets the block's top, too steep passes under it: 79-83 degrees with 1.8's sneaking eye (1.54), 77-82 with 1.14's
     * (1.27).
     */
    private void lookAtFace(Bot b, double past) {
        double down = b.sneakEye + 0.3D + b.random.nextDouble() * 0.4D;
        pitch = (float) Math.toDegrees(Math.atan2(down, past));
    }

    @Override
    public void tick(Bot b) {
        int slot = b.hotbarSlotOf(DIRT);
        if (slot >= 0 && slot != b.heldSlot) {
            b.selectSlot(slot);
        }
        b.sprintKey = false;
        b.jump = false;
        b.strafe = 0;
        if (cooldown > 0) {
            cooldown--;
        }
        if (b.p.y < blockY + 0.5D) {
            fell = true;
        }
        int edge = edgeX(b);
        if (fell || pauseTicks > 0 || edge >= endX) {
            pauseTicks--;
            b.forward = 0;
            b.sneakKey = true;
            if (lookTicks > 0) {
                lookTicks--;
                aim.toward(b, lookYaw, 20.0F);
                if (lookTicks == 0) {
                    newPitch(b); // a hand does not come back to the same look
                }
            } else {
                aim.toward(b, BACK, pitch);
            }
            return;
        }
        double toEdge = edge + 1.0D - b.p.x; // the edge is the east side of the last block
        // Sneak from about half a block before the edge (a step is 0.1 a tick unsneaked); now and then early.
        b.sneakKey = toEdge < 0.45D + b.random.nextDouble() * 0.1D || b.random.nextInt(40) == 0;
        // Sideways drift is corrected like a hand would: a little yaw towards the lane's middle.
        float drift = (float) ((b.p.z - (laneZ + 0.5D)) * -12.0D);
        aim.toward(b, BACK + drift + (float) (b.random.nextGaussian() * 0.5D), pitch);
        // After a look around the hand turns back before the feet move, or the player walks off the side.
        b.forward = Math.abs(Bot.wrap(BACK - b.yaw)) < 20.0F ? -1 : 0;
        boolean onFace = b.hitBlock[0] == edge && b.hitBlock[1] == blockY && b.hitBlock[2] == laneZ
                && b.hitBlock[3] == 5;
        if (toEdge < -0.22D && !onFace && ++stuck > 8) {
            lookAtFace(b, -toEdge); // the ray misses the face: aim again from where the player stands
            stuck = 0;
        }
        if (onFace && cooldown == 0 && b.countItem(DIRT) > 0 && b.onGround()) {
            b.usePresses = 1;
            placed++;
            stuck = 0;
            cooldown = 3 + b.random.nextInt(4);
            if (b.random.nextInt(5) == 0) {
                newPitch(b);
            }
            if (b.random.nextInt(14) == 0) {
                pauseTicks = 10 + b.random.nextInt(30);
                if (b.random.nextBoolean()) {
                    lookTicks = 5 + b.random.nextInt(10);
                    lookYaw = BACK + (float) (b.random.nextGaussian() * 50.0D);
                }
            }
        }
    }

    /** The x of the last block of the bridge in the lane (the one the bot overhangs or stands on). */
    private int edgeX(Bot b) {
        int x = Bot.floor(b.p.x);
        if (b.world.state(x, blockY, laneZ) == 0) {
            x--; // overhanging: the block under the box is the one behind the centre
        }
        while (b.world.state(x + 1, blockY, laneZ) != 0 && x <= endX) {
            x++;
        }
        return x;
    }
}
