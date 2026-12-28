package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;

/**
 * Legit: walks to a chest, looks at it and right-clicks once the 1.8.9 pick lands on it, takes a few stacks out with
 * shift-clicks at a hand's pace (150-450 ms apart), closes it, walks away and comes back.
 */
public class ChestUser implements Bot.Script {

    private final int cx;
    private final int cy;
    private final int cz;
    private Aim aim;
    private int phase;
    private int wait;
    /** When the player has seen what the window that just opened holds. */
    private long seen;
    private int clicks;
    private double awayX;
    private double awayZ;
    public int opened;
    public int taken;

    public ChestUser(int cx, int cy, int cz) {
        this.cx = cx;
        this.cy = cy;
        this.cz = cz;
    }

    @Override
    public void start(Bot b) {
        aim = new Aim(b.random);
        aim.maxTurn = 10.0F;
    }

    @Override
    public void tick(Bot b) {
        b.sprintKey = false;
        b.jump = b.p.collidedHorizontally;
        double dx = cx + 0.5D - b.p.x;
        double dz = cz + 0.5D - b.p.z;
        double dist = Math.sqrt(dx * dx + dz * dz);
        switch (phase) {
            case 0: // walk to the chest
                aim.toward(b, cx + 0.5D, cy + 0.5D, cz + 0.5D);
                b.forward = dist > 2.3D ? 1 : 0;
                if (dist <= 2.3D) {
                    phase = 1;
                    wait = 60;
                }
                break;
            case 1: // look at it and open it
                b.forward = 0;
                aim.toward(b, cx + 0.5D, cy + 0.55D, cz + 0.5D);
                if (b.hitBlock[0] == cx && b.hitBlock[1] == cy && b.hitBlock[2] == cz && Math.abs(b.turnYaw) < 3.0F) {
                    b.usePresses = 1;
                    phase = 2;
                    wait = 20;
                } else if (--wait <= 0) {
                    phase = 0;
                }
                break;
            case 2: // wait for the window
                if (b.screenOpen && b.windowSlots != null) {
                    opened++;
                    phase = 3;
                    wait = 6 + b.random.nextInt(8);
                    // Ticks that a slow computer catches up are no time to see what is in the chest.
                    seen = System.nanoTime() + wait * 50_000_000L;
                    clicks = 2 + b.random.nextInt(4);
                } else if (--wait <= 0) {
                    phase = 0;
                }
                break;
            case 3: // take stacks
                if (!b.screenOpen) {
                    phase = 4;
                    break;
                }
                if (--wait > 0 || System.nanoTime() - seen < 0L) {
                    break;
                }
                int slot = -1;
                for (int i = 0; i < b.windowSize; i++) {
                    if (b.windowSlots[i] != null) {
                        slot = i;
                        break;
                    }
                }
                if (slot < 0 || clicks-- <= 0) {
                    wait = 5 + b.random.nextInt(10);
                    phase = 5;
                    break;
                }
                b.shiftClick(slot);
                taken++;
                wait = 3 + b.random.nextInt(7);
                break;
            case 5: // close after a moment
                if (--wait <= 0) {
                    b.closeScreen();
                    phase = 4;
                    double a = b.random.nextDouble() * Math.PI * 2.0D;
                    awayX = cx + 0.5D + Math.cos(a) * 6.0D;
                    awayZ = cz + 0.5D + Math.sin(a) * 6.0D;
                    wait = 50 + b.random.nextInt(40);
                }
                break;
            default: // walk away, then back
                double ax = awayX - b.p.x;
                double az = awayZ - b.p.z;
                float want = (float) (Math.toDegrees(Math.atan2(az, ax)) - 90.0D);
                aim.toward(b, want, 10.0F);
                b.forward = ax * ax + az * az > 1.0D ? 1 : 0;
                if (--wait <= 0) {
                    phase = 0;
                }
                break;
        }
    }
}
