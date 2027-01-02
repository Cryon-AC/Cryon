package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.movement.ClientSpeed;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.Boats;
import com.rajozost.anticheat.core.tracking.IdleSkips;
import com.rajozost.anticheat.core.tracking.PutBacks;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;

/** Whether a client's move is too far for the first tick after a skipped one ({@link IdleSkips}). */
final class MoveProof {

    private static final double[] POSE_HEIGHTS = {(double) 1.8F, (double) 1.5F, (double) 0.6F};
    /**
     * How far the client may show an entity from where the server has it, for pushing: its interpolation lag (a
     * sprinting player's view trails the latest position by about 0.6) and the moves still in flight to the client.
     */
    private static final double PUSH_LAG = 1.0D;
    /** A piston moves its blocks for three ticks at most, which a lagging client runs later; a slime block throws. */
    private static final long PISTON_NANOS = 1_000_000_000L;

    private final PlayerContext player;
    private final SelfState self;
    /** Movement-speed attribute of the server's last {@code S20} and of the one before ({@link IdleSkips}). */
    private double moveAttribute = ClientSpeed.DEFAULT_BASE;
    private double moveAttributeBefore = ClientSpeed.DEFAULT_BASE;
    private final ModernMoveProof modern;
    /** The last piston near it: the transaction written before it, and until when it may still push. */
    private long pistonSeq;
    private long pistonUntil = Long.MIN_VALUE;

    MoveProof(PlayerContext player, SelfState self) {
        this.player = player;
        this.self = self;
        this.modern = new ModernMoveProof(player, self);
    }

    /** {@code S20} for the player's movement speed. */
    void speedAttribute(double base, long[] uuidMost, long[] uuidLeast, double[] amounts, int[] operations) {
        moveAttributeBefore = moveAttribute;
        moveAttribute = IdleSkips.attributeValue(base, amounts, operations);
        if (player.modernSelf() != null) {
            modern.speed(moveAttribute, ClientSpeed.walking(moveAttribute, uuidMost, uuidLeast, amounts),
                    player.latency().sentSequence());
        }
    }

    /** A piston moves: it pushes one that stands still as far as no step of its own takes it. */
    void onPiston(int x, int y, int z) {
        if (!self.hasPosition() || Math.abs(self.x() - x) < Boats.PISTON_REACH
                && Math.abs(self.y() - y) < Boats.PISTON_REACH && Math.abs(self.z() - z) < Boats.PISTON_REACH) {
            pistonSeq = player.latency().sentSequence();
            pistonUntil = Long.MAX_VALUE;
        }
    }

    /** Whether a piston may push it in this tick: until a second after the first tick it surely knew of it in. */
    private boolean pistonMayPush(long nanos) {
        if (pistonUntil == Long.MAX_VALUE && player.latency().ackedSequence() > pistonSeq) {
            pistonUntil = nanos + PISTON_NANOS;
        }
        return nanos < pistonUntil;
    }

    /** As {@link #pistonMayPush}, for a packet that ends no tick. */
    boolean pistonNear(long nanos) {
        return nanos < pistonUntil;
    }

    /** At the packet that ends a tick: whether its position proves that the client left none out before it. */
    boolean noTickBefore(long nanos, boolean hasPos, double x, double y, double z, boolean onGround) {
        if (pistonMayPush(nanos)) {
            return false;
        }
        return player.modernSelf() != null ? modern.proves(player.modernSelf(), nanos, hasPos, x, y, z, onGround)
                : hasPos && movedTooFarForSkip(x, y, z, onGround);
    }

    /**
     * True if this tick's position is farther from the last sent one than a tick after a skipped tick can move
     * ({@link IdleSkips}): the client sent a flying packet for every tick since. Only while nothing but its own
     * movement moved it: certainly not riding or allowed to fly, and every server move of the player (velocity,
     * explosion, teleport, death, respawn) processed before the last position it sent, and not to where it may be put
     * back out of a block it changed ({@link PutBacks}), which moves one that stood still.
     */
    private boolean movedTooFarForSkip(double x, double y, double z, boolean onGround) {
        if (player.serverProtocol() != Protocols.V1_8 || !self.hasPosition() || !player.selfCertainlyNotRiding()
                || player.selfPossiblyRiding()
                || player.abilities().possiblyMayFly()
                || player.pushMayBeUnseen()) {
            return false;
        }
        double dx = x - self.x();
        double dz = z - self.z();
        double moved = dx * dx + dz * dz;
        if (moved <= IdleSkips.LEAST * IdleSkips.LEAST) {
            return false;
        }
        // A 1.14+ client's box is 1.5 high crouching and 0.6 crawling. Only one that holds sneak jumps with the sprint
        // boost in either after a skipped tick: no crouching player starts to sprint on land, and one that still
        // sprints moves in every tick, or runs into something and stops sprinting (LocalPlayer.aiStep), unless
        // sneaking holds it back at an edge.
        boolean sneaks = self.sneaking() || self.sneakChangedWithin(2);
        boolean mayJump = IdleSkips.mayHaveJumped(self.y(), y - self.y(), onGround, POSE_HEIGHTS,
                player.protocol() >= Protocols.V1_14 && sneaks ? POSE_HEIGHTS.length : 1);
        // Entities close enough to push the player: boxes overlapping, the client's view lagging the server's.
        int pushers = player.entities().near(x, z, Aabb.PLAYER_HALF_WIDTH, PUSH_LAG)
                + player.mobs().near(x, z, Aabb.PLAYER_HALF_WIDTH,
                PUSH_LAG)
                + player.decoys().near(x, z, Aabb.PLAYER_HALF_WIDTH, PUSH_LAG);
        // The sprint action of a tick comes right before its flying packet: not sprinting now, the tick walked.
        boolean maySprint = !self.sprintKnown() || self.sprinting();
        double most = IdleSkips.maxMoveAfterSkip(Protocols.movementThresholdSquared(player.protocol()),
                Math.max(moveAttribute, moveAttributeBefore), maySprint, mayJump, pushers);
        // From where it may be put back it may jump at once, whatever its height says.
        return moved > most * most
                && (player.putBacks() == null || !player.putBacks().mayLeave(self.x(), self.y(), self.z(), x, z,
                mayJump ? most : IdleSkips.maxMoveAfterSkip(Protocols.movementThresholdSquared(player.protocol()),
                        Math.max(moveAttribute, moveAttributeBefore), maySprint, true, pushers)));
    }
}
