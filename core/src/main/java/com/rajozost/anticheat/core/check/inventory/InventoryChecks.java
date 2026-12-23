package com.rajozost.anticheat.core.check.inventory;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.TickSpans;

import java.util.function.Supplier;

/**
 * InventoryWalk: moving with a window proven open on the client, which releases the keys and the mouse. See
 * {@code docs/checks/inventory.md}.
 * <ul>
 *   <li>A: {@code margin} ticks of at least {@link #MIN_SPEED} blocks that keep more than {@link #MAX_KEPT} of the speed;
 *       friction alone takes 9 %. Swimming 1.13+ clients keep more ({@link #SWIM_KEPT}, {@link #CURRENT})</li>
 *   <li>B: any turn. After a failure the window must be proven again (a portal closes it without a packet)</li>
 *   <li>D: a window click or close while still sprinting; not 1.13+, which sprint on while they swim</li>
 * </ul>
 * A client that skips idle ticks is judged only in spans proven one tick ({@link TickSpans}).
 */
public final class InventoryChecks extends CheckFamily implements PlayerContext.TickListener,
        PlayerContext.WindowListener {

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

    private final SubCheck a = sub(CheckType.INVENTORY_WALK_A);
    private final TickSpans spans = new TickSpans();
    /** A client close ({@code C0D}) arrived since the previous flying packet. */
    private boolean closedThisTick;

    private boolean openLastTick;
    private boolean turnArmed;
    private boolean rotationKnown;
    private float lastYaw;
    private float lastPitch;
    private final SubCheck b = sub(CheckType.INVENTORY_WALK_B);
    private long turnTicksJudged;
    private final SubCheck d = sub(CheckType.INVENTORY_WALK_D);
    private long sprintClicksJudged;
    /**
     * The window was certainly open at the last tick-ending flying packet and no server window was written since (a
     * screen the client closed without a packet, as in a portal, must not arm the first tick of a new server window).
     */
    private boolean sprintArmed;

    public InventoryChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.INVENTORY_WALK_A, CheckType.INVENTORY_WALK_B, CheckType.INVENTORY_WALK_D);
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
        CheckSettings s = settings(CheckType.INVENTORY_WALK_D);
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
            CheckSettings s = settings(CheckType.INVENTORY_WALK_B);
            if (s.enabled && (dYaw > s.margin || dPitch > s.margin)) {
                turnArmed = false;
                b.failWeighted(player, s, sink, 2.0D, Math.max(dYaw, dPitch), String.format(
                        "turned %.2f/%.2f degrees with %s open", dYaw, dPitch,
                        player.openWindow() == 0 ? "the inventory" : "window " + player.openWindow()));
            }
        }
        if (!open && openLastTick) {
            CheckSettings s = settings(CheckType.INVENTORY_WALK_B);
            b.pass(s);
        }
        openLastTick = open;
        sprintArmed = open;
        lastYaw = yaw;
        lastPitch = pitch;
        rotationKnown = true;
    }

    private void judge(PlayerContext player, double speed) {
        CheckSettings s = settings(CheckType.INVENTORY_WALK_A);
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
                CheckSettings s = settings(CheckType.INVENTORY_WALK_A);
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
