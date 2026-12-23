package com.rajozost.anticheat.core.check.anchoraura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.version.TickGrid;

import java.util.function.Supplier;

/**
 * Respawn anchors placed, charged with glowstone and set off by a module (1.16+ clients on a modern server, which says
 * which item each click was made with). The three clicks are predicted by the client, so ping plays no part, and each
 * needs another item in the main hand: {@code handleKeybinds} reads the hotbar keys before the clicks, so two of them
 * never share a tick (PacketOrderC has the ones that do) and a hand presses a slot key before the second and the third.
 *
 * <p>AnchorAuraA is one {@link Evidence} of two kinds:
 *
 * <ul>
 *   <li><b>Fast</b>: from the first click to the third in 2 ticks or less (under 150 ms), nearly every time. The fastest
 *       hands roll the slot keys under a burst of clicks: 80 ms from one click to the next (12.5 per second) gives 3
 *       ticks two times in three, 4 most of the rest and 2 once in 13 ({@link #FAST}).</li>
 *   <li><b>Steady</b>: the three clicks the same ticks apart, anchor after anchor. All clicks are cut to ticks: a hand
 *       whose clicks are off by 8 ms (one standard deviation) gets the same two spans again 0.78 of the time, at a rhythm
 *       of whole ticks; one off by 6 ms, as a drummer's, 0.84. {@value #MODULE} against {@value #HAND}: a module is
 *       known after about 100. An anchor in other ticks (counted wrong, for a module) takes 14 of them back.</li>
 * </ul>
 *
 * <p>Only spans proven one tick each count, and only if they took no longer than their ticks do: a frame that stalls
 * puts the clicks of its whole length in one tick. Network thread only; no allocation unless a check reports.
 */
public final class AnchorAuraChecks implements PlayerContext.TickListener, PlayerContext.PlaceListener,
        PlayerContext.TransactionListener, TickGrid.Ticks {

    /** Anchors followed at a time. */
    private static final int ANCHORS = 4;
    /** Set off so many ticks after it was placed (the last: and more): how much more a module does it than a hand, as a log. */
    private static final double[] FAST = {6.5D, 4.6D, 0.5D, -2D, -3.5D, -5.2D};
    /** Share of anchors in the same ticks as the one before: more than any hand's, and a module's. */
    private static final double HAND = 0.85D;
    private static final double MODULE = 0.98D;
    private static final double SAME = Math.log(MODULE / HAND);
    private static final double OTHER = Math.log((1D - MODULE) / (1D - HAND));
    private static final int SPEED = 0;
    private static final int RHYTHM = 1;
    /** An anchor set off later than this was left standing. */
    private static final int LONGEST = 40;
    private static final long TICK = 50_000_000L;
    private static final long LATE = 25_000_000L;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.ANCHORAURA_A);
    private final Evidence evidence = new Evidence(2);
    private final TickGrid grid = new TickGrid(this);

    // Anchors: ticks of the three clicks (placed 0: free), the spot and the clicked block (tall grass is replaced).
    private final long[] placed = new long[ANCHORS];
    private final long[] charged = new long[ANCHORS];
    private final long[] setOff = new long[ANCHORS];
    private final long[] spot = new long[ANCHORS];
    private final long[] clicked = new long[ANCHORS];
    private int next;

    private int face = -1;
    private int item = -1;
    private long judged;
    /** Anchors since the speed last spoke for a hand, and those within 2 ticks. */
    private int fastOf;
    private int fast;
    private int same;
    private int other;
    private int toCharge = -1;
    private int toSetOff = -1;

    public AnchorAuraChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        grid.arrive(player, nanos);
        this.face = face;
        item = player.usedItemId();
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        if (item < 0) {
            return;
        }
        long block = key(x, y, z);
        for (int i = 0; i < ANCHORS; i++) {
            if (placed[i] == 0L || setOff[i] != 0L || spot[i] != block && clicked[i] != block) {
                continue;
            }
            if (item == ConnectionEvents.ITEM_GLOWSTONE) {
                charged[i] = charged[i] == 0L ? grid.open() : charged[i];
                return;
            }
            if (charged[i] != 0L) {
                setOff[i] = grid.open();
                return;
            }
        }
        if (item == ConnectionEvents.ITEM_RESPAWN_ANCHOR) {
            int i = next;
            next = (next + 1) % ANCHORS;
            placed[i] = grid.open();
            charged[i] = 0L;
            setOff[i] = 0L;
            clicked[i] = block;
            spot[i] = key(x + (face == 5 ? 1 : face == 4 ? -1 : 0), y + (face == 1 ? 1 : face == 0 ? -1 : 0),
                    z + (face == 3 ? 1 : face == 2 ? -1 : 0));
        }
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
        for (int i = 0; i < ANCHORS; i++) {
            if (placed[i] == 0L) {
                continue;
            }
            if (setOff[i] != 0L) {
                judge(player, i);
                placed[i] = 0L;
            } else if (grid.last() - placed[i] > LONGEST) {
                placed[i] = 0L;
            }
        }
    }

    private void judge(PlayerContext player, int i) {
        long from = placed[i];
        long to = setOff[i];
        for (long t = from; t <= to; t++) {
            if (!grid.single(t)) {
                return;
            }
        }
        int ticks = (int) (to - from);
        if (grid.arrived(to) - grid.arrived(from) > ticks * TICK + LATE) {
            return;
        }
        judged++;
        judgeSpeed(ticks);
        judgeRhythm((int) (charged[i] - from), ticks);
        int result = evidence.settle();
        CheckSettings s = config.get().get(CheckType.ANCHORAURA_A);
        if (result < 0) {
            check.pass(s);
        } else if (result > 0 && s.enabled) {
            check.fail(player, s, sink, 1.0D, evidence.strongest() == SPEED
                    ? String.format("placed, charged and set off %d of %d respawn anchors within 2 ticks, with two slot"
                            + " changes each", fast, fastOf)
                    : String.format("charged %d of %d respawn anchors exactly %d and set them off exactly %d ticks after"
                            + " placing them", same, same + other, toCharge, toSetOff));
        }
    }

    private void judgeSpeed(int ticks) {
        fastOf++;
        fast += ticks <= 2 ? 1 : 0;
        if (!evidence.add(SPEED, FAST[Math.min(ticks, FAST.length - 1)])) {
            fastOf = 0;
            fast = 0;
        }
    }

    private void judgeRhythm(int charge, int ticks) {
        boolean again = charge == toCharge && ticks == toSetOff;
        same += again ? 1 : 0;
        other += again ? 0 : 1;
        if (!evidence.add(RHYTHM, again ? SAME : OTHER)) {
            // Nothing speaks for these spans any more: from here on, the ones just seen.
            same = 1;
            other = 0;
            toCharge = charge;
            toSetOff = ticks;
        }
    }

    private static long key(int x, int y, int z) {
        return (x & 0x3FFFFFFL) << 38 | (z & 0x3FFFFFFL) << 12 | y & 0xFFFL;
    }

    // ---- for /ac info and tests ------------------------------------------------------------------------------------

    public static boolean judges(CheckType type) {
        return type == CheckType.ANCHORAURA_A;
    }

    public int violations() {
        return check.violations();
    }

    public double buffer() {
        return check.buffer();
    }

    public long failures() {
        return check.failures();
    }

    /** Anchors placed, charged and set off whose ticks are certain. */
    public long judged() {
        return judged;
    }

    /** Reported from {@link Evidence#FIRST} on. */
    public double evidence() {
        return evidence.value();
    }
}
