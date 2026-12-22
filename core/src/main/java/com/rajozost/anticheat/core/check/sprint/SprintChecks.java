package com.rajozost.anticheat.core.check.sprint;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * SprintA for 1.21.2+ clients whose keys are reported ({@code PlayerContext.inputKeys}, read before ViaVersion), the
 * version branch that needs no movement engine (1.8.9's is in {@code PredictionChecks}). Decompiled 1.21.11
 * {@code LocalPlayer.aiStep}: after the tick's keys are read, a sprinting player that is not swimming stops when it has
 * no forward impulse ({@code shouldStopRunSprinting}: forward without backward) or cannot sprint (food 6 or less without
 * flight, {@code isSprintingPossible}), and a swimming one stops on the food rule too ({@code shouldStopSwimSprinting}).
 * The stop is sent in the same tick, right before its movement packet ({@code sendIsSprintingIfNeeded}), after the
 * keys ({@code LocalPlayer.tick}). So a tick that ends sprinting (the last {@code C0B}) with the keys of that tick
 * lacking the forward impulse is OmniSprint, unless the client may swim: water anywhere in the box it moved through, as
 * the server has it settled ({@link MotionView#clear}, judged on the main thread). With food certainly 6 or less (the
 * client processed the {@code S06} before the tick; it never changes its food itself) any sprinting tick fails.
 * <p>
 * Riding, a possible flight, teleports, respawns and a sprint state never sent are not judged. Each failure weighs 1;
 * a sprinting tick with the forward key passes.
 */
public final class SprintChecks implements PlayerContext.TickListener, PlayerContext.HealthListener {

    /** {@code isSprintingPossible}: food above this. */
    static final int SPRINT_FOOD = 6;
    /** Candidates kept for the main thread; more are dropped (oldest first). */
    static final int MAX_QUEUED = 16;
    static final double HALF_WIDTH = 0.3D;
    static final double HEIGHT = 1.8D;
    static final double MARGIN = 0.05D;
    static final byte OMNI = 1;
    static final byte HUNGRY = 2;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    // Network thread.
    private boolean prevKnown;
    private double prevX;
    private double prevY;
    private double prevZ;
    private long teleports;
    private int respawns;
    /** The food the client certainly has, and the last S06 it may not have processed yet. */
    private int foodConfirmed = 20;
    private int foodPending;
    private int foodPendingMax;
    private long foodSeq = -1L;
    private int foodRespawns;

    // Shared, under the lock: candidates and passes for the main thread.
    private final Object lock = new Object();
    private final double[] boxes = new double[MAX_QUEUED * 6];
    private final long[] acked = new long[MAX_QUEUED];
    private final byte[] kinds = new byte[MAX_QUEUED];
    private final int[] values = new int[MAX_QUEUED];
    private int head;
    private int size;
    private long queuedPasses;
    private UUID uuid;
    private String name;
    private long pingNanos;

    // Main thread.
    private final SubCheck sprintA = new SubCheck(CheckType.SPRINT_A);
    private final double[] box = new double[6];
    private long judged;
    private long omniTicks;
    private long hungryTicks;

    public SprintChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    // ---- network thread ----------------------------------------------------------------------------------------

    @Override
    public void onHealth(PlayerContext player, float health, int food, long nanos) {
        if (!player.inputReported()) {
            return;
        }
        newEntity(player);
        settleFood(player.latency().ackedSequence());
        foodPendingMax = foodSeq >= 0L ? Math.max(foodPendingMax, food) : food;
        foodPending = food;
        foodSeq = player.latency().sentSequence();
    }

    /** A new player entity starts with 20 food; the server's S06 for it follows the respawn. */
    private void newEntity(PlayerContext player) {
        int lives = player.respawns();
        if (lives != foodRespawns) {
            foodRespawns = lives;
            foodConfirmed = 20;
            foodSeq = -1L;
        }
    }

    private void settleFood(long ackedSeq) {
        if (foodSeq >= 0L && ackedSeq > foodSeq) {
            foodConfirmed = foodPending;
            foodSeq = -1L;
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (!player.inputReported()) {
            return;
        }
        newEntity(player);
        long ackedSeq = player.latency().ackedSequence();
        settleFood(ackedSeq);
        long answers = player.teleportAnswers();
        int lives = player.respawns();
        boolean moved = answers != teleports || lives != respawns;
        teleports = answers;
        respawns = lives;
        SelfState self = player.self();
        // A player whose world still loads has the old one's sprint and does not tick, so it does not end it either.
        if (moved || !self.hasPosition() || player.pendingTeleports() > 0 || player.loadingWorld()
                || player.riding().riding(player.selfEntityId())) {
            prevKnown = false;
            return;
        }
        double x = self.x();
        double y = self.y();
        double z = self.z();
        boolean judge = prevKnown && self.sprintKnown() && self.sprinting() && config.get().get(CheckType.SPRINT_A).enabled;
        double px = prevX;
        double py = prevY;
        double pz = prevZ;
        prevKnown = true;
        prevX = x;
        prevY = y;
        prevZ = z;
        if (!judge) {
            return;
        }
        int keys = player.inputKeys();
        boolean hungry = foodConfirmed <= SPRINT_FOOD && (foodSeq < 0L || foodPendingMax <= SPRINT_FOOD)
                && !player.possiblyMayFly();
        if (hungry) {
            enqueue(player, HUNGRY, foodConfirmed, px, py, pz, x, y, z, ackedSeq);
        } else if (InputKeys.forward(keys) <= 0) {
            enqueue(player, OMNI, keys, px, py, pz, x, y, z, ackedSeq);
        } else {
            synchronized (lock) {
                queuedPasses++;
            }
        }
    }

    private void enqueue(PlayerContext player, byte kind, int value, double px, double py, double pz, double x,
                         double y, double z, long ackedSeq) {
        synchronized (lock) {
            if (size == MAX_QUEUED) {
                head = (head + 1) % MAX_QUEUED;
                size--;
            }
            int i = (head + size) % MAX_QUEUED;
            int b = i * 6;
            boxes[b] = Math.min(px, x) - HALF_WIDTH - MARGIN;
            boxes[b + 1] = Math.min(py, y) + Protocols.insideMargin(player.protocol());
            boxes[b + 2] = Math.min(pz, z) - HALF_WIDTH - MARGIN;
            boxes[b + 3] = Math.max(px, x) + HALF_WIDTH + MARGIN;
            boxes[b + 4] = Math.max(py, y) + HEIGHT + MARGIN;
            boxes[b + 5] = Math.max(pz, z) + HALF_WIDTH + MARGIN;
            acked[i] = ackedSeq;
            kinds[i] = kind;
            values[i] = value;
            size++;
            uuid = player.uuid();
            name = player.name();
            pingNanos = player.latency().medianRttNanos();
        }
    }

    // ---- main thread -------------------------------------------------------------------------------------------

    /** Judges the queued ticks against the blocks around the player. Main thread (or the replay thread). */
    public void drain(MotionView view) {
        CheckSettings s = config.get().get(CheckType.SPRINT_A);
        long passes;
        synchronized (lock) {
            passes = queuedPasses;
            queuedPasses = 0L;
        }
        if (passes > 0L && s.enabled) {
            judged += passes;
            sprintA.pass(s, passes);
        }
        while (true) {
            byte kind;
            int value;
            long ackedSeq;
            UUID id;
            String who;
            long ping;
            synchronized (lock) {
                if (size == 0) {
                    return;
                }
                int b = head * 6;
                System.arraycopy(boxes, b, box, 0, 6);
                kind = kinds[head];
                value = values[head];
                ackedSeq = acked[head];
                head = (head + 1) % MAX_QUEUED;
                size--;
                id = uuid;
                who = name;
                ping = pingNanos;
            }
            if (!s.enabled) {
                continue;
            }
            String detail;
            if (kind == HUNGRY) {
                hungryTicks++;
                detail = String.format(Locale.ROOT, "sprinting with food %d (1.21 stops the sprint at %d or less)",
                        value, SPRINT_FOOD);
            } else {
                if (!view.clear(box[0], box[1], box[2], box[3], box[4], box[5], ackedSeq)) {
                    // Water (swimming keeps the sprint) or a block that may explain it: neither pass nor fail.
                    continue;
                }
                omniTicks++;
                detail = "sprinting with keys " + InputKeys.names(value) + " (no forward impulse) out of water; 1.21"
                        + " stops the sprint in the same tick";
            }
            judged++;
            sprintA.failWeighted(id, who, ping, s, sink, 1.0D, 1.0D, detail);
        }
    }

    public boolean hasQueued() {
        synchronized (lock) {
            return size > 0 || queuedPasses > 0L;
        }
    }

    /** Sprinting ticks judged. */
    public long judged() {
        return judged;
    }

    /** Of them, without the forward impulse out of water. */
    public long omniTicks() {
        return omniTicks;
    }

    /** Of them, with food certainly 6 or less. */
    public long hungryTicks() {
        return hungryTicks;
    }

    public long failures() {
        return sprintA.failures();
    }

    public int violations() {
        return sprintA.violations();
    }

    public double buffer() {
        return sprintA.buffer();
    }
}
