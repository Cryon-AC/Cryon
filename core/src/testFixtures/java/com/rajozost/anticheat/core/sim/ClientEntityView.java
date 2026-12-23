package com.rajozost.anticheat.core.sim;

import java.util.ArrayDeque;
import java.util.Random;

/**
 * Where one client shows one other entity, by its own release's rules: written down from the decompiled clients (1.7.10,
 * 1.8.9, 1.9.4, 1.12.2, 1.14.4, 1.15.2, 1.16.1, 1.16.2, 1.16.5, 1.19.2, 1.19.3, 1.20.1, 1.20.2, 1.21.4, 1.21.5,
 * 1.21.8, 1.21.9, 1.21.11, 26.3, 26.4) with the packets of ViaRewind, ViaVersion and ViaBackwards, independently of the
 * model under test
 * ({@code TrackedPlayer}, {@code StepRows}, {@code UpdateRules}).
 */
public final class ClientEntityView {

    /** The shown position. */
    public double x;
    public double y;
    public double z;
    /** What the running interpolation goes to (not kept for 26.3's queue). */
    double tx;
    double ty;
    double tz;

    private final int protocol;
    /** The type's update interval: 3 for a mob, 2 for a player. */
    private final int updateInterval;
    /** Whether an update that restates 26.3's target also restates the rotation; its own stream. */
    private final Random rotations;

    // Blocks; a 1.8 server's are multiples of 1/32.
    private double serverX;
    private double serverY;
    private double serverZ;
    /** Up to 1.16.1: the same in 1/4096 blocks. */
    private long wholeX;
    private long wholeY;
    private long wholeZ;
    private long sumX;
    private long sumY;
    private long sumZ;
    /** Steps left; for 26.4+ 1 while the interpolation runs. */
    private int inc;

    // 26.4+ SteppedInterpolationHandler (AbstractInterpolationHandler.interpolateTo, startInterpolating, advance,
    // advanceToNextStep), with ViaVersion's paths: a move or position sync is one step of 3 ticks with startImmediately,
    // a rotation-only packet a linear path to the running target.
    private final ArrayDeque<double[]> steps = new ArrayDeque<>();
    private float stepsTotalWeight;
    private float stepsRemainingTicks;

    // 26.3 SteppedInterpolationHandler (no startImmediately): steps queue up. One object per step: end and tickOffset.
    private final ArrayDeque<double[]> queue = new ArrayDeque<>();
    private double lastStepX;
    private double lastStepY;
    private double lastStepZ;
    /** The handler's own position: the last step's end, 0 before the first. */
    private double handlerX;
    private double handlerY;
    private double handlerZ;
    private float currentStepTicks;
    private float remainingTicks;
    private float interpolationSpeed = 1.0F;

    /** A 26.3+ server's paths as the client gets them: nothing starts at once, a move without steps is one interval. */
    private final boolean paths;
    private final boolean modern;
    /** ViaRewind stands between a modern server and this 1.7-1.8 client ({@code Protocol1_9To1_8}). */
    private final boolean rewind;
    /** {@code EntityTracker1_9.getEntityOffset}, and the second packet of a move too long for one. */
    private final int[] offset = new int[3];
    private byte[] second;
    /** The steps of the packet being read: end and ticks. */
    private final ArrayDeque<double[]> path = new ArrayDeque<>();

    public ClientEntityView(int protocol, boolean mob, long rotationSeed) {
        this(protocol, 47, mob, rotationSeed);
    }

    public ClientEntityView(int protocol, int serverProtocol, boolean mob, long rotationSeed) {
        this.protocol = protocol;
        this.paths = serverProtocol >= 777;
        this.modern = serverProtocol != 47;
        this.rewind = modern && protocol <= 47;
        this.updateInterval = mob ? 3 : 2;
        this.rotations = new Random(rotationSeed);
    }

    // ---- a modern server's packets (1/4096 deltas, positions in blocks)

    /** {@code ClientboundAddEntityPacket}. */
    public void spawnAt(double sx, double sy, double sz) {
        if (rewind) {
            sx = times32(sx) / 32.0;
            sy = times32(sy) / 32.0;
            sz = times32(sz) / 32.0;
        }
        serverX = sx;
        serverY = sy;
        serverZ = sz;
        x = tx = sx;
        y = ty = sy;
        z = tz = sz;
        whole();
        reset();
    }

    /** {@code DOUBLE_TO_INT_TIMES_32}; every such packet resets the offset ({@code resetEntityOffset}). */
    private int times32(double v) {
        offset[0] = offset[1] = offset[2] = 0;
        return (int) Math.round(v * 32.0D);
    }

    /** {@code RelativeMoveUtil.calculateRelativeMoves}, and the client's {@code handleEntityMovement} of the first. */
    private void rewind(long... rel) {
        boolean two = false;
        int[] moved = new int[3];
        for (int i = 0; i < 3; i++) {
            moved[i] = (int) rel[i] + offset[i];
            if (Math.abs(moved[i]) > Short.MAX_VALUE) {
                throw new IllegalArgumentException("no move of a server is this long: " + moved[i]);
            }
            two |= moved[i] > 127 * 128 || moved[i] < -128 * 128;
        }
        byte[] first = new byte[3];
        second = two ? new byte[3] : null;
        for (int i = 0; i < 3; i++) {
            int sent;
            if (two) {
                first[i] = (byte) (moved[i] / 256);
                second[i] = (byte) Math.round((moved[i] - first[i] * 128) / 128f);
                sent = first[i] + second[i];
            } else {
                sent = Math.round(moved[i] / 128f);
                first[i] = (byte) sent;
            }
            offset[i] = moved[i] - sent * 128;
        }
        move(first[0], first[1], first[2]);
    }

    /** The second packet of the last move, if it had one ({@code scheduleSend}). */
    public void secondMove() {
        if (second != null) {
            move(second[0], second[1], second[2]);
            second = null;
        }
    }

    /** {@code ClientboundMoveEntityPacket} with a position: {@code VecDeltaCodec.decode}, then its new base. */
    public void delta(long dx, long dy, long dz) {
        if (rewind) {
            rewind(dx, dy, dz);
            return;
        }
        decode(dx, dy, dz);
        interpolateTo(serverX, serverY, serverZ);
    }

    /** A step of a 26.3+ server's move ({@code VecDelta.Stepped}); {@code more}: the packet has another. */
    public void deltaStep(int ticks, boolean more, long dx, long dy, long dz) {
        if (protocol < 777) {
            olderDelta(more, dx, dy, dz);
            return;
        }
        decode(dx, dy, dz);
        pathStep(ticks, more);
    }

    /** A step of a 26.3+ server's position sync ({@code PositionPath.Stepped}). */
    public void syncStep(int ticks, boolean more, double sx, double sy, double sz) {
        if (protocol < 777) {
            if (!more) {
                sync(sx, sy, sz); // only where it ends
            }
            return;
        }
        serverX = sx;
        serverY = sy;
        serverZ = sz;
        pathStep(ticks, more);
    }

    /** A step of a move as {@code EntityPacketRewriter26_3} (ViaBackwards) gives them to a client before 26.3: added up. */
    private void olderDelta(boolean more, long dx, long dy, long dz) {
        sumX += dx;
        sumY += dy;
        sumZ += dz;
        if (!more) {
            delta(sumX, sumY, sumZ);
            sumX = sumY = sumZ = 0L;
        }
    }

    private void pathStep(int ticks, boolean more) {
        path.addLast(new double[]{serverX, serverY, serverZ, ticks});
        if (!more) {
            follow(rotations.nextBoolean());
            path.clear();
        }
    }

    /** {@code interpolateTo} and {@code startInterpolating} with the steps of {@link #path}. */
    private void follow(boolean sameRotation) {
        double[] end = path.peekLast();
        boolean same = end[0] == handlerX && end[1] == handlerY && end[2] == handlerZ;
        boolean active = protocol == 777 ? !queue.isEmpty() : inc > 0;
        if (active && same && sameRotation) {
            return;
        }
        if (same) {
            path.clear();
            path.addLast(end);
            end[3] = updateInterval;
        }
        for (double[] step : path) {
            if (protocol == 777) {
                enqueue(step[0], step[1], step[2], (int) step[3]);
            } else {
                add(step[0], step[1], step[2], (float) step[3]);
            }
        }
    }

    private void decode(long dx, long dy, long dz) {
        if (protocol < 751) {
            // handleEntityMovement: serverPosX += packet.getX(), shown at serverPosX / 4096.0D.
            wholeX += dx;
            wholeY += dy;
            wholeZ += dz;
            serverX = (double) wholeX / 4096.0D;
            serverY = (double) wholeY / 4096.0D;
            serverZ = (double) wholeZ / 4096.0D;
            return;
        }
        if (protocol < 761) {
            // updateEntityPosition: packetToEntity(entityToPacket(position.x) + xa) on an axis that moves.
            serverX = dx == 0L ? serverX : (double) (lfloor(serverX * 4096.0D) + dx) / 4096.0D;
            serverY = dy == 0L ? serverY : (double) (lfloor(serverY * 4096.0D) + dy) / 4096.0D;
            serverZ = dz == 0L ? serverZ : (double) (lfloor(serverZ * 4096.0D) + dz) / 4096.0D;
            return;
        }
        if (dx != 0L) {
            serverX = (double) (Math.round(serverX * 4096.0) + dx) / 4096.0;
        }
        if (dy != 0L) {
            serverY = (double) (Math.round(serverY * 4096.0) + dy) / 4096.0;
        }
        if (dz != 0L) {
            serverZ = (double) (Math.round(serverZ * 4096.0) + dz) / 4096.0;
        }
    }

    private static long lfloor(double v) {
        long l = (long) v;
        return v < (double) l ? l - 1L : l;
    }

    /** Up to 1.16.1 the position is kept in 1/4096 blocks ({@code setPacketCoordinates}). */
    private void whole() {
        wholeX = lfloor(serverX * 4096.0D);
        wholeY = lfloor(serverY * 4096.0D);
        wholeZ = lfloor(serverZ * 4096.0D);
    }

    /** {@code ClientboundEntityPositionSyncPacket} (up to 1.21.1 {@code ClientboundTeleportEntityPacket}). */
    public void sync(double sx, double sy, double sz) {
        if (rewind) {
            sx = times32(sx) / 32.0;
            sy = times32(sy) / 32.0;
            sz = times32(sz) / 32.0;
        }
        serverX = sx;
        serverY = sy;
        serverZ = sz;
        whole();
        placeAt(sx, sy, sz);
    }

    /** {@code ClientboundTeleportEntityPacket} of 1.21.2+: the position codec keeps its base. */
    public void teleportShown(double sx, double sy, double sz) {
        placeAt(sx, sy, sz);
    }

    // ---- packets (fixed point, 1/32)

    /** {@code S0C}/{@code S0F}. */
    public void spawn(int sx, int sy, int sz) {
        spawnAt(sx / 32.0, sy / 32.0, sz / 32.0);
    }

    private void reset() {
        cancelSteps();
        queue.clear();
        handlerX = handlerY = handlerZ = 0.0D;
        remainingTicks = 0.0F;
        interpolationSpeed = 1.0F;
    }

    /** {@code S15}/{@code S17}: towards the server position in 3 steps. */
    public void move(int dx, int dy, int dz) {
        serverX += dx / 32.0;
        serverY += dy / 32.0;
        serverZ += dz / 32.0;
        interpolateTo(serverX, serverY, serverZ);
    }

    /**
     * {@code S18} (1.21.2+: position sync): 1.7 lifts it by 1/64 and has no near rule; 1.8-1.16.1 keep a client
     * within 1/32 (y: 1/64) where it is (1.9-1.14.4 with 0 steps, the same positions); 1.21.2+ snap one beyond 64.
     */
    public void teleport(int sx, int sy, int sz) {
        sync(sx / 32.0, sy / 32.0, sz / 32.0);
    }

    private void placeAt(double toX, double toY, double toZ) {
        if (protocol == 4 || protocol == 5) {
            toY += 0.015625;
        } else if (protocol < 751
                && Math.abs(x - toX) < 0.03125 && Math.abs(y - toY) < 0.015625 && Math.abs(z - toZ) < 0.03125) {
            toX = x;
            toY = y;
            toZ = z;
        }
        if (protocol >= 768) {
            double dx = x - toX;
            double dy = y - toY;
            double dz = z - toZ;
            if (dx * dx + dy * dy + dz * dz > 4096.0) {
                x = tx = toX;
                y = ty = toY;
                z = tz = toZ;
                inc = 0;
                return;
            }
        }
        interpolateTo(toX, toY, toZ);
    }

    /**
     * {@code S16}: up to 1.14.4 towards the server position; 1.15-1.20.1 and 1.21.5-1.21.8 towards where it is shown
     * (it stops); 1.20.2-1.21.4 and 1.21.9+ towards the running target, or where it is shown when none runs.
     */
    public void rotation() {
        if (protocol == 777) {
            if (queue.isEmpty()) {
                queue(x, y, z, false, updateInterval);
            } else {
                queue(handlerX, handlerY, handlerZ, false, updateInterval);
            }
            return;
        }
        if (protocol >= 778) {
            // moveOrInterpolateTo(yRot, xRot): the running target, or the shown position; a new rotation never matches.
            if (inc > 0) {
                step(tx, ty, tz, false);
            } else {
                step(x, y, z, false);
            }
            return;
        }
        if (protocol < 573) {
            if (modern && !rewind) {
                decode(0L, 0L, 0L);
            }
            tx = serverX;
            ty = serverY;
            tz = serverZ;
        } else if (protocol < 764 || protocol >= 770 && protocol < 773 || inc == 0) {
            tx = x;
            ty = y;
            tz = z;
        }
        inc = 3;
    }

    private void interpolateTo(double toX, double toY, double toZ) {
        if (paths && protocol >= 777) {
            path.addLast(new double[]{toX, toY, toZ, updateInterval});
            follow(rotations.nextBoolean());
            path.clear();
            return;
        }
        if (protocol == 777) {
            // Half of the restating updates have a new rotation.
            queue(toX, toY, toZ, rotations.nextBoolean(), 3);
            return;
        }
        if (protocol >= 773 && inc > 0 && tx == toX && ty == toY && tz == toZ) {
            // 1.21.9+ keep a running interpolation with the same target.
            return;
        }
        if (protocol >= 778) {
            step(toX, toY, toZ, true);
            return;
        }
        tx = toX;
        ty = toY;
        tz = toZ;
        inc = 3;
    }

    // ---- the entity's tick

    public void tick() {
        if (protocol == 777) {
            tickQueue();
        } else if (protocol >= 778) {
            tickSteps();
        } else if (inc > 0) {
            if (protocol >= 764) {
                // Mth.lerp(1.0 / steps, x, target)
                double f = 1.0 / inc;
                x = x + f * (tx - x);
                y = y + f * (ty - y);
                z = z + f * (tz - z);
            } else {
                x += (tx - x) / inc;
                y += (ty - y) / inc;
                z += (tz - z) / inc;
            }
            inc--;
        }
    }

    // ---- 26.4+

    private void cancelSteps() {
        steps.clear();
        stepsRemainingTicks = 0.0F;
        stepsTotalWeight = 0.0F;
        inc = 0;
    }

    private void step(double toX, double toY, double toZ, boolean stepped) {
        if (stepped) {
            cancelSteps(); // startImmediately
        }
        add(toX, toY, toZ, toX == tx && toY == ty && toZ == tz ? updateInterval : stepped ? 3.0F : updateInterval);
    }

    private void add(double toX, double toY, double toZ, float weight) {
        steps.addLast(new double[]{toX, toY, toZ, weight});
        stepsTotalWeight += weight;
        tx = handlerX = toX;
        ty = handlerY = toY;
        tz = handlerZ = toZ;
        stepsRemainingTicks = 3.0F;
        inc = 1;
    }

    private void tickSteps() {
        if (stepsRemainingTicks <= 0.0F) {
            cancelSteps();
            return;
        }
        float advanceByWeight = 1.0F * stepsTotalWeight / stepsRemainingTicks;
        stepsTotalWeight -= advanceByWeight;
        stepsRemainingTicks -= 1.0F;
        boolean more = false;
        while (!steps.isEmpty()) {
            double[] step = steps.peekFirst();
            float weight = (float) step[3];
            if (advanceByWeight < weight) {
                float a = advanceByWeight / weight;
                if (a > 0.0F) {
                    x = x + (double) a * (step[0] - x);
                    y = y + (double) a * (step[1] - y);
                    z = z + (double) a * (step[2] - z);
                }
                step[3] = weight - advanceByWeight;
                more = true;
                break;
            }
            advanceByWeight -= weight;
            x = step[0];
            y = step[1];
            z = step[2];
            steps.removeFirst();
        }
        if (!more) {
            cancelSteps();
        }
        inc = stepsRemainingTicks > 0.0F ? 1 : 0;
    }

    // ---- 26.3

    /** {@code interpolateTo}; {@code sameRotation}: the update has the last one's rotation (or none). */
    private void queue(double toX, double toY, double toZ, boolean sameRotation, int tickOffset) {
        boolean same = toX == handlerX && toY == handlerY && toZ == handlerZ;
        if (!queue.isEmpty() && same && sameRotation) {
            return;
        }
        enqueue(toX, toY, toZ, same ? updateInterval : tickOffset);
    }

    private void enqueue(double toX, double toY, double toZ, int offset) {
        if (queue.isEmpty()) {
            lastStepX = x;
            lastStepY = y;
            lastStepZ = z;
            currentStepTicks = 1.0F;
        }
        queue.addLast(new double[]{toX, toY, toZ, offset});
        remainingTicks += (float) offset;
        handlerX = toX;
        handlerY = toY;
        handlerZ = toZ;
    }

    private void tickQueue() {
        if (queue.isEmpty()) {
            remainingTicks = 0.0F;
            interpolationSpeed = 1.0F;
            return;
        }
        double toX = handlerX;
        double toY = handlerY;
        double toZ = handlerZ;
        while (!queue.isEmpty()) {
            double[] step = queue.getFirst();
            int offset = (int) step[3];
            if (currentStepTicks < (float) offset) {
                double a = (double) (currentStepTicks / (float) offset);
                toX = lastStepX + a * (step[0] - lastStepX);
                toY = lastStepY + a * (step[1] - lastStepY);
                toZ = lastStepZ + a * (step[2] - lastStepZ);
                break;
            }
            currentStepTicks -= (float) offset;
            lastStepX = step[0];
            lastStepY = step[1];
            lastStepZ = step[2];
            queue.removeFirst();
        }
        x = toX;
        y = toY;
        z = toZ;
        float ticks = 1.0F;
        float targetSpeed = Math.max(remainingTicks / (float) updateInterval, 1.0F);
        interpolationSpeed = interpolationSpeed + 1.0F / (float) updateInterval * (targetSpeed - interpolationSpeed);
        if (ticks * interpolationSpeed < remainingTicks) {
            ticks *= interpolationSpeed;
        } else {
            ticks = remainingTicks;
            interpolationSpeed = 1.0F;
        }
        currentStepTicks += ticks;
        remainingTicks -= ticks;
    }
}
