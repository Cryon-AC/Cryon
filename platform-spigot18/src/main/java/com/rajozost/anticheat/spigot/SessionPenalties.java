package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.punish.SuspectWindow;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

/** What one session has been confirmed for and what was dropped or cancelled for it. Any thread unless noted. */
final class SessionPenalties {

    /** Confirmed violations per {@link CheckType} ordinal; the auto-ban's counters live per UUID, across rejoins. */
    private final AtomicIntegerArray confirmedVl = new AtomicIntegerArray(CheckType.values().length);
    /** Confirmed flags per {@link Check} ordinal, also those that cost nothing (1.9+ clients). */
    private final AtomicIntegerArray flags = new AtomicIntegerArray(Check.values().length);
    private volatile long cancelHitsUntil = Long.MIN_VALUE;
    private final AtomicInteger cancelledAttacks = new AtomicInteger();
    private final AtomicInteger mitigatedAttacks = new AtomicInteger();
    private final AtomicInteger cpsCappedAttacks = new AtomicInteger();
    /** Network thread only: when the player was last told about the CPS cap. */
    private long cpsMessageNanos;
    private boolean cpsMessageSent;
    private final AtomicInteger droppedTicks = new AtomicInteger();
    /** Which independent checks confirmed the player lately ({@link SuspectHits}). */
    final SuspectWindow suspicion = new SuspectWindow();
    private final AtomicInteger weakenedHits = new AtomicInteger();
    private final AtomicInteger harderKnockbacks = new AtomicInteger();

    void countWeakenedHit() {
        weakenedHits.incrementAndGet();
    }

    /** Hits on players that did less damage because the player was a suspect. */
    int weakenedHits() {
        return weakenedHits.get();
    }

    void countHarderKnockback() {
        harderKnockbacks.incrementAndGet();
    }

    /** Knockbacks that were made harder because the player was a suspect. */
    int harderKnockbacks() {
        return harderKnockbacks.get();
    }

    void countCancelledAttack() {
        cancelledAttacks.incrementAndGet();
    }

    /** Attacks dropped before the server processed them because they were impossible. */
    int cancelledAttacks() {
        return cancelledAttacks.get();
    }

    /** Any thread: one more confirmed violation of {@code type}; returns the session's total for it. */
    int addConfirmed(CheckType type) {
        return confirmedVl.incrementAndGet(type.ordinal());
    }

    /** Confirmed violations of {@code type} this session. */
    int confirmed(CheckType type) {
        return confirmedVl.get(type.ordinal());
    }

    void countFlag(CheckType type) {
        flags.incrementAndGet(Check.of(type).ordinal());
    }

    /** Confirmed flags of {@code check} this session. */
    int flags(Check check) {
        return flags.get(check.ordinal());
    }

    void cancelHitsUntil(long nanos) {
        if (nanos > cancelHitsUntil) {
            cancelHitsUntil = nanos;
        }
    }

    boolean hitsCancelled(long now) {
        return now < cancelHitsUntil;
    }

    void countCpsCappedAttack() {
        cpsCappedAttacks.incrementAndGet();
    }

    /** Attacks dropped by the CPS cap. */
    int cpsCappedAttacks() {
        return cpsCappedAttacks.get();
    }

    /** Network thread: true (and resets the timer) if the CPS-cap message was not sent in the last {@code every}. */
    boolean cpsMessageDue(long now, long every) {
        if (cpsMessageSent && now - cpsMessageNanos < every) {
            return false;
        }
        cpsMessageSent = true;
        cpsMessageNanos = now;
        return true;
    }

    void countMitigatedAttack() {
        mitigatedAttacks.incrementAndGet();
    }

    /** Attacks dropped because a combat check had confirmed cheating shortly before. */
    int mitigatedAttacks() {
        return mitigatedAttacks.get();
    }

    void countDroppedTick() {
        droppedTicks.incrementAndGet();
    }

    /** Movement packets dropped by timer mitigation (ticks beyond real time). */
    int droppedTicks() {
        return droppedTicks.get();
    }
}
