package com.rajozost.anticheat.core.check.automine;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.DugBlock;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.SelfState;

import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * AutoMine: walking and digging by software that finds the blocks and turns to them itself. See {@code docs/checks/automine.md}.
 * <ul>
 *   <li>A ({@link BlockBait}): dug a block only it was shown, outside its view</li>
 *   <li>B ({@link MiddleAim}): the look goes exactly through the middle of block after block</li>
 *   <li>C ({@link TurnRoute}): turns that end on exactly the same yaw and pitch again and again</li>
 *   <li>D ({@link ShakenLook}): the look shakes from side to side every tick and hardly moves up or down</li>
 *   <li>E ({@link MiddleWalk}): walks with every new yaw exactly to the middle of a block beside it</li>
 * </ul>
 */
public final class AutoMineChecks extends CheckFamily implements PlayerContext.DigListener, PlayerContext.TickListener,
        PlayerContext.TransactionListener, PlayerContext.TeleportAnswerListener, PlayerContext.PlaceListener {

    /** Digs with at most {@link #PAUSE_NANOS} between them after which the player is mining. */
    static final int STEADY_DIGS = 8;
    private static final long PAUSE_NANOS = 2_000_000_000L;
    /** MiddleAim: an exact look is 1 in 100,000 for a hand, a close one 1 in 250. */
    private static final double EXACT_WEIGHT = 2.0D;
    private static final double CLOSE_WEIGHT = 1.0D;

    private final SubCheck baitCheck = sub(CheckType.AUTOMINE_A);
    private final SubCheck aimCheck = sub(CheckType.AUTOMINE_B);
    private final SubCheck routeCheck = sub(CheckType.AUTOMINE_C);
    private final SubCheck shakenCheck = sub(CheckType.AUTOMINE_D);
    private final SubCheck walkCheck = sub(CheckType.AUTOMINE_E);
    private final BlockBait bait = new BlockBait();
    private final MiddleAim aim = new MiddleAim();
    private final TurnRoute route = new TurnRoute();
    private final ShakenLook shaken = new ShakenLook();
    private final MiddleWalk walk = new MiddleWalk();

    private int action = -1;
    /** Right clicks on a block this tick. */
    private int placed;
    /** The weight of a lone look at the middle, which waits for another. */
    private double lone;
    /** How the look could be worked out at every one in the middle since the lone one ({@link MiddleAim#ways}). */
    private int ways;
    private volatile long lastDig;
    private volatile int digsInRow;
    private volatile int lastBlock;

    public AutoMineChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.AUTOMINE_A, CheckType.AUTOMINE_B, CheckType.AUTOMINE_C, CheckType.AUTOMINE_D,
                CheckType.AUTOMINE_E);
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        this.action = action;
        if (action != ConnectionEvents.DIG_START) {
            return;
        }
        digsInRow = nanos - lastDig > PAUSE_NANOS ? 1 : Math.min(digsInRow + 1, STEADY_DIGS);
        lastDig = nanos;
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        if (action != ConnectionEvents.DIG_START) {
            return;
        }
        if (bait.dug(x, y, z)) {
            return;
        }
        DugBlock own = player.digs().dug();
        int block = own == null ? blockId : own.block();
        if (block > 0) {
            lastBlock = block;
        }
        aim.dug(player, x, y, z);
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        placed++;
    }

    @Override
    public void onBlockBait(PlayerContext player, int action, int x, int y, int z, long nanos) {
        bait.changed(action, x, y, z, player.latency().sentSequence());
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        int result = bait.answered(sequence);
        if (result == BlockBait.LEFT_ALONE) {
            baitCheck.pass();
        } else if (result == BlockBait.TAKEN) {
            baitCheck.fail(player, 0.0D, String.format("dug a block only it was shown, behind and above it, %d of %d"
                    + " taken", baitCheck.failures() + 1, bait.judged()));
        }
    }

    @Override
    public void onTeleportAnswer(PlayerContext player, long nanos, boolean judged, boolean matched, float yaw,
            float pitch, float expectedYaw, float expectedPitch, int relativeFlags) {
        route.lookSet();
        aim.lookSet();
        shaken.lookSet();
        walk.lookSet();
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        action = -1;
        judgeAim(player, aim.tick(player));
        int turned = route.tick(player);
        if (turned == TurnRoute.REPEATED) {
            routeCheck.fail(player, 0.0D, String.format("turned to exactly yaw %.3f, pitch %.3f again, %d of %d turns",
                    player.self().yaw(), player.self().pitch(), routeCheck.failures() + 1, route.turns()));
        } else if (turned == TurnRoute.NEW) {
            routeCheck.pass();
        }
        judgeLook(player);
        placed = 0;
    }

    /** D and E: the look of a player who may be doing anything, unless a vehicle, a spectated entity or the server turns it. */
    private void judgeLook(PlayerContext player) {
        SelfState self = player.self();
        if (!self.hasLook() || !self.hasPosition() || player.pendingTeleports() > 0 || player.selfPossiblyRiding()
                || player.camera().cameraAwayThisTick()) {
            shaken.lookSet();
            walk.lookSet();
            return;
        }
        int clicks = placed + Math.max(player.clicks().leftClicksThisTick(), player.clicks().attacksThisTick());
        int shakes = shaken.tick(self.yaw(), self.pitch(), clicks);
        if (shakes == ShakenLook.SHAKEN) {
            shakenCheck.fail(player, 0.0D, String.format("turned sideways alone in %d of %d ticks and back again in %d of"
                    + " them", shaken.sideways(), ShakenLook.WINDOW, shaken.turnedBack()));
        } else if (shakes == ShakenLook.CALM) {
            shakenCheck.pass();
        }
        int walks = walk.tick(self.x(), self.z(), self.yaw());
        if (walks == MiddleWalk.LED) {
            walkCheck.fail(player, 0.0D, String.format("turned exactly to the middle of the next block in %d of %d turns"
                    + " while walking", walk.exact(), MiddleWalk.WINDOW));
        } else if (walks == MiddleWalk.FREE) {
            walkCheck.pass();
        }
    }

    /** Over thousands of blocks a hand has a lone one, so that says nothing before another one comes with it. */
    private void judgeAim(PlayerContext player, int looked) {
        if (looked == MiddleAim.NONE) {
            return;
        }
        if (looked == MiddleAim.OFF) {
            // An exact one waits for two more blocks, a close one only for the next.
            lone = lone > CLOSE_WEIGHT ? lone - aimCheck.settings().decay : 0.0D;
            aimCheck.pass();
            return;
        }
        double weight = looked == MiddleAim.EXACT ? EXACT_WEIGHT : CLOSE_WEIGHT;
        int same = lone == 0.0D && aimCheck.buffer() == 0.0D ? 0 : ways & aim.ways();
        if (same == 0) {
            ways = aim.ways();
            lone = weight;
            return;
        }
        ways = same;
        aimCheck.failWeighted(player, lone + weight, 0.0D, String.format(
                "looked %.3f degrees from the exact middle of the block it dug, %d of %d blocks", aim.off(),
                aimCheck.failures() + 1, aim.judged()));
        lone = 0.0D;
    }

    // ---- for the platform's bait ------------------------------------------------------------------------------------

    /** Any thread: digs block after block right now. */
    public boolean mining(long nanos) {
        return digsInRow >= STEADY_DIGS && nanos - lastDig < PAUSE_NANOS;
    }

    /** Any thread: the last block it started to dig, its 1.8 id or a modern server's own number; 0 before the first. */
    public int lastBlock() {
        return lastBlock;
    }

    /** Network thread: a dig at this block is one at the bait, which the server's world does not hold. */
    public boolean baited(int x, int y, int z) {
        return bait.at(x, y, z);
    }

    /** Network thread, right before the bait's record: who hears its {@link BlockBait} result, once. */
    public void reportBait(IntConsumer report) {
        bait.report(report);
    }

    /** Baits judged (taken, or left alone by a client that went on digging). */
    public long baitsJudged() {
        return bait.judged();
    }
}
