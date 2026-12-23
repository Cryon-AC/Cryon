package com.rajozost.anticheat.core.check;

import java.util.function.Consumer;

/** A check that can show its rules: what {@code /ac info} lists of each is its failures, flags and buffer. */
public interface RuleSource {

    /** Gives every {@link SubCheck}; a rule judged in two places comes twice. */
    void rules(Consumer<SubCheck> each);
}
