package com.rajozost.anticheat.core.check.inventory;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.TickSpans;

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
 * AutoArmor/AutoPot that turn the camera while a window is open. A tick with a client close ({@code C0D}) is not
 * judged either: the screen was off between the close and a reopen proven in the same tick (a 1.13+ client handles
 * both in GLFW callbacks between ticks, and a client that skips idle ticks may send no flying packet for the close's
 * tick).
 *
 * <p>1.9+ clients (ViaVersion): a screen releases the keys and the mouse as in 1.8.9 ({@code setScreen}:
 * {@code KeyMapping.releaseAll}; {@code MouseHandler.turnPlayer} only while the mouse is grabbed). A 1.13+ client that
 * swims along the ground keeps its sprint without input, and sprinting in water keeps 0.9 of the speed while a current
 * adds up to 0.014 ({@link Protocols#swims}): its walking tick must be faster than that coast too
 * ({@link #SWIM_KEPT}, {@link #CURRENT}). A client that skips idle ticks ({@link PlayerContext#skipsTicks}) may send
 * one position for several ticks: InventoryWalkA judges only ticks whose span and the previous one's are proven one
 * tick ({@link TickSpans}).
 */
public final class InventoryChecks implements PlayerContext.TickListener, PlayerContext.WindowListener {

    /** Blocks per tick: sneaking is 0.065, a push from water or another player stays below about 0.1. */
    static final double MIN_SPEED = 0.15D;
    /** Air friction keeps 0.91 of the speed; a little more is allowed for rounding of the sent positions. */
    static final double MAX_KEPT = 0.92D;
    /** 1.13+ {@code travel}: horizontal friction of a player that sprints in water. */
    static final double SWIM_KEPT = 0.9D;
    /** 1.13+ {@code updateFluidHeightAndDoFluidPushing}: a current adds at most 0.014 a tick; rounded up. */
    static final double CURRENT = 0.015D;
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

    private final SubCheck a = new SubCheck(CheckType.INVENTORY_WALK_A);
    private final TickSpans spans = new TickSpans();
    /** A client close ({@code C0D}) arrived since the previous flying packet. */
    private boolean closedThisTick;

    private boolean openLastTick;
    private boolean turnArmed;
    private boolean rotationKnown;
    private float lastYaw;
    private float lastPitch;
    private final SubCheck b = new SubCheck(CheckType.INVENTORY_WALK_B);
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

        boolean oneTick = spans.next(player);
        double speed = Double.NaN;
        if (self.hasPosition() && self.positionExact()) {
            if (hasPrevious && oneTick) {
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
                && speed >= MIN_SPEED && speed > previousSpeed * MAX_KEPT
                && (!Protocols.swims(player.protocol()) || speed > previousSpeed * SWIM_KEPT + CURRENT)) {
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
        boolean closed = closedThisTick;
        closedThisTick = false;
        if (open && openLastTick && turnArmed && rotationKnown && !closed && !player.rotationForcedThisTick()
                && !player.selfPossiblyRiding()) {
            turnTicksJudged++;
            float dYaw = Math.abs(yaw - lastYaw);
            float dPitch = Math.abs(pitch - lastPitch);
            CheckSettings s = config.get().get(CheckType.INVENTORY_WALK_B);
            if (s.enabled && (dYaw > s.margin || dPitch > s.margin)) {
                turnArmed = false;
                b.failWeighted(player, s, sink, 2.0D, Math.max(dYaw, dPitch), String.format(
                        "turned %.2f/%.2f degrees with %s open", dYaw, dPitch,
                        player.openWindow() == 0 ? "the inventory" : "window " + player.openWindow()));
            }
        }
        if (!open && openLastTick) {
            CheckSettings s = config.get().get(CheckType.INVENTORY_WALK_B);
            b.pass(s);
        }
        openLastTick = open;
        lastYaw = yaw;
        lastPitch = pitch;
        rotationKnown = true;
    }

    private void judge(PlayerContext player, double speed) {
        CheckSettings s = config.get().get(CheckType.INVENTORY_WALK_A);
        if (!s.enabled || walkingTicks < Math.max(1, (int) s.margin) || walkingTicks < nextFailAt) {
            return;
        }
        nextFailAt = walkingTicks + REPEAT_TICKS;
        windowFailed = true;
        double weight = 1.0D + Math.min(1.0D, (speed - MIN_SPEED) / MIN_SPEED);
        a.failWeighted(player, s, sink, weight, speed, String.format("%d ticks walking with %s open, %.2f blocks/tick",
                walkingTicks, window == 0 ? "the inventory" : "window " + window, speed));
    }

    private void endWindow(int open) {
        if (window >= 0) {
            windowsJudged++;
            if (!windowFailed) {
                CheckSettings s = config.get().get(CheckType.INVENTORY_WALK_A);
                a.pass(s);
            }
        }
        window = open;
        walkingTicks = 0;
        nextFailAt = 0;
        windowFailed = false;
    }

    @Override
    public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        if (!fromServer) {
            closedThisTick = true;
        }
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.INVENTORY_WALK_A || type == CheckType.INVENTORY_WALK_B;
    }

    public double bufferB() {
        return b.buffer();
    }

    public int violationsB() {
        return b.violations();
    }

    public long failuresB() {
        return b.failures();
    }

    /** Ticks InventoryWalkB judged (a proven window on screen for the whole tick). */
    public long turnTicksJudged() {
        return turnTicksJudged;
    }

    public double buffer() {
        return a.buffer();
    }

    public int violations() {
        return a.violations();
    }

    public long failures() {
        return a.failures();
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
