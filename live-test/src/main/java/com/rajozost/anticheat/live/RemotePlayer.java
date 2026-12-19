package com.rajozost.anticheat.live;

/**
 * Another player as a 1.8.9 client shows it ({@code EntityOtherPlayerMP}): the server position in 1/32 blocks, and a
 * shown position that moves a third, a half, then all of the way to the newest target, one step per client tick
 * ({@code docs/reference/client-1.8.9.md} P3-P6).
 */
public final class RemotePlayer {

    public final int entityId;
    public String name;
    public int serverX;
    public int serverY;
    public int serverZ;
    public double x;
    public double y;
    public double z;
    private double targetX;
    private double targetY;
    private double targetZ;
    private int increments;

    RemotePlayer(int entityId, int sx, int sy, int sz) {
        this.entityId = entityId;
        serverX = sx;
        serverY = sy;
        serverZ = sz;
        // S0C: placed at once (P6).
        x = sx / 32.0D;
        y = sy / 32.0D;
        z = sz / 32.0D;
    }

    /** S15/S16/S17 (P4): the delta joins the server position, which becomes the target in 3 steps. */
    void move(int dx, int dy, int dz) {
        serverX += dx;
        serverY += dy;
        serverZ += dz;
        target(serverX / 32.0D, serverY / 32.0D, serverZ / 32.0D);
    }

    /** S18 (P5). */
    void teleport(int sx, int sy, int sz) {
        serverX = sx;
        serverY = sy;
        serverZ = sz;
        double d0 = sx / 32.0D;
        double d1 = sy / 32.0D;
        double d2 = sz / 32.0D;
        if (Math.abs(x - d0) < 0.03125D && Math.abs(y - d1) < 0.015625D && Math.abs(z - d2) < 0.03125D) {
            target(x, y, z);
        } else {
            target(d0, d1, d2);
        }
    }

    private void target(double tx, double ty, double tz) {
        targetX = tx;
        targetY = ty;
        targetZ = tz;
        increments = 3;
    }

    /** {@code EntityOtherPlayerMP.onLivingUpdate} (P3). */
    void tick() {
        if (increments > 0) {
            x = x + (targetX - x) / increments;
            y = y + (targetY - y) / increments;
            z = z + (targetZ - z) / increments;
            increments--;
        }
    }
}
