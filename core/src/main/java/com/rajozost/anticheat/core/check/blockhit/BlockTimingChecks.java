package com.rajozost.anticheat.core.check.blockhit;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.ReachScan;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.version.TickGrid;

import java.util.function.Supplier;

/**
 * BlockHitB: an AutoBlock on the player's own hurt time. A sword block halves the next hit, and one that starts right
 * before the player can be hurt again (10 ticks after the last hit) costs the fewest hits of its own. A module counts
 * the ticks since the hit it took, so its block starts the same number of ticks after every one. A hand that aims at
 * the next hit, or answers the last one, presses 25 ms off (one standard deviation) at the very best, which gives the
 * same tick again {@link #HAND} of the time.
 *
 * <p>One sample per hit taken: the first block that starts after it, {@value #SOONEST}-{@value #LATEST} ticks later. A
 * module blocks only with an opponent in range, so a hit counts only if some player is certainly within reach in the
 * expected tick, whatever became of the block. Only a press of the hand is a start: not a block the client begins again
 * by itself with the key held, after the server gave it another sword. The knockback has to be placed in one certain
 * tick by the transactions around it, and the ticks up to the block have to be certain ({@link TickGrid}).
 *
 * <p>See {@code docs/checks/blockhit.md}. Network thread only; O(1) per packet, one scan of the tracked players in the
 * expected tick; no allocation unless it reports.
 */
public final class BlockTimingChecks extends CheckFamily implements PlayerContext.TickListener,
        PlayerContext.ItemUseListener, PlayerContext.MotionListener, PlayerContext.TransactionListener,
        TickGrid.Ticks {

    /** Share of a hand's blocks in the tick it hits most often, at most; and a module's. */
    static final double HAND = 0.7D;
    private static final double MODULE = 0.92D;
    private static final double SAME = Math.log(MODULE / HAND);
    private static final double OTHER = Math.log((1.0D - MODULE) / (1.0D - HAND));
    /** Ticks after the hit in which a block may be meant for the next one. */
    static final int SOONEST = 2;
    static final int LATEST = 12;
    /**
     * A button pressed several times between two hits falls in with them: at 10 presses a second every fifth one comes
     * 10 ticks after the one before. So a block speaks for a module only if the one before is this many ticks back.
     */
    private static final int APART = 8;
    /** Smallest knockback (blocks per tick) that counts as a hit's. */
    private static final double MIN_KNOCKBACK = 0.1D;
    /** Modules look from 3 blocks on, some to the box without its border of 0.1. */
    private static final double REACH = 2.8D;
    /** Knockbacks the client has not handled yet. */
    private static final int PENDING = 8;
    private static final long TICK = 50_000_000L;
    private static final long LATE = 25_000_000L;
    /** Two ticks closer together than this ran in one frame, with the clicks of both. */
    private static final long FRAME = 20_000_000L;

    private final SubCheck check = checks[0];
    private final Evidence evidence = new Evidence(1);
    private final TickGrid grid = new TickGrid(this);
    private final ReachScan reach = new ReachScan(REACH);

    /** The transaction written before each knockback on its way, oldest first. */
    private final long[] pending = new long[PENDING];
    private int pendingCount;
    /** The tick that handled the last hit, until its block has started; 0: none. */
    private long hurtTick;
    /** The tick of the first block since, 0 for none. */
    private long blockTick;
    /** ... and of the last block before that one. */
    private long blockBefore = -APART;
    private boolean blocking;
    /** The last use ended by the hand: the next one is a press. */
    private boolean keyUp = true;
    private long teleports;

    /** Ticks from a hit to the block after it, as seen last; 0: none yet. */
    private int expected;
    private int same;
    private int other;
    private double most;
    private long judged;

    public BlockTimingChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.BLOCKHIT_B);
    }

    // ---- packets ---------------------------------------------------------------------------------------------------

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        if (x * x + z * z < MIN_KNOCKBACK * MIN_KNOCKBACK) {
            return;
        }
        if (pendingCount == PENDING) {
            removePending();
        }
        pending[pendingCount++] = player.latency().sentSequence();
    }

    @Override
    public void onItemUse(PlayerContext player, int kind, long nanos) {
        grid.arrive(player, nanos);
        onItemUse(player, kind);
    }

    /** Called on its own for a use of a 1.9+ client's off hand. */
    @Override
    public void onItemUse(PlayerContext player, int kind) {
        boolean block = kind == ConnectionEvents.USE_BLOCK;
        if (block && !blocking && blockTick == 0L) {
            if (keyUp) {
                blockTick = grid.open();
            } else {
                hurtTick = 0L;
            }
        }
        blocking = block;
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        if (blocking || !fromServer) {
            keyUp = !fromServer;
        }
        blocking = false;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        grid.acked(player, sequence, nanos);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        grid.tick(player, nanos);
    }

    @Override
    public void onTickClosed(PlayerContext player, boolean idle) {
        long tick = grid.last();
        boolean usable = player.self().hasPosition() && !player.selfPossiblyRiding()
                && player.placements() == teleports && !player.camera().cameraMayBeAway();
        teleports = player.placements();
        if (!usable) {
            hurtTick = 0L;
        }
        if (hurtTick != 0L) {
            wait(player, (int) (tick - hurtTick));
        }
        blockBefore = blockTick != 0L ? blockTick : blockBefore;
        blockTick = 0L;
        hurt(tick);
    }

    /**
     * A tick, {@code age} after the hit, is over. A module looks for its opponent between the end of the tick before and
     * the end of this one, so there has to be one in reach at both.
     */
    private void wait(PlayerContext player, int age) {
        boolean open = blockTick == 0L;
        boolean expects = expected != 0 && (age == expected || open && age == expected - 1);
        if (age > LATEST || expects && !reach.anyone(player)) {
            hurtTick = 0L;
        } else if (!open) {
            judge(player, age);
            hurtTick = 0L;
        }
    }

    /** Whether the client handled a hit in {@code tick}, for certain and before that tick's clicks. */
    private void hurt(long tick) {
        while (pendingCount > 0 && grid.maybeAnswered(tick) > pending[0]) {
            boolean placed = tick > 1L && grid.maybeAnswered(tick - 1L) < pending[0]
                    && grid.answered(tick) > pending[0];
            hurtTick = placed ? tick : 0L;
            removePending();
        }
    }

    private void removePending() {
        System.arraycopy(pending, 1, pending, 0, --pendingCount);
    }

    // ---- judgement -------------------------------------------------------------------------------------------------

    private void judge(PlayerContext player, int age) {
        judged++;
        if (expected != 0 && age == expected) {
            if (blockTick - blockBefore < APART || !certain(hurtTick, blockTick)) {
                return;
            }
            same++;
            evidence.add(0, SAME);
            most = Math.max(most, evidence.value());
            settle(player);
            return;
        }
        if (expected != 0) {
            other++;
            if (evidence.add(0, OTHER)) {
                settle(player);
                return;
            }
            settle(player);
        }
        expected = age >= SOONEST ? age : 0;
        same = 0;
        other = 0;
    }

    /** Every tick between them is proven one tick, and they came as far apart as ticks do. */
    private boolean certain(long from, long to) {
        for (long t = from; t <= to; t++) {
            if (!grid.single(t) || t > from && grid.arrived(t) - grid.arrived(t - 1L) < FRAME) {
                return false;
            }
        }
        return grid.arrived(to) - grid.arrived(from) <= (to - from) * TICK + LATE;
    }

    private void settle(PlayerContext player) {
        int result = evidence.settle();
        CheckSettings s = settings(CheckType.BLOCKHIT_B);
        if (result < 0) {
            check.pass(s);
        } else if (result > 0 && s.enabled) {
            check.fail(player, s, sink, 1.0D, String.format("its sword block started exactly %d ticks after the hit it"
                    + " took, %d of %d times with an opponent in reach", expected, same, same + other));
        }
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    /** Hits taken with a block after them. */
    public long judged() {
        return judged;
    }

    /** The most evidence there was, {@link Evidence#FIRST} reports. */
    public double mostEvidence() {
        return most;
    }
}
