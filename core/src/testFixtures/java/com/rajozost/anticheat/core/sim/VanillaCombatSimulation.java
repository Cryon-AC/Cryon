package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Discrete-event simulation of one 1.8.9 client (the attacker) fighting one other player on a server, used as a
 * ground-truth generator. The client side follows the decompiled 1.8.9 behaviour the core models
 * (docs/reference/client-1.8.9.md): packets are processed in frame batches before ticks, mouse-over runs at tick
 * start with the head yaw from the previous tick and the live pitch, other players interpolate over 3 ticks,
 * positions are sent only after moving more than 0.03 blocks or every 20 ticks.
 *
 * <p>The network delivers packets in order with configurable latency and jitter. The server writes one own
 * transaction per tick and moves the target every 2 ticks. The resulting server-side wire log is replayed into
 * {@link ConnectionEvents} in arrival/write order.
 *
 * <p>{@code reach} sets the cheat: the simulated client attacks whenever its mouse-over ray hits within that
 * distance. {@code reach <= 3.0} is a vanilla client.
 */
public final class VanillaCombatSimulation {

    public static final class Config {
        public long seed = 1;
        public int ticks = 2000;
        public double reach = 3.0;
        public double baseLatencyMs = 40;
        public double jitterMs = 15;
        /** Probability per tick of attempting a click when aiming. */
        public double clickChance = 0.6;
        /** Aim noise in degrees. */
        public double aimNoiseDeg = 2.0;
        /** Target speed in blocks per tick. */
        public double targetSpeed = 0.22;
        /** Only attack when the hit distance is above this (to focus adversarial runs on cheating hits). */
        public double minHitDistance = 0.0;
        /** Send a transaction right after each burst of entity updates, as the platform adapter does. */
        public boolean postTransaction = true;
        /** The target is a mob of this {@code MobSizes} type (spawned with {@code S0F}, hit on its box); -1: a player. */
        public int mobType = -1;
        /** Probability per tick of a right click (block-hit) when the mouse-over ray hits within {@link #interactReach}. */
        public double rightClickChance = 0.0;
        /** Reach of right clicks: 3.0 for a vanilla client, larger for an aura AutoBlock range. */
        public double interactReach = 3.0;
        /** Client tick at which a cheat is switched on mid-session (ShiftA), -1: never. */
        public long switchTick = -1;
        /** Reach, aim noise and click chance from {@link #switchTick} on. */
        public double switchReach = 3.0;
        public double switchAimNoiseDeg = 2.0;
        public double switchClickChance = 0.6;
        /** Misplace: the client shows the target this much closer, horizontally (pick, hits and hit points). */
        public double misplace = 0.0;
        /** Hitbox cheat: the mouse-over ray hits the target box grown by this much on every side (0: vanilla). */
        public double hitboxExpand = 0.0;
        /** Reach cheat: chance that a hit farther than 3.0 is taken (drawn only below 1, so 1 keeps the draws). */
        public double farHitChance = 1.0;
    }

    /** One attack the simulated client made, with the distance its own mouse-over measured. */
    public static final class TrueAttack {
        public final long clientTick;
        public final double distance;

        TrueAttack(long clientTick, double distance) {
            this.clientTick = clientTick;
            this.distance = distance;
        }
    }

    private interface WireEvent {
        void apply(ConnectionEvents sink, long nanos);
    }

    private static final class Timed {
        final long nanos;
        final long order;
        final WireEvent event;

        Timed(long nanos, long order, WireEvent event) {
            this.nanos = nanos;
            this.order = order;
            this.event = event;
        }
    }

    private static final int TARGET_ID = 42;
    private static final long TICK = 50_000_000L;

    private final Config cfg;
    private final Random random;
    private final List<Timed> wire = new ArrayList<>();
    private final List<TrueAttack> attacks = new ArrayList<>();
    private long order;

    // Network: in-order delivery.
    private long lastToClient;
    private long lastToServer;

    // Server-side target state.
    private double targetX = 2.0, targetY = 64.0, targetZ = 2.0;
    private double targetVx, targetVz;
    private int sentFx, sentFy, sentFz;

    // Packets in flight to the client: delivery time and an action on the client.
    private final ArrayDeque<long[]> toClientTimes = new ArrayDeque<>();
    private final ArrayDeque<Runnable> toClientActions = new ArrayDeque<>();

    // Client state.
    private double cPosX = 0.0, cPosY = 64.0, cPosZ = 0.0;
    private double lastSentX = Double.NaN, lastSentY, lastSentZ;
    private int positionTicks;
    private float cYaw, cPitch, headYaw, lastSentYaw, lastSentPitch;
    private boolean sneaking, sentSneaking;
    // Client's view of the target.
    private double eX, eY, eZ, eTx, eTy, eTz;
    private int eInc;
    private int eServerX, eServerY, eServerZ;
    private boolean eSpawned;
    private long clientTick;

    public VanillaCombatSimulation(Config cfg) {
        this.cfg = cfg;
        this.random = new Random(cfg.seed);
    }

    public List<TrueAttack> attacks() {
        return attacks;
    }

    /** Runs the simulation and replays the server-side wire log into {@code sink}. */
    public void run(ConnectionEvents sink) {
        long serverTime = 0;
        long clientTime = 1_000_000L + (long) (random.nextDouble() * TICK); // client tick phase offset
        long nextClientTick = clientTime;

        // Spawn the target.
        sentFx = floor32(targetX);
        sentFy = floor32(targetY);
        sentFz = floor32(targetZ);
        final int sx = sentFx, sy = sentFy, sz = sentFz;
        toClient(serverTime, (s, n) -> {
            if (cfg.mobType >= 0) {
                s.serverSpawnMob(n, TARGET_ID, cfg.mobType, sx, sy, sz);
            } else {
                s.serverSpawnPlayer(n, TARGET_ID, sx, sy, sz);
            }
        }, () -> {
            eServerX = sx;
            eServerY = sy;
            eServerZ = sz;
            eX = eTx = sx / 32.0;
            eY = eTy = sy / 32.0;
            eZ = eTz = sz / 32.0;
            eInc = 0;
            eSpawned = true;
        });

        short txId = 0;
        int serverTick = 0;
        long end = (long) cfg.ticks * TICK;
        long frameTime = 0;
        while (serverTime < end || frameTime < end) {
            // Advance whichever side is earlier: server tick or client frame.
            long nextFrame = frameTime + 4_000_000L + (long) (random.nextDouble() * 20_000_000L);
            if (serverTime <= nextFrame) {
                serverTick(serverTick++, serverTime, txId);
                serverTime += TICK;
            } else {
                frameTime = nextFrame;
                currentFrameTime = frameTime;
                // Process all packets delivered by now (frame batch), then run due ticks.
                while (!toClientTimes.isEmpty() && toClientTimes.peekFirst()[0] <= frameTime) {
                    toClientTimes.pollFirst();
                    toClientActions.pollFirst().run();
                }
                // Mouse movement during the frame changes live yaw/pitch.
                aim();
                while (nextClientTick <= frameTime) {
                    clientTick(frameTime);
                    nextClientTick += TICK;
                }
            }
        }

        wire.sort((a, b) -> a.nanos != b.nanos ? Long.compare(a.nanos, b.nanos) : Long.compare(a.order, b.order));
        for (Timed t : wire) {
            t.event.apply(sink, t.nanos);
        }
    }

    private short nextTxId = -1;

    private void sendTransaction(long now) {
        final short id = nextTxId;
        nextTxId = nextTxId == Short.MIN_VALUE ? -1 : (short) (nextTxId - 1);
        toClient(now, (s, n) -> s.serverTransaction(n, 0, id, false), () -> toServerAt(currentFrameTime,
                (s, n) -> s.clientTransaction(n, 0, id, true)));
    }

    private void serverTick(int tick, long now, short unused) {
        // Own transaction at tick start; another right after this tick's entity updates if there were any
        // (the platform adapter sends one after each outbound burst of entity packets).
        sendTransaction(now);

        // Move the target.
        if (tick % 40 == 0) {
            double angle = random.nextDouble() * Math.PI * 2;
            targetVx = Math.cos(angle) * cfg.targetSpeed;
            targetVz = Math.sin(angle) * cfg.targetSpeed;
        }
        // Keep the fight within a few blocks of the attacker.
        double dx = targetX - cPosX, dz = targetZ - cPosZ;
        if (dx * dx + dz * dz > 16) {
            targetVx = -dx * 0.05;
            targetVz = -dz * 0.05;
        }
        targetX += targetVx;
        targetZ += targetVz;
        if (tick % 2 == 0) {
            int fx = floor32(targetX), fy = floor32(targetY), fz = floor32(targetZ);
            final int ddx = fx - sentFx, ddy = fy - sentFy, ddz = fz - sentFz;
            if (random.nextDouble() < 0.02 || Math.abs(ddx) > 127 || Math.abs(ddz) > 127) {
                toClient(now, (s, n) -> s.serverEntityTeleport(n, TARGET_ID, fx, fy, fz, true), () -> {
                    eServerX = fx;
                    eServerY = fy;
                    eServerZ = fz;
                    double tx = fx / 32.0, ty = fy / 32.0, tz = fz / 32.0;
                    if (Math.abs(eX - tx) < 0.03125 && Math.abs(eY - ty) < 0.015625 && Math.abs(eZ - tz) < 0.03125) {
                        eTx = eX;
                        eTy = eY;
                        eTz = eZ;
                    } else {
                        eTx = tx;
                        eTy = ty;
                        eTz = tz;
                    }
                    eInc = 3;
                });
            } else {
                toClient(now, (s, n) -> s.serverEntityRelativeMove(n, TARGET_ID, ddx, ddy, ddz, true), () -> {
                    eServerX += ddx;
                    eServerY += ddy;
                    eServerZ += ddz;
                    eTx = eServerX / 32.0;
                    eTy = eServerY / 32.0;
                    eTz = eServerZ / 32.0;
                    eInc = 3;
                });
            }
            sentFx = fx;
            sentFy = fy;
            sentFz = fz;
            if (cfg.postTransaction) {
                sendTransaction(now);
            }
        }
    }

    private long currentFrameTime;

    private void aim() {
        if (!eSpawned) {
            return;
        }
        double dx = eX - cPosX, dz = eZ - cPosZ;
        double dy = (eY + 0.9) - (cPosY + eyeHeight());
        float wantYaw = (float) (Math.toDegrees(Math.atan2(-dx, dz)) + random.nextGaussian() * cfg.aimNoiseDeg);
        float wantPitch = (float) (-Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)))
                + random.nextGaussian() * cfg.aimNoiseDeg);
        // Mouse moves part of the way per frame.
        float dYaw = wrap(wantYaw - cYaw);
        cYaw += dYaw * 0.5F;
        cPitch = clamp(cPitch + (wantPitch - cPitch) * 0.5F, -90F, 90F);
    }

    /** Distance along {@code look} from a point inside {@code box} to where the ray leaves it. */
    private static double exitDistance(double ex, double ey, double ez, Vec3 look, Aabb box) {
        double t = Double.POSITIVE_INFINITY;
        if (look.x != 0.0D) {
            t = Math.min(t, ((look.x > 0.0D ? box.maxX : box.minX) - ex) / look.x);
        }
        if (look.y != 0.0D) {
            t = Math.min(t, ((look.y > 0.0D ? box.maxY : box.minY) - ey) / look.y);
        }
        if (look.z != 0.0D) {
            t = Math.min(t, ((look.z > 0.0D ? box.maxZ : box.minZ) - ez) / look.z);
        }
        return t;
    }

    private void clientTick(long frameTime) {
        currentFrameTime = frameTime;
        clientTick++;
        if (clientTick == cfg.switchTick) {
            cfg.reach = cfg.switchReach;
            cfg.aimNoiseDeg = cfg.switchAimNoiseDeg;
            cfg.clickChance = cfg.switchClickChance;
        }
        // Mouse-over at tick start: eye at current position, head yaw from the previous tick, live pitch.
        if (eSpawned) {
            double ex = cPosX, ey = cPosY + eyeHeight(), ez = cPosZ;
            Vec3 look = LookVector.vanilla(headYaw, cPitch, new Vec3());
            // The target as this client shows it (Misplace moves it towards the viewer).
            double sX = eX;
            double sZ = eZ;
            if (cfg.misplace > 0) {
                double mx = eX - ex, mz = eZ - ez;
                double md = Math.sqrt(mx * mx + mz * mz);
                if (md > 1e-6) {
                    double shift = Math.min(cfg.misplace, md * 0.5);
                    sX -= mx / md * shift;
                    sZ -= mz / md * shift;
                }
            }
            Aabb box = (cfg.mobType >= 0
                    ? new Aabb().set(sX - MobSizes.halfWidth(cfg.mobType), eY, sZ - MobSizes.halfWidth(cfg.mobType),
                    sX + MobSizes.halfWidth(cfg.mobType), eY + MobSizes.height(cfg.mobType),
                    sZ + MobSizes.halfWidth(cfg.mobType))
                    : new Aabb().setPlayer(sX, eY, sZ)).expand(Aabb.COLLISION_BORDER + cfg.hitboxExpand);
            double d = Intersections.rayEntryDistance(ex, ey, ez, look.x, look.y, look.z, box);
            boolean far = d > 3.0 && d <= cfg.reach && cfg.farHitChance < 1.0;
            if (d <= cfg.reach && d >= cfg.minHitDistance && random.nextDouble() < cfg.clickChance
                    && (!far || random.nextDouble() < cfg.farHitChance)) {
                attacks.add(new TrueAttack(clientTick, d));
                toServerAt(frameTime, (s, n) -> s.clientSwing(n));
                toServerAt(frameTime, (s, n) -> s.clientAttack(n, TARGET_ID));
            }
            if (cfg.rightClickChance > 0 && d <= cfg.interactReach && random.nextDouble() < cfg.rightClickChance) {
                // rightClickMouse: INTERACT_AT with the mouse-over hit point relative to the entity, then INTERACT.
                // Eye inside the box: calculateIntercept from inside gives the exit face, never the eye.
                double t = d == 0.0D ? exitDistance(ex, ey, ez, look, box) : d;
                float hx = (float) (ex + look.x * t - sX);
                float hy = (float) (ey + look.y * t - eY);
                float hz = (float) (ez + look.z * t - sZ);
                toServerAt(frameTime, (s, n) -> s.clientInteractEntity(n, TARGET_ID, true, hx, hy, hz));
                toServerAt(frameTime, (s, n) -> s.clientInteractEntity(n, TARGET_ID, false, 0F, 0F, 0F));
            }
        }
        // Entity update: other player interpolation.
        if (eInc > 0) {
            eX += (eTx - eX) / eInc;
            eY += (eTy - eY) / eInc;
            eZ += (eTz - eZ) / eInc;
            eInc--;
        }
        // Own movement (simple random walk), sneak toggles.
        cPosX += (random.nextDouble() - 0.5) * 0.15;
        cPosZ += (random.nextDouble() - 0.5) * 0.15;
        if (random.nextDouble() < 0.03) {
            sneaking = !sneaking;
        }
        if (sneaking != sentSneaking) {
            final int action = sneaking ? ConnectionEvents.ACTION_START_SNEAKING : ConnectionEvents.ACTION_STOP_SNEAKING;
            toServerAt(frameTime, (s, n) -> s.clientEntityAction(n, action));
            sentSneaking = sneaking;
        }
        headYaw = cYaw;
        // onUpdateWalkingPlayer send rules.
        double mx = cPosX - lastSentX, my = cPosY - lastSentY, mz = cPosZ - lastSentZ;
        boolean sendPos = Double.isNaN(lastSentX) || mx * mx + my * my + mz * mz > 9.0E-4 || positionTicks >= 20;
        boolean sendLook = cYaw != lastSentYaw || cPitch != lastSentPitch;
        final double px = cPosX, py = cPosY, pz = cPosZ;
        final float yaw = cYaw, pitch = cPitch;
        final boolean fPos = sendPos, fLook = sendLook;
        toServerAt(frameTime, (s, n) -> s.clientFlying(n, fPos, px, py, pz, fLook, yaw, pitch, true));
        positionTicks++;
        if (sendPos) {
            lastSentX = cPosX;
            lastSentY = cPosY;
            lastSentZ = cPosZ;
            positionTicks = 0;
        }
        if (sendLook) {
            lastSentYaw = cYaw;
            lastSentPitch = cPitch;
        }
    }

    private double eyeHeight() {
        return sneaking ? (double) (1.62F - 0.08F) : (double) 1.62F;
    }

    private void toClient(long now, WireEvent serverWrite, Runnable clientAction) {
        wire.add(new Timed(now, order++, serverWrite));
        long arrive = Math.max(lastToClient, now + latencyNanos());
        lastToClient = arrive;
        toClientTimes.addLast(new long[]{arrive});
        toClientActions.addLast(clientAction);
    }

    private void toServerAt(long clientSendTime, WireEvent serverRead) {
        long arrive = Math.max(lastToServer, clientSendTime + latencyNanos());
        lastToServer = arrive;
        wire.add(new Timed(arrive, order++, serverRead));
    }

    private long latencyNanos() {
        double ms = cfg.baseLatencyMs / 2.0 + Math.abs(random.nextGaussian()) * cfg.jitterMs / 2.0;
        return (long) (ms * 1_000_000L);
    }

    private static int floor32(double v) {
        return (int) Math.floor(v * 32.0);
    }

    private static float wrap(float deg) {
        deg %= 360F;
        if (deg >= 180F) {
            deg -= 360F;
        }
        if (deg < -180F) {
            deg += 360F;
        }
        return deg;
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
