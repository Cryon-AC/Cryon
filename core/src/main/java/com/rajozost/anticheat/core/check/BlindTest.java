package com.rajozost.anticheat.core.check;

/**
 * A client is given something that looks and works the same for its player whether it is real or not, drawn anew for each
 * window: {@value #FAKES} of the time a look-alike that only a program can tell apart. Two things speak against the player,
 * and a report needs {@link Evidence#FIRST} of both:
 *
 * <ul>
 *   <li><b>It knows the draw.</b> What a hand does cannot depend on the draw, however it plays: the windows it acts in hold
 *       look-alikes as often as those it does nothing in. A program acts on look-alikes and leaves the real ones alone.
 *       Nothing is assumed about hands, only that they cannot see it: on average one needs a million windows.</li>
 *   <li><b>It never fails to act.</b> A mod may tell its player what only a program sees (a warning while the off hand holds
 *       no totem). Then the hand knows too, but in a fight it does not act in time more than {@value #TOLD} of the time,
 *       look-alike after look-alike, with the real thing on its screen. Fewer than one player in a hundred has such a mod,
 *       so this starts at ln 100.</li>
 * </ul>
 *
 * <p>The count starts at a look-alike that was acted on, so real ones left alone never speak on their own. Not thread-safe;
 * no allocation.
 */
public final class BlindTest {

    /** The share of look-alikes that whoever draws has to keep to. */
    public static final double FAKES = 0.75D;
    /** How often a program acts on a look-alike in time, and on a real one. */
    private static final double STEADY = 0.97D;
    private static final double ASTRAY = 0.02D;
    /** ln of how much more often such a window is the one drawn when a program acts, or does nothing, than by chance. */
    private static final double ACTED = STEADY * FAKES + ASTRAY * (1D - FAKES);
    private static final double FAKE_ACTED = Math.log(STEADY / ACTED);
    private static final double REAL_ACTED = Math.log(ASTRAY / ACTED);
    private static final double FAKE_LEFT = Math.log((1D - STEADY) / (1D - ACTED));
    private static final double REAL_LEFT = Math.log((1D - ASTRAY) / (1D - ACTED));
    /** How often a hand that is told acts on a look-alike in time. */
    private static final double TOLD = 0.8D;
    private static final double ACTS = Math.log(STEADY / TOLD);
    private static final double FAILS = Math.log((1D - STEADY) / (1D - TOLD));
    private static final double FEW = Math.log(100D);

    private final Evidence knows = new Evidence(1);
    private final Evidence acts = new Evidence(1);
    /** Since nothing spoke for a program: look-alikes and real ones, and those acted on. */
    private int fakes;
    private int fakesTaken;
    private int reals;
    private int realsTaken;
    private long windows;

    /**
     * One window is over; as {@link Evidence#settle()}. {@code timed}: a program has had to act within the time it had,
     * otherwise a look-alike left alone says nothing about how steady it is.
     */
    public int window(boolean fake, boolean acted, boolean timed) {
        windows++;
        if (knows.value() == 0D && !(fake && acted)) {
            return 0;
        }
        fakes += fake ? 1 : 0;
        fakesTaken += fake && acted ? 1 : 0;
        reals += fake ? 0 : 1;
        realsTaken += !fake && acted ? 1 : 0;
        if (fake && timed) {
            acts.add(0, acted ? ACTS : FAILS);
        }
        if (!knows.add(0, fake ? acted ? FAKE_ACTED : FAKE_LEFT : acted ? REAL_ACTED : REAL_LEFT)) {
            fakes = 0;
            fakesTaken = 0;
            reals = 0;
            realsTaken = 0;
        }
        return knows.settle(evidence());
    }

    /** Whether more windows can still tell: something speaks for a program, and it is not yet certain. */
    public boolean undecided() {
        return knows.value() > 0D && acts.value() > 0D && evidence() < Evidence.FIRST + 2D * Evidence.NEXT;
    }

    /** {@code 12 of 12 look-alikes and 0 of 11 real ones}. */
    public String counts() {
        return fakesTaken + " of " + fakes + " look-alikes and " + realsTaken + " of " + reals + " real ones";
    }

    /** The weaker of the two, which counts only from the first look-alike acted on: reported from {@link Evidence#FIRST} on. */
    public double evidence() {
        return Math.min(knows.value(), FEW + acts.value());
    }

    /** Windows that ended with a result. */
    public long windows() {
        return windows;
    }
}
