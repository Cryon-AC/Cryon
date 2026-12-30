package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

/**
 * Hits the fireballs that fly past it, which it flies as the 1.21.11 client does: by hand, with the look it has, or as
 * a module that hits what is near.
 */
public final class ModernPuncher implements ModernClient.Script {

    /** Who hits; also a player name in the live test. */
    public enum Way {
        /** Turns to them and clicks when one is under the crosshair; at small ones it only swings. */
        PUNCHER,
        /** Hits each large one that is near, wherever it looks. */
        BALLAURA,
        /** Looks right at them, and hits the small ones too. */
        SMALLBALLS
    }

    private static final int S_ADD_ENTITY = 0x01;
    private static final int S_ENTITY_POSITION_SYNC = 0x23;
    private static final int S_MOVE_ENTITY_POS = 0x33;
    private static final int S_MOVE_ENTITY_POS_ROT = 0x34;
    private static final int S_REMOVE_ENTITIES = 0x4B;
    private static final int S_SET_ENTITY_MOTION = 0x63;
    private static final int S_PROJECTILE_POWER = 0x85;
    private static final int FIREBALL = 52;
    private static final int SMALL_FIREBALL = 118;
    /** {@code ENTITY_INTERACTION_RANGE}, and what the module takes for it. */
    private static final double RANGE = 3.0D;
    private static final double FAR = 4.5D;
    /** {@code Projectile.getPickRadius}. */
    private static final double BORDER = 1.0D;
    private static final float TURN = 25.0F;

    /** One fireball as its client flies it ({@code AbstractHurtingProjectile}). */
    private static final class Ball {
        boolean small;
        double[] at;
        double[] base;
        double[] motion;
        double power = 0.1D;
        boolean hit;

        void tick() {
            double length = Math.sqrt(motion[0] * motion[0] + motion[1] * motion[1] + motion[2] * motion[2]);
            for (int i = 0; i < 3; i++) {
                double along = length < 1.0E-5D ? 0.0D : motion[i] / length;
                motion[i] = (motion[i] + along * power) * 0.95F;
                at[i] += motion[i];
            }
        }
    }

    private final Way way;
    private final Random random;
    private final Map<Integer, Ball> balls = new LinkedHashMap<>();
    private final Vec3 look = new Vec3();
    private final Aabb box = new Aabb();
    private final double[] eye = new double[3];
    private float yaw;
    private float pitch;
    private int rest;
    private volatile int hits;

    public ModernPuncher(Way way, long seed) {
        this.way = way;
        random = new Random(seed);
    }

    /** Fireballs it hit. */
    public int hits() {
        return hits;
    }

    @Override
    public void packet(int id, Buf in) {
        if (id == S_ADD_ENTITY) {
            spawned(in);
        } else if (id == S_REMOVE_ENTITIES) {
            for (int n = in.readVarInt(); n > 0; n--) {
                balls.remove(in.readVarInt());
            }
        } else if (id == S_ENTITY_POSITION_SYNC || id == S_MOVE_ENTITY_POS || id == S_MOVE_ENTITY_POS_ROT
                || id == S_SET_ENTITY_MOTION || id == S_PROJECTILE_POWER) {
            Ball ball = balls.get(in.readVarInt());
            if (ball != null) {
                told(ball, id, in);
            }
        }
    }

    private void spawned(Buf in) {
        int id = in.readVarInt();
        in.readUuid();
        int type = in.readVarInt();
        if (type == FIREBALL || type == SMALL_FIREBALL) {
            Ball ball = new Ball();
            ball.small = type == SMALL_FIREBALL;
            ball.at = new double[] {in.readDouble(), in.readDouble(), in.readDouble()};
            ball.base = ball.at.clone();
            ball.motion = in.readMotion();
            balls.put(id, ball);
        }
    }

    private static void told(Ball ball, int id, Buf in) {
        if (id == S_SET_ENTITY_MOTION) {
            ball.motion = in.readMotion();
        } else if (id == S_PROJECTILE_POWER) {
            ball.power = in.readDouble();
        } else {
            for (int i = 0; i < 3; i++) {
                ball.base[i] = id == S_ENTITY_POSITION_SYNC ? in.readDouble() : ball.base[i] + in.readShort() / 4096.0D;
                ball.at[i] = ball.base[i];
            }
        }
    }

    @Override
    public void tick(int tick, Connection out) throws IOException {
        for (Iterator<Map.Entry<Integer, Ball>> it = balls.entrySet().iterator(); it.hasNext();) {
            Map.Entry<Integer, Ball> e = it.next();
            Ball ball = e.getValue();
            if (!ball.hit && near(ball) < 20.0D) {
                meet(e.getKey(), ball, out);
                break;
            }
        }
        rest--;
        balls.values().forEach(Ball::tick);
    }

    /** From the eye to its middle. */
    private double near(Ball ball) {
        double x = ball.at[0] - eye[0];
        double y = ball.at[1] + half(ball) - eye[1];
        double z = ball.at[2] - eye[2];
        return Math.sqrt(x * x + y * y + z * z);
    }

    private static double half(Ball ball) {
        return ball.small ? 0.15625D : 0.5D;
    }

    private void meet(int id, Ball ball, Connection out) throws IOException {
        if (way == Way.BALLAURA) {
            if (!ball.small && near(ball) < FAR) {
                hit(id, ball, out);
            }
            return;
        }
        turn(ball, way == Way.PUNCHER);
        if (rest > 0 || !underCrosshair(ball)) {
            return;
        }
        if (way == Way.SMALLBALLS || !ball.small && random.nextInt(4) > 0) {
            hit(id, ball, out);
        } else {
            ModernBuilder.swing(out);
        }
        rest = 2 + random.nextInt(4);
    }

    private void hit(int id, Ball ball, Connection out) throws IOException {
        out.send(ModernClient.C_INTERACT, new Buf().writeVarInt(id).writeVarInt(1).writeBoolean(false));
        ModernBuilder.swing(out);
        ball.hit = true; // flies on as its own client's copy says, which nobody follows
        hits++;
    }

    private void turn(Ball ball, boolean hand) {
        double x = ball.at[0] - eye[0];
        double y = ball.at[1] + half(ball) - eye[1];
        double z = ball.at[2] - eye[2];
        float by = (float) (Math.toDegrees(Math.atan2(z, x)) - 90.0D - yaw) % 360.0F;
        by = by > 180.0F ? by - 360.0F : by < -180.0F ? by + 360.0F : by;
        float up = (float) -Math.toDegrees(Math.atan2(y, Math.hypot(x, z))) - pitch;
        if (hand) {
            by = limit(by, TURN) + (float) random.nextGaussian() * 2.0F;
            up = limit(up, TURN) + (float) random.nextGaussian() * 2.0F;
        }
        yaw += by;
        pitch = limit(pitch + up, 90.0F);
    }

    private static float limit(float v, float most) {
        return Math.max(-most, Math.min(most, v));
    }

    private boolean underCrosshair(Ball ball) {
        LookVector.variant(Protocols.lookFormula(Connection.BOTS), 0, yaw, pitch, look);
        double side = half(ball) + BORDER;
        box.set(ball.at[0] - side, ball.at[1] - BORDER, ball.at[2] - side, ball.at[0] + side,
                ball.at[1] + 2.0D * half(ball) + BORDER, ball.at[2] + side);
        return Intersections.rayEntryDistance(eye[0], eye[1], eye[2], look.x, look.y, look.z, box) < RANGE;
    }

    @Override
    public float yaw(int tick, float now) {
        return yaw;
    }

    @Override
    public float pitch(int tick, float now) {
        return pitch;
    }

    @Override
    public void turned(float toYaw, float toPitch) {
        yaw = toYaw;
        pitch = toPitch;
    }

    @Override
    public void placed(double x, double y, double z) {
        eye[0] = x;
        eye[1] = y + 1.62F;
        eye[2] = z;
    }
}
