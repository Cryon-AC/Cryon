package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;

/**
 * AimL: in fights, turn after turn lands on the float one frame of its whole mouse counts makes.
 *
 * <p>The 1.8.9 client applies the mouse once per rendered frame and rounds the float angle after every frame
 * ({@link MouseFloat}). Above 20 FPS a tick's turn of {@value #MIN_COUNTS}+ counts is spread over several frames, and
 * its float then often lands an ulp or more off the float a single frame of the same counts makes. An aura or aim
 * assist that adds its whole counts once per tick ({@code Entity.setAngles}, or one frame's mouse delta) turns by whole
 * steps of the player's own sensitivity and lands on vanilla's own float (KillAuraD, AimG and AimK see nothing), but
 * on the one-frame float every time.
 *
 * <p>Telling turns: one axis of a tick that turned {@value #MIN_COUNTS}+ whole counts of the player's sensitivity and
 * lies within {@link MouseFloat#FIT_ULPS} ulps of one frame of them (a mouse turn). Between attacks (one within
 * {@value #BETWEEN_TICKS} ticks before and one within {@value #BETWEEN_TICKS} after) each one on the one-frame float
 * adds 1 to the run and each one off it passes and takes {@value #OFF_FRAME_COST} off (not below 0); a run of
 * {@code margin} fails. Turns at the edge of a fight (the hand turning
 * towards or away from it) neither count nor break the run, so a run goes on over the next fight. Judged only while at
 * least {@value #CALM_MIN_SHARE} of the player's last {@value #CALM_WINDOW} telling calm turns (no attack within 20
 * ticks) were off it (the client renders well over 20 FPS outside fights): a client at 20 FPS or less turns in one
 * frame per tick anyway and is never judged. A client that renders over 25 FPS outside fights and about 21 in them
 * could reach the margin. The assist must leave the mouse alone: counts it adds on top of a hand that turns too land
 * off one frame like the hand's. Yaw is used only while 4 * {@link MouseFloat#FIT_ULPS} of its ulps are under one
 * step. No allocation.
 *
 * <p>1.13+ turn once per cursor event (1.13-1.20.4) or frame (1.20.5+) with a sensitivity that is any double: whether a
 * turn was made at once shows in the step it leaves ({@link OneTurnFit}, one for the calm turns and one for the
 * fight's). A turn that events of one count each make as well (the same whole number of ulps per count) tells nothing and
 * is left out; of the rest at least {@value #FIT_MIN_SHARE} of the calm turns must have been off. The turns of a GCD
 * fix differ from one frame of the mouse only by the rounding of its step and keep a step too, so AimL judges for those
 * releases what AimK does up to 1.12.2.
 */
final class OneFrameCheck {

    static final int MIN_COUNTS = 2;
    /** Ticks to an attack on either side that make a turn part of the fight. */
    static final int BETWEEN_TICKS = 10;
    static final int CALM_WINDOW = 32;
    /** Telling calm turns needed before the share counts. */
    static final int CALM_MIN = 16;
    static final double CALM_MIN_SHARE = 0.25D;
    /** 1.13+: the share, of turns that one count per event or frame does not make as well. */
    static final double FIT_MIN_SHARE = 0.4D;
    /**
     * What one fight turn off the one-frame float takes off the run (review 2026-12-20: it used to end it, so one
     * off-frame turn per 299 kept an aura under the margin). An aura now needs about one in {@value #OFF_FRAME_COST}.
     */
    static final int OFF_FRAME_COST = 100;
    /** Ulp of the pitch the step is learnt from (up to 75 degrees). */
    private static final double PITCH_ULP = Math.ulp(64.0F);
    private static final long CALM_MASK = (1L << CALM_WINDOW) - 1L;

    private final SubCheck check = new SubCheck(CheckType.AIM_L);
    private int candidate = -1;
    /** The last calm telling turns, bit set = off the one-frame float. */
    private long calmBits;
    private int calmCount;
    private int run;
    private int longest;
    /** 1.13+ (see the class comment). */
    private final OneTurnFit calmFit = new OneTurnFit();
    private final OneTurnFit fightFit = new OneTurnFit();
    private int stepChanges;
    private long judged;

    /**
     * One axis of one tick's turn, with its whole counts {@code k} and the float one frame of them makes, for the
     * sensitivity candidate {@code c} (as {@link GcdFixCheck} computes them).
     */
    void turn(PlayerContext player, CheckSettings s, ViolationSink sink, int c, float from, float to, float frame,
              int k, boolean calm, boolean between) {
        if (c != candidate) {
            // Another sensitivity: what was counted belongs to the old one.
            candidate = c;
            clear();
        }
        if (k < MIN_COUNTS && k > -MIN_COUNTS) {
            return;
        }
        double ulp = MouseFloat.ulp(from, to);
        double fit = MouseFloat.FIT_ULPS * ulp;
        if (4.0D * fit >= MouseFloat.step(c) || Math.abs((double) to - (double) frame) > fit) {
            // Too coarse to tell frames apart, or not a mouse turn of these counts.
            return;
        }
        count(player, s, sink, to == frame, calm, between, null);
    }

    /** As {@link #turn} for a 1.13+ client, against the step {@link MouseStep} learnt. */
    void turnAtOnce(PlayerContext player, CheckSettings s, ViolationSink sink, MouseStep mouse, float from, float to,
                    boolean calm, boolean between) {
        if (mouse.changes() != stepChanges) {
            stepChanges = mouse.changes();
            clear();
            calmFit.reset();
            fightFit.reset();
        }
        if (from == to || !calm && !between) {
            return;
        }
        double d = (double) to - (double) from;
        double step = mouse.step();
        double k = Math.rint(d / step);
        if (Math.abs(k) < MIN_COUNTS) {
            return;
        }
        double ulp = MouseFloat.ulp(from, to);
        // Every event may round its share the same way: up to half an ulp per count, also in the turns the step is from.
        double error = mouse.stepError() + 0.5D * PITCH_ULP;
        double fit = MouseFloat.FIT_ULPS * ulp + Math.abs(k) * (error + 0.5D * ulp);
        if (4.0D * fit >= step || Math.abs(d - k * step) > fit) {
            return;
        }
        // Learn from every turn; judge by those one count per event would not make as well.
        int fits = (calm ? calmFit : fightFit).turn(from, to, (int) k, step, error);
        if (fits == OneTurnFit.UNKNOWN || d / ulp % k == 0.0D) {
            return;
        }
        count(player, s, sink, fits == OneTurnFit.FITS, calm, between, mouse);
    }

    private void clear() {
        calmBits = 0L;
        calmCount = 0;
        run = 0;
    }

    /** {@code mouse}: the step learnt on 1.13+, null up to 1.12.2 (the sensitivity's candidate). */
    private void count(PlayerContext player, CheckSettings s, ViolationSink sink, boolean oneFrame, boolean calm,
                       boolean between, MouseStep mouse) {
        if (calm) {
            calmBits = ((calmBits << 1) | (oneFrame ? 0L : 1L)) & CALM_MASK;
            if (calmCount < CALM_WINDOW) {
                calmCount++;
            }
            return;
        }
        if (!between) {
            return;
        }
        boolean armed = mouse == null ? armed() : armed(FIT_MIN_SHARE);
        if (!oneFrame) {
            run = Math.max(0, run - OFF_FRAME_COST);
            if (armed && s.enabled) {
                judged++;
                check.pass(s);
            }
            return;
        }
        run++;
        if (run > longest) {
            longest = run;
        }
        int limit = (int) Math.max(8.0D, s.margin);
        if (run < limit || !armed) {
            return;
        }
        run = 0;
        if (!s.enabled) {
            return;
        }
        judged++;
        check.fail(player, s, sink, 1.0D, String.format(
                "%d turns in a row between attacks on the float of one frame of whole mouse counts (one turn per tick, not "
                        + "frame by frame), calm turns over several frames %d of %d; sensitivity %s",
                limit, Long.bitCount(calmBits), calmCount, mouse == null ? MouseFloat.describe(candidate)
                        : String.format("step %.5f deg", mouse.step())));
    }

    /** True while the player's calm turns show a client that turns over several frames per tick. */
    boolean armed() {
        return armed(CALM_MIN_SHARE);
    }

    private boolean armed(double share) {
        return calmCount >= CALM_MIN && Long.bitCount(calmBits) >= share * calmCount;
    }

    SubCheck check() {
        return check;
    }

    /** Off-frame turns that passed plus runs that failed. */
    long judged() {
        return judged;
    }

    /** For the F8 profile: whether AimL judges, the calm share off one frame and the longest fight run on it. */
    String describe() {
        return String.format("AimL %s (calm turns off one frame %d of %d), longest fight run on one frame %d",
                armed() ? "judging" : "not judging", Long.bitCount(calmBits), calmCount, longest);
    }

    /** Longest run of fight turns on the one-frame float (research). */
    int longest() {
        return longest;
    }
}
