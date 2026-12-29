package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.LateVersion;
import com.rajozost.anticheat.core.check.Violation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One session's violations while its version is not known yet ({@link ClientVersions}): behind a proxy with ViaVersion
 * on it, the server first sees a 1.8 connection, and a 1.21 client judged by 1.8 rules for that moment would raise
 * flags it never earned. Violations come from the network thread and the drains, so the held list is locked; the
 * state is one volatile read when settled.
 */
final class VersionHold {

    /** Judged as they come. */
    static final int SETTLED = 0;
    /** Held until the version is known. */
    static final int PENDING = 1;
    /**
     * A 1.9+ client whose checks were set up for 1.8: only those count that follow the client's release by themselves
     * ({@link LateVersion}); the rest is judged by new instances (LateViaCombat).
     */
    static final int MISJUDGED = 2;
    /** A modern server's client is of another release than its checks took it for: nothing counts for a while. */
    static final int STALE = 3;
    static final int MAX_HELD = 64;
    /**
     * What a misjudged session's checks report so soon after the version was named may still rest on ticks read before
     * it: the main thread judges them from queues.
     */
    static final long STALE_NANOS = 1_000_000_000L;

    private volatile int state = SETTLED;
    private List<Violation> held;
    /** Network thread: when the wait for the version began, 0 before; and the transaction before it was named. */
    long since;
    long namedAfter;
    /** When {@link #settle} left the pending state. Guarded by this. */
    private long settledAt;

    void hold() {
        state = PENDING;
    }

    /** The version is known, and what the checks found so far was judged by another one's rules ({@link #STALE}). */
    synchronized void drop() {
        held = null;
        state = STALE;
    }

    boolean stale() {
        return state == STALE;
    }

    boolean settled() {
        return state == SETTLED;
    }

    boolean pending() {
        return state == PENDING;
    }

    boolean misjudged() {
        return state == MISJUDGED;
    }

    /**
     * False if {@code v} must not be judged now: kept while pending (at most {@link #MAX_HELD}), dropped if misjudged.
     *
     * @param now {@code System.nanoTime()}
     */
    boolean admit(Violation v, long now) {
        if (state == SETTLED) {
            return true;
        }
        synchronized (this) {
            int s = state;
            if (s == PENDING) {
                if (held == null) {
                    held = new ArrayList<>();
                }
                if (held.size() < MAX_HELD) {
                    held.add(v);
                }
                return false;
            }
            if (s == STALE) {
                return false;
            }
            return s == SETTLED || "Client".equals(v.check.family())
                    || LateVersion.judged(v.check) && now - settledAt >= STALE_NANOS;
        }
    }

    /**
     * The version is known: leaves the pending state and returns the held violations to judge now, in order (never
     * null). For a client that cannot be judged ({@code judged} false) only the facts that do not depend on the
     * version survive: a forbidden brand, mod or channel (ClientA-C).
     *
     * @param now {@code System.nanoTime()}
     */
    List<Violation> settle(boolean judged, long now) {
        List<Violation> out;
        synchronized (this) {
            out = held == null ? Collections.<Violation>emptyList() : held;
            held = null;
            settledAt = now;
            state = judged ? SETTLED : MISJUDGED;
        }
        if (judged || out.isEmpty()) {
            return out;
        }
        List<Violation> kept = new ArrayList<>();
        for (Violation v : out) {
            if (v.check == CheckType.CLIENT_A || v.check == CheckType.CLIENT_B || v.check == CheckType.CLIENT_C) {
                kept.add(v);
            }
        }
        return kept;
    }
}
