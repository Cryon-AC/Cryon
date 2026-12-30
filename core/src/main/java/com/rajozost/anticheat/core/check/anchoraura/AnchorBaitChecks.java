package com.rajozost.anticheat.core.check.anchoraura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.BaitWindows;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.DelayDraws;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/**
 * AnchorAuraB: a module or a macro that charges respawn anchors, however long and however unevenly it waits, and whoever
 * aims. Now and then in an anchor fight the client is given its hotbar's glowstone anew, half of the time as a look-alike:
 * another item with its picture, name and size, which swings and is used up on a block as glowstone is. The server holds the
 * real one, so the anchor is charged as before, and the client gets the real one back at once. A hand cannot tell which it
 * has before that click; a module looks for the item, finds none and does nothing, and its player comes later or not at all
 * ({@link ConnectionEvents#serverHotbarItems}, {@link DelayDraws}).
 *
 * <p>A window ends with the first click with glowstone. Network thread; no allocation unless it reports.
 */
public final class AnchorBaitChecks extends CheckFamily implements PlayerContext.TickListener,
        PlayerContext.TransactionListener, PlayerContext.PlaceListener, PlayerContext.HotbarItemsListener {

    /** A window without a click is over so long after the client got the item, or placed an anchor in it. */
    static final long IDLE_NANOS = 3_000_000_000L;
    /** This many anchors placed soon after each other are a fight. */
    private static final int FIGHT = 3;

    private final BaitWindows windows = new BaitWindows(FIGHT);
    private final DelayDraws draws = new DelayDraws();
    private final Evidence evidence = new Evidence(1);
    /** Since when an anchor waits for glowstone; 0: none does. */
    private long waits;
    /** The block that last got some: a click on it with another anchor sets it off. */
    private int chargedX;
    private int chargedY = Integer.MIN_VALUE;
    private int chargedZ;
    private long clicked;
    private long judged;

    public AnchorBaitChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.ANCHORAURA_B);
    }

    /** Without a table (a replay) only the windows it is told of are judged. */
    public void setTable(BaitWindows.Table table) {
        windows.setTable(table);
    }

    @Override
    public void onHotbarItems(PlayerContext player, int flags, long nanos) {
        if ((flags & ConnectionEvents.HOTBAR_GLOWSTONE) != 0) {
            windows.given(player, flags);
        }
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        windows.answered(sequence, nanos);
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        clicked = nanos;
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        int item = player.hand().usedItemId();
        boolean charged = x == chargedX && y == chargedY && z == chargedZ;
        if (item == ConnectionEvents.ITEM_GLOWSTONE) {
            if (windows.open()) {
                over(player, clicked - since());
            }
            waits = 0L;
            chargedX = x;
            chargedY = y;
            chargedZ = z;
        } else if (charged) {
            chargedY = Integer.MIN_VALUE;
        } else if (item == ConnectionEvents.ITEM_RESPAWN_ANCHOR) {
            waits = waits == 0L || windows.open() && waits < windows.since() ? clicked : waits;
            windows.used(clicked);
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (windows.open() && nanos - since() > IDLE_NANOS) {
            over(player, waits == 0L ? DelayDraws.IDLE : DelayDraws.NEVER);
            waits = 0L;
        }
        windows.tick(nanos, evidence.value() > 0D && evidence.value() < Evidence.FIRST + 2D * Evidence.NEXT);
    }

    /** When it could first have used glowstone in this window. */
    private long since() {
        return Math.max(windows.since(), waits);
    }

    private void over(PlayerContext player, long nanos) {
        windows.over();
        judged++;
        if (!evidence.add(0, draws.says(windows.lookalike(), nanos))) {
            draws.forget();
        }
        int result = evidence.settle();
        CheckSettings s = settings(CheckType.ANCHORAURA_B);
        if (result < 0) {
            sub(CheckType.ANCHORAURA_B).pass(s);
        } else if (result > 0 && s.enabled) {
            sub(CheckType.ANCHORAURA_B).fail(player, s, sink, 1.0D, draws.detail("used glowstone"));
        }
    }

    // ---- for /ac info and tests ------------------------------------------------------------------------------------

    /** Windows so far. */
    public long judged() {
        return judged;
    }

    public double evidence() {
        return evidence.value();
    }
}
