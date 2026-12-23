package com.rajozost.anticheat.core.check.interact;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.ClientWorld;
import com.rajozost.anticheat.core.version.BlockPick;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.UUID;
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
 * A click names its point to a float, and so the ray itself but for the eye's height; a dig only its block, so any of the
 * tick's rays may be it. What the client saw is only used where it is certain: of two states a cell may have, both have
 * to be in the way, and one of them is enough to be clicked. Not judged: a click that no ray explains (that is
 * {@link ClickPointChecks}'), and while the player may ride, spectate, sleep, look through another entity, or when the
 * server turned it in that tick.
 *
 * <p>The network thread writes the clicks of a tick into a ring, the main thread's drain judges them. Nothing is
 * allocated but the text of a failure.
 */
public final class BlockClickChecks implements PlayerContext.BlockClickListener, PlayerContext.DigListener,
        PlayerContext.PacketFieldListener, PlayerContext.TickListener {

    /** Clicks that wait for a drain. A power of two; one more is not judged. */
    static final int SLOTS = 32;
    /** Clicks of one tick: a second right click and a dig belong together, a tick of more is a module's. */
    static final int PER_TICK = 8;
    /** In place of the side: a dig whose side was not told. */
    private static final int ANY_SIDE = -1;

    /** Rounding of the look and the cursor, which are floats. */
    private static final double ROUNDING = ClickPointChecks.ROUNDING;
    /** How far a point may lie off its side: {@code (float) (hit.x - pos.x)}. */
    private static final double PLANE = 1.0E-6D;
    /** Vanilla begins this part of the pick's length on: a block it is inside of is hit there. */
    private static final double INSIDE = 1.0E-3D;
    /** The way through a box that surely is one, and its end if the eye is in it. */
    private static final double CHORD = 1.0E-6D;
    private static final double LEAVES = 1.0E-2D;
    /** {@code BlockBehaviour.OffsetType}: a flower's outline lies up to so far off. */
    private static final double OFFSET = 0.25D;
    /** Positions that {@link ClientWorld#returns} may give. */
    private static final int BACKS = 8;
    private static final double[] CUBE = {0, 0, 0, 1, 1, 1};

    // What a ray makes of a click, the best first.
    private static final int SEEN = 0;
    private static final int UNSURE = 1;
    /** No ray leads there. */
    private static final int ELSEWHERE = 2;
    private static final int THROUGH = 3;
    private static final int NOTHING = 4;
    private static final int PAST = 5;
    private static final int OTHER_SIDE = 6;
    private static final int BEHIND = 7;

    private static final class Click {
        boolean judged;
        boolean dig;
        int x;
        int y;
        int z;
        int side;
        /** The point of a click, from the world's origin. */
        double px;
        double py;
        double pz;
        double eyeX;
        double eyeY;
        double eyeZ;
        double slack;
        double range;
        final double[] heights = new double[3];
        final float[] yaws = new float[BlockPick.MAX_ROTATIONS];
        final float[] pitches = new float[BlockPick.MAX_ROTATIONS];
        int rotations;
        float yaw;
        float pitch;
        float tickYaw;
        float tickPitch;
        /**
         * What the client had answered when it picked, and when: at the first click of its tick. A client that skips
         * ticks may have picked anew before each click since its last packet.
         */
        final long[] acked = new long[PER_TICK];
        final long[] nanos = new long[PER_TICK];
        int picks;
        long lastAcked;
        UUID player;
        String name;
        long ping;
    }

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck through = new SubCheck(CheckType.INTERACT_A);
    private final SubCheck past = new SubCheck(CheckType.INTERACT_D);
    private final SubCheck behind = new SubCheck(CheckType.INTERACT_E);
    private final SubCheck clickedAir = new SubCheck(CheckType.SCAFFOLD_F);
    private final SubCheck offSide = new SubCheck(CheckType.SCAFFOLD_H);
    private final SubCheck dugAir = new SubCheck(CheckType.NUKER_B);
    private final SubCheck[] ofClicks = {through, clickedAir, offSide};
    private final SubCheck[] ofDigs = {through, dugAir, past, behind};

    private final Click[] clicks = new Click[SLOTS];
    private volatile long written;
    private volatile long read;

    // Network thread.
    private final BlockPick pick = new BlockPick();
    private int pending;
    private int side = ANY_SIDE;
    private long digNanos;
    private final long[] acked = new long[PER_TICK];
    private final long[] nanos = new long[PER_TICK];
    private long lastAcked = -1L;

    // Drain.
    private final double[] backs = new double[3 * BACKS];
    private final Vec3 look = new Vec3();
    private int formula;
    private double entry;
    private double exit;
    /** The block that was in the way. */
    private int wallX;
    private int wallY;
    private int wallZ;
    private volatile long judged;

    public BlockClickChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
        for (int i = 0; i < SLOTS; i++) {
            clicks[i] = new Click();
        }
    }

    // ---- network thread ---------------------------------------------------------------------------------------------

    @Override
    public void onClickPoint(PlayerContext player, boolean offHand, int x, int y, int z, int face, float cursorX,
                             float cursorY, float cursorZ, long nanos) {
        Click c = add(player, x, y, z, nanos);
        if (c != null) {
            c.dig = false;
            c.side = face;
            c.judged &= face >= 0 && face <= 5;
            c.px = x + (double) cursorX;
            c.py = y + (double) cursorY;
            c.pz = z + (double) cursorZ;
        }
    }

    @Override
    public void onBlockSequence(PlayerContext player, int sequence, long nanos) {
    }

    @Override
    public void onRawFields(PlayerContext player, int kind, int a, int b, int c, int d, int e, long nanos) {
        if (kind == ConnectionEvents.RAW_DIG) {
            side = e;
        }
    }

    @Override
    public void onRemovedTarget(PlayerContext player, int entityId, boolean attack, long nanos) {
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        digNanos = nanos;
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        Click c = add(player, x, y, z, digNanos);
        if (c != null) {
            c.dig = true;
            c.side = side >= 0 && side <= 5 ? side : ANY_SIDE;
        }
        side = ANY_SIDE;
    }

    private Click add(PlayerContext player, int x, int y, int z, long nanos) {
        if (pending == PER_TICK || written + pending - read >= SLOTS) {
            return null;
        }
        acked[pending] = player.latency().ackedSequence();
        // Its own digs and clicks of the tick come after the pick.
        this.nanos[pending] = nanos - 1L;
        Click c = clicks[(int) (written + pending++) & SLOTS - 1];
        SelfState self = player.self();
        ModernSelf modern = player.modernSelf();
        c.judged = self.hasPosition() && self.hasLook() && !player.selfPossiblyRiding() && !modern.tinyPossible()
                && !player.gameMode().possiblyAtPick(GameModeTracker.SPECTATOR, false)
                && modern.scale().latest() == modern.scale().applied();
        if (!c.judged) {
            return c;
        }
        pick.follow(player);
        c.x = x;
        c.y = y;
        c.z = z;
        c.eyeX = self.x();
        c.eyeY = self.y();
        c.eyeZ = self.z();
        c.slack = pick.positionSlack(self) + ROUNDING;
        boolean creative = player.gameMode().possiblyAtPick(GameModeTracker.CREATIVE, false);
        c.range = Math.max(modern.blockRange(), creative ? InteractChecks.CREATIVE_REACH : 0D);
        float scale = (float) modern.scale().applied();
        c.heights[0] = (float) SelfState.EYE_HEIGHT * scale;
        c.heights[1] = (float) pick.sneakEye() * scale;
        c.heights[2] = (float) BlockPick.SWIM_EYE_HEIGHT * scale;
        c.yaw = self.yaw();
        c.pitch = self.pitch();
        c.tickYaw = self.tickYaw();
        c.tickPitch = self.tickPitch();
        return c;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        int n = pending;
        pending = 0;
        long before = lastAcked;
        lastAcked = player.latency().ackedSequence();
        if (n == 0) {
            return;
        }
        boolean blind = player.rotationForcedThisTick() || player.cameraAwayThisTick();
        formula = pick.lookFormula();
        for (int i = 0; i < n; i++) {
            Click c = clicks[(int) (written + i) & SLOTS - 1];
            c.judged &= !blind;
            if (!c.judged) {
                continue;
            }
            c.rotations = pick.rotations(c.yaw, c.pitch, player.self().yaw(), player.self().pitch(), c.tickYaw,
                    c.tickPitch, player.skipsTicks(), c.yaws, c.pitches);
            c.picks = player.skipsTicks() ? i + 1 : 1;
            System.arraycopy(acked, 0, c.acked, 0, c.picks);
            System.arraycopy(this.nanos, 0, c.nanos, 0, c.picks);
            c.lastAcked = before;
            c.player = player.uuid();
            c.name = player.name();
            c.ping = player.latency().medianRttNanos();
        }
        written += n;
    }

    // ---- main thread -------------------------------------------------------------------------------------------------

    public boolean hasQueued() {
        return read != written;
    }

    /** Judges the clicks that arrived since the last call, among the blocks {@code world} says the client had. */
    public void drain(ClientWorld world) {
        while (read != written) {
            Click c = clicks[(int) read & SLOTS - 1];
            try {
                if (c.judged) {
                    judge(world, c);
                }
            } finally {
                read++;
            }
        }
    }

    private void judge(ClientWorld world, Click c) {
        int verdict = ELSEWHERE;
        for (int i = 0; i < c.picks && (i == 0 || verdict > ELSEWHERE); i++) {
            world.at(c.acked[i], c.nanos[i]);
            verdict = look(world, c, c.eyeX, c.eyeY, c.eyeZ);
            if (verdict > ELSEWHERE) {
                verdict = world.mayPush((int) Math.floor(c.eyeX), (int) Math.floor(c.eyeY),
                        (int) Math.floor(c.eyeZ)) ? UNSURE : fromBefore(world, c, verdict);
            }
        }
        if (verdict == UNSURE || verdict == ELSEWHERE) {
            return;
        }
        judged++;
        CheckConfig settings = config.get();
        if (verdict == SEEN) {
            for (SubCheck sub : c.dig ? ofDigs : ofClicks) {
                sub.pass(settings.get(sub.type));
            }
            return;
        }
        SubCheck sub = verdict == THROUGH ? through : verdict == NOTHING ? c.dig ? dugAir : clickedAir
                : !c.dig ? offSide : verdict == BEHIND ? behind : past;
        CheckSettings s = settings.get(sub.type);
        if (s.enabled) {
            sub.fail(c.player, c.name, c.ping, s, sink, 1.0D, describe(c, verdict));
        }
    }

    private String describe(Click c, int verdict) {
        String what = (c.dig ? "dug " : "clicked ") + c.x + "," + c.y + "," + c.z
                + (c.side == ANY_SIDE ? "" : " on its " + InteractChecks.FACE_NAMES[c.side] + " side");
        if (!c.dig) {
            what += String.format(" at %.4f,%.4f,%.4f", c.px - c.x, c.py - c.y, c.pz - c.z);
        }
        switch (verdict) {
            case THROUGH:
                return what + " through the block at " + wallX + "," + wallY + "," + wallZ;
            case NOTHING:
                return what + ", where it saw no block";
            case PAST:
                return what + (c.dig ? ", which its look passes" : ", a point the block does not have there");
            case OTHER_SIDE:
                return what + ", but its look meets another";
            default:
                return what + ", which faces away from it";
        }
    }

    /** The click as seen from where a refused dig or block may have put the player back before the tick. */
    private int fromBefore(ClientWorld world, Click c, int verdict) {
        int n = world.returns(c.lastAcked, backs);
        for (int i = 0; i < n; i++) {
            int other = look(world, c, backs[3 * i], backs[3 * i + 1], backs[3 * i + 2]);
            if (other < ELSEWHERE) {
                return other;
            }
        }
        return verdict;
    }

    /** The best that a ray from an eye above {@code x, y, z} makes of the click. */
    private int look(ClientWorld world, Click c, double x, double y, double z) {
        int best = ELSEWHERE;
        for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
            for (int r = 0; r < c.rotations; r++) {
                LookVector.variant(formula, trig, c.yaws[r], c.pitches[r], look);
                double length = Math.sqrt(look.x * look.x + look.y * look.y + look.z * look.z);
                for (double height : c.heights) {
                    int verdict = c.dig
                            ? dug(world, c, x, y + height, z, look.x / length, look.y / length, look.z / length)
                            : clicked(world, c, x, y + height, z, look.x / length, look.y / length, look.z / length);
                    if (verdict == SEEN) {
                        return SEEN;
                    }
                    if (best == ELSEWHERE || verdict < ELSEWHERE) {
                        best = verdict;
                    }
                }
            }
        }
        return best;
    }

    // ---- a click ----

    private int clicked(ClientWorld world, Click c, double ex, double ey, double ez, double dx, double dy, double dz) {
        double px = c.px - ex;
        double py = c.py - ey;
        double pz = c.pz - ez;
        double along = px * dx + py * dy + pz * dz;
        double offX = px - along * dx;
        double offY = py - along * dy;
        double offZ = pz - along * dz;
        double length = Math.sqrt(px * px + py * py + pz * pz);
        if (along <= 0.0D || offX * offX + offY * offY + offZ * offZ > c.slack * c.slack || length > c.range + c.slack
                || outwards(c.side, dx, dy, dz) > ROUNDING) {
            return ELSEWHERE;
        }
        dx = px / length;
        dy = py / length;
        dz = pz / length;
        if (blocked(world, c, ex, ey, ez, dx, dy, dz, length - c.slack - CHORD)) {
            return THROUGH;
        }
        int state = world.state(c.x, c.y, c.z);
        if (state == BlockStates.UNKNOWN) {
            return UNSURE;
        }
        BlockTable table = world.table();
        double rx = ex - c.x;
        double ry = ey - c.y;
        double rz = ez - c.z;
        int first = onBlock(table, BlockStates.first(state), c, rx, ry, rz, dx, dy, dz, length);
        if (!BlockStates.twoStates(state) || first == SEEN) {
            return first;
        }
        return either(first, onBlock(table, BlockStates.second(state), c, rx, ry, rz, dx, dy, dz, length));
    }

    /** What the click is if the client saw one of two states there. */
    private static int either(int first, int second) {
        return Math.min(first, second) < ELSEWHERE ? Math.min(first, second) : first == NOTHING ? second : first;
    }

    /** Whether the click's point is where the ray meets the block, {@code ex, ey, ez} being the eye from its corner. */
    private int onBlock(BlockTable table, int state, Click c, double ex, double ey, double ez, double dx, double dy,
                        double dz, double length) {
        if (state == 0) {
            return NOTHING;
        }
        double[] outline = table.outline(state);
        boolean cube = table.is(state, BlockTable.HELD_CUBE);
        if (outline.length == 0 && !cube) {
            return NOTHING;
        }
        if (table.is(state, BlockTable.OFFSET)) {
            // Where the block lies is not known, only how far off at most.
            for (int i = 0; i < outline.length; i += 6) {
                if (holds(outline, i, c, OFFSET + PLANE)) {
                    return UNSURE;
                }
            }
            return PAST;
        }
        boolean anySide = table.is(state, BlockTable.INNER_SHAPE);
        return meets(outline, c, anySide, ex, ey, ez, dx, dy, dz, length)
                || cube && meets(CUBE, c, anySide, ex, ey, ez, dx, dy, dz, length) ? SEEN : PAST;
    }

    private boolean meets(double[] boxes, Click c, boolean anySide, double ex, double ey, double ez, double dx,
                          double dy, double dz, double length) {
        boolean found = false;
        for (int i = 0; i < boxes.length && !found; i += 6) {
            found = holds(boxes, i, c, c.slack) && (length <= INSIDE * c.range + c.slack
                    || (anySide ? onAnySide(boxes, i, c, dx, dy, dz) : onSide(boxes, i, c, c.side)));
        }
        for (int i = 0; i < boxes.length && found; i += 6) {
            if (length > INSIDE * c.range + c.slack && enters(boxes, i, ex, ey, ez, dx, dy, dz, -c.slack)
                    && entry < length - c.slack - CHORD) {
                return false; // behind another part of the block
            }
        }
        return found;
    }

    private static boolean onAnySide(double[] boxes, int i, Click c, double dx, double dy, double dz) {
        for (int side = 0; side < 6; side++) {
            if (outwards(side, dx, dy, dz) <= ROUNDING && onSide(boxes, i, c, side)) {
                return true;
            }
        }
        return false;
    }

    private static boolean onSide(double[] boxes, int i, Click c, int side) {
        double at = side < 2 ? c.py - c.y : side < 4 ? c.pz - c.z : c.px - c.x;
        return Math.abs(at - boxes[i + axis(side) + ((side & 1) == 0 ? 0 : 3)]) <= PLANE;
    }

    private static boolean holds(double[] boxes, int i, Click c, double slack) {
        double x = c.px - c.x;
        double y = c.py - c.y;
        double z = c.pz - c.z;
        return x >= boxes[i] - slack && y >= boxes[i + 1] - slack && z >= boxes[i + 2] - slack
                && x <= boxes[i + 3] + slack && y <= boxes[i + 4] + slack && z <= boxes[i + 5] + slack;
    }

    /** Down, up, north, south, west, east: y, y, z, z, x, x. */
    private static int axis(int side) {
        return side < 2 ? 1 : side < 4 ? 2 : 0;
    }

    /** The part of the way along the side's outward normal. */
    private static double outwards(int side, double dx, double dy, double dz) {
        double part = side < 2 ? dy : side < 4 ? dz : dx;
        return (side & 1) == 0 ? -part : part;
    }

    // ---- a dig ----

    private int dug(ClientWorld world, Click c, double ex, double ey, double ez, double dx, double dy, double dz) {
        double rx = ex - c.x;
        double ry = ey - c.y;
        double rz = ez - c.z;
        if (!enters(CUBE, 0, rx, ry, rz, dx, dy, dz, c.slack) || entry > c.range + c.slack) {
            return ELSEWHERE;
        }
        if (blocked(world, c, ex, ey, ez, dx, dy, dz, entry - c.slack)) {
            return THROUGH;
        }
        int state = world.state(c.x, c.y, c.z);
        if (state == BlockStates.UNKNOWN) {
            return UNSURE;
        }
        int first = met(world.table(), BlockStates.first(state), c, rx, ry, rz, dx, dy, dz);
        return !BlockStates.twoStates(state) || first == SEEN ? first
                : either(first, met(world.table(), BlockStates.second(state), c, rx, ry, rz, dx, dy, dz));
    }

    /** Whether the ray may meet the block on the side that was named. */
    private int met(BlockTable table, int state, Click c, double ex, double ey, double ez, double dx, double dy,
                    double dz) {
        boolean cube = state != 0 && table.is(state, BlockTable.HELD_CUBE);
        double[] outline = state == 0 ? null : table.outline(state);
        if (state == 0 || outline.length == 0 && !cube) {
            return NOTHING;
        }
        double slack = c.slack + (table.is(state, BlockTable.OFFSET) ? OFFSET : 0.0D);
        boolean anySide = c.side == ANY_SIDE || table.is(state, BlockTable.INNER_SHAPE)
                || table.is(state, BlockTable.OFFSET);
        boolean met = false;
        for (int i = cube ? -6 : 0; i < outline.length; i += 6) {
            double[] boxes = i < 0 ? CUBE : outline;
            int box = Math.max(i, 0);
            if (enters(boxes, box, ex, ey, ez, dx, dy, dz, slack) && entry <= c.range + slack) {
                met = true;
                if (anySide || entry <= INSIDE * c.range + slack
                        || crosses(boxes, box, c.side, ex, ey, ez, dx, dy, dz, slack)) {
                    return SEEN;
                }
            }
        }
        return !met ? PAST : outwards(c.side, dx, dy, dz) > ROUNDING ? BEHIND : OTHER_SIDE;
    }

    /** Whether the ray comes in through this side of the box. */
    private static boolean crosses(double[] boxes, int i, int side, double ex, double ey, double ez, double dx,
                                   double dy, double dz, double slack) {
        int axis = axis(side);
        double d = axis == 0 ? dx : axis == 1 ? dy : dz;
        if (outwards(side, dx, dy, dz) > ROUNDING) {
            return false;
        }
        double from = axis == 0 ? ex : axis == 1 ? ey : ez;
        double plane = boxes[i + axis + ((side & 1) == 0 ? 0 : 3)];
        if (Math.abs(d) <= ROUNDING) {
            return Math.abs(from - plane) <= slack;
        }
        // The plane may lie as far off as the eye: along a flat ray that is a longer way.
        double t = (plane - from) / d;
        double reach = slack + slack / Math.abs(d);
        for (int a = 0; a < 3; a++) {
            double at = a == 0 ? ex + t * dx : a == 1 ? ey + t * dy : ez + t * dz;
            if (a != axis && (at < boxes[i + a] - reach || at > boxes[i + a + 3] + reach)) {
                return false;
            }
        }
        return true;
    }

    // ---- the way ----

    /**
     * Whether another block than the clicked one surely stops the ray before {@code limit}: {@code
     * BlockGetter.traverseBlocks} up to the clicked cell.
     */
    private boolean blocked(ClientWorld world, Click c, double ex, double ey, double ez, double dx, double dy,
                            double dz, double limit) {
        int x = (int) Math.floor(ex);
        int y = (int) Math.floor(ey);
        int z = (int) Math.floor(ez);
        BlockTable table = world.table();
        while (x != c.x || y != c.y || z != c.z) {
            int state = world.state(x, y, z);
            if (state > 0 && stops(table, BlockStates.first(state), c, ex - x, ey - y, ez - z, dx, dy, dz, limit)
                    && (!BlockStates.twoStates(state)
                    || stops(table, BlockStates.second(state), c, ex - x, ey - y, ez - z, dx, dy, dz, limit))) {
                wallX = x;
                wallY = y;
                wallZ = z;
                return true;
            }
            double tx = dx == 0.0D ? Double.POSITIVE_INFINITY : (x + (dx > 0.0D ? 1 : 0) - ex) / dx;
            double ty = dy == 0.0D ? Double.POSITIVE_INFINITY : (y + (dy > 0.0D ? 1 : 0) - ey) / dy;
            double tz = dz == 0.0D ? Double.POSITIVE_INFINITY : (z + (dz > 0.0D ? 1 : 0) - ez) / dz;
            if (!(Math.min(tx, Math.min(ty, tz)) < limit)) {
                return false;
            }
            if (tx <= ty && tx <= tz) {
                x += dx > 0.0D ? 1 : -1;
            } else if (ty <= tz) {
                y += dy > 0.0D ? 1 : -1;
            } else {
                z += dz > 0.0D ? 1 : -1;
            }
        }
        return false;
    }

    private boolean stops(BlockTable table, int state, Click c, double ex, double ey, double ez, double dx, double dy,
                          double dz, double limit) {
        if (state == 0 || table.is(state, BlockTable.OFFSET)) {
            return false;
        }
        double[] outline = table.outline(state);
        for (int i = 0; i < outline.length; i += 6) {
            if (enters(outline, i, ex, ey, ez, dx, dy, dz, -c.slack) && entry < limit && exit > LEAVES) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the ray goes through the box, grown by {@code slack} on every side; {@link #entry} (0 if it begins inside)
     * and {@link #exit} are how far along.
     */
    private boolean enters(double[] boxes, int i, double ex, double ey, double ez, double dx, double dy, double dz,
                           double slack) {
        double in = 0.0D;
        double out = Double.POSITIVE_INFINITY;
        for (int axis = 0; axis < 3; axis++) {
            double from = axis == 0 ? ex : axis == 1 ? ey : ez;
            double d = axis == 0 ? dx : axis == 1 ? dy : dz;
            double min = boxes[i + axis] - slack;
            double max = boxes[i + axis + 3] + slack;
            if (d == 0.0D) {
                if (from < min || from > max) {
                    return false;
                }
                continue;
            }
            in = Math.max(in, ((d > 0.0D ? min : max) - from) / d);
            out = Math.min(out, ((d > 0.0D ? max : min) - from) / d);
        }
        entry = in;
        exit = out;
        return out - in >= (slack < 0.0D ? CHORD : 0.0D);
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    public static boolean judges(CheckType type) {
        return type == CheckType.INTERACT_A || type == CheckType.INTERACT_D || type == CheckType.INTERACT_E
                || type == CheckType.SCAFFOLD_F || type == CheckType.SCAFFOLD_H || type == CheckType.NUKER_B;
    }

    private SubCheck sub(CheckType type) {
        for (SubCheck sub : ofClicks) {
            if (sub.type == type) {
                return sub;
            }
        }
        for (SubCheck sub : ofDigs) {
            if (sub.type == type) {
                return sub;
            }
        }
        throw new IllegalArgumentException(type.id() + " is not judged here");
    }

    /** Clicks and digs whose outcome was certain. */
    public long judged() {
        return judged;
    }

    public long failures(CheckType type) {
        return sub(type).failures();
    }

    public double buffer(CheckType type) {
        return sub(type).buffer();
    }

    public int violations(CheckType type) {
        return sub(type).violations();
    }
}
