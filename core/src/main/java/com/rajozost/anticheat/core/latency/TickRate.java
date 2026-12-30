package com.rajozost.anticheat.core.latency;

/**
 * How long one client tick takes under a modern server's {@code /tick} command (1.20.3+), as this client has it. The
 * client's timer divides real time by {@code max(50 ms, 1 s / rate)} while the game runs normally and by 50 ms while it
 * is frozen ({@code Minecraft.getTickTargetMillis}): a rate above 20 never makes the client tick faster.
 *
 * <p>The client applies a change when it handles the packet, so the length is known exactly only once a transaction
 * written after it is answered. Until then, and for the ticks that vanilla still runs with the old length after it, both
 * lengths are possible: {@link #shortest} and {@link #longest}. Those ticks are the rest of the frame that handled the
 * packet (its tick count was computed before) and the first tick of a later one, which began under the old length; a
 * later frame shows by a newer transaction answer. The end of a freeze takes one tick more to apply
 * ({@code TickRateManager.tick} sets {@code runGameElements}), which that frame's tick is.
 *
 * <p>Network thread only; fixed size.
 */
public final class TickRate {

    /** 20 ticks per second: the fastest a vanilla client runs. */
    public static final long NORMAL_NANOS = 50_000_000L;

    private static final int PENDING = 8;

    private float rate = 20.0F;
    private boolean frozen;

    /** The length before the oldest change that may still be on its way. */
    private long settled = NORMAL_NANOS;
    // The changes on their way, oldest first: the length each one sets, the transaction written before it, and the
    // ticks it takes after it is handled (/tick step). low and high span the lengths of changes merged into one.
    private final long[] length = new long[PENDING];
    private final long[] low = new long[PENDING];
    private final long[] high = new long[PENDING];
    private final long[] sequence = new long[PENDING];
    private final int[] steps = new int[PENDING];
    private int count;
    /** At most this many ticks of the last /tick step are left, and the transaction written before it. */
    private int stepping;
    private long stepSequence;

    /** The oldest change was handled: the newest answer at the first tick after it. -1 while not proven. */
    private long provenAt = -1;
    private int stepsLeft;
    /** The previous tick was the last one the oldest change's old length could reach. */
    private boolean over;

    private long shortest = NORMAL_NANOS;
    private long longest = NORMAL_NANOS;
    private int changes;

    /** {@code ClientboundTickingStatePacket}, written after transaction {@code seq}. */
    public void state(float rate, boolean frozen, long seq) {
        this.rate = rate;
        this.frozen = frozen;
        if (frozen && stepping > 0) {
            // TickRateManager.frozenTicksToRun outlives a state packet: the steps left run at the new rate.
            stepThenFreeze(stepping, seq);
        } else {
            change(frozen ? NORMAL_NANOS : serverTick(), 0, seq);
        }
    }

    /** {@code ClientboundTickingStepPacket}: a frozen client runs this many ticks normally, then freezes again. */
    public void step(int ticks, long seq) {
        // Also at 20 ticks a second or before a freeze, where it changes nothing yet: a rate or a freeze may follow.
        stepping = Math.max(ticks, 0);
        stepSequence = seq;
        if (frozen && ticks > 0) {
            stepThenFreeze(ticks, seq);
        }
    }

    private void stepThenFreeze(int ticks, long seq) {
        long normal = serverTick();
        change(normal, 0, seq);
        if (normal != NORMAL_NANOS) {
            change(NORMAL_NANOS, ticks, seq);
        }
    }

    /** A respawn may give the client a new world, which ticks normally until the server sends its state again. */
    public void newWorld(long seq) {
        change(NORMAL_NANOS, 0, seq);
    }

    /** How long the server's own ticks take, also while it is frozen: 50 ms at least. */
    public long serverTick() {
        // TickRateManager.setTickRate: no slower than one tick per second.
        return Math.max(NORMAL_NANOS, (long) (1.0E9D / Math.max(rate, 1.0F)));
    }

    private void change(long to, int ticks, long seq) {
        if (to == (count == 0 ? settled : length[count - 1]) && ticks == 0) {
            return;
        }
        int i = count;
        if (count == PENDING) {
            // More changes than one round trip should hold: the newest ones become one, with every length they had.
            i--;
            low[i] = Math.min(low[i], to);
            high[i] = Math.max(high[i], to);
            steps[i] += ticks;
        } else {
            count++;
            low[i] = to;
            high[i] = to;
            steps[i] = ticks;
        }
        length[i] = to;
        sequence[i] = seq;
        span();
    }

    /** Before each client tick is judged; {@code acked} is the newest transaction the client has answered. */
    public void onTick(long acked) {
        if (stepping > 0 && acked > stepSequence) {
            stepping--;
        }
        if (count == 0) {
            return;
        }
        if (over) {
            over = false;
            provenAt = -1;
            settled = length[0];
            count--;
            for (int i = 0; i < count; i++) {
                length[i] = length[i + 1];
                low[i] = low[i + 1];
                high[i] = high[i + 1];
                sequence[i] = sequence[i + 1];
                steps[i] = steps[i + 1];
            }
            span();
            if (count == 0) {
                return;
            }
        }
        if (provenAt < 0) {
            if (acked > sequence[0]) {
                provenAt = acked;
                stepsLeft = steps[0];
            }
        } else if (stepsLeft > 0) {
            stepsLeft--;
            provenAt = acked;
        } else if (acked != provenAt) {
            over = true;
        }
    }

    private void span() {
        long min = settled;
        long max = settled;
        for (int i = 0; i < count; i++) {
            min = Math.min(min, low[i]);
            max = Math.max(max, high[i]);
        }
        if (min != shortest || max != longest) {
            shortest = min;
            longest = max;
            changes++;
        }
    }

    /** The latest state sent ({@link #state}). */
    public float rate() {
        return rate;
    }

    public boolean frozen() {
        return frozen;
    }

    /** The shortest tick the client may run now (nanos). */
    public long shortest() {
        return shortest;
    }

    /** The longest tick the client may run now (nanos). */
    public long longest() {
        return longest;
    }

    /**
     * Whether the client surely runs 20 ticks a second, and the server at least that many, also while it is frozen
     * ({@code rate}: null when the client was never sent one).
     */
    public static boolean normal(TickRate rate) {
        return rate == null || rate.longest == NORMAL_NANOS && rate.serverTick() == NORMAL_NANOS;
    }

    /** How often {@link #shortest} or {@link #longest} has changed. */
    public int changes() {
        return changes;
    }
}
