package com.rajozost.anticheat.core.check.vehicle;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.movement.Geysers;
import com.rajozost.anticheat.core.movement.vehicle.FreePhysics;
import com.rajozost.anticheat.core.movement.vehicle.VehiclePhysics;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.Locale;

/**
 * VehicleA and VehicleB: each move of the steered vehicle against the one before it and the blocks around it. Main
 * thread. See {@code docs/checks/vehicle.md}.
 */
final class VehicleJudge {

    static final double WEIGHT = 2.0D;
    /** Per axis the client may stop a motion of a mount below 0.003 before or after its drag, by release. */
    private static final double MOUNT_SLACK = 0.0045D;
    /** A mount's move this far from its free fall was stopped. */
    private static final double HELD = 1.0E-3D;
    /** Around the box: what touches it; and below: a fence's box reaches half a block out of its cell. */
    private static final double SIDE = 0.1D;
    static final double BELOW = 0.55D;
    /** A block beside the vehicle ends where its box begins, or this little inside: vanilla stops at 1.0E-7. */
    private static final double TOUCH = 1.0E-6D;
    /** Blocks per tick: more than a motion that is not known may be. */
    private static final double ANY = 4.0D;
    private static final int WET = VehicleWorld.WATER | VehicleWorld.LAVA;

    private final SubCheck a;
    private final SubCheck b;
    private final ViolationSink sink;

    /** The boat may have been in free air when the last move began. */
    private boolean aloftBefore = true;
    /** Moves in a row with nothing but air around, up to this one, and with nothing that holds it up below. */
    private int airMoves;
    private int openMoves;
    private int flagsBefore;
    private double slipBefore;
    /** Of the move before that: the block a mount stands on is remembered a tick after it left it. */
    private double slipOnce;
    private int jumpsUsed;
    /** This move needs the jump that waits. */
    private boolean leapt;
    private long leapTick = Long.MIN_VALUE / 2;
    private final FreeJudge free = new FreeJudge();
    /** The mount certainly stood on a block after the last move, and after the one before it. */
    private boolean stood;
    /** It stepped up onto nothing ({@link #hangs}) and has not stood since. */
    private boolean hung;
    private boolean stoodBefore;
    /** Rises put down to the last jump: the landing it waited for may step up first. */
    private int rises;
    private int risesOf;
    /** The water lifted the boat to its surface ({@code Boat.floatBoat}): it moved, and has no motion upwards. */
    private boolean lifted;
    /** {@link VehicleMove#corners}: the most of its motion along x that a corner may have left it. */
    private double kept;
    /** How much higher than without it a geyser made this move begin, and the one after it; NaN if that is not known. */
    private double up;
    private double thrown;
    /** How far a boat falls in this move with nothing below it, and in the one before ({@code lastYd}). */
    private double drop;
    private double dropBefore;
    /** The longest this move could be, if not in free air. */
    private double farthest;
    private long judged;
    private long judgedAir;

    VehicleJudge(SubCheck a, SubCheck b, ViolationSink sink) {
        this.a = a;
        this.b = b;
        this.sink = sink;
    }

    void judge(VehicleMove m, VehicleWorld world, CheckSettings fall, CheckSettings speed) {
        if (lifted) {
            lifted = false;
            m.motions[1] = Math.min(0.0D, m.motions[1]);
        }
        up = thrown;
        thrown = thrown(m, world);
        m.judged &= up == 0.0D || up == up && !m.putBack && !dashes(m);
        m.motions[1] += up == up ? up : 0.0D;
        dropBefore = drop;
        drop = VehiclePhysics.boatFall(m.downward(), m.gravity);
        if (m.kind == ConnectionEvents.VEHICLE_GHAST) {
            judgeFree(m, world, speed);
            return;
        }
        int flags = ladders(m, look(m, world, m.width / 2.0D + SIDE, m.height + SIDE));
        if (m.kind == ConnectionEvents.VEHICLE_NAUTILUS
                && ((flags | flagsBefore) & (VehicleWorld.WATER | VehicleWorld.UNKNOWN)) != 0) {
            restart(flags, world.slip());
            judgeFree(m, world, speed);
            return;
        }
        judgeFalling(m, world, flags, Math.max(world.slip(), deeper(m, world)), fall, speed);
    }

    /** What the geysers do to the vehicle after this move, as part of the displacement the next one is told from. */
    private static double thrown(VehicleMove m, VehicleWorld world) {
        double limit = world.geyser(m.x, m.y, m.z, (double) (m.width / 2.0F), (double) m.height);
        if (limit == 0.0D) {
            return 0.0D;
        }
        boolean ghast = m.kind == ConnectionEvents.VEHICLE_GHAST;
        double drag = m.boat() ? 1.0D : ghast ? FreePhysics.GHAST_DRAG : VehiclePhysics.FALL_DRAG;
        double left = m.boat() || ghast ? m.dy() * drag : VehiclePhysics.mountFall(m.dy(), m.gravity, false, m.dragged);
        if (left < limit - HELD) {
            return Geysers.FORCE / drag;
        }
        // Too fast for the geyser, unless it was a step or a ceiling that made the move, and not its motion.
        return left > limit + HELD && look(m, world, m.width / 2.0D + SIDE, m.height + SIDE) == 0 ? 0.0D : Double.NaN;
    }

    /** One that falls when nothing holds it up: {@code flags} are around the way it went, {@code slip} is under it. */
    private void judgeFalling(VehicleMove m, VehicleWorld world, int flags, double slip, CheckSettings fall,
                              CheckSettings speed) {
        double half = m.width / 2.0D;
        // What it could stand on: nothing beside it.
        boolean open = flags == 0 || (look(m, world, half - TOUCH, 0.0D) & VehicleWorld.SOLID) == 0;
        int around = flags | flagsBefore;
        double slippery = Math.max(slip, Math.max(slipBefore, slipOnce));
        airMoves = flags == 0 && !m.putBack ? airMoves + 1 : 0;
        openMoves = open && (flags & ~VehicleWorld.SOLID) == 0 && !m.putBack ? openMoves + 1 : 0;
        flagsBefore = flags;
        slipOnce = slipBefore;
        slipBefore = slip;
        boolean stoodThen = stoodBefore;
        stoodBefore = stood;
        stood = false;
        boolean aloft = aloftBefore;
        aloftBefore = true;
        if (!m.judged || m.crowded || (around & VehicleWorld.ODD) != 0) {
            // What it did is not known, nor what the next motion begins with.
            airMoves = 0;
            openMoves = 0;
            kept = m.corners ? ANY : 0.0D;
            return;
        }
        // A strider stands on lava as on a block, and is still then; what floats it up in lava is no ground.
        int soft = m.kind == ConnectionEvents.VEHICLE_STRIDER ? VehicleWorld.WATER : WET;
        boolean certain = (around & (soft | VehicleWorld.UNKNOWN)) == 0;
        boolean grounded;
        if (m.boat()) {
            // A boat takes its drag where the tick starts: held up at once, it lay on a block there.
            aloftBefore = (flags & VehicleWorld.PAD) != 0 || aloft(m, (flags & VehicleWorld.SOLID) != 0);
            grounded = certain && m.count == 1 && m.y == m.fromY && m.motions[1] <= 0.0D;
        } else {
            stood = (around & soft) == 0
                    && ((around & VehicleWorld.LAVA) == 0 || m.y == m.fromY && m.motions[1] == 0.0D) && heldUp(m, world, half);
            grounded = certain && stoodThen;
        }
        // A mount's drag is of what it stood on when the move before began, which it knows from the one before that.
        int past = m.boat() ? 1 : 2;
        boolean air = airMoves > past;
        judged++;
        if (air) {
            judgedAir++;
        }
        m.sprinted &= m.tick - leapTick >= m.rest();
        boolean leaps = mayLeap(m) && leaps(m, world, half);
        leapt = false;
        judgeFall(m, fall, air, openMoves > past, step(m, world, half, around), around, aloft, leaps);
        judgeSpeed(m, speed, air, around, slippery, grounded, aloft, leaps);
        kept = m.corners && faces(m.x, half) && faces(m.z, half) ? farthest : 0.0D;
        if (leapt) {
            leap(m);
        }
    }

    /** Whether a side of it touches a block's, which lie on sixteenths: one stopped it there, or none did on this axis. */
    private static boolean faces(double at, double half) {
        return sixteenth(at - half) || sixteenth(at + half);
    }

    private static boolean sixteenth(double side) {
        double parts = side * 16.0D;
        return Math.abs(parts - Math.rint(parts)) <= TOUCH * 16.0D;
    }

    private boolean mayLeap(VehicleMove m) {
        return m.jumps > jumpsUsed && m.tick - leapTick >= m.rest();
    }

    private void leap(VehicleMove m) {
        jumpsUsed = m.jumps; // one waits until the mount stands, and a new one replaces it
        leapTick = m.tick;
    }

    /** One that goes where its rider looks. */
    private void judgeFree(VehicleMove m, VehicleWorld world, CheckSettings s) {
        if (!m.judged || m.crowded || m.keys < 0 || !s.enabled) {
            return;
        }
        double enough = s.margin + FreeJudge.ROUNDING;
        double off = free.miss(m, world, enough, m.kind == ConnectionEvents.VEHICLE_NAUTILUS && mayLeap(m));
        if (off == FreeJudge.NOT_KNOWN) {
            return;
        }
        judged++;
        if (free.dashed()) {
            leap(m);
        }
        if (off <= enough) {
            b.pass(s);
            return;
        }
        report(b, m, s, off, String.format(Locale.ROOT, "%s moved %.4f %+.4f %.4f, %.4f from where its keys take it", name(m),
                m.x - m.fromX, m.dy(), m.z - m.fromZ, off));
    }

    /** Nothing is known of the ticks before the next one, but the blocks around this one. */
    private void restart(int flags, double slip) {
        airMoves = 0;
        openMoves = 0;
        flagsBefore = flags;
        slipOnce = slipBefore;
        slipBefore = slip;
        stoodBefore = false;
        stood = false;
        aloftBefore = true;
        lifted = false;
        hung = false;
    }

    /** A horse and a camel do not climb, nor does a boat: to them a ladder is what its box makes it. */
    private static int ladders(VehicleMove m, int flags) {
        boolean climbs = m.kind == ConnectionEvents.VEHICLE_PIG || m.kind == ConnectionEvents.VEHICLE_STRIDER || dashes(m);
        return climbs && (flags & VehicleWorld.CLIMB) != 0 ? flags | VehicleWorld.ODD : flags & ~VehicleWorld.CLIMB;
    }

    /** Whether the move goes up as a jump does, or below a ceiling that may have stopped it. */
    private static boolean leaps(VehicleMove m, VehicleWorld world, double half) {
        return dashes(m) || m.dy() >= m.leap() - HELD || ceiling(m, world, half, m.leap());
    }

    /** How high it may have stepped in this move. */
    private double step(VehicleMove m, VehicleWorld world, double half, int around) {
        hung &= !stood || m.dy() > 0.0D;
        return m.boat() || m.dy() <= 0.0D || (around & (WET | VehicleWorld.UNKNOWN)) != 0 || onto(m, world, half)
                || hangs(m, world, half) ? m.step : 0.0D;
    }

    /** Whether there is a block it may have stepped onto, or over. */
    private static boolean onto(VehicleMove m, VehicleWorld world, double half) {
        double inset = half - TOUCH;
        return (world.look(Math.min(m.fromX, m.x) - inset, m.y - BELOW, Math.min(m.fromZ, m.z) - inset,
                Math.max(m.fromX, m.x) + inset, m.y - TOUCH, Math.max(m.fromZ, m.z) + inset) & VehicleWorld.SOLID) != 0;
    }

    /**
     * Whether it may have stepped up onto nothing: since 1.21 a step tries the height of every edge it meets, a block's
     * underside too, and takes the first that gets it farther. Once, until it stands: a climb has blocks under it.
     */
    private boolean hangs(VehicleMove m, VehicleWorld world, double half) {
        if (hung || !Protocols.candidateStep(m.player.protocol())) {
            return false;
        }
        double speed = 0.0D;
        for (int i = 0; i < m.count; i++) {
            speed = Math.max(speed, Math.max(Math.abs(m.motions[i * 3]), Math.abs(m.motions[i * 3 + 2])));
        }
        double wide = half + speed + m.pace();
        hung = (world.look(m.fromX - wide, m.y - TOUCH, m.fromZ - wide, m.fromX + wide, m.y + TOUCH, m.fromZ + wide)
                & VehicleWorld.SOLID) != 0;
        return hung;
    }

    private static boolean ceiling(VehicleMove m, VehicleWorld world, double half, double up) {
        double top = m.fromY + m.height;
        return (world.look(Math.min(m.fromX, m.x) - half, top, Math.min(m.fromZ, m.z) - half, Math.max(m.fromX, m.x) + half,
                top + up, Math.max(m.fromZ, m.z) + half) & VehicleWorld.SOLID) != 0;
    }

    /** What is in the space the move went through, {@code half} to each side and {@code up} above its feet. */
    private static int look(VehicleMove m, VehicleWorld world, double half, double up) {
        return world.look(Math.min(m.fromX, m.x) - half, Math.min(m.fromY, m.y) - BELOW, Math.min(m.fromZ, m.z) - half,
                Math.max(m.fromX, m.x) + half, Math.max(m.fromY, m.y) + up, Math.max(m.fromZ, m.z) + half);
    }

    /** Up to 1.14.4 a mount slides on the block a whole one below its feet ({@link Protocols#frictionY}): how slippery. */
    private static double deeper(VehicleMove m, VehicleWorld world) {
        if (m.boat() || m.player.protocol() >= Protocols.V1_15) {
            return 0.0D;
        }
        double half = m.width / 2.0D;
        double y = Math.min(m.fromY, m.y);
        world.look(Math.min(m.fromX, m.x) - half, y - 1.0D, Math.min(m.fromZ, m.z) - half,
                Math.max(m.fromX, m.x) + half, y - BELOW, Math.max(m.fromZ, m.z) + half);
        return world.slip();
    }

    /** True if something certainly stopped the mount's fall in this move: then it stands ({@code Entity.onGround}). */
    private boolean heldUp(VehicleMove m, VehicleWorld world, double half) {
        double dy = m.dy();
        double fall = VehiclePhysics.mountFall(m.motions[1], m.gravity, false, m.dragged);
        // On its way up only a ceiling stops it. From rest too: a step or a ceiling took the motion.
        double near = HELD + m.climb(false);
        if (m.count > 1 || !m.falls() || fall >= 0.0D || dashes(m) && mayLeap(m) || Math.abs(dy - fall) <= near
                || Math.abs(dy - VehiclePhysics.mountFall(0.0D, m.gravity, false, m.dragged)) <= near) {
            return false;
        }
        if (m.jumps != risesOf) {
            risesOf = m.jumps;
            rises = 0;
        }
        // A jump right below a ceiling does not even rise, and ends in the air too.
        if (m.jumps > 0 && rises < 2 && (dy > 0.0D || dy == 0.0D && ceiling(m, world, half, HELD))) {
            rises++;
            return false;
        }
        return true;
    }

    /**
     * False if the boat certainly was in no free air when the move began: then it would have fallen freely, or onto a
     * block. {@code floatBoat} takes no drag in the tick a boat comes from free air into water.
     */
    private static boolean aloft(VehicleMove m, boolean solid) {
        double dy = m.dy();
        return m.count > 1 || !m.falls() || Math.abs(dy - m.motions[1] + m.gravity) <= HELD
                || Math.abs(dy + m.gravity) <= HELD || solid && dy < 0.0D;
    }

    /** {@code open}: nothing holds it up, but there may be something beside it. {@code step}: how high it may step. */
    private void judgeFall(VehicleMove m, CheckSettings s, boolean air, boolean open, double step, int around,
                           boolean aloft, boolean leaps) {
        // Beside a wall it falls as in free air, unless a ceiling may have stopped it.
        boolean exact = air || open && m.upward() == 0.0D;
        if (!s.enabled || !m.falls() || !exact && (around & VehicleWorld.UNKNOWN) != 0) {
            return;
        }
        double dy = m.dy();
        boolean wet = m.boat() && (around & WET) != 0;
        double miss = Double.MAX_VALUE;
        for (int i = 0; i < m.count; i++) {
            double from = m.motions[i * 3 + 1];
            double off;
            if (!m.boat()) {
                // Over land a mount steps and jumps.
                double fall = VehiclePhysics.mountFall(from, m.gravity, i > 0, m.dragged);
                off = exact ? Math.abs(dy - fall) - m.climb(true) : open ? dy - Math.max(0.0D, fall) - m.climb(true)
                        : dy - Math.max(step, from) - m.climb(false);
            } else if (wet && !exact) {
                // The water may have put it down to its surface too, with no motion but the geyser's.
                double geyser = i == 0 && up > 0.0D ? up : 0.0D;
                off = dy - VehiclePhysics.boatRise(Math.max(0.0D, from - geyser) + geyser, m.gravity,
                        (around & VehicleWorld.FLOWING) != 0);
            } else {
                double fall = VehiclePhysics.boatFall(from, m.gravity);
                // On land it may be held up, never lifted, and never falls faster (a ceiling takes the motion up).
                off = exact ? Math.abs(dy - fall) : dy > 0.0D ? dy - Math.max(0.0D, fall)
                        : VehiclePhysics.boatFall(Math.min(0.0D, from), m.gravity) - dy;
            }
            miss = Math.min(miss, off);
        }
        if (leaps && miss > s.margin && (!exact && !open || dashes(m))) {
            leapt = true;
            miss = dashes(m) ? miss - m.leapPush() : dy - m.leapMost((around & WET) != 0);
        }
        if (wet && !exact && miss > s.margin && aloft) {
            lifted = true;
            miss = dy - VehiclePhysics.boatLift(Math.min(m.motions[1], dropBefore));
        }
        if (miss > s.margin) {
            report(a, m, s, miss, String.format(Locale.ROOT, "%s moved %+.4f up or down %s, %.4f from vanilla", name(m),
                    dy, exact || open ? "in free air" : wet ? "in water" : "over land", miss));
        } else if (exact || m.boat() && !wet) {
            a.pass(s);
        }
    }

    private void judgeSpeed(VehicleMove m, CheckSettings s, boolean air, int around, double slip, boolean grounded,
                            boolean aloft, boolean leaps) {
        if (!s.enabled) {
            return;
        }
        boolean boat = m.boat();
        boolean unknown = (around & VehicleWorld.UNKNOWN) != 0;
        boolean solid = unknown || (around & VehicleWorld.SOLID) != 0;
        boolean fluid = unknown || (around & WET) != 0;
        // Only water keeps more of a motion than air, and no lava lets a mount swim faster than it walks.
        boolean water = unknown || (around & VehicleWorld.WATER) != 0;
        boolean splash = boat && water && aloft;
        boolean cold = m.kind == ConnectionEvents.VEHICLE_STRIDER && !unknown && (around & VehicleWorld.LAVA) == 0;
        double pace = m.airSpeed > 0.0D && !solid && !fluid ? m.airSpeed : cold ? m.speed * VehiclePhysics.COLD : m.pace();
        double dx = m.x - m.fromX;
        double dz = m.z - m.fromZ;
        double length = Math.sqrt(dx * dx + dz * dz);
        double over = Double.MAX_VALUE;
        farthest = 0.0D;
        for (int i = 0; i < m.count; i++) {
            double mx = m.motions[i * 3];
            double mz = m.motions[i * 3 + 2];
            double miss;
            if (air) {
                miss = boat ? VehiclePhysics.boatMiss(mx, mz, dx, dz, m.yaw)
                        : VehiclePhysics.mountMiss(mx, mz, dx, dz, pace, i > 0, m.dragged);
            } else {
                mx = Math.max(Math.abs(mx), kept);
                double most = VehiclePhysics.reach(boat, Math.sqrt(mx * mx + mz * mz), pace, solid,
                        unknown ? VehiclePhysics.MAX_SLIP : slip, fluid, water, boat ? splash : i > 0, grounded,
                        m.dragged);
                farthest = Math.max(farthest, most);
                miss = length - most;
            }
            over = Math.min(over, miss);
        }
        double margin = s.margin + (boat ? 0.0D : MOUNT_SLACK);
        if (over > margin && leaps && (!air || dashes(m))) {
            leapt = true;
            over -= m.leapPush();
        }
        if (over <= margin) {
            b.pass(s);
            return;
        }
        report(b, m, s, over, String.format(Locale.ROOT, "%s moved %.4f, %.4f more than vanilla %s", name(m), length,
                over, air ? "in free air" : unknown ? "on any block" : "there"));
    }

    /** Whether it needs no ground to jump, and goes anywhere then. */
    private static boolean dashes(VehicleMove m) {
        return m.kind == ConnectionEvents.VEHICLE_NAUTILUS;
    }

    private static String name(VehicleMove m) {
        return m.boat() ? "boat" : m.kind == ConnectionEvents.VEHICLE_GHAST ? "happy ghast" : "mount";
    }

    private void report(SubCheck check, VehicleMove m, CheckSettings s, double magnitude, String detail) {
        check.failWeighted(m.player.uuid(), m.player.name(), m.pingNanos, s, sink, WEIGHT, magnitude, detail);
    }

    /** Moves judged. */
    long judged() {
        return judged;
    }

    /** Those of them in free air, judged exactly. */
    long judgedAir() {
        return judgedAir;
    }
}
