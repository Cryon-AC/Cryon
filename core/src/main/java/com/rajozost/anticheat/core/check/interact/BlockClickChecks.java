package com.rajozost.anticheat.core.check.interact;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.tracking.ClientWorld;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.function.Supplier;

/**
 * Modern servers: every click on a block and every dig (START, FINISH) picked again among the blocks the client saw
 * ({@link ClientWorld}). The client picks once a tick, before its keys: {@code BlockGetter.clip} from its eye along the
 * tick's look over the outlines, and the first block on that ray is the one it clicks. {@link ClickPointChecks} asks
 * whether a click lies on the ray; here the ray has to end there:
 * <ul>
 *   <li>InteractA: another block is on the way.</li>
 *   <li>ScaffoldF, NukerB (a dig): the client had nothing there that a crosshair stops at.</li>
 *   <li>ScaffoldH: the point is not on that side of the block's outline, or behind another part of it.</li>
 *   <li>InteractD: the ray passes the block, or meets it on another side. InteractE: that side faces away.</li>
 * </ul>
 * A click names its point to a float, and so the ray itself but for the eye's height; a dig only its block, so any
 * of the tick's rays may be it. Not judged: a click that no ray explains (that is {@link ClickPointChecks}'), and while
 * the player may ride, spectate, sleep, look through another entity, change its size, or when the server turned it in
 * that tick.
 *
 * <p>The network thread writes the clicks ({@link BlockClicks}), the main thread's drain judges them. Nothing is
 * allocated but the text of a failure.
 */
public final class BlockClickChecks extends CheckFamily implements PlayerContext.BlockClickListener,
        PlayerContext.DigListener, PlayerContext.PacketFieldListener, PlayerContext.TickListener {

    /** Positions that {@link ClientWorld#returns} may give. */
    private static final int BACKS = 8;

    private final SubCheck through = sub(CheckType.INTERACT_A);
    private final SubCheck past = sub(CheckType.INTERACT_D);
    private final SubCheck behind = sub(CheckType.INTERACT_E);
    private final SubCheck clickedAir = sub(CheckType.SCAFFOLD_F);
    private final SubCheck offSide = sub(CheckType.SCAFFOLD_H);
    private final SubCheck dugAir = sub(CheckType.NUKER_B);
    private final SubCheck[] ofClicks = {through, clickedAir, offSide};
    private final SubCheck[] ofDigs = {through, dugAir, past, behind};

    private final BlockClicks clicks = new BlockClicks();
    private final ClickRay ray = new ClickRay();
    private double[] backs = new double[3 * BACKS];
    private final Vec3 look = new Vec3();
    private volatile long judged;

    public BlockClickChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.INTERACT_A, CheckType.INTERACT_D, CheckType.INTERACT_E, CheckType.SCAFFOLD_F,
                CheckType.SCAFFOLD_H, CheckType.NUKER_B);
    }

    // ---- network thread --------------------------------------------------------------------------------------------

    @Override
    public void onClickPoint(PlayerContext player, boolean offHand, int x, int y, int z, int face, float cursorX,
                             float cursorY, float cursorZ, long nanos) {
        clicks.click(player, x, y, z, face, cursorX, cursorY, cursorZ, nanos);
    }

    @Override
    public void onBlockSequence(PlayerContext player, int sequence, long nanos) {
    }

    @Override
    public void onRawFields(PlayerContext player, int kind, int a, int b, int c, int d, int e, long nanos) {
        clicks.digSide(kind, e);
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        clicks.digAt(nanos);
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        clicks.dig(player, x, y, z);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        clicks.tick(player);
    }

    // ---- main thread -----------------------------------------------------------------------------------------------

    public boolean hasQueued() {
        return clicks.next() != null;
    }

    /**
     * What the client had answered in the tick before the first whose clicks {@link #drain} has still to read, for
     * {@code ClientBlocks.settle}: one that stands still may tell of its clicks a second before their tick ends.
     */
    public long answeredBefore() {
        return clicks.answeredBefore();
    }

    /** Judges the clicks that arrived since the last call, among the blocks {@code world} says the client had. */
    public void drain(ClientWorld world) {
        for (BlockClick c = clicks.next(); c != null; c = clicks.next()) {
            try {
                if (c.judged) {
                    judge(world, c);
                }
            } finally {
                clicks.done();
            }
        }
    }

    private void judge(ClientWorld world, BlockClick c) {
        int verdict = Integer.MAX_VALUE;
        for (int i = 0; i < c.picks && verdict != ClickRay.SEEN; i++) {
            world.at(c.acked[i], c.nanos[i]);
            ray.of(world, c, c.slack);
            int pick = from(c, c.feetX, c.feetY, c.feetZ);
            if (pick > ClickRay.ELSEWHERE) {
                pick = world.mayPush((int) Math.floor(c.feetX), (int) Math.floor(c.feetY), (int) Math.floor(c.feetZ))
                        ? ClickRay.UNSURE : fromBefore(world, c, pick);
            }
            verdict = Math.min(verdict, pick);
        }
        if (verdict == ClickRay.UNSURE || verdict == ClickRay.ELSEWHERE) {
            return;
        }
        judged++;
        if (verdict == ClickRay.SEEN) {
            for (SubCheck check : c.dig ? ofDigs : ofClicks) {
                check.pass();
            }
            return;
        }
        SubCheck check = verdict == ClickRay.THROUGH ? through
                : verdict == ClickRay.NOTHING ? c.dig ? dugAir : clickedAir
                : !c.dig ? offSide : verdict == ClickRay.BEHIND ? behind : past;
        CheckSettings s = check.settings();
        if (s.enabled) {
            check.fail(c.player, c.name, c.ping, s, sink, 1.0D, c.describe() + why(c, verdict));
        }
    }

    private String why(BlockClick c, int verdict) {
        switch (verdict) {
            case ClickRay.THROUGH:
                return " through the block at " + ray.wallX + "," + ray.wallY + "," + ray.wallZ;
            case ClickRay.NOTHING:
                return ", where it saw no block";
            case ClickRay.PAST:
                return c.dig ? ", which its look passes" : ", a point the block does not have there";
            case ClickRay.OTHER_SIDE:
                return ", but its look meets another";
            default:
                return ", which faces away from it";
        }
    }

    /** The click as seen from where a refused dig or block may have put the player back before the tick. */
    private int fromBefore(ClientWorld world, BlockClick c, int verdict) {
        int n = world.returns(c.lastAcked, backs);
        while (3 * n > backs.length) {
            backs = new double[3 * n];
            n = world.returns(c.lastAcked, backs);
        }
        if (n > 0) {
            ray.of(world, c, c.backSlack);
        }
        for (int i = 0; i < n; i++) {
            int other = from(c, backs[3 * i], backs[3 * i + 1], backs[3 * i + 2]);
            if (other < ClickRay.ELSEWHERE) {
                return other;
            }
        }
        return verdict;
    }

    /** The best that a ray of a player at {@code x, y, z} makes of the click. */
    private int from(BlockClick c, double x, double y, double z) {
        int best = ClickRay.ELSEWHERE;
        for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
            for (int r = 0; r < c.rotations; r++) {
                LookVector.variant(clicks.lookFormula(), trig, c.yaws[r], c.pitches[r], look);
                double length = Math.sqrt(look.x * look.x + look.y * look.y + look.z * look.z);
                for (double height : c.heights) {
                    int verdict = ray.look(x, y + height, z, look.x / length, look.y / length, look.z / length);
                    if (verdict == ClickRay.SEEN) {
                        return verdict;
                    }
                    if (best == ClickRay.ELSEWHERE || verdict < ClickRay.ELSEWHERE) {
                        best = verdict;
                    }
                }
            }
        }
        return best;
    }

    /** Clicks and digs whose outcome was certain. */
    public long judged() {
        return judged;
    }
}
