package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.Arrays;

/**
 * AimK: turns in fights that land on the float a GCD fix computes, where the mouse's own float is another one.
 *
 * <p>A mouse turns the camera frame by frame, rounding the float angle after every frame ({@link MouseFloat}). A GCD
 * fix ("sensitivity fix") makes an aura's turn a whole number of mouse steps and applies it once per tick from the last
 * sent angle, so it passes KillAuraD and AimG. Its float is the angle plus the steps, rounded once or twice in its own
 * way ({@link MouseFloat#formula}). For most turns that is the same float one frame of the mouse makes; for some (a
 * tenth of the larger pitch turns) it is not. Only those turns tell, and only where the same counts spread over several
 * frames mostly miss the fix's float too ({@link #framesMakeIt}): on them a mouse lands on it now and then (several
 * frames per tick spread its float over a few ulps), an aura with that fix every time.
 *
 * <p>For every formula, the telling turns away from calm (an attack within 20 ticks) fill windows of
 * {@value #WINDOW}; a window with at least {@code margin} of them on the formula's float fails, or more where the
 * player's own calm turns land on it often ({@link #byChance}). A formula is judged
 * once the player's own calm turns have missed its float {@value #CALM_MIN} times (any calm turn, by a few ulps) and at
 * most {@value #CALM_MAX_SHARE} of the last telling calm turns (up to {@value #CALM_WINDOW}) landed on it. A client
 * that turns that way itself lands on it every time and is never judged. A failed window starts every formula's window
 * over, so one turn is never counted twice.
 */
final class GcdFixCheck {

    static final int WINDOW = 24;
    static final int CALM_WINDOW = 16;
    static final int CALM_MIN = 4;
    static final double CALM_MAX_SHARE = 0.75D;
    /** Standard deviations a failing window lies over the player's own chance share. */
    private static final double CHANCE_SD = 4.0D;
    /** Most frames of one tick a turn is spread over to see what the mouse makes of it (160 FPS). */
    private static final int SPLIT_FRAMES = 8;
    /** Turns of at least this many counts make up the frames profile. */
    static final int BIG_TURN = 4;

    private static final int FORMULAS = MouseFloat.FORMULAS;
    private static final int CALM_MASK = (1 << CALM_WINDOW) - 1;

    private final SubCheck check = new SubCheck(CheckType.AIM_K);
    /** AimL: the same turns against one frame of the mouse. */
    private final OneFrameCheck oneFrame = new OneFrameCheck();
    private final int[] fight = new int[FORMULAS];
    private final int[] fightMatches = new int[FORMULAS];
    private final int[] calmBits = new int[FORMULAS];
    private final int[] calmCount = new int[FORMULAS];
    private final long[] calmTelling = new long[FORMULAS];
    private final long[] calmMatched = new long[FORMULAS];
    private final int[] calmMisses = new int[FORMULAS];
    /** Bit per formula the player's own calm turns have shown not to be theirs (kept until the sensitivity changes). */
    private int armed;
    private int candidate = -1;
    private long judged;
    private long calmTurns;
    private long calmSpread;

    /**
     * One axis of one tick's turn, for AimK ({@code s}) and AimL ({@code frames}). {@code calm}: no attack within 20
     * ticks either side; {@code between}: an attack within {@value OneFrameCheck#BETWEEN_TICKS} ticks before and
     * after. The caller leaves out ticks that are not judged (server rotations, spectating) and pitch near the clamp.
     */
    void turn(PlayerContext player, CheckSettings s, CheckSettings frames, ViolationSink sink, MouseFloat mouse,
              float from, float to, boolean pitch, boolean calm, boolean between) {
        int c = mouse.lastFound();
        if (c != candidate) {
            // Another sensitivity: what was counted belongs to the old one.
            candidate = c;
            clear();
        }
        if (c < 0 || from == to) {
            return;
        }
        int k = MouseFloat.counts(c, from, to, pitch);
        if (k == 0) {
            return;
        }
        float frame = MouseFloat.frame(c, from, k, pitch);
        oneFrame.turn(player, frames, sink, c, from, to, frame, k, calm, between);
        if (calm && Math.abs(k) >= BIG_TURN) {
            calmTurns++;
            if (Math.abs((double) to - (double) frame) >= 2.0D * MouseFloat.ulp(from, to)) {
                calmSpread++;
            }
        }
        for (int f = 0; f < FORMULAS; f++) {
            if (!MouseFloat.distinct(c, f)) {
                continue;
            }
            float fixed = MouseFloat.formula(c, f, from, k, pitch);
            boolean match = fixed == to;
            if (calm) {
                calm(f, from, to, fixed, fixed != frame && !framesMakeIt(c, from, k, pitch, fixed), match);
                continue;
            }
            if (fixed == frame || framesMakeIt(c, from, k, pitch, fixed)) {
                // The float the mouse makes too: tells nothing.
                continue;
            }
            fight[f]++;
            if (match) {
                fightMatches[f]++;
            }
            if (fight[f] == WINDOW && judge(player, s, sink, f)) {
                return;
            }
        }
    }

    /**
     * A calm turn arms formula {@code f} once the player's own turns have missed its float {@value #CALM_MIN} times
     * (any turn: a client that turns by it lands on it every time) or {@value #CALM_MIN} telling turns came in, and at
     * most {@value #CALM_MAX_SHARE} of the last telling ones landed on it.
     */
    private void calm(int f, float from, float to, float fixed, boolean telling, boolean match) {
        if (!match && calmMisses[f] < CALM_MIN
                && Math.abs((double) to - (double) fixed) <= MouseFloat.FIT_ULPS * MouseFloat.ulp(from, to)) {
            calmMisses[f]++;
        }
        if (telling) {
            calmBits[f] = ((calmBits[f] << 1) | (match ? 1 : 0)) & CALM_MASK;
            if (calmCount[f] < CALM_WINDOW) {
                calmCount[f]++;
            }
            calmTelling[f]++;
            if (match) {
                calmMatched[f]++;
            }
        }
        boolean share = calmCount[f] < CALM_MIN || Integer.bitCount(calmBits[f]) <= CALM_MAX_SHARE * calmCount[f];
        if (share && (calmMisses[f] >= CALM_MIN || calmCount[f] >= CALM_MIN)) {
            armed |= 1 << f;
        }
    }

    /**
     * True if the mouse's own turn of {@code k} counts lands on {@code fixed} in at least half of the ways to spread it
     * evenly over 2 to {@value #SPLIT_FRAMES} frames. Every frame rounds the same small counts the same way, so at some
     * sensitivities a hand that turns by the same few counts lands there tick after tick.
     */
    static boolean framesMakeIt(int c, float from, int k, boolean pitch, float fixed) {
        int frames = Math.min(Math.abs(k), SPLIT_FRAMES);
        int made = 0;
        for (int n = 2; n <= frames; n++) {
            float a = from;
            int done = 0;
            for (int i = 1; i <= n; i++) {
                int upTo = k * i / n;
                a = MouseFloat.frame(c, a, upTo - done, pitch);
                done = upTo;
            }
            if (a == fixed) {
                made++;
            }
        }
        return made > 0 && 2 * made >= frames - 1;
    }

    /** True if the window failed (and every window started over). */
    private boolean judge(PlayerContext player, CheckSettings s, ViolationSink sink, int f) {
        int matches = fightMatches[f];
        fight[f] = 0;
        fightMatches[f] = 0;
        if (!s.enabled || (armed & (1 << f)) == 0) {
            return false;
        }
        judged++;
        if (matches < Math.min(WINDOW, Math.ceil(WINDOW * Math.max(s.margin, byChance(f)) - 1e-9D))) {
            check.pass(s);
            return false;
        }
        Arrays.fill(fight, 0);
        Arrays.fill(fightMatches, 0);
        int calmShare = calmTelling[f] == 0L ? 0 : (int) Math.round(100.0D * calmMatched[f] / calmTelling[f]);
        check.fail(player, s, sink, (double) matches / WINDOW, String.format(
                "%d of %d telling turns in fights on the float of a GCD fix (%s), calm turns %d %%; sensitivity %s",
                matches, WINDOW, MouseFloat.FORMULA_NAMES[f], calmShare, MouseFloat.describe(candidate)));
        return true;
    }

    /**
     * The share of a window the player's own mouse reaches by chance once in 30,000 windows: {@value #CHANCE_SD} standard
     * deviations over the share of its calm telling turns on formula {@code f}'s float (that share one standard error
     * up, from two hits and two misses at the start). Near slider 200 % a mouse lands on some formulas two times in three.
     */
    private double byChance(int f) {
        double n = calmTelling[f] + 4.0D;
        double share = (calmMatched[f] + 2.0D) / n;
        share = Math.min(1.0D, share + Math.sqrt(share * (1.0D - share) / n));
        return share + CHANCE_SD * Math.sqrt(share * (1.0D - share) / WINDOW);
    }

    private void clear() {
        armed = 0;
        Arrays.fill(calmTelling, 0L);
        Arrays.fill(calmMatched, 0L);
        Arrays.fill(fight, 0);
        Arrays.fill(fightMatches, 0);
        Arrays.fill(calmBits, 0);
        Arrays.fill(calmCount, 0);
        Arrays.fill(calmMisses, 0);
    }

    SubCheck check() {
        return check;
    }

    OneFrameCheck oneFrame() {
        return oneFrame;
    }

    /** Windows judged. */
    long judged() {
        return judged;
    }

    /**
     * F8 profile: the sensitivity, the share of calm turns of {@value #BIG_TURN}+ counts whose float is 2+ ulps off one
     * frame (the mouse turned over several frames), and per formula how often calm telling turns landed on its float.
     */
    String profile(MouseFloat mouse) {
        int c = mouse.lastFound();
        if (c < 0) {
            return mouse.remaining() > 0 && mouse.remaining() < MouseFloat.candidates()
                    ? String.format("sensitivity not found yet (%d candidates left)", mouse.remaining())
                    : "sensitivity not found yet";
        }
        StringBuilder b = new StringBuilder("sensitivity ").append(MouseFloat.describe(c));
        if (mouse.candidate() != c) {
            b.append(" (searching again)");
        }
        if (calmTurns > 0) {
            b.append(String.format(", %d %% of %d calm turns over several frames", Math.round(100.0D * calmSpread
                    / calmTurns), calmTurns));
        }
        long telling = 0L;
        long matched = 0L;
        int worst = -1;
        for (int f = 0; f < FORMULAS; f++) {
            telling += calmTelling[f];
            matched += calmMatched[f];
            if (calmTelling[f] > 0 && (worst < 0
                    || calmMatched[f] * calmTelling[worst] > calmMatched[worst] * calmTelling[f])) {
                worst = f;
            }
        }
        if (worst >= 0) {
            b.append(String.format(", calm turns on a GCD fix's float %d %% (most: %s %d %% of %d)",
                    Math.round(100.0D * matched / telling), MouseFloat.FORMULA_NAMES[worst],
                    Math.round(100.0D * calmMatched[worst] / calmTelling[worst]), calmTelling[worst]));
        }
        b.append(", ").append(oneFrame.describe());
        return b.toString();
    }
}
