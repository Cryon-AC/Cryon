package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.tracking.SkipClock;

import java.util.function.Supplier;

/**
 * ScaffoldD, E and I on a modern server, for every right click on a block and either hand: a look turned to the block
 * for the click only ({@link LookBack}), and the same point of every block ({@link PointClicks}). They need nothing but
 * the client's eye, its looks and the ticks of the clicks. Network thread only, no allocation.
 */
public final class SilentClickChecks extends CheckFamily implements PlayerContext.TickListener,
        PlayerContext.PlaceListener, PlayerContext.BlockClickListener, PlayerContext.TransactionListener {

    /** Modules that keep the look for some ticks after the click: 4 is common. */
    private static final int LONGEST = 6;
    /** Four clicks in a row are confirmed, one more than of a scaffold: a hand that fights glances about. */
    private static final double WEIGHT = 0.8D;

    private final LookBack looks = new LookBack(sub(CheckType.SCAFFOLD_D), sub(CheckType.SCAFFOLD_I),
            LONGEST, WEIGHT);
    private final AnchorRule anchor = new AnchorRule(sub(CheckType.SCAFFOLD_E));
    private final PointClicks points = new PointClicks(anchor);
    private final SkipClock skips = new SkipClock();
    private final ShortFrames frames = new ShortFrames();
    /** The most client ticks so far: one per flying packet plus the ticks each span may have skipped. */
    private long mostTicks;
    private boolean clicked;

    public SilentClickChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.SCAFFOLD_D, CheckType.SCAFFOLD_E, CheckType.SCAFFOLD_I);
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        click();
    }

    @Override
    public void onClickPoint(PlayerContext player, boolean offHand, int x, int y, int z, int face, float cursorX,
                             float cursorY, float cursorZ, long nanos) {
        click();
        points.click(player, x, y, z, face, cursorX, cursorY, cursorZ);
    }

    @Override
    public void onBlockSequence(PlayerContext player, int sequence, long nanos) {
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        frames.answered(nanos);
    }

    private void click() {
        clicked = true;
        looks.click();
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        int gap = 0;
        if (player.skipsTicks()) {
            gap = skips.most(player, nanos);
            skips.take(gap);
            skips.settle(player);
        }
        mostTicks += 1L + gap;
        boolean blind = player.rotationForcedThisTick() || player.camera().cameraAwayThisTick()
                || player.selfPossiblyRiding() || !player.self().hasLook();
        looks.tick(player, nanos, mostTicks, blind, frames.since(nanos));
        looks.judgeSnaps(player);
        looks.judgeReturn(player, clicked && !blind);
        clicked = false;
        points.tick(player, mostTicks, blind);
    }

    // ---- for tests -------------------------------------------------------------------------------------------------

    /** Clicks whose looks around them were judged by ScaffoldD and ScaffoldI, and those whose aim moved (ScaffoldE). */
    public long judged(CheckType type) {
        return type == CheckType.SCAFFOLD_D ? looks.snapsJudged
                : type == CheckType.SCAFFOLD_E ? anchor.judged : looks.returnsJudged;
    }
}
