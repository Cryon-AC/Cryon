package com.rajozost.anticheat.core.self;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.latency.SyncedValue;

/**
 * Whether a client of a modern server may glide or spin with a Riptide trident: moves the movement engine does not play.
 * Network thread.
 */
public final class OtherMoves {

    /** {@code Entity.FLAG_FALL_FLYING}, of the own flag byte. */
    private static final int GLIDES = 0x80;
    /** Own pings the server answers a start in: refused or not, it writes the flags again. */
    private static final int ANSWER = 100;

    /** 1 while the server has it gliding, or spinning. */
    private final SyncedValue glides = new SyncedValue(0.0D);
    private final SyncedValue spins = new SyncedValue(0.0D);
    /** The client started to glide by itself, after this many own pings; the first flags written since end that. */
    private long started = -1L;
    private long told = -1L;

    /** The client started to glide: it does from now on, until flags the server writes say otherwise. */
    void onGlide(long sent) {
        started = sent;
        told = -1L;
    }

    /** The server's flags for the client itself, written after transaction {@code sent}. */
    void onFlags(int flags, long sent) {
        glides.set((flags & GLIDES) != 0 ? 1.0D : 0.0D, sent);
        if (started >= 0L && told < 0L) {
            told = sent;
        }
    }

    /** {@link ConnectionEvents#serverSelfUse}. */
    void onUse(int flags, long sent) {
        spins.set((flags & ConnectionEvents.USE_FLAG_SPIN) != 0 ? 1.0D : 0.0D, sent);
    }

    void onAcked(long acked, long sent) {
        glides.onAcked(acked);
        spins.onAcked(acked);
        if (told >= 0L && acked > told || started >= 0L && sent - started > ANSWER) {
            started = -1L;
            told = -1L;
        }
    }

    /** The server says that it glides or spins, or did when the client may still think so. */
    public boolean possible() {
        return glides.high() > 0.0D || spins.high() > 0.0D;
    }

    /** The client says that it glides, which only holds if it wears something to glide with. */
    public boolean glideStarted() {
        return started >= 0L;
    }
}
