package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.Evidence;

import java.util.Arrays;

/**
 * TriggerBotC's lots and what the clicks say about them. Every tick in which the player could be shown something that no
 * hand can see, a lot decides whether it is. A hand's click falls into the first ticks after one that was shown no more
 * often than the lots say, whatever the hand does, because it cannot depend on a lot it does not know. What clicks at what
 * it was shown does.
 *
 * <p>Each click that followed a quiet time is an e-value: {@code SURE / p} if it hit what was shown in the ticks a kind
 * looks at, {@code (1 - SURE) / (1 - p)} if not, where {@code p} is the most often one of those ticks holds a shown one by
 * chance. A tick whose lot could not be kept (a wall, one still on its way back) counts all the same, which only makes
 * {@code p} larger. Nothing is assumed about hands, so a report costs a hand a million clicks on average ({@link Evidence}).
 *
 * <p>Network thread. O(1), no allocation.
 */
final class TrapDraws {

    /**
     * Ticks on the client in which a click may have been a program's. No eye and finger answer within the first three
     * (150 ms), and few within the fourth, whose clicks say nothing where there is something to see.
     */
    static final int AGES = 4;
    /** One kind per tick, and one for any of them (a random delay). */
    private static final int KINDS = AGES + 1;
    /** How many of its clicks after a quiet time a module makes at what it is shown. */
    private static final double SURE = 0.8D;
    /** Transactions under way whose lots are kept: many times those of the longest way a trap is shown over. */
    static final int KEPT = 64;

    private final Evidence evidence = new Evidence(KINDS);
    /** By transaction: the chance that nothing was shown with it. */
    private final double[] none = new double[KEPT];
    /** By ticks since they came to the client: the chance that nothing was shown then. */
    private final double[] seen = new double[AGES];
    /** The transaction of the last lot, and the last one the client has answered. */
    private long sent;
    private long arrived;
    private boolean speaks;
    private int taken;
    private int others;

    TrapDraws() {
        Arrays.fill(none, 1D);
        Arrays.fill(seen, 1D);
    }

    /** Right before transaction {@code sequence} a lot of {@code chance} was drawn. */
    void lot(long sequence, double chance) {
        for (long s = Math.max(sent, sequence - KEPT) + 1; s <= sequence; s++) {
            none[(int) (s & KEPT - 1)] = 1D;
        }
        sent = Math.max(sent, sequence);
        none[(int) (sequence & KEPT - 1)] *= 1D - chance;
    }

    /** A tick of the client began after it had handled the transactions up to {@code sequence}. */
    void tick(long sequence) {
        System.arraycopy(seen, 0, seen, 1, AGES - 1);
        seen[0] = none(arrived, sequence);
        arrived = Math.max(arrived, sequence);
    }

    private double none(long after, long to) {
        double p = 1D;
        for (long s = Math.max(after, sent - KEPT) + 1; s <= Math.min(to, sent); s++) {
            p *= none[(int) (s & KEPT - 1)];
        }
        return p;
    }

    /**
     * The first click of this tick. {@code age}: it hit what was shown so many ticks ago, -1 if nothing shown; one that
     * the client has not answered for yet counts as age 0. A second click at the same one says nothing new: its lot is
     * used up. {@code visible}: the client may give a hint of it (the attack indicator from 1.9 on), which a quick hand
     * answers in the last of the ticks: such a click says nothing, and the other ticks' chances are those of a click
     * that is not one of these. As {@link Evidence#settle()}.
     */
    int click(int age, boolean early, boolean visible) {
        if (early) {
            seen[0] *= none(arrived, sent);
        }
        int ages = visible ? AGES - 1 : AGES;
        if (age == ages && visible) {
            skip();
            return 0;
        }
        double counts = visible ? seen[ages] : 1D;
        boolean hit = age >= 0 && age < ages && seen[age] < 1D;
        boolean any = false;
        double all = 1D;
        speaks = false;
        for (int kind = 0; kind < ages; kind++) {
            all *= seen[kind];
            any |= weigh(kind, (1D - seen[kind]) / counts, age == kind);
        }
        any |= weigh(AGES, (1D - all) / counts, hit);
        // The next click may be the same finger's: it says nothing new about these lots.
        skip();
        if (!any) {
            return 0;
        }
        taken += hit ? 1 : 0;
        others += hit ? 0 : 1;
        if (!speaks) {
            taken = 0;
            others = 0;
        }
        return evidence.settle();
    }

    /** A click that says nothing: the lots up to it have had their chance. */
    void skip() {
        Arrays.fill(seen, 1D);
    }

    private boolean weigh(int kind, double chance, boolean took) {
        boolean judged = chance > 0D && chance < SURE;
        double value = !judged ? 0D : took ? Math.log(SURE / chance) : Math.log((1D - SURE) / (1D - chance));
        speaks |= evidence.add(kind, value);
        return judged;
    }

    /** Something speaks against a hand: more lots tell sooner. */
    boolean speaks() {
        return speaks;
    }

    double evidence() {
        return evidence.value();
    }

    /** Since something spoke against the player: clicks at what it was shown, and all others that were judged. */
    int taken() {
        return taken;
    }

    int others() {
        return others;
    }
}
