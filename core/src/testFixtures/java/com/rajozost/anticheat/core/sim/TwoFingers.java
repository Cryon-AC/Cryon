package com.rajozost.anticheat.core.sim;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Butterfly clicking: two fingers on one mouse button that press in turns, each once per cycle. The clicks of a
 * finger follow the cycle, not the last click, so a late press makes the gap before it longer and the one after it
 * shorter. No recording of such a hand exists yet; the shares of double clicks and hesitations are far below what the
 * recorded one-finger hands have (7-16 % of the gaps), so a real one is easier to tell from a program.
 */
public final class TwoFingers {

    /** The tempo of the next cycle keeps this much of the last one's error, whose spread is {@link #DRIFT}. */
    private static final double TEMPO_KEPT = 0.97D;
    private static final double DRIFT = 0.03D;
    /** The cycle grows by this share over the first ten seconds of a fight. */
    private static final double FATIGUE = 0.2D;
    private static final double HESITATION_MS = 200.0D;

    /** Clicks per second at the start of a fight. */
    public double cps = 16.0D;
    /** When in the cycle the second finger presses: 0.5 is half-way, even turns. */
    public double turn = 0.5D;
    /** Error of each press and of each cycle, as shares of the cycle. */
    public double press = 0.04D;
    public double cycle = 0.05D;
    /** Presses that bounce into a double click, and presses followed by a pause. */
    public double doubles = 0.02D;
    public double hesitations = 0.02D;

    /** The press times (ms) of fights of 4-16 s with 1-9 s between them, up to {@code endMs}. */
    public List<Double> session(Random r, double endMs) {
        List<Double> presses = new ArrayList<>();
        for (double from = 1_000.0D + r.nextInt(50); from < endMs; ) {
            double to = Math.min(endMs, from + 4_000.0D + r.nextInt(12_000));
            fight(r, from, to, presses);
            from = to + 1_000.0D + r.nextInt(8_000);
        }
        presses.sort(null);
        return presses;
    }

    private void fight(Random r, double from, double to, List<Double> presses) {
        double usual = 2_000.0D / cps;
        double tempo = 0.0D;
        double last = -1.0D;
        for (double at = from; at < to; ) {
            tempo = TEMPO_KEPT * tempo + DRIFT * Math.sqrt(1.0D - TEMPO_KEPT * TEMPO_KEPT) * r.nextGaussian();
            double length = usual * (1.0D + tempo) * (1.0D + FATIGUE * Math.min(1.0D, (at - from) / 10_000.0D));
            for (double finger = 0.0D; finger <= turn; finger += turn) {
                last = Math.max(last + 1.0D, at + finger * length + press * usual * r.nextGaussian());
                presses.add(last);
                if (r.nextDouble() < doubles) {
                    last += 12.0D + 20.0D * r.nextDouble();
                    presses.add(last);
                }
            }
            at += length * (1.0D + cycle * r.nextGaussian());
            if (r.nextDouble() < 2.0D * hesitations) {
                at += -Math.log(1.0D - r.nextDouble()) * HESITATION_MS;
            }
        }
    }
}
