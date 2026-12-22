package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * Another player as the client shows it ({@code EntityOtherPlayerMP}): the server position in 1/32 blocks, and a
 * shown position that moves a third, a half, then all of the way to the newest target, one step per client tick
 * ({@code docs/reference/client-1.8.9.md} P3-P6). Teleports and rotation-only packets follow the client's release
 * ({@code docs/CLIENT-1.9.md}, "Other entities").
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
    private final int protocol;

    RemotePlayer(int entityId, int sx, int sy, int sz, int protocol) {
        this.entityId = entityId;
        this.protocol = protocol;
        serverX = sx;
        serverY = sy;
        serverZ = sz;
        // S0C: placed at once (P6).
        x = sx / 32.0D;
        y = sy / 32.0D;
        z = sz / 32.0D;
    }

    /** S15/S17 (P4): the delta joins the server position, which becomes the target in 3 steps. */
    void move(int dx, int dy, int dz) {
        serverX += dx;
        serverY += dy;
        serverZ += dz;
        target(serverX / 32.0D, serverY / 32.0D, serverZ / 32.0D);
    }

    /** S16: no position, but it restarts the steps towards the server position, the shown one or the running target. */
    void rotation() {
        int rule = Protocols.rotationOnly(protocol);
        if (rule == Protocols.ROTATION_TO_SERVER) {
            move(0, 0, 0);
        } else if (rule == Protocols.ROTATION_STOPS || increments == 0) {
            target(x, y, z);
        } else {
            target(targetX, targetY, targetZ);
        }
    }

    /** S18 (P5). */
    void teleport(int sx, int sy, int sz) {
        serverX = sx;
        serverY = sy;
        serverZ = sz;
        double d0 = sx / 32.0D;
        double d1 = sy / 32.0D;
        double d2 = sz / 32.0D;
        if (Protocols.nearTeleportStays(protocol)
                && Math.abs(x - d0) < 0.03125D && Math.abs(y - d1) < 0.015625D && Math.abs(z - d2) < 0.03125D) {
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
