package com.rajozost.anticheat.core.check;

/** Receives violations on the player's network thread. Must not block. */
public interface ViolationSink {

    void onViolation(Violation violation);
}
