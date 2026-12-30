package com.rajozost.anticheat.core.check.interact;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.sight.AttackLooks;
import com.rajozost.anticheat.core.sight.Occluders;
import com.rajozost.anticheat.core.sight.PlayerCovers;
import com.rajozost.anticheat.core.tracking.PutBacks;
import com.rajozost.anticheat.core.version.BlockPick;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.function.Supplier;

/**
 * InteractB on a modern server: the client picks the first of a block and an entity, so a click or a dig needs a ray of
 * its tick on which no player or crystal comes before the block. The entities are those of its arrival, before the tick
 * moves them. The rays are {@link BlockClick}'s: a click's exact point leaves one or two of them, a dig any that meets
 * its block. Not judged: a click that no ray explains ({@link ClickPointChecks}'), with a spear, which looks past whoever
 * stands close, and a dig while the server may have put the player back.
 *
 * <p>Network thread. Nothing is allocated but the text of a failure and, once, room for the entities around.
 */
public final class ClickCoverChecks extends CheckFamily implements PlayerContext.BlockClickListener,
        PlayerContext.DigListener, PlayerContext.TickListener {

    /** None of the rays reaches the block. */
    private static final int UNKNOWN = PlayerCovers.NOT_AIMED;
    /** How far an outline reaches out of its cell at most (an open shulker box): a dig does not say where it met it. */
    private static final double OUTLINE = 0.5D;

    private final SubCheck check = sub(CheckType.INTERACT_B);
    private final Occluders occluders;
    private final BlockPick pick = new BlockPick();

    private int pending;
    /** The tick they belong to. */
    private long tick;
    private final BlockClick[] clicks = new BlockClick[BlockClick.PER_TICK];
    /** Who stood around, a set of its own for each click of a tick; made with the first that has somebody there. */
    private final PlayerCovers[] covers = new PlayerCovers[BlockClick.PER_TICK];
    /** Who hides the whole of it from every eye, or below 0. */
    private final int[] whole = new int[BlockClick.PER_TICK];
    private long digNanos;

    private final double[] eye = new double[6];
    private final double[] beamEye = new double[6];
    private final double[][] target = new double[1][6];
    private final double[][] rays = new double[BlockPick.MAX_ROTATIONS * LookVector.TRIG_VARIANTS][3];
    private final Vec3 look = new Vec3();
    private volatile long judged;

    public ClickCoverChecks(Supplier<CheckConfig> config, ViolationSink sink, Occluders occluders) {
        super(config, sink, CheckType.INTERACT_B);
        this.occluders = occluders;
    }

    @Override
    public void onClickPoint(PlayerContext player, boolean offHand, int x, int y, int z, int face, float cursorX,
                             float cursorY, float cursorZ, long nanos) {
        BlockClick c = next(player);
        if (c != null) {
            c.arrived(player, pick, x, y, z);
            c.point(face, cursorX, cursorY, cursorZ);
            keep(player, c, nanos);
        }
    }

    @Override
    public void onBlockSequence(PlayerContext player, int sequence, long nanos) {
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        digNanos = nanos;
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        BlockClick c = next(player);
        SelfState self = player.self();
        PutBacks backs = player.putBacks();
        if (c != null && (backs == null || !backs.mayLeave(self.x(), self.y(), self.z()))) {
            c.arrived(player, pick, x, y, z);
            c.dig = true;
            c.side = BlockClick.ANY_SIDE;
            keep(player, c, digNanos);
        }
    }

    /** Room for a click, or null if there is none left or nobody to stand in its way. */
    private BlockClick next(PlayerContext player) {
        if (pending == clicks.length || player.entities().size() + player.mobs().size() == 0) {
            return null;
        }
        if (clicks[pending] == null) {
            clicks[pending] = new BlockClick();
            covers[pending] = new PlayerCovers();
        }
        return clicks[pending];
    }

    /** Keeps the click if somebody stands between its eyes and its block. */
    private void keep(PlayerContext player, BlockClick c, long nanos) {
        if (!c.judged || !check.settings().enabled) {
            return;
        }
        PlayerCovers around = covers[pending];
        around.setBorder(Protocols.pickBorder(player.protocol()));
        // Players may have moved on in ticks the client sent nothing for; a crystal never moves.
        around.setCrystalsOnly(player.spans().tickGapAt(nanos) != 0);
        eye(c, Math.min(c.heights[1], c.heights[2]), c.heights[0]);
        target(c);
        int hidden = around.hiddenBehind(player, -1, eye, target, occluders, false);
        if (hidden != PlayerCovers.SKIP && hidden != PlayerCovers.EYE_INSIDE) {
            tick = player.self().tick();
            whole[pending++] = hidden;
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        int n = pending;
        pending = 0;
        if (n == 0 || player.hand().spearTick() >= tick) {
            return;
        }
        CheckSettings s = check.settings();
        for (int i = 0; i < n; i++) {
            BlockClick c = clicks[i];
            int first = c.tickEnded(player, pick) ? first(i) : UNKNOWN;
            if (first == UNKNOWN || !s.enabled) {
                continue;
            }
            judged++;
            if (first == PlayerCovers.PASS) {
                check.pass(s);
            } else {
                check.fail(player, s, sink, 1.0D, String.format("%s through %s #%d: every ray that reaches it enters its"
                        + " box first", c.describe(), PlayerCovers.name(covers[i].kind(first)), first));
            }
        }
    }

    /** Who is in between on every ray that reaches the block, else {@link PlayerCovers#PASS} or {@link #UNKNOWN}. */
    private int first(int i) {
        BlockClick c = clicks[i];
        int count = 0;
        for (int r = 0; r < c.rotations; r++) {
            for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
                LookVector.variant(pick.lookFormula(), trig, c.yaws[r], c.pitches[r], look);
                double[] ray = rays[count++];
                ray[0] = look.x;
                ray[1] = look.y;
                ray[2] = look.z;
            }
        }
        target(c);
        double reach = c.range + (c.dig ? OUTLINE : 0.0D) + c.slack;
        int hides = UNKNOWN;
        for (double height : c.heights) {
            eye(c, height, height);
            int first = covers[i].hiddenAlong(AttackLooks.beamEye(eye, target, beamEye), target, rays, count, reach);
            if (first == UNKNOWN) {
                continue;
            }
            if (first == PlayerCovers.PASS && whole[i] < 0) {
                return PlayerCovers.PASS;
            }
            hides = first >= 0 ? first : whole[i];
        }
        return hides;
    }

    private void eye(BlockClick c, double lowest, double highest) {
        eye[0] = c.feetX - c.slack;
        eye[1] = c.feetY + lowest - c.slack;
        eye[2] = c.feetZ - c.slack;
        eye[3] = c.feetX + c.slack;
        eye[4] = c.feetY + highest + c.slack;
        eye[5] = c.feetZ + c.slack;
    }

    /** The point, or the whole block and what it may reach out of its cell. */
    private void target(BlockClick c) {
        double[] t = target[0];
        double more = c.dig ? OUTLINE : ClickPointChecks.ROUNDING;
        double size = (c.dig ? 1.0D : 0.0D) + 2.0D * more;
        t[0] = (c.dig ? c.x : c.px) - more;
        t[1] = (c.dig ? c.y : c.py) - more;
        t[2] = (c.dig ? c.z : c.pz) - more;
        t[3] = t[0] + size;
        t[4] = t[1] + size;
        t[5] = t[2] + size;
    }

    /** Clicks and digs with somebody in the way whose outcome was certain. */
    public long judged() {
        return judged;
    }
}
