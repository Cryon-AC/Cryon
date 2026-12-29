package com.rajozost.anticheat.core.check;

/**
 * What one window says about whoever acts in it, or does not, when the client was given a look-alike there or the real
 * thing, drawn at random: the logarithm of how much more often that one is the one drawn if a program with these habits
 * plays, than by chance. A hand cannot see which it was, so what it does tells nothing about the draw, and the mean of the
 * exponential is 1 for every hand, whatever its habits are ({@link Evidence}). No allocation but for itself.
 */
final class Draw {

    private final double fakeActed;
    private final double realActed;
    private final double fakeLeft;
    private final double realLeft;

    /** {@code fakes}: the share of look-alikes; {@code onFake}, {@code onReal}: how often a program acts on them. */
    Draw(double fakes, double onFake, double onReal) {
        double acts = onFake * fakes + onReal * (1D - fakes);
        fakeActed = Math.log(onFake / acts);
        realActed = Math.log(onReal / acts);
        fakeLeft = Math.log((1D - onFake) / (1D - acts));
        realLeft = Math.log((1D - onReal) / (1D - acts));
    }

    double says(boolean fake, boolean acted) {
        return fake ? acted ? fakeActed : fakeLeft : acted ? realActed : realLeft;
    }
}
