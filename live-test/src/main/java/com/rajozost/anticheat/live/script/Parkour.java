package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Legit: runs a parkour lane along x and back. Platforms one block above the ground with gaps of one to four blocks
 * and one-block steps up and down inside them ({@link #course}). The bot sprints (now and then walks a short gap),
 * jumps somewhere in the last half block before an edge (people jump early or late, never on the same spot), jumps up
 * steps a little before it touches them, stops now and then for a look around, and keeps itself in the lane's middle
 * with small turns. A missed jump lands on the ground one block down; every platform starts and ends on the low
 * level, so it climbs back on at the next one. At the end of the lane it turns round.
 */
public final class Parkour implements Bot.Script {

    private final int lowY;
    private final int laneZ;
    private final int startX;
    private final int endX;
    private Aim aim;
    private int dir = 1;
    private double jumpAt = Double.NaN;
    private int gapAt = Integer.MIN_VALUE;
    private boolean walkGap;
    private int pauseTicks;
    private int lookTicks;
    private float lookYaw;
    private int turnTicks;
    /** Jumps over a gap that landed on the next platform, and those that landed on the ground. */
    public int jumps;
    public int misses;
    private boolean inJump;

    /**
     * @param lowY y of the platforms' low blocks (one above the ground's top block)
     * @param laneZ the lane's block z
     */
    public Parkour(int lowY, int laneZ, int startX, int endX) {
        this.lowY = lowY;
        this.laneZ = laneZ;
        this.startX = startX;
        this.endX = endX;
    }

    /**
     * The commands that build a lane from {@code x0} to {@code x1 - 1}: a start platform of four blocks, platforms of
     * two to five blocks between gaps of one to four (a platform's inner blocks may be one higher), and an end platform
     * up to {@code x1 - 1}.
     */
    public static List<String> course(int x0, int x1, int lowY, int laneZ, long seed) {
        Random r = new Random(seed);
        List<String> out = new ArrayList<>();
        out.add(String.format("fill %d %d %d %d %d %d stone", x0, lowY, laneZ, x0 + 3, lowY, laneZ));
        int x = x0 + 4;
        while (true) {
            int gap = 1 + r.nextInt(3) + (r.nextInt(8) == 0 ? 1 : 0);
            int len = 2 + r.nextInt(4);
            int from = x + gap;
            if (from + len + 4 + 2 > x1) {
                break;
            }
            out.add(String.format("fill %d %d %d %d %d %d stone", from, lowY, laneZ, from + len - 1, lowY, laneZ));
            if (len >= 3 && r.nextInt(3) == 0) {
                int up = from + 1 + r.nextInt(len - 2);
                out.add(String.format("setblock %d %d %d stone", up, lowY + 1, laneZ));
            }
            x = from + len;
        }
        // The end platform reaches x1 - 1, where the bot turns round.
        out.add(String.format("fill %d %d %d %d %d %d stone", x + 2, lowY, laneZ, x1 - 1, lowY, laneZ));
        return out;
    }

    @Override
    public void start(Bot b) {
        aim = new Aim(b.random);
        aim.maxTurn = 16.0F;
    }

    private float laneYaw() {
        return dir > 0 ? -90.0F : 90.0F;
    }

    private boolean solid(Bot b, int x, int y) {
        return b.world.state(x, y, laneZ) != 0;
    }

    @Override
    public void tick(Bot b) {
        b.strafe = 0;
        b.jump = false;
        b.sneakKey = false;
        if (inJump && b.onGround()) {
            inJump = false;
            if (b.p.y >= lowY + 0.99D) {
                jumps++;
            } else {
                misses++;
            }
        }
        if (turnTicks > 0) {
            turnTicks--;
            b.forward = 0;
            b.sprintKey = false;
            aim.toward(b, laneYaw(), 12.0F);
            return;
        }
        if (pauseTicks > 0) {
            pauseTicks--;
            b.forward = 0;
            b.sprintKey = false;
            if (lookTicks > 0) {
                lookTicks--;
                aim.toward(b, lookYaw, 5.0F);
            } else {
                aim.toward(b, laneYaw(), 15.0F);
            }
            return;
        }
        int bx = Bot.floor(b.p.x);
        if (b.onGround() && feetOnCourse(b) && ((dir > 0 && bx >= endX - 1) || (dir < 0 && bx <= startX + 1))) {
            dir = -dir;
            turnTicks = 12 + b.random.nextInt(15);
            gapAt = Integer.MIN_VALUE;
            return;
        }
        int feet = Bot.floor(b.p.y + 1.0E-6D);
        // Look a few blocks ahead along the lane, keep to its middle.
        // Yaw -90 + d walks towards +z for d > 0, yaw 90 + d towards -z.
        float drift = (float) Math.max(-25.0D, Math.min(25.0D, (b.p.z - (laneZ + 0.5D)) * 20.0D))
                * (dir > 0 ? -1.0F : 1.0F);
        aim.toward(b, laneYaw() + drift + (float) (b.random.nextGaussian() * 0.8D),
                14.0F + (float) (b.random.nextGaussian() * 2.0D));
        b.forward = 1;
        b.sprintKey = !walkGap;
        if (!b.onGround()) {
            return;
        }
        if (feet < lowY + 1) {
            // On the ground after a miss: walk on, climb the next platform's low end (back if past the lane).
            if (dir > 0 && bx > endX || dir < 0 && bx < startX) {
                dir = -dir;
            }
            b.jump = b.p.collidedHorizontally || solid(b, bx + dir, lowY) && distToNext(b, bx + dir) < 0.75D;
            gapAt = Integer.MIN_VALUE;
            return;
        }
        // The next block along the lane: a step up, or a gap at the feet's level.
        int ahead = bx + dir;
        if (solid(b, ahead, feet)) {
            if (distToNext(b, ahead) < 0.55D + b.random.nextDouble() * 0.3D || b.p.collidedHorizontally) {
                b.jump = true;
            }
            return;
        }
        if (solid(b, ahead, feet - 1) || solid(b, ahead, feet - 2) && feet - 2 >= lowY) {
            return; // the platform goes on, or steps down: walk
        }
        // A gap starts at `ahead`: choose once where to jump (u = distance past the edge; the box leaves at 0.3).
        if (gapAt != ahead) {
            gapAt = ahead;
            int gap = 0;
            while (gap < 6 && !solid(b, ahead + dir * gap, lowY) && !solid(b, ahead + dir * gap, lowY + 1)) {
                gap++;
            }
            walkGap = gap <= 1 && b.random.nextInt(3) == 0;
            jumpAt = -0.35D + b.random.nextDouble() * 0.6D;
            if (b.random.nextInt(10) == 0) {
                pauseTicks = 8 + b.random.nextInt(20);
                if (b.random.nextBoolean()) {
                    lookTicks = pauseTicks / 2;
                    lookYaw = laneYaw() + (float) (b.random.nextGaussian() * 60.0D);
                }
                return;
            }
        }
        double past = -distToNext(b, ahead);
        if (past >= jumpAt) {
            b.jump = true;
            inJump = true;
            gapAt = Integer.MIN_VALUE;
            walkGap = false;
        }
    }

    private boolean feetOnCourse(Bot b) {
        return b.p.y >= lowY + 0.99D;
    }

    /** Distance from the bot's centre to the near side of block column {@code x} along the lane. */
    private double distToNext(Bot b, int x) {
        return dir > 0 ? x - b.p.x : b.p.x - (x + 1);
    }
}
