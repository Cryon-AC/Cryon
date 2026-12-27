package com.rajozost.anticheat.core.check.lag.lift;

/**
 * What all fights of a session show together, to add to the player's other sessions (BacktrackJ): how many times as
 * likely they are with a hold as without, for a cheat that is turned on and off as it goes. {@link FightOdds} forgets the
 * fights before the first held one, which is right for one failure but would count too much over many sessions.
 */
final class SessionOdds {

    /** The chance that the cheat is turned on or off from one fight to the next. */
    private static final double TURNED = 0.02D;

    private final Spell[] spells;

    SessionOdds(int rows) {
        spells = new Spell[rows];
        for (int i = 0; i < rows; i++) {
            spells[i] = new Spell();
        }
    }

    /** Adds a fight to one row of {@link FightOdds}; {@code log10}: how likely a cheat that is on makes it. */
    void add(int row, double log10, boolean late, double ms, double own) {
        spells[row].add(log10, late, ms, own);
    }

    /** The logarithm (base 10) of the mean over the rows, so that the honest mean is 1; 0 without fights. */
    double log10() {
        double most = most().log10;
        double sum = 0.0D;
        for (Spell spell : spells) {
            sum += Math.pow(10.0D, spell.log10 - most);
        }
        return most + Math.log10(sum / spells.length);
    }

    /** The row that says the most. */
    FightOdds.Row most() {
        Spell most = spells[0];
        for (Spell spell : spells) {
            most = spell.log10 > most.log10 ? spell : most;
        }
        return most;
    }

    void clear() {
        for (Spell spell : spells) {
            spell.clear();
        }
    }

    private static final class Spell extends FightOdds.Row {
        /** How likely the cheat is on now, if the player has it. */
        private double on = 0.5D;

        @Override
        void add(double log10, boolean isLate, double ms, double own) {
            double with = (on + TURNED - 2.0D * TURNED * on) * Math.pow(10.0D, log10);
            double without = 1.0D - on - TURNED + 2.0D * TURNED * on;
            this.log10 += Math.log10(with + without);
            on = with / (with + without);
            count(isLate, ms, own);
        }

        @Override
        void clear() {
            super.clear();
            on = 0.5D;
        }
    }
}
