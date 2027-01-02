package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.RuleGroups;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

/** What one session has been confirmed for and what was dropped or cancelled for it. Any thread unless noted. */
final class SessionPenalties {

    /** Flags per rule ({@link RuleGroups#lead}, by ordinal), whichever of its signs judged. */
    private final AtomicIntegerArray failed = new AtomicIntegerArray(CheckType.values().length);
    /** Confirmed violations per rule; the auto-ban's counters live per UUID, across rejoins. */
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

    void countCancelledAttack() {
        cancelledAttacks.incrementAndGet();
    }

    /** Attacks dropped before the server processed them because they were impossible. */
    int cancelledAttacks() {
        return cancelledAttacks.get();
    }

    /** Any thread: one more flag of the rule {@code type} is a sign of; returns the session's total for it. */
    int addFailed(CheckType type) {
        return failed.incrementAndGet(RuleGroups.lead(type).ordinal());
    }

    /** Any thread: one more confirmed violation of {@code type}; returns the session's total for it. */
    int addConfirmed(CheckType type) {
        return confirmedVl.incrementAndGet(RuleGroups.lead(type).ordinal());
    }

    /** Confirmed violations of {@code type} this session. */
    int confirmed(CheckType type) {
        return confirmedVl.get(RuleGroups.lead(type).ordinal());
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
