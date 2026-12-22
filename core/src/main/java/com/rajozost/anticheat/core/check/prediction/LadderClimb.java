package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.movement.BlockEffects;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.MovementPredictor;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * FastLadderA's bound, fed the same ticks as PredictionA. See {@code docs/checks/fastladder.md}.
 *
 * <p>{@code EntityLivingBase.moveEntityWithHeading} on a ladder or vine (the feet cell at the start of the move,
 * {@code isOnLadder}) clamps a fall to -0.15, moves, sets {@code motionY = 0.2} when the move hit a wall, then applies
 * gravity and drag. In the air (no jump, no step: neither end of the move on the ground) a move up is therefore at most
 * {@link #CLIMB} (0.1176) or the last move after gravity, whichever is more; a ceiling or the 0.005 cut only lower it.
 * Water lifts 0.3 at a wall and velocity anything: not judged then, nor where PredictionA does not judge (other
 * entities near, effect changes, teleports, riding, flying). A 1.9+ client climbs by the same code (1.14+ also with
 * the jump key, which sets the same 0.2); one that skips idle ticks may have run some before a packet
 * ({@link MovementPredictor.Tick#ghosts}), which adds at most the move threshold to the rise.
 * PredictionA cannot judge a climb itself: every tick against
 * the wall is a bump, which it only judges strictly, and the keys that climb and those that do not end at the same
 * position, so it never gets strict. Exact; O(1) per tick plus a 3x4x3 liquid scan on ladder ticks.
 */
public final class LadderClimb {

    /** {@code motionY = 0.2} after a climbing move, then gravity and drag: the most a ladder lifts per tick. */
    public static final double CLIMB = (0.2D - 0.08D) * 0.9800000190734863D;
    private static final double EPSILON = 1.0E-7D;

    private boolean prevExact;
    private double prevX;
    private double prevY;
    private double prevZ;
    private boolean prevGround;
    private boolean prevRiseKnown;
    private double prevRise;
    private double rise;
    private double limit;
    private boolean vine;

    public void forget() {
        prevExact = false;
        prevRiseKnown = false;
    }

    /** The excess of this tick's rise over the bound (negative = passed), or NaN when the tick is not judged. */
    public double tick(BlockStates w, MovementPredictor.Tick t, boolean mayFly) {
        if (t.unknown || t.pending || t.reset || !t.exact) {
            forget();
            return Double.NaN;
        }
        double result = Double.NaN;
        double dy = t.y - prevY;
        if (prevExact && prevRiseKnown && !mayFly && !t.noJudge && t.velocity == 0 && !prevGround && !t.onGround) {
            int bx = PlayerPhysics.floor(prevX);
            int by = PlayerPhysics.floor(prevY);
            int bz = PlayerPhysics.floor(prevZ);
            int state = w.state(bx, by, bz);
            if (state != BlockStates.UNKNOWN && climbs(w, state, bx, by, bz) && !liquidNear(w)) {
                rise = dy;
                vine = w.table() == null && (state >>> 4 & 0xFFF) == 106;
                limit = Math.max(CLIMB, (prevRise - 0.08D) * 0.9800000190734863D) + EPSILON;
                if (t.ghosts > 0) {
                    // A client that skips idle ticks (1.9+) may have run some before this packet, each ending within
                    // the move threshold of the last sent position: their rise is at most that, and the last tick's
                    // at most CLIMB (the ticks before it rose under 0.08 twice the threshold, so gravity left nothing).
                    limit = Math.max(limit, CLIMB + Protocols.movementThreshold(t.protocol) + EPSILON);
                }
                result = dy - limit;
            }
        }
        prevRise = dy;
        prevRiseKnown = prevExact;
        prevExact = true;
        prevX = t.x;
        prevY = t.y;
        prevZ = t.z;
        prevGround = t.onGround;
        return result;
    }

    private static boolean climbs(BlockStates w, int state, int x, int y, int z) {
        int id = state >>> 4 & 0xFFF;
        return w.table() == null ? id == 65 || id == 106 : !BlockStates.twoStates(state)
                && !BlockEffects.climbsUnsure(w, state, x, y, z) && BlockEffects.climbs(w, state, x, y, z);
    }

    /** The rise of the last judged tick. */
    public double lastRise() {
        return rise;
    }

    public String detail() {
        return String.format("climbed %.4f in one tick on a %s (at most %.4f)", rise, vine ? "vine" : "ladder", limit);
    }

    /** A liquid or an unknown cell in or next to the box at the start of the move: water lifts 0.3 at a wall. */
    private boolean liquidNear(BlockStates w) {
        int x0 = PlayerPhysics.floor(prevX - 1.0D);
        int x1 = PlayerPhysics.floor(prevX + 1.0D);
        int y0 = PlayerPhysics.floor(prevY - 1.0D);
        int y1 = PlayerPhysics.floor(prevY + 2.0D);
        int z0 = PlayerPhysics.floor(prevZ - 1.0D);
        int z1 = PlayerPhysics.floor(prevZ + 1.0D);
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    int state = w.state(x, y, z);
                    int id = state >>> 4 & 0xFFF;
                    if (w.table() != null ? BlockEffects.mayBeLiquid(w, state)
                            : state == BlockStates.UNKNOWN || (id >= 8 && id <= 11)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
