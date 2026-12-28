package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;

/**
 * Digs a wall two blocks high along x with its hand: walks beside it, looks at the next block, holds the attack key until
 * the block is gone, and now and then lets go half way or keeps holding while it looks at the next one.
 */
public final class Miner implements Bot.Script {

    private static final int NONE = Integer.MIN_VALUE;

    private final int x0;
    private final int x1;
    private final int y;
    private final int z;
    private Aim aim;
    private int blockX = NONE;
    private int blockY;
    private double aimX;
    private double aimY;
    private int rest;
    private int giveUp;

    /** The wall's blocks: {@code x0..x1}, {@code y} and {@code y + 1}, at {@code z}; the bot stands south of it. */
    public Miner(int x0, int x1, int y, int z) {
        this.x0 = x0;
        this.x1 = x1;
        this.y = y;
        this.z = z;
    }

    @Override
    public void start(Bot b) {
        aim = new Aim(b.random);
        aim.maxTurn = 14.0F;
    }

    private void next(Bot b) {
        double best = Double.POSITIVE_INFINITY;
        blockX = NONE;
        for (int x = x0; x <= x1; x++) {
            for (int dy = 0; dy < 2; dy++) {
                double d = Math.abs(x + 0.5D - b.p.x) + b.random.nextDouble() * 0.8D;
                if (b.world.state(x, y + dy, z) != 0 && d < best) {
                    best = d;
                    blockX = x;
                    blockY = y + dy;
                }
            }
        }
        aimX = blockX + 0.3D + b.random.nextDouble() * 0.4D;
        aimY = blockY + 0.3D + b.random.nextDouble() * 0.4D;
        giveUp = b.random.nextInt(8) == 0 ? 4 + b.random.nextInt(8) : NONE;
    }

    @Override
    public void tick(Bot b) {
        if (blockX == NONE || b.world.state(blockX, blockY, z) == 0) {
            next(b);
            if (b.random.nextInt(3) == 0) {
                rest = 2 + b.random.nextInt(10);
            }
        }
        b.forward = 0;
        b.strafe = 0;
        if (blockX == NONE) {
            b.attackKey = false;
            return;
        }
        aim.toward(b, aimX, aimY, z + 1.0D);
        double off = blockX + 0.5D - b.p.x;
        if (Math.abs(off) > 1.2D) {
            // It looks north at the wall: right is east.
            b.strafe = off > 0.0D ? -1 : 1;
        }
        if (--rest > 0) {
            b.attackKey = false;
            return;
        }
        boolean onIt = b.hitBlock[0] == blockX && b.hitBlock[1] == blockY && b.hitBlock[2] == z;
        boolean onWall = b.hitBlock[0] != NONE && b.hitBlock[2] == z && b.hitBlock[1] >= y;
        if (onIt && !b.attackKey) {
            b.attackKey = true;
            b.attackClicks = 1;
        } else if (!onWall) {
            b.attackKey = false;
        }
        if (b.attackKey && giveUp != NONE && --giveUp <= 0) {
            giveUp = NONE;
            b.attackKey = false;
            rest = 3 + b.random.nextInt(10);
        }
    }
}
