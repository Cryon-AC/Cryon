package com.rajozost.anticheat.core.check.inventory;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.SelfState;

import java.util.function.Supplier;

/**
 * InventoryWalkA (moving with a window open) for one player. See {@code docs/checks/inventory.md}.
 *
 * <p>While a window is open, a 1.8.9 client reads no movement keys: {@code displayGuiScreen} releases every key binding
 * and key presses go to the screen. The player only coasts, and friction takes at least 9 % of the horizontal speed
 * every tick (0.91 in air, less on any ground). A tick with the window proven open on the client (C16 or a click) in
 * which the player moves at least {@link #MIN_SPEED} blocks and keeps more than {@link #MAX_KEPT} of the previous
 * tick's speed is a walking tick; {@code margin} walking ticks in one window fail it, then every further
 * {@link #REPEAT_TICKS}. Ticks until a server velocity, explosion or teleport has been applied, and
 * {@link #MOTION_GRACE_TICKS} after, are not judged.
 *
 * <p>InventoryWalkB (turning with a window open): {@code displayGuiScreen} calls {@code setIngameNotInFocus}, and
 * {@code EntityRenderer.updateCameraAndRender} turns the player with the mouse only while {@code inGameHasFocus}. A
 * window certainly open (proof sent after the last server close) at the end of the previous tick and still open at
 * this one was on screen for every frame in between, so this tick's rotation must equal the previous one. The proof's
 * own tick is never judged (the frames before it may have turned). Not judged when the client may have applied a
 * server rotation (S08, respawn) or may be riding. After a failure the window must be proven again (a screen closed
 * without a packet, such as by a portal, fails at most once). Catches InvMove with arrow-key rotation and auras or
 * AutoArmor/AutoPot that turn the camera while a window is open.
 */
public final class InventoryChecks implements PlayerContext.TickListener {

    /** Blocks per tick: sneaking is 0.065, a push from water or another player stays below about 0.1. */
    static final double MIN_SPEED = 0.15D;
    /** Air friction keeps 0.91 of the speed; a little more is allowed for rounding of the sent positions. */
    static final double MAX_KEPT = 0.92D;
    static final int MOTION_GRACE_TICKS = 20;
    static final int REPEAT_TICKS = 10;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    private boolean hasPrevious;
    private double previousX;
    private double previousZ;
    private double previousSpeed = Double.NaN;
    private int window = -1;
    private int walkingTicks;
    private int nextFailAt;
    private int ticksSinceMotion = MOTION_GRACE_TICKS;
    private boolean windowFailed;
    private long windowsJudged;
    private int maxWalkingTicks;

    private double buffer;
    private int violations;
    private long failures;

    private boolean openLastTick;
    private boolean turnArmed;
    private boolean rotationKnown;
    private float lastYaw;
    private float lastPitch;
    private double bufferB;
    private int violationsB;
    private long failuresB;
    private long turnTicksJudged;

    public InventoryChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        SelfState self = player.self();
        boolean pending = player.latency().ackedSequence() < player.serverMotionSeq();
        ticksSinceMotion = pending ? 0 : Math.min(MOTION_GRACE_TICKS, ticksSinceMotion + 1);

        int open = player.windowProven() ? player.openWindow() : -1;
        if (open != window) {
            endWindow(open);
        }

        double speed = Double.NaN;
        if (self.hasPosition() && self.positionExact()) {
            if (hasPrevious) {
                double dx = self.x() - previousX;
                double dz = self.z() - previousZ;
                speed = Math.sqrt(dx * dx + dz * dz);
            }
            previousX = self.x();
            previousZ = self.z();
            hasPrevious = true;
        } else {
            hasPrevious = false;
        }

        if (window >= 0 && !Double.isNaN(speed) && !Double.isNaN(previousSpeed)
                && ticksSinceMotion >= MOTION_GRACE_TICKS
                && !player.riding().possiblyRiding(player.selfEntityId(), player.latency().ackedSequence())
                && speed >= MIN_SPEED && speed > previousSpeed * MAX_KEPT) {
            walkingTicks++;
            maxWalkingTicks = Math.max(maxWalkingTicks, walkingTicks);
            judge(player, speed);
        }
        previousSpeed = speed;
        judgeTurn(player);
    }

    /** InventoryWalkB: a rotation change in a tick a proven window was on screen for its whole span. */
    private void judgeTurn(PlayerContext player) {
        boolean open = player.windowCertainlyOpen();
        if (player.windowProofsThisTick() > 0) {
            turnArmed = true;
        }
        float yaw = player.self().yaw();
        float pitch = player.self().pitch();
        if (open && openLastTick && turnArmed && rotationKnown && !player.rotationForcedThisTick()
                && !player.selfPossiblyRiding()) {
            turnTicksJudged++;
            float dYaw = Math.abs(yaw - lastYaw);
            float dPitch = Math.abs(pitch - lastPitch);
            CheckSettings s = config.get().get(CheckType.INVENTORY_WALK_B);
            if (s.enabled && (dYaw > s.margin || dPitch > s.margin)) {
                turnArmed = false;
                failuresB++;
                buffer(player, s, dYaw, dPitch);
            }
        }
        if (!open && openLastTick) {
            CheckSettings s = config.get().get(CheckType.INVENTORY_WALK_B);
            bufferB = Math.max(0.0D, bufferB - s.decay);
        }
        openLastTick = open;
        lastYaw = yaw;
        lastPitch = pitch;
        rotationKnown = true;
    }

    private void buffer(PlayerContext player, CheckSettings s, float dYaw, float dPitch) {
        bufferB = Math.min(2.0D * s.threshold, bufferB + 2.0D);
        boolean confirmed = bufferB >= s.threshold;
        if (confirmed) {
            violationsB++;
        }
        sink.onViolation(new Violation(CheckType.INVENTORY_WALK_B, player.uuid(), player.name(), (int) failuresB,
                confirmed, bufferB, Math.max(dYaw, dPitch), String.format("turned %.2f/%.2f degrees with %s open",
                dYaw, dPitch, player.openWindow() == 0 ? "the inventory" : "window " + player.openWindow()),
                player.latency().medianRttNanos()));
    }

    private void judge(PlayerContext player, double speed) {
        CheckSettings s = config.get().get(CheckType.INVENTORY_WALK_A);
        if (!s.enabled || walkingTicks < Math.max(1, (int) s.margin) || walkingTicks < nextFailAt) {
            return;
        }
        nextFailAt = walkingTicks + REPEAT_TICKS;
        windowFailed = true;
        failures++;
        double weight = 1.0D + Math.min(1.0D, (speed - MIN_SPEED) / MIN_SPEED);
        buffer = Math.min(2.0D * s.threshold, buffer + weight);
        boolean confirmed = buffer >= s.threshold;
        if (confirmed) {
            violations++;
        }
        sink.onViolation(new Violation(CheckType.INVENTORY_WALK_A, player.uuid(), player.name(), (int) failures,
                confirmed, buffer, speed, String.format("%d ticks walking with %s open, %.2f blocks/tick",
                walkingTicks, window == 0 ? "the inventory" : "window " + window, speed),
                player.latency().medianRttNanos()));
    }

    private void endWindow(int open) {
        if (window >= 0) {
            windowsJudged++;
            if (!windowFailed) {
                CheckSettings s = config.get().get(CheckType.INVENTORY_WALK_A);
                buffer = Math.max(0.0D, buffer - s.decay);
            }
        }
        window = open;
        walkingTicks = 0;
        nextFailAt = 0;
        windowFailed = false;
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.INVENTORY_WALK_A || type == CheckType.INVENTORY_WALK_B;
    }

    public double bufferB() {
        return bufferB;
    }

    public int violationsB() {
        return violationsB;
    }

    public long failuresB() {
        return failuresB;
    }

    /** Ticks InventoryWalkB judged (a proven window on screen for the whole tick). */
    public long turnTicksJudged() {
        return turnTicksJudged;
    }

    public double buffer() {
        return buffer;
    }

    public int violations() {
        return violations;
    }

    public long failures() {
        return failures;
    }

    /** Windows that were open and have closed. */
    public long windowsJudged() {
        return windowsJudged;
    }

    /** Most walking ticks in one window. */
    public int maxWalkingTicks() {
        return maxWalkingTicks;
    }
}
