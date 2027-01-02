package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.util.Angles;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.Consumer;

/**
 * When KillAuraP may show something, and where. The moment: the player has not clicked for a while, could hit by now,
 * turns slowly and looks past everybody near. The place: under its crosshair as it will be when the client reads it.
 * O(players around) in a tick after a quiet time, no allocation.
 */
final class TrapMoment implements Consumer<TrackedPlayer> {

    /** Fewest ticks without a click, on either button; more until a weapon that charges is ready. */
    private static final int QUIET = 5;
    /** Nobody plays who has not clicked for a minute. */
    private static final int AWAY = 1200;
    /** Whoever is this near must be well beside the look: turning onto them, it is not in the way of a hit. */
    private static final double NEAR = 5.0D;
    private static final double BESIDE = Math.cos(Math.toRadians(40.0D));
    /** The most the crosshair may turn in a tick, in degrees. */
    private static final double CALM = 8.0D;
    /** Steeper, it would stand in the player's own way. */
    private static final double STEEPEST = 35.0D;
    /** From the eye to its middle half-way through its time, and that time: in reach at first, never touched at last. */
    private static final double AHEAD = 2.6D;
    private static final double LEAST = 2.2D;
    private static final double MOST = 3.1D;
    private static final double HALF_TIME = 2.0D;
    /** Walked evenly: within this of the tick before, in blocks, for so many ticks. */
    private static final double EVEN = 0.08D;
    private static final int STEADY = 3;
    /** Blocks a tick, along the ground: faster, it may reach the one it is shown while a slow line still holds it. */
    private static final double FASTEST = 0.45D;
    /** A client pushes its player away from another this near. */
    private static final double TOUCHES = 0.8D;
    private static final double HALF_HEIGHT = 0.9D;
    /** The longest way to the client and back it is aimed for, in ticks. */
    private static final double FARTHEST = 7.0D;
    private static final double TICK_NANOS = 50_000_000D;

    private int quiet;
    /** Where the player was and looked when the last tick ended; {@code known}: and it may be compared with. */
    private double lastX;
    private double lastZ;
    private float lastYaw;
    private float lastPitch;
    private boolean known;
    /** How far it went and turned in that tick. */
    private double wentX;
    private double wentZ;
    private double turned;
    private int steady;

    private boolean past;
    private double x;
    private double z;
    private double lookX;
    private double lookZ;
    private final double[] place = new double[3];

    /** The player did something with either hand. */
    void busy() {
        quiet = 0;
    }

    /** Ends a tick; true if the moment fits. */
    boolean fits(PlayerContext player) {
        SelfState self = player.self();
        double beforeX = wentX;
        double beforeZ = wentZ;
        wentX = known ? self.x() - lastX : 0D;
        wentZ = known ? self.z() - lastZ : 0D;
        steady = known && Math.abs(wentX - beforeX) <= EVEN && Math.abs(wentZ - beforeZ) <= EVEN ? steady + 1 : 0;
        turned = known ? Angles.wrap((double) self.yaw() - (double) lastYaw) : 0D;
        past = quiet >= QUIET && pastEverybody(player, self);
        return past && steady >= STEADY && quiet >= ready(player) && quiet <= AWAY && later(player) <= FARTHEST
                && calm(player, self);
    }

    /**
     * The last tick ended a quiet time, with a look past everybody: a click now is at nobody, or at what it was shown.
     */
    boolean past() {
        return past;
    }

    /** After {@link #fits}: this tick is the last one now. */
    void endTick(PlayerContext player) {
        SelfState self = player.self();
        known = self.hasPosition() && self.hasLook() && !player.rotationForcedThisTick();
        lastX = self.x();
        lastZ = self.z();
        lastYaw = self.yaw();
        lastPitch = self.pitch();
        quiet++;
    }

    /** Ticks without a click after which a module hits what it is shown. */
    private static int ready(PlayerContext player) {
        ModernSelf self = player.modernSelf();
        if (self == null) {
            return QUIET;
        }
        double speed = self.attribute(ConnectionEvents.ATTRIBUTE_ATTACK_SPEED).low();
        return (int) Math.max(QUIET, Math.min(1000D, Math.ceil(20D / Math.max(0.01D, speed)) + 1D));
    }

    private boolean calm(PlayerContext player, SelfState self) {
        return !player.rotationForcedThisTick() && player.spans().tickGap() == 0
                && Math.abs(turned) <= CALM && Math.abs(self.pitch() - lastPitch) <= CALM
                && Math.abs(self.pitch()) <= STEEPEST
                && !player.selfPossiblyRiding() && !player.window().certainlyOpen() && !player.digs().digging()
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)
                && wentX * wentX + wentZ * wentZ <= FASTEST * FASTEST;
    }

    private boolean pastEverybody(PlayerContext player, SelfState self) {
        double yaw = Math.toRadians(self.yaw());
        x = self.x();
        z = self.z();
        lookX = -Math.sin(yaw);
        lookZ = Math.cos(yaw);
        past = true;
        player.entities().forEach(this);
        if (past) {
            player.mobs().forEach(this);
        }
        return past;
    }

    @Override
    public void accept(TrackedPlayer other) {
        boolean shown = other.branchCount() > 0;
        double dx = (shown ? other.branchX(0) : other.serverX()) - x;
        double dz = (shown ? other.branchZ(0) : other.serverZ()) - z;
        double far = dx * dx + dz * dz;
        past &= far > NEAR * NEAR || dx * lookX + dz * lookZ < BESIDE * Math.sqrt(far);
    }

    /** Client ticks until it reads what is written now, seen from its newest move here. */
    private static double later(PlayerContext player) {
        return Math.max(0L, player.latency().medianRttNanos()) / TICK_NANOS + 1D;
    }

    /** By the time the client reads this, the player may be about to walk into it. */
    boolean near(PlayerContext player) {
        double later = later(player);
        double dx = place[0] - player.self().x() - wentX * later;
        double dz = place[2] - player.self().z() - wentZ * later;
        double keep = TOUCHES + Math.hypot(wentX, wentZ);
        return dx * dx + dz * dz < keep * keep;
    }

    /** Under the crosshair as it will be when the client reads this: it walks and turns on until then. */
    void aim(PlayerContext player) {
        SelfState self = player.self();
        double later = later(player);
        double yaw = Math.toRadians(self.yaw() + turned * Math.min(1D, later * 0.5D));
        double pitch = Math.toRadians(self.pitch());
        double forward = wentZ * Math.cos(yaw) - wentX * Math.sin(yaw);
        double ahead = Math.max(LEAST, Math.min(MOST, AHEAD + forward * HALF_TIME));
        double flat = ahead * Math.cos(pitch);
        double eye = self.sneaking() ? Protocols.sneakEyeHeight(player.protocol()) : SelfState.EYE_HEIGHT;
        place[0] = self.x() + wentX * later - Math.sin(yaw) * flat;
        place[1] = self.y() + eye - Math.sin(pitch) * ahead - HALF_HEIGHT;
        place[2] = self.z() + wentZ * later + Math.cos(yaw) * flat;
    }

    /** Where it stands, 1/32 block: axis 0 to 2. After {@link #aim}. */
    int fixed(int axis) {
        return LastHitPlace.fixed(place[axis]);
    }
}
