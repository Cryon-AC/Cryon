package com.rajozost.anticheat.core.check.autototem;

import com.rajozost.anticheat.core.check.Surprises;

import java.util.function.Consumer;

/**
 * Staff wants to know now whether a player's off hand is a module's ({@link TotemBaitChecks#ask}): so many look-alikes, also
 * if nothing speaks for one yet, and what became of them. Built on any thread, then the network thread's until it is over.
 */
public final class TotemQuestion {

    /** Client ticks until it ends without all of them. */
    static final int LONGEST = 1_200;

    private final int most;
    private final Consumer<TotemQuestion> end;
    private final StringBuilder delays = new StringBuilder();
    private int ticks;
    private int dealt;
    private int answered;
    private int early;
    private boolean certain;

    /** {@code end} is called once, on the network thread. */
    public TotemQuestion(int most, Consumer<TotemQuestion> end) {
        this.most = most;
        this.end = end;
    }

    /** One more tick has passed; true once it has taken too long. */
    boolean late() {
        return ++ticks > LONGEST;
    }

    /** {@link Surprises#deal}; true if it was the last one. */
    boolean dealt(int answer) {
        if (answer == Surprises.EARLY) {
            early++;
            return false;
        }
        dealt++;
        if (answer >= 0) {
            answered++;
            delays.append(delays.length() == 0 ? "" : ", ").append(answer);
        }
        return dealt >= most;
    }

    void over(boolean certain) {
        this.certain = certain;
        end.accept(this);
    }

    /** The look-alikes it was given. */
    public int dealt() {
        return dealt;
    }

    /** Those it put a new totem over. */
    public int answered() {
        return answered;
    }

    /** Totems put into the off hand with nothing to answer: a hand's, or a key that is held. */
    public int early() {
        return early;
    }

    /** The ticks from a look-alike to the new totem, one after the other. */
    public String delays() {
        return delays.toString();
    }

    public boolean finished() {
        return dealt >= most;
    }

    /** The rule itself is sure of it. */
    public boolean certain() {
        return certain;
    }
}
