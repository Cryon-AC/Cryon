package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * What a 1.9+ client's movement this tick may depend on beyond 1.8.9: Levitation, Slow Falling and elytra gliding,
 * each as the client may hold it now. A change written after transaction {@code seq} is processed once the client
 * answered a later one ({@code acked > seq}), may be when it answered that one ({@code acked == seq}), and is not
 * before, as {@code ClientJumpBoost} counts Jump Boost; so every value is a range ({@link #low}/{@link #high}). Single writer (the connection's netty thread); allocation-free.
 */
public final class SpecialState {

    /** Potion ids as 1.9-1.20.4 send them (1-based); a 1.20.5+ bridge passes the same numbers. */
    public static final int LEVITATION = 25;
    public static final int SLOW_FALLING = 28;

    /** {@code S1C} shared flag 7 ({@code 0x80}): fall flying (gliding with an elytra). */
    public static final int FLAG_FALL_FLYING = 0x80;

    /** Value index for {@link #low}/{@link #high}: Levitation amplifier + 1 (0 = none). */
    public static final int LEVITATION_LEVEL = 0;
    /** Slow Falling amplifier + 1 (0 = none). */
    public static final int SLOW_FALLING_LEVEL = 1;
    /** 1 while gliding. */
    public static final int GLIDING = 2;

    private static final int VALUES = 3;

    private final int[] held = new int[VALUES];
    private final int[] lo = new int[VALUES];
    private final int[] hi = new int[VALUES];
    private final int[] latest = new int[VALUES];
    private final long[] seq = {-1L, -1L, -1L};
    /** Transaction before the oldest change still on its way. */
    private final long[] first = new long[VALUES];

    /** {@code S1D}/{@code S1E} for this player; {@code amplifier} -1 when removed. */
    public void effect(int effectId, int amplifier, long sentSeq, long acked) {
        int level = Math.max(0, amplifier + 1);
        if (effectId == LEVITATION) {
            send(LEVITATION_LEVEL, level, sentSeq, acked);
        } else if (effectId == SLOW_FALLING) {
            send(SLOW_FALLING_LEVEL, level, sentSeq, acked);
        }
    }

    /** The server's echo of the own flag byte ({@code S1C}). */
    public void serverFlags(int flags, long sentSeq, long acked) {
        send(GLIDING, (flags & FLAG_FALL_FLYING) != 0 ? 1 : 0, sentSeq, acked);
    }

    /**
     * {@code START_FALL_FLYING} from the client. From 1.15 the client set its own flag before sending it
     * ({@code tryToStartFallFlying}), so it glides from this tick on until the server says otherwise; 1.9-1.14 only
     * ask, and glide once the server's flag arrives.
     */
    public void clientStartGliding(int protocol, long acked) {
        settle(GLIDING, acked);
        if (protocol >= Protocols.V1_15) {
            // A server flag still in flight overrides it when it arrives, so it stays in the range.
            held[GLIDING] = 1;
        }
    }

    /** Respawn, a dimension change or a new join: the client starts without effects and not gliding. */
    public void reset() {
        for (int i = 0; i < VALUES; i++) {
            held[i] = 0;
            lo[i] = 0;
            hi[i] = 0;
            latest[i] = 0;
            seq[i] = -1L;
        }
    }

    /** Lowest value the client may hold at the given acked sequence. */
    public int low(int value, long acked) {
        settle(value, acked);
        return maybe(value, acked) ? Math.min(held[value], lo[value]) : held[value];
    }

    /** Highest value the client may hold at the given acked sequence. */
    public int high(int value, long acked) {
        settle(value, acked);
        return maybe(value, acked) ? Math.max(held[value], hi[value]) : held[value];
    }

    /** Whether the value is known exactly at the given acked sequence. */
    public boolean certain(int value, long acked) {
        return low(value, acked) == high(value, acked);
    }

    /** A change is on its way and the client may already have processed it (the last one at least was answered). */
    private boolean maybe(int value, long acked) {
        return seq[value] >= 0 && first[value] <= acked;
    }

    private void send(int value, int v, long sentSeq, long acked) {
        settle(value, acked);
        if (seq[value] < 0) {
            lo[value] = v;
            hi[value] = v;
            first[value] = sentSeq;
        } else {
            // Several in flight: the client holds the settled one or any of them until the last is answered.
            lo[value] = Math.min(lo[value], v);
            hi[value] = Math.max(hi[value], v);
        }
        seq[value] = sentSeq;
        latest[value] = v;
    }

    private void settle(int value, long acked) {
        if (seq[value] >= 0 && acked > seq[value]) {
            held[value] = latest[value];
            lo[value] = held[value];
            hi[value] = held[value];
            seq[value] = -1L;
        }
    }
}
