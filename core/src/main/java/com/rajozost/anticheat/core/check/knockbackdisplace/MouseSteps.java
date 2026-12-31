package com.rajozost.anticheat.core.check.knockbackdisplace;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.MouseStep;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * The angle one count of the player's mouse turns, learnt from calm pitch turns and refined by least squares, and which
 * turns are whole numbers of it. Not thread-safe; no allocation.
 */
final class MouseSteps {

    /** Turns this many ticks after an attack or later feed the step. */
    static final int CALM_TICKS = 10;
    /** Most frames per tick a client that turns once per frame is taken to have (1000 fps). */
    private static final double MAX_FRAMES = 50.0D;
    /** Most cursor events per nanosecond: the fastest mice report 8000 times a second. */
    private static final double EVENTS_PER_NANO = 8.0e-6D;
    /** Pitch closer than this to +-90 degrees is not used (a frame may have been clamped). */
    static final double PITCH_LIMIT = 75.0D;
    /** Smallest rounding allowed for one tick's yaw turn, in degrees (hands stay below 0.0015 at any yaw). */
    static final double MIN_ROUNDING = 1.0e-3D;
    /** Float rounding allowed for one tick's yaw turn, in ulps of the larger yaw (hands reach about 6). */
    static final int ROUNDING_ULPS = 16;
    /** Turns below this (degrees) prove the step; larger ones may be the flick itself. */
    static final double SMALL_TURN = 15.0D;
    /** Calm turns on the step before its least-squares refinement is used. */
    static final int MIN_REFINED = 16;
    /** Ticks without a turn in which the sensitivity may have been changed: the options have to be opened for it. */
    private static final int OPTIONS_TICKS = 20;

    private final MouseStep mouse = new MouseStep();
    private int stepChanges;
    private long refined;
    private double sumKD;
    private double sumKK;
    /** Of the multiples times the most each turn's rounding can have moved it ({@link #refine}). */
    private double sumKE;
    private double sumDD;
    private int sinceAttack = CALM_TICKS;
    /** Ticks in a row, but for those without a small turn, whose small turns were whole steps. */
    private int proven;
    /** Ticks in a row without a turn. */
    private int still;

    /** The tick that just ended is {@code trail}'s newest. */
    void onTick(PlayerContext player, LookTrail trail, boolean attacked) {
        sinceAttack = attacked ? 0 : Math.min(CALM_TICKS, sinceAttack + 1);
        if (!trail.own(0) || !trail.own(1)) {
            return;
        }
        rest(trail);
        float pitch = trail.pitch(0);
        float before = trail.pitch(1);
        boolean level = Math.abs(pitch) < PITCH_LIMIT && Math.abs(before) < PITCH_LIMIT;
        double turned = (double) pitch - (double) before;
        if (known()) {
            prove(trail, events(player, trail, 0), level ? turned : 0.0D);
        }
        double d = Math.abs(turned);
        if (sinceAttack >= CALM_TICKS && level && d > 2.0D * MouseStep.PITCH_TOLERANCE) {
            mouse.add(d);
            mouse.update();
            refine(d, Math.max(Math.abs(pitch), Math.abs(before)),
                    perEvent(player) ? events(player, trail, 0) : MAX_FRAMES);
        }
    }

    /** After a long enough rest nothing is proven of the sensitivity any more. */
    private void rest(LookTrail trail) {
        boolean turned = trail.yaw(0) != trail.yaw(1) || trail.pitch(0) != trail.pitch(1);
        still += trail.span(0) - (turned ? 1 : 0);
        if (still >= OPTIONS_TICKS) {
            proven = 0;
        }
        if (turned) {
            still = 0;
        }
    }

    /** {@code events}: {@link #events} of the newest tick; {@code pitchTurn}: 0 when it says nothing. */
    private void prove(LookTrail trail, double events, double pitchTurn) {
        double yawTurn = (double) trail.yaw(0) - (double) trail.yaw(1);
        float larger = Math.max(Math.abs(trail.yaw(0)), Math.abs(trail.yaw(1)));
        double s = step();
        double error = stepError(s);
        int yaw = small(yawTurn, s, yawRounding(larger) + slack(yawTurn, s, error, events, larger));
        int pitch = small(pitchTurn, s, MIN_ROUNDING + slack(pitchTurn, s, error, events, (float) PITCH_LIMIT));
        proven = yaw < 0 || pitch < 0 ? 0 : proven + Math.max(yaw, pitch);
    }

    /** 1: a small turn of whole steps, -1: one that is not, 0: none, or its rounding hides it. */
    private static int small(double turn, double s, double tolerance) {
        if (turn == 0.0D || Math.abs(turn) >= SMALL_TURN || tolerance >= s / 4.0D) {
            return 0;
        }
        return residual(turn, s) > tolerance ? -1 : 1;
    }

    /** {@code d}: a calm turn, up to pitch {@code larger}, made and rounded in up to {@code parts} parts. */
    private void refine(double d, float larger, double parts) {
        if (!mouse.known()) {
            return;
        }
        if (mouse.changes() != stepChanges) {
            stepChanges = mouse.changes();
            refined = 0;
            sumKD = 0.0D;
            sumKK = 0.0D;
            sumKE = 0.0D;
            sumDD = 0.0D;
            proven = 0;
        }
        double k = Math.rint(d / mouse.step());
        if (k < 1.0D || Math.abs(d - k * mouse.step()) > MouseStep.PITCH_TOLERANCE) {
            return;
        }
        refined++;
        sumKD += k * d;
        sumKK += k * k;
        sumKE += k * Math.min(k, parts) * 0.5D * Math.ulp(larger);
        sumDD += d * d;
    }

    /** True once enough calm turns fit the step. */
    boolean known() {
        return mouse.known() && refined >= MIN_REFINED;
    }

    /** The step in degrees, refined when enough turns fit it, or 0 if unknown. */
    double step() {
        if (!mouse.known()) {
            return 0.0D;
        }
        return refined >= MIN_REFINED ? sumKD / sumKK : mouse.step();
    }

    /** How many ticks with small turns, the newest ones, had only whole steps. */
    int proven() {
        return proven;
    }

    /**
     * Error bound of {@link #step()} per step: three times the fit's RMS over the root of the summed multiples, and the
     * most the turns' own rounding can have moved it. Slow turns of the same few counts all round the same way.
     */
    private double stepError(double s) {
        double sq = Math.max(0.0D, sumDD - 2.0D * s * sumKD + s * s * sumKK);
        return 3.0D * Math.sqrt(sq / refined) / Math.sqrt(sumKK) + sumKE / sumKK + 1.0e-9D;
    }

    /** 1.13-1.20.4: the camera turns, and rounds, on every cursor event. */
    private static boolean perEvent(PlayerContext player) {
        return Protocols.turnsPerCursorEvent(player.protocol());
    }

    /**
     * Most cursor events whose turns the packet of tick {@code back} was the first to send: those since the packet
     * before the one before it. The client polls them at the end of the frame that sent the packet before, and a stall
     * may have held that one up. 0 for a client that turns once per frame.
     */
    static double events(PlayerContext player, LookTrail trail, int back) {
        return perEvent(player) ? trail.sinceTwoBefore(back) * EVENTS_PER_NANO : 0.0D;
    }

    private static double yawRounding(float larger) {
        return Math.max(MIN_ROUNDING, ROUNDING_ULPS * Math.ulp(larger));
    }

    /**
     * How far a turn of whole steps may be off them beside the angle's own rounding: the learnt step's error, and the
     * rounding of up to {@code events} parts it was made in.
     */
    private static double slack(double turn, double s, double error, double events, float angle) {
        double steps = Math.abs(turn) / s;
        return steps * error + Math.min(steps, events) * 0.5D * Math.ulp(angle);
    }

    /** Distance of {@code turn} from the nearest whole number of steps {@code s}. */
    private static double residual(double turn, double s) {
        return Math.abs(turn - Math.rint(turn / s) * s);
    }

    /**
     * True if the jump that ended {@code away} ticks ago or the newest tick's is not whole steps, with the rounding of
     * both well below one.
     */
    boolean addedAngle(PlayerContext player, LookTrail trail, int away) {
        double s = step();
        double error = stepError(s);
        double out = (double) trail.yaw(away) - (double) trail.yaw(away + 1);
        double back = (double) trail.yaw(0) - (double) trail.yaw(1);
        float larger = Math.max(Math.max(Math.abs(trail.yaw(away)), Math.abs(trail.yaw(away + 1))),
                Math.max(Math.abs(trail.yaw(0)), Math.abs(trail.yaw(1))));
        double rounding = yawRounding(larger);
        double outTolerance = rounding + slack(out, s, error, events(player, trail, away), larger);
        double backTolerance = rounding + slack(back, s, error, events(player, trail, 0), larger);
        if (outTolerance >= s / 4.0D || backTolerance >= s / 4.0D) {
            return false;
        }
        return residual(out, s) > outTolerance || residual(back, s) > backTolerance;
    }
}
