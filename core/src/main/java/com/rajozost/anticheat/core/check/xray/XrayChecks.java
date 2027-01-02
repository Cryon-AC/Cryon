package com.rajozost.anticheat.core.check.xray;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/**
 * XRayA: digs to ores that nobody can see. See {@code docs/checks/xray.md}. The platform picks up to {@value #MOST} places
 * deep in the rock around a player who mines, all alike to it, draws one of them and shows its client alone an ore there
 * ({@link ConnectionEvents#serverOreBait}). The player reaches a place with the first dig within {@value #REACH} blocks
 * of it, when rock still covers it on every side. Network thread, but for {@link #open} and {@link #mining}.
 */
public final class XrayChecks extends CheckFamily implements PlayerContext.DigListener {

    public static final int MOST = 20;
    /** A place is this block, the one east of it and the two above them. */
    public static final int REACH = 3;
    /** Digs with at most {@link #PAUSE_NANOS} between them after which the player is mining. */
    static final int STEADY_DIGS = 10;
    private static final long PAUSE_NANOS = 10_000_000_000L;

    private final OreDraw draw = new OreDraw();
    private final int[] places = new int[3 * MOST];
    /** The place with the ore. */
    private int ore;
    /** While the places are being told. */
    private int told;
    /** One bit for each place that is still there and was not reached; none outside a draw. */
    private volatile int open;
    private int action = -1;
    private volatile long lastDig;
    private volatile int digsInRow;

    public XrayChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.XRAY_A);
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        this.action = action;
        if (action == ConnectionEvents.DIG_START) {
            digsInRow = nanos - lastDig > PAUSE_NANOS ? 1 : Math.min(digsInRow + 1, STEADY_DIGS);
            lastDig = nanos;
        }
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        int left = open;
        if (left == 0 || action != ConnectionEvents.DIG_START && action != ConnectionEvents.DIG_FINISH) {
            return;
        }
        for (int i = 0; i < told; i++) {
            if ((left & 1 << i) != 0 && near(x, y, z, places[3 * i], places[3 * i + 1], places[3 * i + 2])) {
                reached(player, i, Integer.bitCount(left));
                return;
            }
        }
    }

    /** Whether the block lies within {@link #REACH} of the place at {@code atX, atY, atZ}, also diagonally. */
    public static boolean near(int x, int y, int z, int atX, int atY, int atZ) {
        return x >= atX - REACH && x <= atX + 1 + REACH && y >= atY - REACH && y <= atY + 1 + REACH
                && z >= atZ - REACH && z <= atZ + REACH;
    }

    private void reached(PlayerContext player, int place, int left) {
        boolean found = place == ore;
        open = found ? 0 : open & ~(1 << place);
        int result = draw.reached(found, left);
        if (result < 0) {
            sub(CheckType.XRAY_A).pass();
        } else if (result > 0) {
            sub(CheckType.XRAY_A).fail(player, 1.0D, "found an ore only it was shown, deep in the rock, at " + draw.counts()
                    + "; just now one of " + left + " had it");
        }
    }

    @Override
    public void onOreBait(PlayerContext player, int action, int place, int x, int y, int z, long nanos) {
        if (action == ConnectionEvents.ORE_PLACE) {
            places[3 * place] = x;
            places[3 * place + 1] = y;
            places[3 * place + 2] = z;
            told = place + 1;
        } else if (action == ConnectionEvents.ORE_DRAWN) {
            ore = place;
            open = (1 << told) - 1;
        } else if (action == ConnectionEvents.ORE_OPENED) {
            // By somebody else, who knows no more of the draw than a hand: the others are as likely as before.
            open = place == ore ? 0 : open & ~(1 << place);
        } else {
            open = 0;
        }
    }

    // ---- for the platform ------------------------------------------------------------------------------------------

    /** Any thread: digs block after block right now. */
    public boolean mining(long nanos) {
        return digsInRow >= STEADY_DIGS && nanos - lastDig < PAUSE_NANOS;
    }

    /** Any thread: a bit for each place that must stay as it was shown. */
    public int open() {
        return open;
    }

    // ---- for tests -------------------------------------------------------------------------------------------------

    /** Places reached. */
    public long judged() {
        return draw.judged();
    }

    public double evidence() {
        return draw.evidence();
    }
}
