package com.rajozost.anticheat.core.check.pingspoof;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.util.RecentFlags;
import com.rajozost.anticheat.core.util.RecentTimes;
import com.rajozost.anticheat.core.util.Stamps;

/**
 * PingSpoofD: the client ran ticks long after its machine had transactions that it only answered later
 * ({@link com.rajozost.anticheat.core.latency.SocketAcks#unreadNanos}).
 */
public final class KernelHold {

    /**
     * Of the last {@value #WINDOW} seconds with answers to judge, {@value #NEED} must be held ones, and those within
     * {@link #RECENT_NANOS}: on a calm line most seconds have none, so ten of them can reach many minutes back.
     */
    private static final int WINDOW = 10;
    private static final int NEED = 6;
    private static final long RECENT_NANOS = 120 * PingSpoofChecks.SECOND;

    private final SubCheck rule;
    /** The second in progress: answers judged, held ones and the longest hold. */
    private long second = Long.MIN_VALUE;
    private int answers;
    private int held;
    private long longest;
    private final RecentFlags heldSeconds = new RecentFlags(WINDOW);
    private final RecentTimes heldAt = new RecentTimes(8);
    private long judged;
    private long maxHold = Long.MIN_VALUE;

    KernelHold(SubCheck rule) {
        this.rule = rule;
    }

    void onAnswer(PlayerContext player, long sequence, long nanos) {
        if (second != nanos / PingSpoofChecks.SECOND) {
            second = nanos / PingSpoofChecks.SECOND;
            secondEnds(player, nanos);
        }
        // A game that froze runs no tick before it answers, and an outbound hold is BlinkB-F's and FakeLagA's. If another
        // machine acknowledges for the player, a packet lost behind it looks held.
        long hold = player.socket().unreadNanos(sequence);
        if (hold == Stamps.NEVER || player.socket().relayed() || player.latency().hasOverflowed()) {
            return;
        }
        judged++;
        maxHold = Math.max(maxHold, hold);
        answers++;
        if (hold > Math.max((long) (rule.settings().margin * 1e6), player.socket().marginNanos())) {
            held++;
            longest = Math.max(longest, hold);
        }
    }

    private void secondEnds(PlayerContext player, long nanos) {
        if (answers >= 2) {
            boolean heldSecond = held * 2 >= answers;
            heldSeconds.add(heldSecond);
            if (heldSecond) {
                heldAt.add(nanos);
            }
            CheckSettings s = rule.settings();
            if (!heldSecond) {
                rule.pass(s);
            } else if (s.enabled && heldSeconds.count() >= NEED && heldAt.within(nanos, RECENT_NANOS) >= NEED) {
                rule.failWeighted(player, 1.0D, longest / 1e6, String.format("held %d of %d transactions: ticks ran without "
                                + "them over %.0f ms after the client's machine had them (up to %.0f ms), in %d of the "
                                + "last %d seconds judged", held, answers, s.margin, longest / 1e6, heldSeconds.count(),
                        heldSeconds.size()));
            }
        }
        answers = 0;
        held = 0;
        longest = 0L;
    }

    /** Transactions that a tick could have run without. */
    public long judged() {
        return judged;
    }

    /** The longest hold seen, or Long.MIN_VALUE. */
    public long maxHoldNanos() {
        return maxHold;
    }
}
