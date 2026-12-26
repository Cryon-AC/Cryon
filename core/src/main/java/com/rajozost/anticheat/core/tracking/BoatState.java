package com.rajozost.anticheat.core.tracking;

/** A {@link Boat} as the client has it after some of its packets: {@code EntityBoat} and what the handlers do to it. */
final class BoatState {

    /** What 8 ticks in a flow may still move it on the ground, sideways: 8 x 0.014, halved every tick after. */
    private static final double DRIFT = 0.25D;

    /** Too little motion to change a coordinate. */
    private static final double RESTING = 1.0E-16D;

    // Packets.
    static final int SPAWN = 0;
    static final int MOVE = 1;
    static final int TELEPORT = 2;
    static final int VELOCITY = 3;
    static final int RIDDEN = 4;
    static final int LEFT = 5;
    static final int DESTROY = 6;
    static final int PUSHED = 7;

    static final double SAME = 1.0E-9D;
    /** {@code setPositionAndRotation2}: 3 ticks, and 5 more for a boat without the player in it. */
    private static final int STEPS = 8;
    /** {@code handleEntityTeleport} keeps a position this close (half of it in height). */
    private static final double NEAR = 0.03125D;
    /** Motion this small moves it less than {@link #SAME} in all the ticks its packets may have come earlier. */
    private static final double STOPPED = 1.0E-12D;

    int applied;
    /** The client has it. */
    boolean shown;
    /** Its place is known; if not, it is again once it got where a later move sent it. */
    boolean placed;
    /** It may be anywhere: not even within {@link #area}. */
    boolean lost;
    /**
     * Where it goes is known, not when it set out: placed once it is there and its motion has died out, which is
     * the same place for every order.
     */
    boolean late;
    /** Its last packet sent it to a place, whatever came before; nothing has changed its motion since. */
    boolean aimed;
    /** Somebody sits in it: the client may put it anywhere at once, and does not drop it when he gets off. */
    boolean ridden;
    boolean onGround;
    int steps;
    double x;
    double y;
    double z;
    double toX;
    double toY;
    double toZ;
    /** Where it set out for there. */
    double outX;
    double outY;
    double outZ;
    double motionX;
    double motionY;
    double motionZ;
    double velocityX;
    double velocityY;
    double velocityZ;
    /** Where it is; and while that is not known, all the places it may be. */
    final Extent area = new Extent();
    /**
     * Every place from which something may have made its place and motion what they are: water that flows there would
     * have pushed the client's boat, which is not followed.
     */
    final Extent cause = new Extent();
    /** Its place came from a packet alone, on the ground, where a push it still has moves it {@link #DRIFT} at most. */
    boolean rested;
    /** It set out for {@link #toX} from such a place. */
    boolean fromRest;
    /** The most it may move in a tick beyond {@link #motionX}: packets it may have and this branch has not. */
    double moreX;
    double moreY;
    double moreZ;

    void reset() {
        applied = 0;
        shown = false;
        placed = false;
        lost = true;
        late = false;
        moreX = 0.0D;
        moreY = 0.0D;
        moreZ = 0.0D;
        aimed = false;
    }

    void copyFrom(BoatState o) {
        applied = o.applied;
        shown = o.shown;
        placed = o.placed;
        lost = o.lost;
        late = o.late;
        moreX = o.moreX;
        moreY = o.moreY;
        moreZ = o.moreZ;
        aimed = o.aimed;
        ridden = o.ridden;
        onGround = o.onGround;
        steps = o.steps;
        x = o.x;
        y = o.y;
        z = o.z;
        toX = o.toX;
        toY = o.toY;
        toZ = o.toZ;
        outX = o.outX;
        outY = o.outY;
        outZ = o.outZ;
        motionX = o.motionX;
        motionY = o.motionY;
        motionZ = o.motionZ;
        velocityX = o.velocityX;
        velocityY = o.velocityY;
        velocityZ = o.velocityZ;
        area.copyFrom(o.area);
        cause.copyFrom(o.cause);
        rested = o.rested;
        fromRest = o.fromRest;
    }

    boolean same(BoatState o) {
        if (applied != o.applied || shown != o.shown || placed != o.placed || lost != o.lost || late != o.late
                || aimed != o.aimed || ridden != o.ridden || rested != o.rested || fromRest != o.fromRest
                || onGround != o.onGround || steps != o.steps) {
            return false;
        }
        boolean place = lost || near(x, o.x) && near(y, o.y) && near(z, o.z) && area.same(o.area, SAME);
        boolean way = steps == 0 || near(toX, o.toX) && near(toY, o.toY) && near(toZ, o.toZ)
                && near(outX, o.outX) && near(outY, o.outY) && near(outZ, o.outZ);
        return !shown || place && way && sameCause(o) && near(motionX, o.motionX) && near(motionY, o.motionY)
                && near(motionZ, o.motionZ) && near(velocityX, o.velocityX) && near(velocityY, o.velocityY)
                && near(velocityZ, o.velocityZ);
    }

    private boolean sameCause(BoatState o) {
        return cause.minX == o.cause.minX && cause.maxX == o.cause.maxX || cause.same(o.cause, SAME);
    }

    private static boolean near(double a, double b) {
        return Math.abs(a - b) <= SAME;
    }

    void apply(int kind, int a, int b, int c, boolean ground) {
        switch (kind) {
            case SPAWN:
                shown = true;
                placed = true;
                lost = false;
                ridden = false;
                onGround = false;
                steps = 0;
                x = a / 32.0D;
                y = b / 32.0D;
                z = c / 32.0D;
                velocity(0.0D, 0.0D, 0.0D);
                late = false;
                aimed = true;
                rested = true;
                area.only(x, y, z);
                cause.only(x, y, z);
                break;
            case MOVE:
                head(a / 32.0D, b / 32.0D, c / 32.0D);
                aimed = !ridden;
                steps = ridden ? 0 : steps;
                onGround = ground;
                break;
            case TELEPORT:
                teleport(a / 32.0D, b / 32.0D, c / 32.0D);
                // Which of the two it was depended on where it was.
                fromRest = false;
                aimed = false;
                onGround = ground;
                break;
            case VELOCITY:
                velocity(a / 8000.0D, b / 8000.0D, c / 8000.0D);
                aimed = false;
                if (late) {
                    // Where it was when this came is not known, nor how far it drifted before.
                    unsure();
                }
                break;
            case RIDDEN:
                ridden = true;
                lose();
                break;
            case LEFT:
                ridden = false;
                break;
            case PUSHED:
                lose();
                break;
            default:
                shown = false;
                break;
        }
    }

    private void velocity(double vx, double vy, double vz) {
        velocityX = vx;
        velocityY = vy;
        velocityZ = vz;
        motionX = vx;
        motionY = vy;
        motionZ = vz;
    }

    private void wasAt(double px, double py, double pz) {
        area.add(px, py, pz);
        cause.add(px, py, pz);
    }

    /** Its place is not known: it moved on by at most its motion, whichever way that is for the other orders. */
    private void spread() {
        area.grow(Math.max(moreX, Math.abs(motionX)), Math.max(moreY, Math.abs(motionY)),
                Math.max(moreZ, Math.abs(motionZ)));
        cause.add(area);
    }

    /** {@code EntityBoat.setPositionAndRotation2} without a rider. */
    private void head(double tx, double ty, double tz) {
        toX = tx;
        toY = ty;
        toZ = tz;
        steps = STEPS;
        outX = x;
        outY = y;
        outZ = z;
        fromRest = rested && placed;
        rested = false;
        wasAt(tx, ty, tz);
        motionX = velocityX;
        motionY = velocityY;
        motionZ = velocityZ;
        late = false;
    }

    /** {@code NetHandlerPlayClient.handleEntityTeleport}: one already this close is sent to where it is. */
    private void teleport(double tx, double ty, double tz) {
        if (placed && Math.abs(x - tx) < NEAR && Math.abs(y - ty) < NEAR / 2.0D && Math.abs(z - tz) < NEAR) {
            head(x, y, z);
        } else if (placed) {
            head(tx, ty, tz);
        } else {
            // Where it was is not known, so neither is whether that is close.
            wasAt(tx, ty, tz);
            aimed = false;
            unsure();
        }
    }

    private void lose() {
        aimed = false;
        unsure();
        lost = true;
        cause.everywhere();
    }

    boolean near(double px, double py, double pz, double reach) {
        return area.near(px, py, pz, reach);
    }

    /** It may be where {@code o} is instead. */
    void orWhere(BoatState o) {
        lost |= o.lost;
        area.add(o.area);
        cause.add(o.cause);
        more(Math.abs(o.motionX), Math.abs(o.motionY), Math.abs(o.motionZ));
    }

    /** It may have had this packet, too. */
    void orAfter(int kind, int a, int b, int c) {
        if (kind == MOVE || kind == TELEPORT) {
            wasAt(a / 32.0D, b / 32.0D, c / 32.0D);
        } else if (kind == VELOCITY) {
            more(Math.abs(a / 8000.0D), Math.abs(b / 8000.0D), Math.abs(c / 8000.0D));
        } else if (kind == RIDDEN || kind == PUSHED) {
            lost = true;
            cause.everywhere();
        }
    }

    private void more(double vx, double vy, double vz) {
        moreX = Math.max(moreX, vx);
        moreY = Math.max(moreY, vy);
        moreZ = Math.max(moreZ, vz);
    }

    /** Its last packets may have come earlier than it has them: only {@link #aimed}, all orders end alike. */
    void unsure() {
        placed = false;
        rested = false;
        fromRest = false;
        late = aimed;
        steps = aimed ? steps : 0;
        motionX = velocityX;
        motionY = velocityY;
        motionZ = velocityZ;
    }

    /** {@code settles}: every packet the client may have is applied. */
    void tick(boolean settles) {
        if (!placed) {
            spread();
            if (settles) {
                moreX = 0.0D;
                moreY = 0.0D;
                moreZ = 0.0D;
            }
        }
        if (steps > 0) {
            x += (toX - x) / (double) steps;
            y += (toY - y) / (double) steps;
            z += (toZ - z) / (double) steps;
            if (--steps > 0) {
                wasAt(x, y, z);
                return;
            }
            if (!placed) {
                x = toX;
                y = toY;
                z = toZ;
            }
            if (!late) {
                arrive();
            }
            return;
        }
        x += motionX;
        y += motionY;
        z += motionZ;
        wasAt(x, y, z);
        if (onGround) {
            motionX *= 0.5D;
            motionY *= 0.5D;
            motionZ *= 0.5D;
        }
        motionX *= (double) 0.99F;
        motionY *= (double) 0.95F;
        motionZ *= (double) 0.99F;
        if (settles && late && Math.abs(motionX) < STOPPED && Math.abs(motionY) < STOPPED
                && Math.abs(motionZ) < STOPPED) {
            late = false;
            settle();
        }
    }

    /** It does more than turn. */
    boolean moves() {
        return steps > 0 ? x != toX || y != toY || z != toZ
                : Math.abs(motionX) > RESTING || Math.abs(motionY) > RESTING || Math.abs(motionZ) > RESTING;
    }

    /** Where it was sent. A teleport may have sent it to where it already was, which is not only the packet's. */
    private void arrive() {
        if (fromRest) {
            cause.only(outX, outY, outZ);
            cause.add(x, y, z);
            cause.grow(DRIFT, DRIFT, DRIFT);
        }
        settle();
        rested &= aimed;
    }

    private void settle() {
        placed = true;
        lost = false;
        rested = onGround;
        area.only(x, y, z);
    }
}
