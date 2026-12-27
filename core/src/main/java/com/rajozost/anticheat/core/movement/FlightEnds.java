package com.rajozost.anticheat.core.movement;

/**
 * Flying or not both possible (a C13 that stops the flight, an S39 maybe processed): the closest tick of each, so that
 * two that end in the same place with different motions (a stop in the air with the jump and sneak keys) leave the
 * spread.
 */
final class FlightEnds {

    /** Both are possible in this tick. */
    boolean open;
    private final PlayerPhysics fly = new PlayerPhysics();
    private final PlayerPhysics walk = new PlayerPhysics();
    private double flyScore;
    private double walkScore;

    void begin(ClientTick t) {
        open = t.eitherFlight() && (t.fly & ClientFlight.FLYING) != 0;
        flyScore = Double.MAX_VALUE;
        walkScore = Double.MAX_VALUE;
    }

    /** {@code p} ended this far from the client. */
    void note(PlayerPhysics p, double score) {
        if (!open) {
            return;
        }
        if (p.flying) {
            if (score < flyScore) {
                flyScore = score;
                fly.copyFrom(p);
            }
        } else if (score < walkScore) {
            walkScore = score;
            walk.copyFrom(p);
        }
    }

    /** The score of the farther one, {@link Double#MAX_VALUE} unless both were played. */
    double farther() {
        return Math.max(flyScore, walkScore);
    }

    /** {@link TieEnds#divergence} of the two. */
    double divergence() {
        return TieEnds.divergence(fly, walk);
    }

    /** How far apart the two leave the motion once both are corrected to the client. */
    double correctedGap(BlockStates w, ClientTick t) {
        // Sinking in a chunk the client does not have yet replaces the motion: none of a correction is left.
        double kept = walk.inWater ? 0.800000011920929D : walk.inLava ? 0.5D
                : w.columnLoaded((int) walk.x, (int) walk.z) ? 0.9800000190734863D : 0.0D;
        double dx = fly.motionX - walk.motionX;
        double dy = fly.motionY + 0.6D * (t.y - fly.y) - walk.motionY - kept * (t.y - walk.y);
        double dz = fly.motionZ - walk.motionZ;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
