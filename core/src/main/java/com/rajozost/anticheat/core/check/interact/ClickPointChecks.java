package com.rajozost.anticheat.core.check.interact;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.ClientBlocks;
import com.rajozost.anticheat.core.version.BlockPick;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.function.Supplier;

/**
 * InteractF: clicks on blocks that the game never sends. On a modern server a 1.11+ client's {@code USE_ITEM_ON} carries
 * its hit point as floats, so a click is compared with the look exactly, without knowing the blocks (decompiled
 * 1.14.4-26.4.1, {@code docs/checks/interact.md}):
 * <ol>
 *   <li><b>The point.</b> The pick runs once a tick, {@code eye + t * look}: the point lies on that ray, within the block
 *       reach, on a face that is turned to the eye. Every eye height and rotation the pick may have used counts, and
 *       only float rounding is let through (and the release's move threshold, where the last position was left out). The
 *       game's sine is a table (mods have others), up to 1.0E-4 rad off: a client keeps to one of them, so a point worked
 *       out with a better sine than the player's own clicks shows as well. A
 *       piston or a shulker box moves the player after its tick, along one axis: a click such a push explains weighs
 *       {@value #PUSHED_WEIGHT}.</li>
 *   <li><b>The exact middle</b> of a face, off the axes: two floats that a hand meets once in 25 million clicks and a
 *       module that aims at the block meets every time.</li>
 *   <li><b>The hand</b> (1.14+): {@code startUseItem} tries the main hand first, and its click on a block is always sent,
 *       so an off hand's click follows a main hand's on the same point. Marlow's Crystal Optimizer lets the main hand
 *       meet the crystal it hides instead.</li>
 *   <li><b>The number</b> (1.19+ client and server): every block prediction (dig START and FINISH, click on a block, item
 *       use) counts up by one, from 1 in a new world. A module that writes its own packets sends 0, or one twice.</li>
 * </ol>
 * A dig (START and FINISH) names its block alone: one of the same rays has to enter it within reach (packet miners). A
 * click or dig fails once, however many of these it breaks. Not judged: the point while the player may ride, spectate, look
 * through another entity, change its size, or when the server turned it in that tick.
 *
 * <p>Network thread. Fixed arrays, at most {@value #MAX_PENDING} clicks a tick, up to 48 rays per click.
 */
public final class ClickPointChecks extends CheckFamily
        implements PlayerContext.BlockClickListener, PlayerContext.DigListener,
        PlayerContext.InteractListener, PlayerContext.CrystalListener, PlayerContext.TickListener {

    static final int MAX_PENDING = 8;
    /** Rounding of the look and the cursor, which are floats. */
    static final double ROUNDING = 1.0e-5D;
    /** {@code PistonMovingBlockEntity.moveCollidedEntities}: up to half a block, and 0.01. */
    static final double PUSH = 0.51D;
    static final double SMALLEST_PUSH = 0.01D;
    static final double PUSHED_WEIGHT = 0.25D;
    /** Half the width of the middle of a face. */
    static final double MIDDLE = 1.0e-4D;
    /** A look this straight at a face shows where the player stands, not where it aims. */
    private static final double STRAIGHT = 0.9999D;
    /** A second click on the same middle counts once the look turned this far, in degrees. */
    private static final double ANEW = 1.0D;
    /** In place of a face: a dig, whose point the packet does not say. */
    private static final int DIG = 6;
    /** How far an outline reaches out of its cell at most (an open shulker box), and so begins before it. */
    private static final double OUTLINE = 0.5D;
    /** How far a dig's miss is measured. */
    private static final double FAR = 3D;
    private static final int CRYSTALS = 64;
    private static final int NO_NUMBER = Integer.MIN_VALUE;

    private final SubCheck check = sub(CheckType.INTERACT_F);
    private final BlockPick pick = new BlockPick();

    // The clicks of the current tick, with the state of their arrival.
    private int pending;
    private final int[] blocks = new int[MAX_PENDING * 3];
    private final int[] faces = new int[MAX_PENDING];
    private final double[] points = new double[MAX_PENDING * 3];
    private final double[] eyes = new double[MAX_PENDING * 3];
    private final double[] slacks = new double[MAX_PENDING];
    private final double[] scales = new double[MAX_PENDING];
    private final double[] ranges = new double[MAX_PENDING];
    private final float[] looks = new float[MAX_PENDING * 4];
    /** Whether the point is judged. */
    private final boolean[] aimed = new boolean[MAX_PENDING];
    /** The off hand clicked where the main hand had not. */
    private final boolean[] alone = new boolean[MAX_PENDING];
    /** The number the click had instead of the next one, or {@link #NO_NUMBER}. */
    private final int[] numbers = new int[MAX_PENDING];

    // The main hand's last click on a block that no off-hand click has followed yet.
    private boolean main;
    private int mainX;
    private int mainY;
    private int mainZ;
    private int mainFace;
    private float mainCursorX;
    private float mainCursorY;
    private float mainCursorZ;
    /** The main hand met an end crystal in this tick. */
    private boolean metCrystal;
    private final int[] crystals = new int[CRYSTALS];
    private int nextCrystal;

    // Block predictions.
    private int last = NO_NUMBER;
    private int stray = NO_NUMBER;
    private int worlds;
    /** A wrong number whose packet has not been judged yet. */
    private int wrong = NO_NUMBER;

    // The last middle.
    private int middleX;
    private int middleY = Integer.MIN_VALUE;
    private int middleZ;
    private float middleYaw;
    private float middlePitch;

    private final float[] yaws = new float[BlockPick.MAX_ROTATIONS];
    private final float[] pitches = new float[BlockPick.MAX_ROTATIONS];
    private final double[] heights = new double[3];
    private final Vec3 look = new Vec3();
    private final Aabb cell = new Aabb();
    private final Aabb grown = new Aabb();
    private final Aabb scratch = new Aabb();

    /** The sines (a bit for each of {@link LookVector}'s) that fit all clicks so far. */
    private int sines = (1 << LookVector.TRIG_VARIANTS) - 1;

    // Of the click last measured.
    /** The sines whose rays meet the point. */
    private int fits;
    /** The look's part along the face's normal. */
    private double straight;
    private double off;
    private double beyond;
    private boolean pushed;
    private long judged;

    /** What the client sees, null where nobody follows it (a replay): it may put its player back ({@link #fromBefore}). */
    private final ClientBlocks client;
    private final double[] back = new double[3 * 8];

    public ClickPointChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this(config, sink, null);
    }

    public ClickPointChecks(Supplier<CheckConfig> config, ViolationSink sink, ClientBlocks client) {
        super(config, sink, CheckType.INTERACT_F);
        this.client = client;
    }

    @Override
    public void onBlockSequence(PlayerContext player, int sequence, long nanos) {
        judgeNumber(player);
        int respawns = player.respawns();
        if (last == NO_NUMBER || sequence == last + 1 || sequence == 1 && respawns != worlds) {
            if (sequence == 1) {
                // The last respawn may still be on its way: then this is the first click of the world before it.
                worlds = player.latency().ackedSequence() > player.lastRespawnSeq() ? respawns : respawns - 1;
            }
            last = sequence;
            stray = NO_NUMBER;
            return;
        }
        wrong = sequence;
        if (stray != NO_NUMBER && sequence == stray + 1) {
            last = sequence; // it counts on from there
            stray = NO_NUMBER;
        } else {
            stray = sequence;
        }
    }

    /** A wrong number that no click or dig took with it: of an item. */
    private void judgeNumber(PlayerContext player) {
        if (wrong == NO_NUMBER) {
            return;
        }
        int number = wrong;
        wrong = NO_NUMBER;
        CheckSettings s = settings(CheckType.INTERACT_F);
        if (s.enabled) {
            check.failWeighted(player, s, sink, 1D, 1D, numberDetail("used an item", number));
        }
    }

    private static String numberDetail(String what, int number) {
        return what + " with block prediction " + number + ", which is not the next one";
    }

    @Override
    public void onInteract(PlayerContext player, long nanos, int entityId, boolean at, float x, float y, float z) {
        for (int crystal : crystals) {
            if (crystal == entityId) {
                metCrystal = true;
                return;
            }
        }
    }

    @Override
    public void onCrystalSpawn(PlayerContext player, int entityId, int fixedX, int fixedY, int fixedZ) {
        crystals[nextCrystal++ % CRYSTALS] = entityId;
    }

    @Override
    public void onCrystalDestroy(PlayerContext player, int entityId) {
    }

    @Override
    public void onClickPoint(PlayerContext player, boolean offHand, int x, int y, int z, int face, float cursorX,
                             float cursorY, float cursorZ, long nanos) {
        boolean lone = false;
        if (offHand) {
            lone = player.protocol() >= Protocols.V1_14 && !metCrystal && !(main && x == mainX && y == mainY
                    && z == mainZ && face == mainFace && cursorX == mainCursorX && cursorY == mainCursorY
                    && cursorZ == mainCursorZ);
            main = false;
        } else {
            main = true;
            mainX = x;
            mainY = y;
            mainZ = z;
            mainFace = face;
            mainCursorX = cursorX;
            mainCursorY = cursorY;
            mainCursorZ = cursorZ;
        }
        int i = add(player, x, y, z, face);
        if (i >= 0) {
            alone[i] = lone;
            points[3 * i] = cursorX;
            points[3 * i + 1] = cursorY;
            points[3 * i + 2] = cursorZ;
        }
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        add(player, x, y, z, DIG);
    }

    /** Takes a click with the state of its arrival, and the wrong number it came with; its index, or -1. */
    private int add(PlayerContext player, int x, int y, int z, int face) {
        if (pending == MAX_PENDING) {
            wrong = NO_NUMBER;
            return -1;
        }
        int i = pending++;
        alone[i] = false;
        numbers[i] = wrong;
        wrong = NO_NUMBER;
        blocks[3 * i] = x;
        blocks[3 * i + 1] = y;
        blocks[3 * i + 2] = z;
        faces[i] = face;
        SelfState self = player.self();
        ModernSelf modern = player.modernSelf();
        boolean creative = player.gameMode().possiblyAtPick(GameModeTracker.CREATIVE, false);
        aimed[i] = face >= 0 && face <= DIG && self.hasPosition() && self.hasLook() && !player.selfPossiblyRiding()
                && !player.gameMode().possiblyAtPick(GameModeTracker.SPECTATOR, false)
                && (modern == null || modern.scale().sure());
        if (!aimed[i]) {
            return i;
        }
        pick.follow(player);
        eyes[3 * i] = self.baseX();
        eyes[3 * i + 1] = self.baseY();
        eyes[3 * i + 2] = self.baseZ();
        slacks[i] = pick.positionSlack(self) + ROUNDING;
        scales[i] = modern == null ? 1D : modern.scale().applied();
        double reach = creative ? InteractChecks.CREATIVE_REACH : InteractChecks.SURVIVAL_REACH;
        ranges[i] = modern == null || player.protocol() < Protocols.V1_20_5 ? reach
                : Math.max(modern.blockRange(), creative ? reach : 0D);
        looks[4 * i] = self.yaw();
        looks[4 * i + 1] = self.pitch();
        looks[4 * i + 2] = self.tickYaw();
        looks[4 * i + 3] = self.tickPitch();
        return i;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        judgeNumber(player);
        main = false;
        metCrystal = false;
        int n = pending;
        if (n == 0) {
            return;
        }
        pending = 0;
        CheckSettings s = settings(CheckType.INTERACT_F);
        if (!s.enabled) {
            return;
        }
        boolean blind = player.rotationForcedThisTick() || player.camera().cameraAwayThisTick();
        for (int i = 0; i < n; i++) {
            judge(player, s, i, aimed[i] && !blind, nanos);
        }
    }

    private void judge(PlayerContext player, CheckSettings s, int i, boolean aimKnown, long nanos) {
        float yaw = player.self().yaw();
        float pitch = player.self().pitch();
        boolean dig = faces[i] == DIG;
        boolean onRay = !aimKnown || (dig ? enters(player, i, yaw, pitch) : measure(player, i, yaw, pitch))
                || fromBefore(player, i, yaw, pitch, nanos);
        if (aimKnown) {
            judged++;
        }
        if (!onRay && !pushed) {
            boolean past = off > slacks[i];
            check.fail(player, s, sink, past ? off : beyond > 0D ? beyond : 1D, String.format(
                    "%s %s (yaw %.1f, pitch %.1f)", describe(i), past ? String.format("%.4f past its look", off)
                            : beyond > 0D ? String.format("%.4f beyond its reach", beyond) : "on a face turned away",
                    yaw, pitch));
        } else if (aimKnown && onRay && !dig && (fits & sines) == 0) {
            sines = fits;
            check.failWeighted(player, s, sink, 1D, 1D, describe(i) + " by another sine than before");
        } else if (alone[i]) {
            check.failWeighted(player, s, sink, 2D, 1D, describe(i) + " with the off hand alone");
        } else if (numbers[i] != NO_NUMBER) {
            check.failWeighted(player, s, sink, 1D, 1D, numberDetail(describe(i), numbers[i]));
        } else if (!onRay) {
            check.failWeighted(player, s, sink, PUSHED_WEIGHT, off, String.format(
                    "%s %.4f past its look, as after a piston", describe(i), off));
        } else if (aimKnown && !dig && middle(i, yaw, pitch)) {
            check.failWeighted(player, s, sink, 1D, 1D, describe(i) + ", the exact middle");
        } else {
            check.pass(s);
        }
        if (aimKnown && onRay && !dig) {
            sines &= fits;
        }
    }

    /**
     * As {@link #measure} and {@link #enters}, from where the client may have put its player back to before the click: the
     * server refused a block, and what stood there before collides with the player ({@link ClientBlocks#returns}).
     */
    private boolean fromBefore(PlayerContext player, int i, float yaw, float pitch, long nanos) {
        int n = client == null ? 0 : client.returns(player.latency().ackedSequence(), nanos, back);
        if (n == 0) {
            return false;
        }
        double missed = off;
        double far = beyond;
        boolean piston = pushed;
        double slack = slacks[i];
        // The place is the last one sent, which the player may have left by less than it sends.
        slacks[i] = pick.threshold() + ROUNDING;
        for (int k = 0; k < n; k++) {
            System.arraycopy(back, 3 * k, eyes, 3 * i, 3);
            if (faces[i] == DIG ? enters(player, i, yaw, pitch) : measure(player, i, yaw, pitch)) {
                return true;
            }
        }
        slacks[i] = slack;
        off = missed;
        beyond = far;
        pushed = piston;
        return false;
    }

    private String describe(int i) {
        String block = blocks[3 * i] + "," + blocks[3 * i + 1] + "," + blocks[3 * i + 2];
        return faces[i] == DIG ? "dug " + block : String.format("clicked %s face %d at %.4f,%.4f,%.4f", block, faces[i],
                points[3 * i], points[3 * i + 1], points[3 * i + 2]);
    }

    /** The rotations and eye heights of click {@code i}'s pick; returns how many rotations. */
    private int candidates(PlayerContext player, int i, float yaw, float pitch) {
        pick.follow(player);
        // Any pose, whatever the server knows of it: a click is only ever off by one of these by chance.
        float scale = (float) scales[i];
        heights[0] = (float) SelfState.EYE_HEIGHT * scale;
        heights[1] = (float) pick.sneakEye() * scale;
        heights[2] = (float) BlockPick.SWIM_EYE_HEIGHT * scale;
        // Whether a tick was skipped goes by the clock (tickGap), which a sudden fall of the ping misleads.
        return pick.rotations(looks[4 * i], looks[4 * i + 1], yaw, pitch, looks[4 * i + 2], looks[4 * i + 3],
                player.skipsTicks(), yaws, pitches);
    }

    /**
     * True if one of the pick's rays enters the block a dig names, within reach. Else {@link #off}, {@link #beyond} and
     * {@link #pushed} as {@link #measure}.
     */
    private boolean enters(PlayerContext player, int i, float yaw, float pitch) {
        double slack = slacks[i];
        cell.set(blocks[3 * i], blocks[3 * i + 1], blocks[3 * i + 2], blocks[3 * i] + 1, blocks[3 * i + 1] + 1,
                blocks[3 * i + 2] + 1).expand(slack);
        int rotations = candidates(player, i, yaw, pitch);
        double nearest = nearest(i, rotations, cell);
        double reach = ranges[i] + OUTLINE + slack;
        off = 0D;
        beyond = 0D;
        pushed = false;
        if (nearest <= reach) {
            return true;
        }
        for (int axis = 0; axis < 3 && !pushed; axis++) {
            double x = axis == 0 ? PUSH : 0D;
            double y = axis == 1 ? PUSH : 0D;
            double z = axis == 2 ? PUSH : 0D;
            grown.set(cell.minX - x, cell.minY - y, cell.minZ - z, cell.maxX + x, cell.maxY + y, cell.maxZ + z);
            pushed = nearest(i, rotations, grown) <= reach;
        }
        if (nearest < Intersections.MISS) {
            beyond = nearest - reach;
            off = pushed ? beyond : 0D;
            return false;
        }
        off = FAR;
        for (int r = 0; r < rotations; r++) {
            LookVector.variant(pick.lookFormula(), 0, yaws[r], pitches[r], look);
            for (int h = 0; h < 3; h++) {
                off = Math.min(off, Intersections.requiredExpansion(eyes[3 * i], eyes[3 * i + 1] + heights[h],
                        eyes[3 * i + 2], look.x, look.y, look.z, cell, FAR, 1.0e-3D, scratch));
            }
        }
        off = Math.max(off, 2D * slack);
        return false;
    }

    /** How far along one of click {@code i}'s rays {@code box} begins, or {@link Intersections#MISS}. */
    private double nearest(int i, int rotations, Aabb box) {
        double nearest = Intersections.MISS;
        for (int r = 0; r < rotations; r++) {
            for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
                LookVector.variant(pick.lookFormula(), trig, yaws[r], pitches[r], look);
                for (int h = 0; h < 3; h++) {
                    nearest = Math.min(nearest, Intersections.rayEntryDistance(eyes[3 * i],
                            eyes[3 * i + 1] + heights[h], eyes[3 * i + 2], look.x, look.y, look.z, box));
                }
            }
        }
        return nearest;
    }

    /**
     * True if one of the pick's rays meets the point. Else {@link #off} is how far the nearest ray passes it, or if that
     * is nothing {@link #beyond} how far the point lies out of reach, or if that is nothing too the face is turned away;
     * {@link #pushed}: a push of the eye along one axis brings a ray to it.
     */
    private boolean measure(PlayerContext player, int i, float yaw, float pitch) {
        int face = faces[i];
        int axis = face < 2 ? 1 : face < 4 ? 2 : 0;
        double outwards = (face & 1) == 0 ? -1D : 1D;
        double dx = blocks[3 * i] + points[3 * i] - eyes[3 * i];
        double dy = blocks[3 * i + 1] + points[3 * i + 1] - eyes[3 * i + 1];
        double dz = blocks[3 * i + 2] + points[3 * i + 2] - eyes[3 * i + 2];
        double slack = slacks[i];
        int rotations = candidates(player, i, yaw, pitch);
        int formula = pick.lookFormula();
        fits = 0;
        off = Double.POSITIVE_INFINITY;
        beyond = 0D;
        pushed = false;
        for (int r = 0; r < rotations; r++) {
            for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
                LookVector.variant(formula, trig, yaws[r], pitches[r], look);
                double length = look.x * look.x + look.y * look.y + look.z * look.z;
                double lookOut = (axis == 0 ? look.x : axis == 1 ? look.y : look.z) * outwards;
                boolean away = lookOut > ROUNDING;
                for (int h = 0; h < 3; h++) {
                    double ey = dy - heights[h];
                    double along = (dx * look.x + ey * look.y + dz * look.z) / length;
                    double px = dx - along * look.x;
                    double py = ey - along * look.y;
                    double pz = dz - along * look.z;
                    double distance = Math.sqrt(dx * dx + ey * ey + dz * dz);
                    double miss = along < 0D ? distance : Math.sqrt(px * px + py * py + pz * pz);
                    if (miss <= slack && !away) {
                        double over = distance - ranges[i];
                        if (over <= slack) {
                            fits |= 1 << trig;
                            straight = -lookOut;
                        }
                        beyond = beyond == 0D ? over : Math.min(beyond, over);
                    }
                    pushed |= !away && (onAxis(px, py, pz, along, look.x, length, 0, slack)
                            || onAxis(px, py, pz, along, look.y, length, 1, slack)
                            || onAxis(px, py, pz, along, look.z, length, 2, slack));
                    off = Math.min(off, miss);
                }
            }
        }
        pushed &= off > slack;
        return fits != 0;
    }

    /** Whether the way {@code p} from a ray to the point goes away when a push moves the eye on an axis. */
    private static boolean onAxis(double px, double py, double pz, double along, double lookOnAxis, double length,
                                  int axis, double slack) {
        // The part of the axis that leads away from the ray, squared, and p along it.
        double part = 1D - lookOnAxis * lookOnAxis / length;
        if (part < 1.0e-6D) {
            return false;
        }
        double move = (axis == 0 ? px : axis == 1 ? py : pz) / part;
        return Math.abs(move) <= PUSH + slack && Math.abs(move) >= SMALLEST_PUSH - slack
                && along - move * lookOnAxis / length >= 0D
                && px * px + py * py + pz * pz - move * move * part <= slack * slack;
    }

    /** The point is the middle of the face, and not because of where the player stands or of a click before. */
    private boolean middle(int i, float yaw, float pitch) {
        int axis = faces[i] < 2 ? 1 : faces[i] < 4 ? 2 : 0;
        for (int a = 0; a < 3; a++) {
            if (a != axis && Math.abs(points[3 * i + a] - 0.5D) > MIDDLE) {
                return false;
            }
        }
        if (straight > STRAIGHT) {
            return false;
        }
        boolean again = blocks[3 * i] == middleX && blocks[3 * i + 1] == middleY && blocks[3 * i + 2] == middleZ
                && Math.abs(yaw - middleYaw) < ANEW && Math.abs(pitch - middlePitch) < ANEW;
        middleX = blocks[3 * i];
        middleY = blocks[3 * i + 1];
        middleZ = blocks[3 * i + 2];
        middleYaw = yaw;
        middlePitch = pitch;
        return !again;
    }

    /** Clicks whose point was judged. */
    public long judged() {
        return judged;
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.INTERACT_F;
    }
}
