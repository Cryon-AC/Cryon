package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.version.Protocols;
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
        /**
         * Box-moving reach (Drip Lite style): the mouse-over ray hits the target's box moved this much horizontally
         * towards the viewer, while the target keeps its position, so hit points are relative to the unmoved target.
         */
        public double boxShift = 0.0;
        /** Reach cheat: chance that a hit farther than 3.0 is taken (drawn only below 1, so 1 keeps the draws). */
        public double farHitChance = 1.0;
        /**
         * Ack-only hold: from client tick {@link #ackHoldFromTick} on, every transaction answer is written this long
         * after the client handled it. The client still handles (and shows) everything on time, so the server thinks
         * it shows the target where it was this long ago.
         */
        public long ackHoldMs;
        public long ackHoldFromTick = 600;
        /**
         * With a hold: a hit farther than 3.0 is only taken when the same ray also enters, within 3.0, the box this
         * client showed {@link #ackHoldMs} earlier (where the server thinks it is shown), as a cheat that knows its
         * own hold aims its reach.
         */
        public boolean smartReach;
        /** Every this many server ticks the target is destroyed and spawned again where it is (respawn); 0: never. */
        public int respawnEveryTicks;
        /** Every this many server ticks the server teleports the attacker to where it stands (S08); 0: never. */
        public int teleportEveryTicks;
        /**
         * After handling a respawn or a teleport, the client withholds every transaction answer (and the teleport's
         * {@code C06}) this long and takes hits within {@link #holdReach} meanwhile.
         */
        public long eventHoldMs;
        public double holdReach = 3.0;
        /**
         * The client's release ({@code Protocols}): its pick border, sneaking eye, look formula and pick yaw, and move
         * threshold. 1.9+ send no flying packet for a tick without movement or rotation (ViaVersion on a Bukkit
         * server ticks them directly) unless {@link #tickEnd}.
         */
        public int protocol = 47;
        /** The translator ends each tick with a flying packet ({@code ConnectionEvents.clientTickEnd}; 1.21.2+). */
        public boolean tickEnd;
        /**
         * Chance per tick that the player starts an idle stretch: neither moves nor turns for 1 to {@link #idleTicksMax}
         * ticks (clicks go on), so a 1.9+ client sends no flying packet in those ticks.
         */
        public double idleChance;
        public int idleTicksMax = 8;
        /** Chance per frame that the next frame comes {@link #stallMs} late, then the missed ticks run in one frame. */
        public double stallChance;
        public long stallMs = 250;
        /**
         * Cheat: every this many ticks the client leaves out the tick's flying packet although it moved or turned
         * (its next packet carries both ticks' movement), to make its ticks unknown to the server; 0: never.
         */
        public int skipEvery;
        /**
         * Ground movement instead of the random walk: input acceleration per tick (0.13 sprinting, 0.098 walking) in a
         * direction relative to the target (towards, away or strafing, changed every 10 to 30 ticks), the 1.9+ order
         * (input, move, friction 0.546). Idle stretches drop the input, so the player slows down to a stop. 0: off.
         */
        public double moveAccel;
        /** Chance per target update of a teleport ({@code S18}) instead of a relative move. */
        public double teleportChance = 0.02;
        /** Chance per odd server tick of a rotation-only packet ({@code S16}) for the target. */
        public double rotationChance;
        /**
         * ViaVersion 5.13+: a 1.9-1.14.4 client gets a rotation-only packet right after every teleport of the target,
         * which the server does not see.
         */
        public boolean viaTeleportRotation;
        /**
         * Cheat ("movement blink"): every {@link #flyingHoldEvery} ticks from tick 600 on, the client holds its tick
         * packets (flying packet, sprint/sneak actions) of this many ticks while it keeps handling the server's
         * packets, answering them and ticking (its own view stays fresh), then sends them at once before its next
         * tick; 0: never.
         */
        public int flyingHoldTicks;
        public int flyingHoldEvery = 40;
        /**
         * With a flying hold: the attack is banked. One the vanilla mouse-over allows (within 3.0) in the hold's first
         * tick is sent only at the end of the hold, right before the held packets, so it belongs to that first tick
         * whatever the target did meanwhile (backtrack by the hold). Without it, attacks go out at once, ahead of their
         * tick's held flying packet (KillAuraA and BadPacketsK see the answers between them).
         */
        public boolean flyingHoldBank;
        /**
         * 1.21.11+ ({@code Protocols.picksWithItemRange}): the client holds an item, to which ViaVersion gives an attack
         * range, so it picks with that first: the head yaw, the box grown by 0.1, a ray of 3 plus its motion along the
         * look, the attack only with the hit point within 3.1 (a reach cheat adds its excess to that). False: fists,
         * the normal pick only.
         */
        public boolean holdsItem = true;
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

    private static final int SELF_ID = 1;
    // Answers the client withholds, in order: release time, and the answer.
    private final ArrayDeque<long[]> heldTimes = new ArrayDeque<>();
    private final ArrayDeque<WireEvent> heldAnswers = new ArrayDeque<>();
    private long heldLast;
    /** The client withholds answers until this time (eventHoldMs after a respawn or teleport). */
    private long eventHoldUntil = -1;
    // smartReach: the view of a client that handles every target update ackHoldMs later (the server's model).
    private final ArrayDeque<double[]> lagUpdates = new ArrayDeque<>();
    private double lagX, lagY, lagZ, lagTx, lagTy, lagTz;
    private int lagInc;
    private boolean lagSpawned;

    /** smartReach: the client handled a target update {x, y, z, teleport-or-spawn (1) or move (0)} now. */
    private void lagUpdate(double x, double y, double z, boolean jump) {
        if (cfg.smartReach) {
            lagUpdates.addLast(new double[]{currentFrameTime + cfg.ackHoldMs * 1_000_000L, x, y, z, jump ? 1 : 0});
        }
    }

    private void lagApply(long frameTime) {
        while (!lagUpdates.isEmpty() && lagUpdates.peekFirst()[0] <= frameTime) {
            double[] u = lagUpdates.pollFirst();
            if (u[4] == 1 && !lagSpawned) {
                lagX = lagTx = u[1];
                lagY = lagTy = u[2];
                lagZ = lagTz = u[3];
                lagInc = 0;
                lagSpawned = true;
            } else {
                lagTx = u[1];
                lagTy = u[2];
                lagTz = u[3];
                lagInc = 3;
            }
        }
    }

    /** The client writes an answer now, or later while it withholds them (in order). */
    private void answer(WireEvent e) {
        long release = currentFrameTime;
        if (cfg.ackHoldMs > 0 && clientTick >= cfg.ackHoldFromTick) {
            release += cfg.ackHoldMs * 1_000_000L;
        }
        if (currentFrameTime < eventHoldUntil) {
            release = Math.max(release, eventHoldUntil);
        }
        release = Math.max(release, heldLast);
        if (release <= currentFrameTime && heldAnswers.isEmpty()) {
            toServerAt(currentFrameTime, e);
            return;
        }
        heldLast = release;
        heldTimes.addLast(new long[]{release});
        heldAnswers.addLast(e);
    }

    private void releaseAnswers(long frameTime) {
        while (!heldTimes.isEmpty() && heldTimes.peekFirst()[0] <= frameTime) {
            heldTimes.pollFirst();
            toServerAt(frameTime, heldAnswers.pollFirst());
        }
    }

    private boolean eventHolding() {
        return currentFrameTime < eventHoldUntil;
    }

    private void startEventHold() {
        if (cfg.eventHoldMs > 0) {
            eventHoldUntil = currentFrameTime + cfg.eventHoldMs * 1_000_000L;
        }
    }

    /** Runs the simulation and replays the server-side wire log into {@code sink}. */
    public void run(ConnectionEvents sink) {
        long serverTime = 0;
        long clientTime = 1_000_000L + (long) (random.nextDouble() * TICK); // client tick phase offset
        long nextClientTick = clientTime;

        if (cfg.protocol != 47) {
            final int protocol = cfg.protocol;
            wire.add(new Timed(serverTime, order++, (s, n) -> s.clientVersion(n, protocol)));
            if (cfg.tickEnd) {
                wire.add(new Timed(serverTime, order++, (s, n) -> s.clientTickEnd(n)));
            }
        }
        if (cfg.teleportEveryTicks > 0 || cfg.moveAccel > 0) {
            wire.add(new Timed(serverTime, order++, (s, n) -> s.serverJoinGame(n, SELF_ID)));
        }
        spawnTarget(serverTime, false);

        short txId = 0;
        int serverTick = 0;
        long end = (long) cfg.ticks * TICK;
        long frameTime = 0;
        while (serverTime < end || frameTime < end) {
            // Advance whichever side is earlier: server tick or client frame.
            long nextFrame = frameTime + 4_000_000L + (long) (random.nextDouble() * 20_000_000L);
            if (cfg.stallChance > 0 && random.nextDouble() < cfg.stallChance) {
                nextFrame += cfg.stallMs * 1_000_000L;
            }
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
                releaseAnswers(frameTime);
                lagApply(frameTime);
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

    /** Spawns the target where the server has it (again after a destroy: a respawn). */
    private void spawnTarget(long now, boolean respawn) {
        sentFx = floor32(targetX);
        sentFy = floor32(targetY);
        sentFz = floor32(targetZ);
        final int sx = sentFx, sy = sentFy, sz = sentFz;
        if (respawn) {
            toClient(now, (s, n) -> s.serverDestroyEntities(n, new int[]{TARGET_ID}), () -> eSpawned = false);
        }
        toClient(now, (s, n) -> {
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
            steps.clear();
            stepsRemainingTicks = 0.0F;
            stepsTotalWeight = 0.0F;
            queue263.clear();
            handlerX = handlerY = handlerZ = 0.0D;
            remainingTicks = 0.0F;
            interpolationSpeed = 1.0F;
            eSpawned = true;
            lagUpdate(eX, eY, eZ, true);
            if (respawn) {
                startEventHold();
            }
        });
    }

    /** S08 to the attacker at where the server has it (its last sent position): a pearl or a setback. */
    private void teleportAttacker(long now) {
        if (Double.isNaN(lastSentX)) {
            return;
        }
        final double x = lastSentX, y = lastSentY, z = lastSentZ;
        toClient(now, (s, n) -> s.serverPlayerPosLook(n, x, y, z, 0F, 0F, 0), () -> {
            // NetHandlerPlayClient.handlePlayerPosLook: position and rotation set, C06 answered at once (onGround false).
            cPosX = x;
            cPosY = y;
            cPosZ = z;
            cYaw = 0F;
            cPitch = 0F;
            headYaw = 0F;
            lastSentX = x;
            lastSentY = y;
            lastSentZ = z;
            lastSentYaw = 0F;
            lastSentPitch = 0F;
            positionTicks = 0;
            startEventHold();
            answer((s, n) -> s.clientFlying(n, true, x, y, z, true, 0F, 0F, false));
        });
    }

    private short nextTxId = -1;

    private void sendTransaction(long now) {
        final short id = nextTxId;
        nextTxId = nextTxId == Short.MIN_VALUE ? -1 : (short) (nextTxId - 1);
        toClient(now, (s, n) -> s.serverTransaction(n, 0, id, false), () -> answer(
                (s, n) -> s.clientTransaction(n, 0, id, true)));
    }

    private void serverTick(int tick, long now, short unused) {
        // Own transaction at tick start; another right after this tick's entity updates if there were any
        // (the platform adapter sends one after each outbound burst of entity packets).
        sendTransaction(now);
        if (cfg.teleportEveryTicks > 0 && tick > 0 && tick % cfg.teleportEveryTicks == 0) {
            teleportAttacker(now);
        }
        if (cfg.respawnEveryTicks > 0 && tick > 0 && tick % cfg.respawnEveryTicks == 0) {
            spawnTarget(now, true);
            if (cfg.postTransaction) {
                sendTransaction(now);
            }
        }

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
            if (random.nextDouble() < cfg.teleportChance || Math.abs(ddx) > 127 || Math.abs(ddz) > 127) {
                toClient(now, (s, n) -> s.serverEntityTeleport(n, TARGET_ID, fx, fy, fz, true), () -> {
                    eServerX = fx;
                    eServerY = fy;
                    eServerZ = fz;
                    clientTeleport(fx / 32.0, fy / 32.0, fz / 32.0);
                    if (cfg.viaTeleportRotation && cfg.protocol >= 107 && cfg.protocol < 573) {
                        clientRotation();
                    }
                    lagUpdate(eTx, eTy, eTz, false);
                });
            } else {
                toClient(now, (s, n) -> s.serverEntityRelativeMove(n, TARGET_ID, ddx, ddy, ddz, true), () -> {
                    eServerX += ddx;
                    eServerY += ddy;
                    eServerZ += ddz;
                    clientMove(eServerX / 32.0, eServerY / 32.0, eServerZ / 32.0);
                    lagUpdate(eTx, eTy, eTz, false);
                });
            }
            sentFx = fx;
            sentFy = fy;
            sentFz = fz;
            if (cfg.postTransaction) {
                sendTransaction(now);
            }
        } else if (cfg.rotationChance > 0 && random.nextDouble() < cfg.rotationChance) {
            toClient(now, (s, n) -> s.serverEntityRotation(n, TARGET_ID, true), this::clientRotation);
            if (cfg.postTransaction) {
                sendTransaction(now);
            }
        }
    }

    // The viewer's release handling the target's updates, written down from the decompiled clients (1.7.10, 1.8.9,
    // 1.9.4, 1.12.2, 1.14.4, 1.15.2, 1.16.1, 1.16.2, 1.16.5, 1.20.1, 1.20.2, 1.21.4, 1.21.5, 1.21.8, 1.21.9, 1.21.11, 26.3, 26.4)
    // independently of the model under test (TrackedPlayer, UpdateRules).

    // 26.4+ SteppedInterpolationHandler (AbstractInterpolationHandler.interpolateTo, startInterpolating, advance,
    // advanceToNextStep), with ViaVersion's paths: a move or position sync is one step of 3 ticks with startImmediately,
    // a rotation-only packet a linear path to the running target. eInc > 0 while remainingTicks > 0.
    private final ArrayDeque<double[]> steps = new ArrayDeque<>();
    private float stepsTotalWeight;
    private float stepsRemainingTicks;

    private void steppedTo(double tx, double ty, double tz, boolean stepped) {
        float updateInterval = cfg.mobType >= 0 ? 3.0F : 2.0F;
        if (stepped) {
            steps.clear(); // startImmediately: cancel()
            stepsRemainingTicks = 0.0F;
            stepsTotalWeight = 0.0F;
            eInc = 0;
        }
        float weight = tx == eTx && ty == eTy && tz == eTz ? updateInterval : stepped ? 3.0F : updateInterval;
        steps.addLast(new double[]{tx, ty, tz, weight});
        stepsTotalWeight += weight;
        eTx = tx;
        eTy = ty;
        eTz = tz;
        stepsRemainingTicks = 3.0F;
        eInc = 1;
    }

    private void steppedTick() {
        if (stepsRemainingTicks <= 0.0F) {
            steps.clear();
            stepsRemainingTicks = 0.0F;
            stepsTotalWeight = 0.0F;
            eInc = 0;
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
                    eX = eX + (double) a * (step[0] - eX);
                    eY = eY + (double) a * (step[1] - eY);
                    eZ = eZ + (double) a * (step[2] - eZ);
                }
                step[3] = weight - advanceByWeight;
                more = true;
                break;
            }
            advanceByWeight -= weight;
            eX = step[0];
            eY = step[1];
            eZ = step[2];
            steps.removeFirst();
        }
        if (!more) {
            steps.clear();
            stepsRemainingTicks = 0.0F;
            stepsTotalWeight = 0.0F;
        }
        eInc = stepsRemainingTicks > 0.0F ? 1 : 0;
    }

    // 26.3 SteppedInterpolationHandler (no startImmediately): steps queue up. One object per step: end and tickOffset.
    private final ArrayDeque<double[]> queue263 = new ArrayDeque<>();
    private double lastStepX, lastStepY, lastStepZ;
    private double handlerX, handlerY, handlerZ; // the handler's own position: the last step's end, 0 before the first
    private float currentStepTicks;
    private float remainingTicks;
    private float interpolationSpeed = 1.0F;
    /** Whether an update that restates the target also restates the rotation; its own stream, so no other run moves. */
    private final Random rotations263 = new Random(263L);

    /** {@code interpolateTo}; {@code sameRotation}: the update has the last one's rotation (or none). */
    private void queued263(double tx, double ty, double tz, boolean sameRotation, int tickOffset) {
        boolean same = tx == handlerX && ty == handlerY && tz == handlerZ;
        if (!queue263.isEmpty() && same && sameRotation) {
            return;
        }
        if (queue263.isEmpty()) {
            lastStepX = eX;
            lastStepY = eY;
            lastStepZ = eZ;
            currentStepTicks = 1.0F;
        }
        int offset = same ? updateInterval263() : tickOffset;
        queue263.addLast(new double[]{tx, ty, tz, offset});
        remainingTicks += (float) offset;
        handlerX = tx;
        handlerY = ty;
        handlerZ = tz;
    }

    private int updateInterval263() {
        return cfg.mobType >= 0 ? 3 : 2;
    }

    private void tick263() {
        if (queue263.isEmpty()) {
            remainingTicks = 0.0F;
            interpolationSpeed = 1.0F;
            return;
        }
        double x = handlerX, y = handlerY, z = handlerZ;
        while (!queue263.isEmpty()) {
            double[] step = queue263.getFirst();
            int offset = (int) step[3];
            if (currentStepTicks < (float) offset) {
                double a = (double) (currentStepTicks / (float) offset);
                x = lastStepX + a * (step[0] - lastStepX);
                y = lastStepY + a * (step[1] - lastStepY);
                z = lastStepZ + a * (step[2] - lastStepZ);
                break;
            }
            currentStepTicks -= (float) offset;
            lastStepX = step[0];
            lastStepY = step[1];
            lastStepZ = step[2];
            queue263.removeFirst();
        }
        eX = x;
        eY = y;
        eZ = z;
        float ticks = 1.0F;
        int steps = updateInterval263();
        float targetSpeed = Math.max(remainingTicks / (float) steps, 1.0F);
        interpolationSpeed = interpolationSpeed + 1.0F / (float) steps * (targetSpeed - interpolationSpeed);
        if (ticks * interpolationSpeed < remainingTicks) {
            ticks *= interpolationSpeed;
        } else {
            ticks = remainingTicks;
            interpolationSpeed = 1.0F;
        }
        currentStepTicks += ticks;
        remainingTicks -= ticks;
    }

    // The mob's box in the viewer's own release, written down from the decompiled clients (1.7.10 setSize, 1.9.4 and
    // 1.12.2 setSize, 1.14.4-26.4 EntityType sized) for the types the tests use, independently of MobSizes' tables;
    // other types as 1.8.9.
    private float clientMobWidth() {
        boolean legacy = cfg.protocol == 4 || cfg.protocol == 5;
        boolean modern = cfg.protocol > 47;
        switch (cfg.mobType) {
            case 54: // zombie
                return 0.6F;
            case 92: // cow
                return 0.9F;
            case 99: // iron golem
                return 1.4F;
            case 101: // rabbit (a chicken on 1.7)
                return legacy ? 0.3F : modern ? (cfg.protocol >= 775 ? 0.49F : 0.4F) : 0.6F;
            case 120: // villager
                return 0.6F;
            default:
                return (float) (MobSizes.halfWidth(cfg.mobType) * 2.0);
        }
    }

    private double clientMobHalfWidth() {
        return (double) (clientMobWidth() / 2.0F);
    }

    private double clientMobHeight() {
        boolean legacy = cfg.protocol == 4 || cfg.protocol == 5;
        boolean modern = cfg.protocol > 47;
        switch (cfg.mobType) {
            case 54:
                return legacy ? 1.8F : 1.95F;
            case 92:
                return modern ? 1.4F : 1.3F;
            case 99:
                return modern ? 2.7F : 2.9F;
            case 101:
                return legacy ? 0.7F : modern ? (cfg.protocol >= 775 ? 0.6F : 0.5F) : 0.7F;
            case 120:
                return modern ? 1.95F : 1.8F;
            default:
                return MobSizes.height(cfg.mobType);
        }
    }

    /** The interpolation's target is already this, and 1.21.9+ keep a running interpolation with the same target. */
    private boolean clientKeeps(double tx, double ty, double tz) {
        return cfg.protocol >= 773 && eInc > 0 && eTx == tx && eTy == ty && eTz == tz;
    }

    /** {@code S15}/{@code S17}: towards the server position in 3 steps. */
    private void clientMove(double tx, double ty, double tz) {
        if (clientKeeps(tx, ty, tz)) {
            return;
        }
        if (cfg.protocol == 777) {
            // Half of the restating updates have a new rotation.
            queued263(tx, ty, tz, rotations263.nextBoolean(), 3);
            return;
        }
        if (cfg.protocol >= 778) {
            steppedTo(tx, ty, tz, true);
            return;
        }
        eTx = tx;
        eTy = ty;
        eTz = tz;
        eInc = 3;
    }

    /**
     * {@code S18} (1.21.2+: position sync): 1.7 lifts it by 1/64 and has no near rule; 1.8-1.16.1 keep a client
     * within 1/32 (y: 1/64) where it is (1.9-1.14.4 with 0 steps, the same positions); 1.21.2+ snap one beyond 64.
     */
    private void clientTeleport(double tx, double ty, double tz) {
        int protocol = cfg.protocol;
        if (protocol == 4 || protocol == 5) {
            ty += 0.015625;
        } else if (protocol < 751
                && Math.abs(eX - tx) < 0.03125 && Math.abs(eY - ty) < 0.015625 && Math.abs(eZ - tz) < 0.03125) {
            tx = eX;
            ty = eY;
            tz = eZ;
        }
        if (protocol >= 768) {
            double dx = eX - tx, dy = eY - ty, dz = eZ - tz;
            if (dx * dx + dy * dy + dz * dz > 4096.0) {
                eX = eTx = tx;
                eY = eTy = ty;
                eZ = eTz = tz;
                eInc = 0;
                return;
            }
        }
        clientMove(tx, ty, tz);
    }

    /**
     * {@code S16}: up to 1.14.4 towards the server position; 1.15-1.20.1 and 1.21.5-1.21.8 towards where it is shown
     * (it stops); 1.20.2-1.21.4 and 1.21.9+ towards the running target, or where it is shown when none runs.
     */
    private void clientRotation() {
        int protocol = cfg.protocol;
        if (protocol == 777) {
            if (queue263.isEmpty()) {
                queued263(eX, eY, eZ, false, updateInterval263());
            } else {
                queued263(handlerX, handlerY, handlerZ, false, updateInterval263());
            }
            return;
        }
        if (protocol >= 778) {
            // moveOrInterpolateTo(yRot, xRot): the running target, or the shown position; a new rotation never matches.
            if (eInc > 0) {
                steppedTo(eTx, eTy, eTz, false);
            } else {
                steppedTo(eX, eY, eZ, false);
            }
            return;
        }
        if (protocol < 573) {
            eTx = eServerX / 32.0;
            eTy = eServerY / 32.0;
            eTz = eServerZ / 32.0;
        } else if (protocol < 764 || protocol >= 770 && protocol < 773 || eInc == 0) {
            eTx = eX;
            eTy = eY;
            eTz = eZ;
        }
        eInc = 3;
    }

    private List<double[]> shownTarget;

    /** From now on every flying packet adds where its tick left the target: x, y, z, 1 if the client has it (else 0). */
    public List<double[]> recordShownTarget() {
        shownTarget = new ArrayList<>();
        return shownTarget;
    }

    private long currentFrameTime;
    // Flying hold (movement blink): the held tick packets, and an attack banked in the hold's first tick.
    private final List<WireEvent> heldTickPackets = new ArrayList<>();
    private boolean flyingHolding;
    private boolean bankedAttack;
    private long bankedTick;
    private double bankedEyeX;
    private double bankedEyeY;
    private double bankedEyeZ;
    private long bankedAttacks;
    /** The player neither moves nor turns before this client tick (idle stretch). */
    private long idleUntilTick;
    private long idleSkips;
    private long skippedOnPurpose;
    private double cVx;
    private double cVz;
    private double moveOffset;
    private long moveUntilTick;

    /** Ticks a 1.9+ client sent no flying packet for because it neither moved nor turned. */
    public long idleSkips() {
        return idleSkips;
    }

    /** Attacks a {@link Config#flyingHoldBank} cheat sent at the end of a hold. */
    public long bankedAttacks() {
        return bankedAttacks;
    }

    /** Ticks the {@link Config#skipEvery} cheat left out. */
    public long skippedOnPurpose() {
        return skippedOnPurpose;
    }

    private void aim() {
        if (!eSpawned || clientTick < idleUntilTick) {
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
    /** A 1.9+ player's vertical motion on flat ground after a tick: {@code (0 - 0.08) * 0.98}. */
    private static final double GROUND_MOTION_Y = (0.0D - 0.08D) * 0.98D;

    /**
     * The 1.21.11 item pick on one box ({@code AttackRange.getClosesetHit}, {@code ProjectileUtil.getHitEntitiesAlong}
     * and {@code getManyEntityHitResult}) for a ray of this length: the eye inside the box, the ray's entry into it, or
     * from its entry into the box grown by the margin towards the box's centre. Null when it finds nothing.
     */
    static double[] itemPick(double ex, double ey, double ez, Vec3 look, Aabb real, double length) {
        if (real.contains(ex, ey, ez)) {
            return new double[]{ex, ey, ez};
        }
        double t = Intersections.rayEntryDistance(ex, ey, ez, look.x, look.y, look.z, real);
        if (t <= length) {
            return new double[]{ex + look.x * t, ey + look.y * t, ez + look.z * t};
        }
        Aabb grown = new Aabb().copyFrom(real).expand((double) 0.1F);
        double g = Intersections.rayEntryDistance(ex, ey, ez, look.x, look.y, look.z, grown);
        if (!(g <= length)) {
            return null;
        }
        double qx = ex + look.x * g;
        double qy = ey + look.y * g;
        double qz = ez + look.z * g;
        double dx = 0.5D * (real.minX + real.maxX) - qx;
        double dy = 0.5D * (real.minY + real.maxY) - qy;
        double dz = 0.5D * (real.minZ + real.maxZ) - qz;
        double l = Math.sqrt(dx * dx + dy * dy + dz * dz);
        double u = Intersections.rayEntryDistance(qx, qy, qz, dx / l, dy / l, dz / l, real);
        if (u == Intersections.MISS) {
            return null;
        }
        return new double[]{qx + dx / l * u, qy + dy / l * u, qz + dz / l * u};
    }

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
        int phase = cfg.flyingHoldTicks > 0 && clientTick >= 600 ? (int) (clientTick % cfg.flyingHoldEvery) : -1;
        flyingHolding = phase >= 0 && phase < cfg.flyingHoldTicks;
        boolean firstHeld = flyingHolding && phase == 0;
        if (!flyingHolding && (bankedAttack || !heldTickPackets.isEmpty())) {
            // The hold ends before this tick runs: the held ticks went out a hold late.
            releaseHeldTicks(frameTime);
        }
        if (clientTick == cfg.switchTick) {
            cfg.reach = cfg.switchReach;
            cfg.aimNoiseDeg = cfg.switchAimNoiseDeg;
            cfg.clickChance = cfg.switchClickChance;
        }
        // Mouse-over at tick start: eye at current position, head yaw from the previous tick (up to 1.10; the live yaw
        // from 1.11), live pitch.
        if (eSpawned) {
            double ex = cPosX, ey = cPosY + eyeHeight(), ez = cPosZ;
            Vec3 look = LookVector.variant(Protocols.lookFormula(cfg.protocol), 0,
                    Protocols.picksWithHeadYaw(cfg.protocol) ? headYaw : cYaw, cPitch, new Vec3());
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
            // The box this client ray-traces (a box-moving reach moves only the box, not the position).
            double bX = sX;
            double bZ = sZ;
            if (cfg.boxShift > 0) {
                double mx = eX - ex, mz = eZ - ez;
                double md = Math.sqrt(mx * mx + mz * mz);
                if (md > 1e-6) {
                    bX -= mx / md * cfg.boxShift;
                    bZ -= mz / md * cfg.boxShift;
                }
            }
            double mobHalf = cfg.mobType >= 0 ? clientMobHalfWidth() : 0.0;
            Aabb box = (cfg.mobType >= 0
                    ? new Aabb().set(bX - mobHalf, eY, bZ - mobHalf, bX + mobHalf, eY + clientMobHeight(), bZ + mobHalf)
                    : new Aabb().setPlayer(bX, eY, bZ)).expand(Protocols.pickBorder(cfg.protocol) + cfg.hitboxExpand);
            // 1.21.11+ with an item: ViaVersion's attack range picks first (LocalPlayer.raycastHitResult); when it
            // finds the target, its hit point decides (Minecraft.startAttack), else the normal pick runs.
            double[] itemPoint = null;
            if (Protocols.picksWithItemRange(cfg.protocol) && cfg.holdsItem) {
                Vec3 head = LookVector.variant(Protocols.lookFormula(cfg.protocol), 0, headYaw, cPitch, new Vec3());
                double known = (cfg.moveAccel > 0 ? cVx * head.x + cVz * head.z : 0.0D) + GROUND_MOTION_Y * head.y;
                itemPoint = itemPick(ex, ey, ez, head, box, 3.0D + Math.max(0.0D, known));
            }
            double shift = itemPoint == null ? 0.0D : AttackGeometry.ITEM_MARGIN;
            double d = itemPoint == null ? Intersections.rayEntryDistance(ex, ey, ez, look.x, look.y, look.z, box)
                    : Math.sqrt((itemPoint[0] - ex) * (itemPoint[0] - ex) + (itemPoint[1] - ey) * (itemPoint[1] - ey)
                    + (itemPoint[2] - ez) * (itemPoint[2] - ez));
            boolean far = d > 3.0 + shift && d <= cfg.reach + shift && cfg.farHitChance < 1.0;
            double reach = (eventHolding() ? Math.max(cfg.reach, cfg.holdReach) : cfg.reach) + shift;
            boolean allowed = true;
            if (cfg.smartReach && !(cfg.ackHoldMs > 0 && clientTick >= cfg.ackHoldFromTick)) {
                reach = Math.min(reach, 3.0 + shift);
            } else if (cfg.smartReach) {
                // Only hits the server's model allows: the target as a client that handled every update a hold later
                // shows it (lagX..., interpolated like the real view).
                Aabb old = new Aabb().setPlayer(lagX, lagY, lagZ).expand(Protocols.pickBorder(cfg.protocol));
                allowed = lagSpawned
                        && Intersections.rayEntryDistance(ex, ey, ez, look.x, look.y, look.z, old) <= 3.0
                        && Intersections.pointDistance(ex, ey, ez, old) <= 3.0;
            }
            boolean bank = flyingHolding && cfg.flyingHoldBank;
            if (bank && firstHeld && d <= Math.min(reach, 3.0) && random.nextDouble() < cfg.clickChance) {
                // Banked: sent at the end of the hold, right before the held packets (so it belongs to this tick).
                bankedAttack = true;
                bankedTick = clientTick;
                bankedEyeX = ex;
                bankedEyeY = ey;
                bankedEyeZ = ez;
            } else if (!bank && d <= reach && allowed && d >= cfg.minHitDistance
                    && random.nextDouble() < cfg.clickChance
                    && (!far || random.nextDouble() < cfg.farHitChance)) {
                attacks.add(new TrueAttack(clientTick, d));
                if (Protocols.swingsAfterAttack(cfg.protocol)) {
                    // 1.9+ startAttack: the attack, then its swing.
                    toServerAt(frameTime, (s, n) -> s.clientAttack(n, TARGET_ID));
                    toServerAt(frameTime, (s, n) -> s.clientSwing(n));
                } else {
                    toServerAt(frameTime, (s, n) -> s.clientSwing(n));
                    toServerAt(frameTime, (s, n) -> s.clientAttack(n, TARGET_ID));
                }
            }
            if (!flyingHolding && itemPoint != null && cfg.rightClickChance > 0
                    && Intersections.pointDistance(ex, ey, ez, box) < cfg.interactReach
                    && random.nextDouble() < cfg.rightClickChance) {
                // The item pick's hit point; the click is sent while the box is within the entity reach.
                float hx = (float) (itemPoint[0] - sX);
                float hy = (float) (itemPoint[1] - eY);
                float hz = (float) (itemPoint[2] - sZ);
                toServerAt(frameTime, (s, n) -> s.clientInteractEntity(n, TARGET_ID, true, hx, hy, hz));
                toServerAt(frameTime, (s, n) -> s.clientInteractEntity(n, TARGET_ID, false, 0F, 0F, 0F));
            } else if (!flyingHolding && itemPoint == null && cfg.rightClickChance > 0 && d <= cfg.interactReach
                    && random.nextDouble() < cfg.rightClickChance) {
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
        if (lagInc > 0) {
            lagX += (lagTx - lagX) / lagInc;
            lagY += (lagTy - lagY) / lagInc;
            lagZ += (lagTz - lagZ) / lagInc;
            lagInc--;
        }
        // Entity update: other player interpolation.
        if (cfg.protocol == 777) {
            tick263();
        } else if (cfg.protocol >= 778) {
            steppedTick();
        } else if (eInc > 0) {
            if (cfg.protocol >= 764) {
                // Mth.lerp(1.0 / steps, x, target)
                double f = 1.0 / eInc;
                eX = eX + f * (eTx - eX);
                eY = eY + f * (eTy - eY);
                eZ = eZ + f * (eTz - eZ);
            } else {
                eX += (eTx - eX) / eInc;
                eY += (eTy - eY) / eInc;
                eZ += (eTz - eZ) / eInc;
            }
            eInc--;
        }
        // Own movement (simple random walk), sneak toggles; nothing while idle.
        boolean idle = clientTick < idleUntilTick;
        if (!idle && cfg.idleChance > 0 && random.nextDouble() < cfg.idleChance) {
            // From the next tick on (aim() runs per frame before the ticks): no movement, no turning.
            idleUntilTick = clientTick + 1 + 1 + random.nextInt(cfg.idleTicksMax);
        }
        if (cfg.moveAccel > 0) {
            if (clientTick >= moveUntilTick) {
                moveUntilTick = clientTick + 10 + random.nextInt(21);
                double[] offsets = {0.0, Math.PI, Math.PI / 2, -Math.PI / 2, Math.PI / 4, -Math.PI / 4};
                moveOffset = offsets[random.nextInt(offsets.length)];
            }
            if (!idle) {
                double angle = Math.atan2(eZ - cPosZ, eX - cPosX) + moveOffset;
                double accel = sneaking ? cfg.moveAccel * 0.3 / 1.3 : cfg.moveAccel;
                cVx += Math.cos(angle) * accel * 0.98;
                cVz += Math.sin(angle) * accel * 0.98;
                if (random.nextDouble() < 0.01) {
                    sneaking = !sneaking;
                }
            }
            cPosX += cVx;
            cPosZ += cVz;
            cVx *= 0.546;
            cVz *= 0.546;
        } else if (!idle) {
            cPosX += (random.nextDouble() - 0.5) * 0.15;
            cPosZ += (random.nextDouble() - 0.5) * 0.15;
            if (random.nextDouble() < 0.03) {
                sneaking = !sneaking;
            }
        }
        if (sneaking != sentSneaking) {
            final int action = sneaking ? ConnectionEvents.ACTION_START_SNEAKING : ConnectionEvents.ACTION_STOP_SNEAKING;
            tickPacket(frameTime, (s, n) -> s.clientEntityAction(n, action));
            sentSneaking = sneaking;
        }
        headYaw = cYaw;
        // onUpdateWalkingPlayer send rules.
        double mx = cPosX - lastSentX, my = cPosY - lastSentY, mz = cPosZ - lastSentZ;
        boolean sendPos = Double.isNaN(lastSentX)
                || mx * mx + my * my + mz * mz > Protocols.movementThresholdSquared(cfg.protocol)
                || positionTicks >= 20;
        boolean sendLook = cYaw != lastSentYaw || cPitch != lastSentPitch;
        final double px = cPosX, py = cPosY, pz = cPosZ;
        final float yaw = cYaw, pitch = cPitch;
        final boolean fPos = sendPos, fLook = sendLook;
        if (cfg.skipEvery > 0 && clientTick % cfg.skipEvery == 0 && Protocols.skipsTicks(cfg.protocol, cfg.tickEnd)) {
            // The cheat leaves this tick's packet out; the next one carries its movement and rotation.
            positionTicks++;
            skippedOnPurpose++;
            return;
        }
        if (sendPos || sendLook || !Protocols.skipsTicks(cfg.protocol, cfg.tickEnd)) {
            tickPacket(frameTime, (s, n) -> s.clientFlying(n, fPos, px, py, pz, fLook, yaw, pitch, true));
            if (shownTarget != null) {
                shownTarget.add(new double[]{eX, eY, eZ, eSpawned ? 1.0D : 0.0D});
            }
        } else {
            idleSkips++;
        }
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

    /** A packet of the client's tick: sent now, or held while a flying hold runs. */
    private void tickPacket(long frameTime, WireEvent e) {
        if (flyingHolding) {
            heldTickPackets.add(e);
        } else {
            toServerAt(frameTime, e);
        }
    }

    /**
     * End of a flying hold: a banked attack, then every held packet in order. Its distance is how far the target the
     * client shows now is from the eye it attacked with (nearest point): the backtrack the hold gave the hit.
     */
    private void releaseHeldTicks(long frameTime) {
        if (bankedAttack && eSpawned) {
            Aabb now = new Aabb().setPlayer(eX, eY, eZ).expand(Protocols.pickBorder(cfg.protocol));
            attacks.add(new TrueAttack(bankedTick,
                    Intersections.pointDistance(bankedEyeX, bankedEyeY, bankedEyeZ, now)));
            bankedAttacks++;
            toServerAt(frameTime, (s, n) -> s.clientSwing(n));
            toServerAt(frameTime, (s, n) -> s.clientAttack(n, TARGET_ID));
        }
        bankedAttack = false;
        for (WireEvent e : heldTickPackets) {
            toServerAt(frameTime, e);
        }
        heldTickPackets.clear();
    }

    private double eyeHeight() {
        return sneaking ? Protocols.sneakEyeHeight(cfg.protocol) : (double) 1.62F;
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
