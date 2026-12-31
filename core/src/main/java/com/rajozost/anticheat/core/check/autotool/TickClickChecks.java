package com.rajozost.anticheat.core.check.autotool;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/**
 * AutoToolE: clicks made when a client tick has just ended. The game clicks in one place only, {@code
 * Minecraft.handleKeybinds}: within a tick, right before the player's own tick and its movement packet. A mod that
 * clicks for the player often does it in its hook for the end of a tick: its click comes with the {@code
 * CLIENT_TICK_END} of the last tick (1.21.2+), and the movement packet most of a tick later.
 *
 * <p>A click says something only in an even stretch of ticks ({@link #EVEN_FROM}, {@link #EVEN_TO}): the ticks before and
 * after it came as far apart as ticks do. Then neither the line nor a frame that took long held any of these packets
 * back, or it held back all of them but the click, which comes in between. A game that catches up runs its ticks right
 * after each other, and is not judged.
 *
 * <p>Two kinds of {@link Evidence}: a module that clicks for the player nearly always, and one that adds a click to the
 * player's own now and then. On the network thread, no allocation unless it reports.
 */
public final class TickClickChecks extends CheckFamily implements PlayerContext.TickListener,
        PlayerContext.LeftClickListener, PlayerContext.FlagListener, PlayerContext.PlaceListener,
        PlayerContext.InteractListener, PlayerContext.OffhandListener {

    private static final long MS = 1_000_000L;
    /** A click so soon after the end of a tick, and so long before the movement packet of its own, is early. */
    private static final long SOON = 6L * MS;
    private static final long AHEAD = 28L * MS;
    /** Two movement packets as far apart as this are one tick apart. */
    private static final long EVEN_FROM = 40L * MS;
    private static final long EVEN_TO = 62L * MS;
    /** Share of a hand's clicks that are early at most: it takes two delays in a row that cancel out. */
    private static final double HAND = 0.01D;
    /** ... and of those of a player with a module. */
    private static final double[] MODULE = {0.5D, 0.05D};

    /** Between two reports. */
    private static final long PAUSE = 5_000L * MS;

    private static final int NOTHING = 0;
    private static final int IN_TICK = 1;
    private static final int EARLY = 2;

    private final SubCheck check = sub(CheckType.AUTOTOOL_E);
    private final Evidence evidence = new Evidence(MODULE.length);
    private long clickedAt;
    private long movedAt;
    private boolean even;
    /** The last tick's click, until the tick after it shows that its packets came in time. */
    private int waits;
    private int early;
    private int all;
    private long reportedAt;

    public TickClickChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.AUTOTOOL_E);
    }

    // ---- the clicks ------------------------------------------------------------------------------------------------

    @Override
    public void onAttackClick(PlayerContext player, int entityId, long nanos) {
        click(nanos);
    }

    @Override
    public void onStab(PlayerContext player, boolean full, long nanos) {
        click(nanos);
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.USE_ITEM || cause == PlayerContext.FlagCause.RELEASE_ITEM) {
            click(player.flagNanos());
        }
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        click(nanos);
    }

    @Override
    public void onInteract(PlayerContext player, long nanos, int entityId, boolean at, float x, float y, float z) {
        click(nanos);
    }

    @Override
    public void onOffhandSwap(PlayerContext player, int item, long nanos) {
        click(nanos);
    }

    private void click(long nanos) {
        clickedAt = clickedAt == 0L ? nanos : clickedAt;
    }

    // ---- judgement -------------------------------------------------------------------------------------------------

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean known = player.ends().read() && player.spans().tickGap() == 0;
        boolean evenNow = known && nanos - movedAt >= EVEN_FROM && nanos - movedAt <= EVEN_TO;
        if (waits != NOTHING && evenNow) {
            judge(player, waits == EARLY);
        }
        long after = clickedAt - player.ends().endedAt();
        waits = clickedAt == 0L || !even || !evenNow || after < 0L ? NOTHING
                : after <= SOON && nanos - clickedAt >= AHEAD ? EARLY : IN_TICK;
        even = evenNow;
        movedAt = nanos;
        clickedAt = 0L;
    }

    private void judge(PlayerContext player, boolean soon) {
        check.judged++;
        all++;
        early += soon ? 1 : 0;
        boolean left = false;
        for (int i = 0; i < MODULE.length; i++) {
            left |= evidence.add(i, Math.log(soon ? MODULE[i] / HAND : (1D - MODULE[i]) / (1D - HAND)));
        }
        int says = movedAt - reportedAt < PAUSE && reportedAt != 0L ? 0 : evidence.settle();
        if (says < 0) {
            check.pass();
        } else if (says > 0 && check.settings().enabled) {
            reportedAt = movedAt;
            check.failWeighted(player, evidence.value(), 2D, String.format("clicked right after a tick had ended, "
                    + "before the next one began, %d of %d times", early, all));
        }
        if (!left) {
            early = 0;
            all = 0;
        }
    }

    /** Clicks in an even stretch of ticks (tests). */
    long judged() {
        return check.judged;
    }

    /** What speaks against the hand, in the units of {@link Evidence} (tests). */
    double evidence() {
        return evidence.value();
    }
}
