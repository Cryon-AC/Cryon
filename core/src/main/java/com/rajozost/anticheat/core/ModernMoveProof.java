package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.latency.SyncedValue;
import com.rajozost.anticheat.core.movement.ClientSpeed;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.IdleSkips;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * {@link MoveProof} for a client of a modern server that does not tell its ticks (1.20 to 1.21.1): whether its move is
 * too far for the first tick after one it left out. That one ended within {@link Protocols#movementThreshold} of where
 * the last packet left the player, so the next starts at rest, on the ground only if that packet said so ({@code
 * LocalPlayer.sendPosition} tells of a change). It is not judged where anything but the player's legs may have moved it:
 * a glide, a Riptide trident, an entity that is no player on its feet, a server's push. Nor while it may sneak, which
 * holds it at an edge with its speed. Network thread.
 */
final class ModernMoveProof {

    /** An input of two keys is as long as one of one key ({@code Entity.getInputVector}). */
    private static final double SPRINT = 1.0D + (double) 0.3F;
    /** {@code LivingEntity.jumpFromGround} while sprinting. */
    private static final double SPRINT_JUMP = 0.2D;
    /** A current ({@code Entity.updateFluidHeightAndDoFluidPushing}: 0.014), and rounding. */
    private static final double FLOW = 0.015D;
    /** {@code Entity.push}: at most 0.05 on each axis, once a tick for each. */
    private static final double PUSH = 0.0708D;
    /** More players than that around it are not told apart. */
    private static final int MOST = 8;
    /** No jump in the air rises this much in its second tick, unless Jump Boost made it: out of water, no ground is told. */
    private static final double RISE = 0.4D;
    private static final double LEVEL = 1.0E-7D;
    /** What a tick from rest falls beyond gravity: a dive (0.085), sinking on purpose (0.04), a bubble column (0.03). */
    private static final double SINK = 0.2D;
    /** A player stands still for this long only where its client does not run it: the chunk around it has not come. */
    private static final long FROZEN_NANOS = 1_000_000_000L;
    /** The same in own pings, one for each server tick. */
    private static final long FROZEN_PINGS = 20L;

    private final PlayerContext player;
    private final SelfState self;
    /** The movement speed, and without the modifier of a sprint: the client adds and removes that one itself. */
    private final SyncedValue speed = new SyncedValue(ClientSpeed.DEFAULT_BASE);
    private final SyncedValue walk = new SyncedValue(ClientSpeed.DEFAULT_BASE);
    private final int[] ids = new int[MOST];
    private long lastNanos;
    private long lastAcked;
    private long lastReleases;

    ModernMoveProof(PlayerContext player, SelfState self) {
        this.player = player;
        this.self = self;
    }

    void speed(double value, double walking, long sentSequence) {
        speed.set(value, sentSequence);
        walk.set(walking, sentSequence);
    }

    /** At every packet that ends a tick: whether its position proves that no tick was left out before it. */
    boolean proves(ModernSelf own, long nanos, boolean hasPos, double x, double y, double z, boolean onGround) {
        long acked = player.latency().ackedSequence();
        speed.onAcked(acked);
        walk.onAcked(acked);
        long releases = player.digs().releases();
        boolean ran = nanos - lastNanos < FROZEN_NANOS && acked - lastAcked <= FROZEN_PINGS;
        boolean threw = releases != lastReleases;
        lastNanos = nanos;
        lastAcked = acked;
        lastReleases = releases;
        return hasPos && ran && !threw && self.hasPosition() && walks(own) && tooFar(own, x, y, z, onGround);
    }

    /** Nothing but its own legs moves it. */
    private boolean walks(ModernSelf own) {
        return player.selfCertainlyNotRiding() && !player.selfPossiblyRiding() && !player.abilities().possiblyMayFly()
                && !player.pushMayBeUnseen() && !own.startedGlide()
                && !own.lowPosePossible(player.latency().sentSequence())
                && !self.sneaking() && !self.sneakLate() && !self.sneakChangedWithin(2);
    }

    private boolean tooFar(ModernSelf own, double x, double y, double z, boolean onGround) {
        double dx = x - self.x();
        double dy = y - self.y();
        double dz = z - self.z();
        double moved = Math.sqrt(dx * dx + dz * dz);
        double omitted = Protocols.movementThreshold(player.protocol());
        // The sprint of a tick is told right before its flying packet.
        boolean maySprint = !self.sprintKnown() || self.sprinting();
        double most = 3.0D * omitted + FLOW + (maySprint ? SPRINT * Math.max(walk.high(), ClientSpeed.DEFAULT_BASE)
                : Math.max(speed.high(), ClientSpeed.DEFAULT_BASE));
        boolean falls = dy < -own.attribute(ConnectionEvents.ATTRIBUTE_GRAVITY).high() - SINK;
        if (!falls && moved <= most) {
            return false;
        }
        double jump = maySprint && mayJump(own, dy, onGround) ? SPRINT_JUMP : 0.0D;
        if (!falls && moved <= most + jump) {
            return false;
        }
        int pushers = pushers(own, x, y, z);
        return pushers >= 0 && (falls || moved > most + jump + pushers * PUSH) && !putBack(x, z, most + SPRINT_JUMP
                + pushers * PUSH);
    }

    private boolean mayJump(ModernSelf own, double dy, boolean onGround) {
        if (dy > RISE) {
            return true;
        }
        if (!self.tickGround() || dy < -LEVEL && onGround) {
            return false;
        }
        // The step up a block beside a jump takes all of its rise back.
        if (dy > LEVEL || !onGround && dy >= -own.stepHeight().high() - LEVEL && IdleSkips.floorAtFeet(self.y() + dy)) {
            return true;
        }
        // A ceiling right at its head holds it down: all are at a sixteenth.
        double head = (self.y() + PlayerPhysics.HEIGHT * own.scale().low()) * 16.0D;
        return dy >= -LEVEL && (own.scale().low() != own.scale().high() || Math.abs(head - Math.rint(head)) < 0.0016D);
    }

    /** How many players may have pushed it on its way, or -1 if something else may have. */
    private int pushers(ModernSelf own, double x, double y, double z) {
        double half = PlayerPhysics.HALF_WIDTH * own.scale().high() + PUSH;
        double top = PlayerPhysics.HEIGHT * own.scale().high() + own.stepHeight().high();
        double minX = Math.min(x, self.x()) - half;
        double minY = Math.min(y, self.y()) - PUSH;
        double minZ = Math.min(z, self.z()) - half;
        double maxX = Math.max(x, self.x()) + half;
        double maxY = Math.max(y, self.y()) + top;
        double maxZ = Math.max(z, self.z()) + half;
        long sent = player.latency().sentSequence();
        return player.bodies().free(minX, minY, minZ, maxX, maxY, maxZ, Double.NEGATIVE_INFINITY, sent)
                ? player.bodies().walkers(minX, minY, minZ, maxX, maxY, maxZ, sent, ids) : -1;
    }

    /** From where a refused dig or block may put it back it may go on at once, whatever its height says. */
    private boolean putBack(double x, double z, double most) {
        return player.putBacks() != null && player.putBacks().mayLeave(self.x(), self.y(), self.z(), x, z, most);
    }
}
