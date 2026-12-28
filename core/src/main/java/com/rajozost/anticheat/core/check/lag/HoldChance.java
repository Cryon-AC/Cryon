package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.SECOND;

import com.rajozost.anticheat.core.util.Chance;
import com.rajozost.anticheat.core.util.RecentTimes;

/**
 * BacktrackB's measurement: how much the server's packets were held back in the last {@value #WINDOW_SECONDS} s of a
 * fight, and how likely this player's own line is to do that by itself. It counts the holds of {@value #MIN_HOLD_MS}
 * ms or more.
 *
 * <p>What the line does by itself comes from the time out of combat: how much it held, and how unevenly. Its holds are
 * taken to come at random. For a sum of random holds {@code u = sum(x^2) / sum(x)} is the hold that gives the sum's
 * mean and variance, so held time divided by {@code u} counts like equal holds; the fight's own holds count in it too,
 * for a line's longest ones are rare. How often they come is only known from a few of them, so the count in a fight is
 * negative binomial (Poisson with a gamma rate): a short calm proves less than a long one.
 *
 * <p>A line loses packets, not seconds: the more the server sends, the more often it holds. A fight sends more, so a calm
 * second tells as much about it as the packets sent in it ({@link #busier}). O(holds), no allocation.
 */
final class HoldChance {

    static final int WINDOW_SECONDS = 10;
    static final int MIN_HOLD_MS = 150;
    /** Less held time than this, or fewer holds, gains a cheat little and is not judged. */
    static final int MIN_HELD_MS = 750;
    static final int MIN_HOLDS = 3;
    /** Seconds out of combat needed to know the line. */
    static final int MIN_CALM_SECONDS = 20;
    /** The most likely the line may be to hold this much by itself. One fight asks many times: once for every hold. */
    static final double CHANCE = 0.001D;
    /** What every line is taken to have done before it is known: one hold of this length in this time. */
    static final double PRIOR_HOLD_SECONDS = 0.2D;
    static final int PRIOR_SECONDS = 10;
    /** More packets than this many times the calm ones count as this many: losses this close make one hold. */
    static final double MOST_BUSIER = 4.0D;
    private static final int CAPACITY = 64;

    /** The last holds in combat: their start, and their excess in seconds. */
    private final RecentTimes starts = new RecentTimes(CAPACITY);
    private final double[] lengths = new double[CAPACITY];
    /** Out of combat, decayed: the time, the packets sent in it, the held time, and the sum of the holds' squares. */
    private double calmSeconds;
    private double calmPackets;
    private double calmHeld;
    private double calmSquares;
    /** Packets the server sent a second lately, over about a window. */
    private double packetRate;
    /** The window that ended with the last hold. */
    private double held;
    private double squares;
    private int holds;

    void decay(double keep) {
        calmSeconds *= keep;
        calmPackets *= keep;
        calmHeld *= keep;
        calmSquares *= keep;
    }

    /** Time went by in which a hold could have been seen, and the server sent {@code packets}. */
    void addTime(double seconds, double packets, boolean calm) {
        packetRate += (packets - packetRate * seconds) / WINDOW_SECONDS;
        if (calm) {
            calmSeconds += seconds;
            calmPackets += packets;
        }
    }

    /** How many times as many packets as in calm play the server sends now, at least as many. */
    private double busier() {
        return calmPackets == 0.0D ? 1.0D
                : Math.max(1.0D, Math.min(MOST_BUSIER, packetRate * calmSeconds / calmPackets));
    }

    /** The calm time that tells about the line, in seconds of this fight. */
    private double knownSeconds() {
        return calmSeconds / busier() + PRIOR_SECONDS;
    }

    void calmHold(long excess) {
        double seconds = excess / 1e9;
        calmHeld += seconds;
        calmSquares += seconds * seconds;
    }

    /**
     * A hold in combat; true if this line hardly ever holds as much by itself as in the window that ends with it. The
     * holds of such a window are used up: the next one stands on holds of its own, so one chance event counts once.
     */
    boolean fightHold(long start, long excess, double marginMs) {
        lengths[starts.add(start)] = excess / 1e9;
        holds = starts.within(start, WINDOW_SECONDS * SECOND);
        held = 0.0D;
        squares = 0.0D;
        for (int k = holds; k >= 1; k--) {
            double seconds = lengths[starts.slot(k)];
            held += seconds;
            squares += seconds * seconds;
        }
        boolean rare = holds >= MIN_HOLDS && held * 1000.0D >= MIN_HELD_MS + marginMs
                && calmSeconds >= MIN_CALM_SECONDS && chance() < CHANCE;
        if (rare) {
            starts.clear();
        }
        return rare;
    }

    /** The chance that the line holds this much in a window by itself. */
    private double chance() {
        double usual = calmHeld + PRIOR_HOLD_SECONDS;
        double hold = (calmSquares + PRIOR_HOLD_SECONDS * PRIOR_HOLD_SECONDS + squares) / (usual + held);
        double known = knownSeconds();
        return Chance.negativeBinomial((int) (held / hold), usual / hold, known / (known + WINDOW_SECONDS));
    }

    /**
     * The window was held for more than half of its time: worth two failures. A line that loses packets holds for a tenth
     * of it, and a Blink of 2 s has only four or five holds in one, too few for a second failure on holds of its own.
     */
    boolean mostlyHeld() {
        return held > WINDOW_SECONDS / 2.0D;
    }

    double heldMs() {
        return held * 1000.0D;
    }

    int holds() {
        return holds;
    }

    /** What the line holds in a window by itself, on average. */
    double usualMs() {
        return (calmHeld + PRIOR_HOLD_SECONDS) / knownSeconds() * WINDOW_SECONDS * 1000.0D;
    }
}
