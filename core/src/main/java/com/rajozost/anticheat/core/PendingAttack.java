package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackResult;

/**
 * An attack waiting for the flying packet that ends its tick: its packet order facts, how far the client's answers were
 * behind when it arrived, and where a client that answers within its window would have shown the target
 * ({@link HeldAnswers#date}).
 */
final class PendingAttack {

    /** Points of a fresh view; a view that needs more is coarsened ({@code TrackedPlayer.freshView}). */
    static final int MAX_FRESH_POINTS = 24;

    int target;
    long nanos;
    long serial;
    boolean swung;
    boolean afterAction;
    boolean afterMovement;
    byte charge;
    long acked;
    long teleportAnswers;
    /** The client's sneak state as it last sent it before the attack ({@link Attacker}). */
    boolean sneaking;

    // How far the answers were behind (AttackResult.heldNanos, floorNanos, windowNanos, answersStalled): -1 unknown.
    long held;
    long floor;
    long window;
    boolean stalled;
    boolean uploadFull;
    /**
     * The newest own transaction a client answering within the window had answered when the attack arrived, or -1 when
     * there is no window (no floor yet).
     */
    long freshSeq;
    /** The fresh view's points: x, y, z, radius each. */
    final double[] fresh = new double[MAX_FRESH_POINTS * 4];
    int freshCount;

    /** Nothing is known of what the client held back. */
    void unknownView() {
        held = -1L;
        floor = -1L;
        window = -1L;
        stalled = false;
        uploadFull = false;
        freshSeq = -1L;
        freshCount = 0;
    }

    /** Hands its facts to the attack's result. */
    void describe(AttackResult r) {
        r.targetId = target;
        r.serial = serial;
        r.arrivalNanos = nanos;
        r.swung = swung;
        r.afterEntityAction = afterAction;
        r.afterMovement = afterMovement;
        r.ackedSequenceAtArrival = acked;
        r.teleportAnswersAtArrival = teleportAnswers;
        r.heldNanos = held;
        r.floorNanos = floor;
        r.windowNanos = window;
        r.answersStalled = stalled;
        r.uploadFull = uploadFull;
        r.answersHeld = freshSeq > acked;
    }
}
