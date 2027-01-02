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
 * When TriggerBotC may show something, and where. The moment: the player has not clicked for a while, could hit by now,
 * turns slowly, and has nobody in reach and before its crosshair, or about to be ({@link #next}). The place: under its
 * crosshair as it will be when the client reads it.
 * O(players around) in a tick after a quiet time, no allocation.
 */
final class TrapMoment implements Consumer<TrackedPlayer> {

    /** Fewest ticks without a click, on either button; more until a weapon that charges is ready. */
    private static final int QUIET = 5;
    /** Nobody plays who has not clicked for a minute. */
    private static final int AWAY = 1200;
    /** A player this near, and this little beside the look, is about to be hit: what is shown now would stand before them. */
    private static final double NEXT = 3.8D;
    private static final double ASIDE = Math.toRadians(10.0D);
    private static final double BODY = 0.6D;
    /** A mob this near must be well beside the look: whether a click may have been on it is not known better. */
    private static final double NEAR = 5.0D;
    private static final double BESIDE = Math.cos(Math.toRadians(40.0D));
    /** The most the crosshair may turn in a tick, in degrees. */
    private static final double CALM = 15.0D;
    /** Steeper, it would stand in the player's own way. */
    private static final double STEEPEST = 35.0D;
    /** From the eye to its middle half-way through its time, and that time: in reach at first, never touched at last. */
    private static final double AHEAD = 2.9D;
    private static final double LEAST = 2.6D;
    private static final double MOST = 3.1D;
    private static final double HALF_TIME = 2.0D;
    /** Walks evenly: within this of the tick before, in blocks. */
    private static final double EVEN = 0.2D;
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

    private boolean past;
    private boolean next;
    /** {@link #accept} is given mobs. */
    private boolean mobs;
    private double x;
    private double z;
    private double lookX;
    private double lookZ;
    private final double[] place = new double[3];

    /** The player did something with either hand. */
    void busy() {
        quiet = 0;
    }

    /** Ends a tick; true if the moment fits. {@code out}: one is shown now. */
    boolean fits(PlayerContext player, boolean out) {
        SelfState self = player.self();
        double beforeX = wentX;
        double beforeZ = wentZ;
        wentX = known ? self.x() - lastX : 0D;
        wentZ = known ? self.z() - lastZ : 0D;
        boolean even = known && Math.abs(wentX - beforeX) <= EVEN && Math.abs(wentZ - beforeZ) <= EVEN;
        turned = known ? Angles.wrap((double) self.yaw() - (double) lastYaw) : 0D;
        past = quiet >= QUIET;
        next = false;
        if (past || out) {
            lookAround(player, self);
        }
        return past && !next && even && quiet >= ready(player) && quiet <= AWAY && later(player) <= FARTHEST
                && calm(player, self);
    }

    /** The last tick ended a quiet time, with a look past every mob. */
    boolean past() {
        return past;
    }

    /** Somebody is under the crosshair and in reach, or may soon be. */
    boolean next() {
        return next;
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

    private void lookAround(PlayerContext player, SelfState self) {
        double yaw = Math.toRadians(self.yaw());
        x = self.x();
        z = self.z();
        lookX = -Math.sin(yaw);
        lookZ = Math.cos(yaw);
        mobs = false;
        player.entities().forEach(this);
        if (past) {
            mobs = true;
            player.mobs().forEach(this);
        }
    }

    @Override
    public void accept(TrackedPlayer other) {
        boolean shown = other.branchCount() > 0;
        double dx = (shown ? other.branchX(0) : other.serverX()) - x;
        double dz = (shown ? other.branchZ(0) : other.serverZ()) - z;
        double far = dx * dx + dz * dz;
        double along = dx * lookX + dz * lookZ;
        if (mobs) {
            past &= far > NEAR * NEAR || along < BESIDE * Math.sqrt(far);
        } else if (far <= NEXT * NEXT) {
            double d = Math.sqrt(far);
            next |= along >= Math.cos(Math.atan(BODY / Math.max(BODY, d)) + ASIDE) * d;
        }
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
