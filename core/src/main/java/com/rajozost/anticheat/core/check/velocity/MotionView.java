package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwimPose;

/** The blocks around a player that the Velocity checks need, provided by the platform. */
public interface MotionView {

    /**
     * True only if nothing in the box could have changed the client's movement in that tick: every block the box
     * touches was certainly passable on the client ({@code ackedSequence}, see {@code LatencyTracker.ackedSequence()})
     * with no collision box, liquid, cobweb, ladder or vine, and the layer below holds nothing taller than a full block
     * (fences, walls). Also false when the player may fly. When in doubt, false: an unclear box only costs a detection.
     */
    boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, long ackedSequence);

    /**
     * True only if the block whose slipperiness the client uses for a player standing at {@code x, y, z} (the block at
     * {@code floor(x), floor(y) - 1, floor(z)}, {@code EntityLivingBase.moveEntityWithHeading}) certainly has the
     * default slipperiness 0.6 on the client: not ice, packed ice or slime, and settled. When in doubt, false.
     */
    default boolean plainFloor(double x, double y, double z, long ackedSequence) {
        return false;
    }

    /**
     * {@link #plainFloor} for a 1.9+ client standing at {@code x, y, z}: friction and slime are read from
     * {@code floor(y - 0.5000001)} from 1.15 and from the block that supports the box from 1.20, so every column under
     * the box (its corners, plus the move threshold) must be plain at the 1.8 layer and at that one. A platform also
     * counts a bed as not plain: from 1.12 it bounces the player ({@code BedBlock.updateEntityAfterFallOn}).
     */
    default boolean plainFloorUnder(double x, double y, double z, long ackedSequence) {
        double modernY = Math.floor(y - 0.5000001D) + 1.0D;
        double h = 0.3D + 0.03D;
        for (int i = 0; i < 4; i++) {
            double cx = x + ((i & 1) == 0 ? -h : h);
            double cz = z + ((i & 2) == 0 ? -h : h);
            if (!plainFloor(cx, y, cz, ackedSequence) || !plainFloor(cx, modernY, cz, ackedSequence)) {
                return false;
            }
        }
        return true;
    }

    /**
     * True if soul sand below a 1.15+ client whose feet are at {@code x, y, z} may have slowed it: from 1.15 the move
     * that ended there leaves 0.4 of its horizontal motion ({@code Entity.getBlockSpeedFactor}) also when only the block
     * at {@code floor(y - 0.5000001)} is soul sand (from 1.20 the one that supports the box, so any column under it):
     * feet up to half a block above its cell, which neither {@link #calm} nor {@link #clear} looks into. When in doubt,
     * true.
     */
    default boolean soulSandUnder(double x, double y, double z, long ackedSequence) {
        return false;
    }

    /**
     * The floor a client of {@code protocol} that stood at {@code x, y, z} takes its friction (and a bounce) from is
     * plain: {@link #plainFloor} up to 1.8, {@link #plainFloorUnder} from 1.9. From 1.20 the supporting block is the one
     * the last move ended on, which a glide off its edge leaves up to that move behind: every column within
     * {@link #SUPPORT_REACH} more.
     */
    default boolean plainFloorFor(int protocol, double x, double y, double z, long ackedSequence) {
        if (!Protocols.newerThan18(protocol)) {
            return plainFloor(x, y, z, ackedSequence);
        }
        if (protocol < Protocols.V1_20) {
            return plainFloorUnder(x, y, z, ackedSequence);
        }
        // Four boxes 0.66 wide whose gaps are narrower than a block.
        return plainFloorUnder(x - SUPPORT_REACH, y, z - SUPPORT_REACH, ackedSequence)
                && plainFloorUnder(x + SUPPORT_REACH, y, z - SUPPORT_REACH, ackedSequence)
                && plainFloorUnder(x - SUPPORT_REACH, y, z + SUPPORT_REACH, ackedSequence)
                && plainFloorUnder(x + SUPPORT_REACH, y, z + SUPPORT_REACH, ackedSequence);
    }

    /** {@link #plainFloorFor}: a sprint jump's move. */
    double SUPPORT_REACH = 0.62D;

    /**
     * True only if nothing in the box can have moved the client further than its own input and motion: no liquid
     * (flow), no moving piston, and the player cannot fly or ride. Unlike {@link #clear}, blocks that only stop or slow
     * a move (walls, ladders, cobweb, soul sand) are allowed. When in doubt, false.
     */
    default boolean calm(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                         long ackedSequence) {
        return clear(minX, minY, minZ, maxX, maxY, maxZ, ackedSequence);
    }

    /**
     * 1.15+: soul sand slows the motion through the air too, up to half a block above it ({@code
     * Entity.getBlockSpeedFactor}: the block at {@code y - 0.5000001}). True if a client of that release with its feet
     * at {@code minY} or higher within these columns certainly has none under it; always for an older one.
     */
    default boolean noSpeedFactor(int protocol, double minX, double minY, double minZ, double maxX, double maxZ,
                                  long ackedSequence) {
        return !Protocols.speedFactorBelow(protocol)
                || calm(minX, minY - 0.500001D, minZ, maxX, minY, maxZ, ackedSequence);
    }

    /**
     * True if no boat or minecart (the only entities with a collision box the 1.8.9 client collides with) is near a
     * player moving in this box. Players and mobs never push the client's own player: {@code
     * collideWithNearbyEntities} runs only on the server. When in doubt, false.
     */
    default boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return true;
    }

    /**
     * True if no player or mob a 1.9+ client pushes its own player away from ({@code LivingEntity.pushEntities}, at most
     * 0.05 per axis and tick; armor stands not) may be in this box on the client. A 1.8 client never pushes itself (the
     * server does, and sends no velocity for it). A view that knows no entities (a replay) has none to report.
     */
    default boolean unpushed(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return true;
    }

    /**
     * True if a player whose feet are at {@code x, y, z} may be inside a block on the client:
     * {@code EntityPlayerSP.pushOutOfBlocks} then sets its motion to 0.1 away from it. It tests the four points
     * {@code 0.21} from the centre at feet height + 0.5: a normal cube there or right above pushes. When in doubt,
     * true.
     */
    default boolean stuck(double x, double y, double z, long ackedSequence) {
        return false;
    }

    /**
     * True only if a player standing with its feet at {@code feetY} cannot be stopped at an edge by sneaking anywhere in
     * {@code minX..maxX, minZ..maxZ} ({@code Entity.moveEntity} clamps a sneaking player's x/z only while the box moved
     * there and one block down touches nothing): every block of the layer under the feet there is certainly a full
     * cube on the client and settled. When in doubt, false: a sneaking player's horizontal move is then not judged.
     */
    default boolean solidFloor(double minX, double minZ, double maxX, double maxZ, double feetY, long ackedSequence) {
        return false;
    }

    /**
     * True only if a 1.13+ client whose feet were at {@code x, y, z} when it attacked certainly had its standing or
     * sneaking eye, not the swimming pose's (0.4): no water where it may have been the tick before, and room to stand,
     * all of it settled on the client ({@code SwimPose}). When in doubt, false: such a hit is then judged with the
     * swimming eye too.
     */
    default boolean upright(double x, double y, double z, long ackedSequence) {
        return false;
    }

    /**
     * The lowest pose a 1.13+ client whose feet were at {@code x, y, z}, at most {@code slack} off, can have had when it
     * clicked a block ({@code SwimPose.lowest}); {@code maySwim}: it may sprint, so water counts too. When in doubt the
     * swimming one.
     */
    default int lowestPose(double x, double y, double z, boolean maySwim, double slack, long ackedSequence) {
        return upright(x, y, z, ackedSequence) ? SwimPose.OWN : SwimPose.LYING;
    }

    /**
     * True only if nothing could hold feet anywhere in {@code minX..maxX, minZ..maxZ} at a height in
     * {@code minFeetY..maxFeetY} (FlyB): every block whose collision box could have its top there is certainly
     * passable on the client and settled, no boat or minecart is close, and the player may not fly. When in doubt,
     * false: an unclear spot only costs a detection.
     */
    default boolean unsupported(double minX, double minZ, double maxX, double maxZ, double minFeetY, double maxFeetY,
                                long ackedSequence) {
        return false;
    }
}
