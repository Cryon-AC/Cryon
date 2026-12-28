package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.ItemPick;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.sight.WallGeometry;
import com.rajozost.anticheat.core.tracking.Hangings;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Other players as cover between an eye and a target box (WallB, InteractB). 1.8.9's {@code getMouseOver} picks the
 * entity whose box (grown by the collision border) the look ray enters before anything else it would select, so a
 * player that takes every line of sight from the eye to the target is what a vanilla client clicks instead.
 *
 * <p>The cover of a player is the part every candidate position shares: its boxes grown by the release's pick border
 * ({@link #setBorder}), as high as the client certainly shows them ({@link TrackedPlayer#certainHeight}: newer releases
 * shrink a sneaking player), shrunk by each candidate's radius and {@link AttackGeometry#NUMERIC_SLACK}. Players the
 * client may not have, may have removed, or may show elsewhere do not count: spawn not certainly processed, a destroy
 * written, degraded tracking, possibly ridden by the eye's owner, or reported by the platform as unreliable (dead,
 * spectator, sleeping). The ray must enter the cover at least {@link #GAP} before the target ({@link #setPick}). Not
 * thread-safe; one per check, on the network thread.
 *
 * <p>For a 1.9+ client the end crystals it surely shows are covers too: pickable like a player, 2 x 2 blocks, and never
 * moved, so the cover is the whole box whatever ticks the client skipped. Its box takes the click until the client
 * processed the destroy or attacked it: no release takes a crystal away by itself when it is hit
 * ({@code EndCrystal.hurtClient}), but widely used mods ("crystal optimizer") do. An eye that is surely inside one picks
 * it before any block (the hit point is then the eye itself), so the block behind is covered; one that only may be
 * inside makes it no cover for a block.
 *
 * <p>For an attack, paintings and item frames are covers too ({@link Hangings}), on every release: where the client
 * surely shows one, its whole box takes the look.
 */
public final class PlayerCovers {

    /** The ray must enter the cover at least this much earlier along the axis than the target. */
    static final double GAP = 1.0e-3D;
    /**
     * The same for an item pick: the greatest {@code |u_axis| * ItemPick.depth(u)} of any unit look
     * {@code u}, 0.1936 on a horizontal axis and 0.2686 on the vertical one.
     */
    static final double ITEM_GAP_FLAT = 0.195D;
    static final double ITEM_GAP_UP = 0.27D;
    /** The look vector is unit only to float precision, and the trig variants differ by less than this. */
    private static final double ITEM_ROUNDING = 1.0e-3D;
    /** Outcomes of {@link #hiddenBehind}; a cover's entity id (0 or more) means every line is covered. */
    public static final int PASS = -1;
    public static final int SKIP = -2;
    public static final int EYE_INSIDE = -3;
    private static final int PLAYER = 0;
    private static final int CRYSTAL = 1;
    private static final int PAINTING = 2;
    private static final int ITEM_FRAME = 3;
    private static final String[] NAMES = {"player", "end crystal", "painting", "item frame"};
    /** Hangings further from the eye than this are out of every pick's way (creative reach 6, a painting 4 wide). */
    private static final double HANGING_RANGE = 11.0D;
    /** Outcome of {@link #hiddenAlong}: no look ray reaches a target candidate (HitboxA's attack, not WallE's). */
    public static final int NOT_AIMED = -4;

    private final Aabb box = new Aabb();
    /** The pick border of the viewer's release ({@code Protocols.pickBorder}): 0.1 up to 1.8, 0 from 1.9. */
    private double border = Aabb.COLLISION_BORDER;
    /** The pick takes the nearest hit point, not the nearest entry ({@link #setPick}). */
    private boolean itemPick;
    private final List<double[]> covers = new ArrayList<>();
    /** Entity id and {@link #name kind} of each of {@link #covers}. */
    private int[] coverIds = new int[16];
    private int[] coverKinds = new int[16];
    private final WallGeometry.Blocker blocker = this::cover;
    private final WallGeometry.Blocker beamBlocker = this::beamCover;
    private final WallGeometry.Scratch scratch = new WallGeometry.Scratch();
    /** The look direction {@link #beamCover} works along (set by {@link #hiddenAlong}). */
    private double[] beamDir;
    private final double[] rect = new double[4];
    private final Aabb reachBox = new Aabb();
    /** Reused cover boxes: {@link #covers} holds the first ones of a call. Grows to the most players seen at once. */
    private final List<double[]> corePool = new ArrayList<>();
    private final double[] span = new double[6];
    // The current collect call's arguments, read by the one reused visitor (no capturing lambda per call).
    private PlayerContext visitPlayer;
    private int visitExclude;
    private double[] visitEye;
    private EntityWallChecks.Occluders visitOccluders;
    private long visitAcked;
    private long visitPicked;
    private boolean visitInside;
    private final java.util.function.Consumer<TrackedPlayer> visitor = this::visit;
    private final java.util.function.Consumer<TrackedPlayer> crystalVisitor = this::visitCrystal;
    private final java.util.function.Consumer<Hangings.Hanging> hangingVisitor = this::visitHanging;
    private boolean crystalsOnly;
    /** Index in {@link #covers} of a crystal the eye is surely inside, or -1. */
    private int around;

    /**
     * The border the client's release grows entity boxes by for the calls that follow ({@code AttackResult.pickBorder}):
     * 0.1 (the default) up to 1.8, 0 from 1.9.
     */
    public void setBorder(double border) {
        this.border = border;
        this.itemPick = false;
    }

    /**
     * The border for the pick of {@code a}. An item pick (1.21.11+) takes the nearest hit point, and the target's may
     * lie {@link ItemPick#depth} nearer than where the look enters its margin, so a cover counts from that
     * far before the target on ({@link #ITEM_GAP_FLAT}, {@link #ITEM_GAP_UP} along an axis, whatever the look). The
     * cover's own margin never counts: only its real box is surely hit where the look enters it.
     */
    public void setPick(AttackResult a) {
        border = a.pickBorder;
        itemPick = a.itemPick;
    }

    /** The gap a cover needs before the target along {@code axis} for a look in any direction. */
    private double gap(int axis) {
        return !itemPick ? GAP : axis == 1 ? ITEM_GAP_UP : ITEM_GAP_FLAT;
    }

    /** As above, for looks along {@code dir}. */
    private double gap(double[] dir, int axis) {
        return !itemPick ? GAP
                : Math.max(GAP, Math.abs(dir[axis]) * ItemPick.depth(dir[0], dir[1], dir[2]) + ITEM_ROUNDING);
    }

    /**
     * Leaves players out of the following calls (default false): their positions are not sure when the viewer may have
     * skipped ticks, a crystal's is.
     */
    public void setCrystalsOnly(boolean crystalsOnly) {
        this.crystalsOnly = crystalsOnly;
    }

    /** What the entity id the last call returned is, for {@link #name}. */
    public int kind(int entityId) {
        for (int i = 0; i < covers.size(); i++) {
            if (coverIds[i] == entityId) {
                return coverKinds[i];
            }
        }
        return PLAYER;
    }

    public static String name(int kind) {
        return NAMES[kind];
    }

    /**
     * The entity id of a player that takes every line of sight from {@code eye} to every box of {@code targets} first,
     * else {@link #PASS} (some line is open), {@link #SKIP} (no player in between, or {@code entityNearEye}) or
     * {@link #EYE_INSIDE} (the eye may be inside some player's box). {@code excludeId} is the target's own entity id,
     * or -1 for a block.
     */
    public int hiddenBehind(PlayerContext player, int excludeId, double[] eye, double[][] targets,
                            EntityWallChecks.Occluders occluders, boolean askEntityNearEye) {
        // Everything between the eye and the target's candidates.
        double[] span = this.span;
        System.arraycopy(eye, 0, span, 0, 6);
        for (double[] t : targets) {
            for (int axis = 0; axis < 3; axis++) {
                span[axis] = Math.min(span[axis], t[axis]);
                span[axis + 3] = Math.max(span[axis + 3], t[axis + 3]);
            }
        }
        if (!collect(player, excludeId, eye, occluders)) {
            return EYE_INSIDE;
        }
        if (covers.isEmpty() || (askEntityNearEye && occluders.otherEntityNearEye())) {
            return SKIP;
        }
        if (around >= 0) {
            return coverIds[around];
        }
        int coverIndex = -1;
        for (double[] t : targets) {
            long code = WallGeometry.firstCode(eye, t, blocker, false, scratch);
            if (code == WallGeometry.NONE) {
                return PASS;
            }
            coverIndex = (int) code;
        }
        return coverIds[coverIndex];
    }

    /**
     * WallE: the entity id of a player that takes every look ray first, else {@link #PASS} or {@link #NOT_AIMED}. For
     * each of the first {@code dirCount} look directions and each box of {@code targets} that a ray along it from
     * {@code eye} enters within {@code reach}, every such ray must enter one cover through the cover's near face on
     * some axis, at least {@link #GAP} before the target. Uses the covers of the last {@link #hiddenBehind} call, so
     * call it right after that returned {@link #PASS}; {@code eye} is that call's eye grown by the look's rounding
     * slack (less than {@link AttackGeometry#NUMERIC_SLACK}, by which the eye kept clear of every player's box).
     */
    public int hiddenAlong(double[] eye, double[][] targets, double[][] dirs, int dirCount, double reach) {
        int coverIndex = -1;
        try {
            for (int i = 0; i < dirCount; i++) {
                beamDir = dirs[i];
                for (double[] t : targets) {
                    if (!WallGeometry.reaches(eye, t, beamDir, reach, reachBox)) {
                        continue;
                    }
                    long code = WallGeometry.firstCode(eye, t, beamBlocker, false, scratch);
                    if (code == WallGeometry.NONE) {
                        return PASS;
                    }
                    coverIndex = (int) code;
                }
            }
        } finally {
            beamDir = null;
        }
        return coverIndex < 0 ? NOT_AIMED : coverIds[coverIndex];
    }

    /**
     * Index of a cover whose near face every ray along {@link #beamDir} from {@code eye} that reaches {@code part}
     * enters inside, at least {@link #GAP} before the part, or {@link WallGeometry#NONE}. Only the near face counts:
     * vanilla's {@code AxisAlignedBB.calculateIntercept} skips a face the ray barely moves along, so a ray grazing in
     * through a side may register the cover only where it leaves it; along the face's axis the ray moves at least
     * {@link #GAP}.
     */
    private long beamCover(double[] eye, double[] part) {
        double[] dir = beamDir;
        for (int i = 0; i < covers.size(); i++) {
            double[] o = covers.get(i);
            for (int axis = 0; axis < 3; axis++) {
                double gap = gap(dir, axis);
                double k;
                if (dir[axis] > 0.0D) {
                    k = o[axis];
                    if (eye[axis + 3] > k || k > part[axis] - gap) {
                        continue;
                    }
                } else if (dir[axis] < 0.0D) {
                    k = o[axis + 3];
                    if (eye[axis] < k || k < part[axis + 3] + gap) {
                        continue;
                    }
                } else {
                    continue;
                }
                // Empty: no ray along dir reaches this part at all.
                if (!WallGeometry.beam(eye, part, dir, axis, k, rect) || WallGeometry.inside(rect, o, axis)) {
                    return i;
                }
            }
        }
        return WallGeometry.NONE;
    }

    /**
     * Fills {@link #covers} with the box every candidate position of each other player shares, for players that may
     * stand between the eye and the target. False if the eye may be inside some player's box.
     */
    private boolean collect(PlayerContext player, int excludeId, double[] eye, EntityWallChecks.Occluders occluders) {
        covers.clear();
        visitPlayer = player;
        visitExclude = excludeId;
        visitEye = eye;
        visitOccluders = occluders;
        visitAcked = player.latency().ackedSequence();
        visitInside = false;
        around = -1;
        if (!crystalsOnly) {
            player.entities().forEach(visitor);
        }
        if (Protocols.newerThan18(player.protocol()) && player.mobs().size() > 0) {
            player.mobs().forEach(crystalVisitor);
        }
        if (excludeId >= 0 && player.hangings().size() > 0) {
            visitPicked = player.pickAcked();
            player.hangings().forEach(hangingVisitor);
        }
        visitPlayer = null;
        visitEye = null;
        visitOccluders = null;
        return !visitInside;
    }

    private void visit(TrackedPlayer p) {
        if (visitInside) {
            return;
        }
        double[] eye = visitEye;
        double[] core = nextCore();
        core[0] = Double.NEGATIVE_INFINITY;
        core[1] = Double.NEGATIVE_INFINITY;
        core[2] = Double.NEGATIVE_INFINITY;
        core[3] = Double.POSITIVE_INFINITY;
        core[4] = Double.POSITIVE_INFINITY;
        core[5] = Double.POSITIVE_INFINITY;
        for (int c = 0; c < p.branchCount(); c++) {
            double r = p.branchRadius(c);
            // Any box the client may show, whether or not it has the entity: the eye must be outside all.
            p.branchBox(c, box).expand(r + border + AttackGeometry.NUMERIC_SLACK);
            if (overlaps(eye, box)) {
                visitInside = true;
                return;
            }
            p.branchBox(c, box);
            box.maxY = box.minY + p.certainHeight();
            box.expand(border - r - AttackGeometry.NUMERIC_SLACK);
            core[0] = Math.max(core[0], box.minX);
            core[1] = Math.max(core[1], box.minY);
            core[2] = Math.max(core[2], box.minZ);
            core[3] = Math.min(core[3], box.maxX);
            core[4] = Math.min(core[4], box.maxY);
            core[5] = Math.min(core[5], box.maxZ);
        }
        int id = p.entityId();
        if (id == visitExclude || p.branchCount() == 0 || !p.spawnedOnClient(visitAcked) || p.destroyWritten()
                || p.degraded() || visitPlayer.riding().possiblyRiding(id, visitAcked)
                || visitOccluders.unreliable(id)) {
            return;
        }
        if (inSpan(core)) {
            add(core, id, PLAYER);
        }
    }

    private void add(double[] core, int id, int kind) {
        int i = covers.size();
        if (i == coverIds.length) {
            coverIds = Arrays.copyOf(coverIds, 2 * i);
            coverKinds = Arrays.copyOf(coverKinds, 2 * i);
        }
        coverIds[i] = id;
        coverKinds[i] = kind;
        covers.add(core);
    }

    /** The next free cover box of {@link #corePool}. */
    private double[] nextCore() {
        int used = covers.size();
        if (used < corePool.size()) {
            return corePool.get(used);
        }
        double[] core = new double[6];
        corePool.add(core);
        return core;
    }

    /** True if some of the box lies between the eye and the target's candidates. */
    private boolean inSpan(double[] core) {
        for (int axis = 0; axis < 3; axis++) {
            if (core[axis] >= core[axis + 3] || core[axis + 3] <= span[axis] || core[axis] >= span[axis + 3]) {
                return false;
            }
        }
        return true;
    }

    /** An end crystal the client surely shows; other mobs are no covers. */
    private void visitCrystal(TrackedPlayer p) {
        if (visitInside || p.mobType() != MobSizes.ENDER_CRYSTAL) {
            return;
        }
        double[] eye = visitEye;
        boolean block = visitExclude < 0;
        p.branchBox(0, box).expand(p.branchRadius(0) + border + AttackGeometry.NUMERIC_SLACK);
        boolean mayBeInside = overlaps(eye, box);
        if (mayBeInside && !block) {
            // Shown or not: the pick then starts over with the next entity.
            visitInside = true;
            return;
        }
        if (p.entityId() == visitExclude || p.attacked() || !p.surelyOnClient(visitAcked) || p.degraded()) {
            return;
        }
        double[] core = nextCore();
        p.branchBox(0, box).expand(border - p.branchRadius(0) - AttackGeometry.NUMERIC_SLACK);
        core[0] = box.minX;
        core[1] = box.minY;
        core[2] = box.minZ;
        core[3] = box.maxX;
        core[4] = box.maxY;
        core[5] = box.maxZ;
        if (mayBeInside) {
            if (eye[0] < core[0] || eye[1] < core[1] || eye[2] < core[2] || eye[3] > core[3] || eye[4] > core[4]
                    || eye[5] > core[5]) {
                return;
            }
            around = covers.size();
        } else if (!inSpan(core)) {
            return;
        }
        add(core, p.entityId(), CRYSTAL);
    }

    /** A painting or an item frame before an attack. */
    private void visitHanging(Hangings.Hanging h) {
        double[] eye = visitEye;
        if (visitInside || h.distance(eye[0], eye[1], eye[2]) > HANGING_RANGE) {
            return;
        }
        Hangings hangings = visitPlayer.hangings();
        double[] core = nextCore();
        hangings.box(h, AttackGeometry.NUMERIC_SLACK, core);
        if (overlaps(eye, core)) {
            // Shown or not: the pick then starts over with the next entity.
            visitInside = true;
            return;
        }
        if (h.surelyOnClient(visitPicked)) {
            hangings.box(h, -AttackGeometry.NUMERIC_SLACK, core);
            if (inSpan(core)) {
                add(core, h.entityId(), h.itemFrame() ? ITEM_FRAME : PAINTING);
            }
        }
    }

    /** True if every line from the eye to {@code part} crosses plane {@code k} of {@code axis} inside {@code cover}. */
    private boolean crosses(double[] eye, double[] part, int axis, double k, double[] cover) {
        WallGeometry.lines(eye, part, axis, k, k, rect);
        return WallGeometry.inside(rect, cover, axis);
    }

    private static boolean overlaps(double[] eye, double[] b) {
        return eye[0] <= b[3] && eye[3] >= b[0] && eye[1] <= b[4] && eye[4] >= b[1] && eye[2] <= b[5]
                && eye[5] >= b[2];
    }

    private static boolean overlaps(double[] eye, Aabb b) {
        return eye[0] <= b.maxX && eye[3] >= b.minX && eye[1] <= b.maxY && eye[4] >= b.minY
                && eye[2] <= b.maxZ && eye[5] >= b.minZ;
    }

    /** Index of a cover that takes every line from the eye to {@code part} before it, or {@link WallGeometry#NONE}. */
    private long cover(double[] eye, double[] part) {
        for (int i = 0; i < covers.size(); i++) {
            double[] o = covers.get(i);
            for (int axis = 0; axis < 3; axis++) {
                double gap = gap(axis);
                // Eye before the plane, part after it: the plane anywhere in the cover between them.
                double low = Math.max(eye[axis + 3], o[axis]);
                double high = Math.min(part[axis] - gap, o[axis + 3]);
                if (low <= high && (crosses(eye, part, axis, low, o)
                        || crosses(eye, part, axis, high, o))) {
                    return i;
                }
                // Part before the plane, eye after it.
                low = Math.max(part[axis + 3] + gap, o[axis]);
                high = Math.min(eye[axis], o[axis + 3]);
                if (low <= high && (crosses(eye, part, axis, high, o)
                        || crosses(eye, part, axis, low, o))) {
                    return i;
                }
            }
        }
        return WallGeometry.NONE;
    }
}
