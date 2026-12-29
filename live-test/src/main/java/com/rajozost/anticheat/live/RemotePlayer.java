package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;

import java.util.Map;

/**
 * Another player as the client shows it. 1.8.9 ({@code EntityOtherPlayerMP}): the server position in 1/32 blocks, and a
 * shown position that moves a third, a half, then all of the way to the newest target, one step per client tick
 * ({@code docs/reference/client-1.8.9.md} P3-P6). Other releases differ in what a rotation-only packet and a teleport do.
 */
public class RemotePlayer {

    public final int entityId;
    protected final int protocol;
    public String name;
    public int serverX;
    public int serverY;
    public int serverZ;
    /** Hits the server let through ({@code S19} status 2). */
    public int hurts;
    /** Wears armor ({@code S04}). */
    boolean armored;
    /** Was sent a move with the ground flag ({@code S15}, {@code S17}). */
    boolean walked;
    public double x;
    public double y;
    public double z;
    private double targetX;
    private double targetY;
    private double targetZ;
    protected int increments;
    private boolean crouching;
    /** As its metadata says: no body, but the crosshair meets it as any other. */
    public boolean invisible;
    /** Client ticks since it appeared. */
    public int age;
    /** As its metadata says. */
    public float health = 20.0F;
    /** The tab list's when it appeared, or -1. */
    int ping = -1;

    RemotePlayer(int entityId, int protocol, int sx, int sy, int sz) {
        this.protocol = protocol;
        this.entityId = entityId;
        serverX = sx;
        serverY = sy;
        serverZ = sz;
        // S0C: placed at once (P6).
        x = sx / 32.0D;
        y = sy / 32.0D;
        z = sz / 32.0D;
    }

    /**
     * S16. Up to 1.14.4 it is a move of 0. {@code ClientPacketListener.handleMoveEntity} from 1.15 calls
     * {@code lerpTo(getX(), getY(), getZ(), ...)}: it stops where it is shown; from 1.20.2 {@code lerpTargetX()}: the
     * running target, or where it is shown if no steps are left.
     */
    void rotate() {
        if (protocol < Protocols.V1_15) {
            move(0, 0, 0);
        } else if (protocol >= Protocols.V1_20_2 && increments > 0) {
            increments = 3;
        } else {
            target(x, y, z);
        }
    }

    /** S15/S17 (P4): the delta joins the server position, which becomes the target in 3 steps. */
    void move(int dx, int dy, int dz) {
        serverX += dx;
        serverY += dy;
        serverZ += dz;
        target(serverX / 32.0D, serverY / 32.0D, serverZ / 32.0D);
    }

    /**
     * S18 (P5). 1.9-1.14.4 leave out the steps of a near one, 1.16.2+ do not look at the distance, and 1.21.2+ show the
     * position sync ViaVersion makes of it at once from more than 64 blocks away.
     */
    void teleport(int sx, int sy, int sz) {
        serverX = sx;
        serverY = sy;
        serverZ = sz;
        double d0 = sx / 32.0D;
        // 1.7.10's handleEntityTeleport adds 1/64 and does not look at the distance.
        double d1 = sy / 32.0D + (Protocols.legacy(protocol) ? 0.015625D : 0.0D);
        double d2 = sz / 32.0D;
        if (protocol >= Protocols.V1_21_2
                && (x - d0) * (x - d0) + (y - d1) * (y - d1) + (z - d2) * (z - d2) > 4096.0D) {
            x = d0;
            y = d1;
            z = d2;
            increments = 0;
        } else if (!Protocols.legacy(protocol) && protocol < Protocols.V1_16_2 && Math.abs(x - d0) < 0.03125D
                && Math.abs(y - d1) < 0.015625D && Math.abs(z - d2) < 0.03125D) {
            target(x, y, z);
            if (protocol > Protocols.V1_8 && protocol < Protocols.V1_15) {
                increments = 0;
            }
        } else {
            target(d0, d1, d2);
        }
    }

    /**
     * S0C's and S1C's entries (health, flags): from 1.14 ViaVersion puts the crouching pose in the packet that sets the sneak flag, and
     * the pose has a 1.5-high box.
     */
    void metadata(Map<Integer, Object> entries) {
        if (entries.get(6) instanceof Float) {
            health = (Float) entries.get(6);
        }
        if (entries.get(0) instanceof Byte) {
            int flags = (Byte) entries.get(0);
            crouching = protocol >= Protocols.V1_14 && (flags & 0x02) != 0;
            invisible = (flags & 0x20) != 0;
        }
    }

    /**
     * Whether an aura's AntiBot takes it for a real player: two seconds old, an entity id a server hands out, a tab-list
     * entry with a ping, armor, and a move on the ground.
     */
    public boolean looksReal() {
        return age >= 40 && entityId >= 0 && entityId < 1_000_000_000 && name != null && ping > 0 && armored && walked;
    }

    public double height() {
        return crouching ? (double) 1.5F : Aabb.PLAYER_HEIGHT;
    }

    /** The box the client has around it. */
    void box(Aabb out) {
        out.setPlayer(x, y, z);
        out.maxY = y + height();
    }

    /** S12: other players do not move by it on the client. */
    void velocity(double mx, double my, double mz) {
    }

    /**
     * What the client's own attack does: {@code EntityOtherPlayerMP.attackEntityFrom} says it hit, so a sprint hit slows
     * the attacker; every other living entity's says no on a client.
     */
    boolean slowsAttacker() {
        return true;
    }

    private void target(double tx, double ty, double tz) {
        targetX = tx;
        targetY = ty;
        targetZ = tz;
        increments = 3;
    }

    /** {@code EntityOtherPlayerMP.onLivingUpdate} (P3). */
    void tick(ClientWorld world) {
        age++;
        step();
    }

    /** One step towards the last update; false if none was left. */
    protected final boolean step() {
        if (increments == 3 && protocol >= Protocols.V1_20_2) {
            // Mth.lerp(1.0 / 3, x, target): only this step rounds differently.
            double third = 1.0D / 3.0D;
            x = x + third * (targetX - x);
            y = y + third * (targetY - y);
            z = z + third * (targetZ - z);
            increments--;
            return true;
        } else if (increments > 0) {
            x = x + (targetX - x) / increments;
            y = y + (targetY - y) / increments;
            z = z + (targetZ - z) / increments;
            increments--;
            return true;
        }
        return false;
    }
}
