package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.movement.ClientSpeed;
import com.rajozost.anticheat.core.self.SelfState;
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

    private final PlayerContext player;
    private final SelfState self;
    /** Movement-speed attribute of the server's last {@code S20} and of the one before ({@link IdleSkips}). */
    private double moveAttribute = ClientSpeed.DEFAULT_BASE;
    private double moveAttributeBefore = ClientSpeed.DEFAULT_BASE;

    MoveProof(PlayerContext player, SelfState self) {
        this.player = player;
        this.self = self;
    }

    /** {@code S20} for the player's movement speed. */
    void speedAttribute(double value) {
        moveAttributeBefore = moveAttribute;
        moveAttribute = value;
    }

    /**
     * True if this tick's position is farther from the last sent one than a tick after a skipped tick can move
     * ({@link IdleSkips}): the client sent a flying packet for every tick since. Only while nothing but its own
     * movement moved it: certainly not riding or allowed to fly, and every server move of the player (velocity,
     * explosion, teleport, death, respawn) processed before the last position it sent, and not to where it may be put
     * back out of a block it changed ({@link PutBacks}), which moves one that stood still. Never on a modern server,
     * where more moves a player (riptide, wind charges, elytra, its attributes) than is followed yet.
     */
    boolean movedTooFarForSkip(double x, double y, double z, boolean onGround) {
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
