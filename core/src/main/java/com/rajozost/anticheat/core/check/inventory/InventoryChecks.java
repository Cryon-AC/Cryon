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
 *
 * <p>InventoryWalkD (sprinting into a window): opening a screen releases every key, and with it open
 * {@code MovementInputFromOptions} reads forward 0, so {@code onLivingUpdate} stops the sprint
 * ({@code moveForward < 0.8}) in the first world tick with the screen and {@code onUpdateWalkingPlayer} sends
 * {@code C0B STOP_SPRINTING} before that tick's flying packet; it cannot start again while the screen stays. A window
 * click ({@code C0E}) or close ({@code C0D}) sent while the window was certainly open at the previous tick-ending
 * flying packet and the last {@code C0B} still says sprinting is an InvMove that keeps the keys. Sneaking is not
 * counted: the toggle-sneak mods of legit 1.8.9 clients set {@code MovementInput.sneak} themselves, with a screen open
 * too. The first tick of a window is not judged (a server window can open and be clicked before the tick's world
 * update), nor riding, nor 1.13+ clients (they keep a sprint without input while swimming along the ground). Exact;
 * each failure adds 2.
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
    private final SubCheck d = new SubCheck(CheckType.INVENTORY_WALK_D);
    private long sprintClicksJudged;
    /**
     * The window was certainly open at the last tick-ending flying packet and no server window was written since (a
     * screen the client closed without a packet, as in a portal, must not arm the first tick of a new server window).
     */
    private boolean sprintArmed;

    public InventoryChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        SelfState self = player.self();
        boolean pending = player.latency().ackedSequence() < player.serverMotionSeq();
        ticksSinceMotion = pending ? 0 : Math.min(MOTION_GRACE_TICKS, ticksSinceMotion + 1);

        // Not a click that was in flight when the server closed the window (S2E, S07): the client sends no C0D for that
        // close, so nothing would end the window again.
        int open = player.windowCertainlyOpen() ? player.openWindow() : -1;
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

    @Override
    public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
        sprintArmed = false;
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        judgeSprint(player, "clicked in");
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        if (!fromServer) {
            closedThisTick = true;
            judgeSprint(player, "closed");
        }
    }

    /**
     * InventoryWalkD: a click or close while the window was certainly open at the previous tick-ending flying packet
     * ({@link #sprintArmed}, so a world tick ran with the screen) and the last {@code C0B} still says sprinting.
     */
    private void judgeSprint(PlayerContext player, String what) {
        if (!sprintArmed || player.selfPossiblyRiding() || Protocols.swims(player.protocol())) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.INVENTORY_WALK_D);
        if (!s.enabled) {
            return;
        }
        sprintClicksJudged++;
        if (!player.self().sprintKnown() || !player.self().sprinting()) {
            d.pass(s);
            return;
        }
        int open = player.openWindow();
        d.failWeighted(player, s, sink, 2.0D, 1.0D, String.format("%s %s while still sprinting (a screen releases the"
                + " keys in its first tick)", what, open == 0 ? "the inventory" : open < 0 ? "a window"
                : "window " + open));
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
        sprintArmed = open;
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

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.INVENTORY_WALK_A || type == CheckType.INVENTORY_WALK_B
                || type == CheckType.INVENTORY_WALK_D;
    }

    public long failuresD() {
        return d.failures();
    }

    public int violationsD() {
        return d.violations();
    }

    public double bufferD() {
        return d.buffer();
    }

    /** Window clicks and closes InventoryWalkD judged (window certainly open since the last tick, sprint known). */
    public long sprintClicksJudged() {
        return sprintClicksJudged;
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
