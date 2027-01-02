package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.combat.ItemPick;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.function.Consumer;

/**
 * Which players a look meets, as the client's own pick does at the start of a tick: from the eye at the end of the tick
 * before, against every place each of them may have had then. {@link #scan} keeps those at the end of a tick, for the
 * looks of the next. O(players in range) per tick, no allocation.
 */
final class Crosshair implements Consumer<TrackedPlayer> {

    /** {@link #at}. */
    static final int OFF = 0;
    static final int UNSURE = 1;
    static final int ON = 2;
    /** {@link #met}: nobody, or one of several. */
    static final int SEVERAL = Integer.MIN_VALUE;

    static final double NEAR = 3.0D;
    /** Players farther away than the reach and this (their width, a branch's radius) are not looked at. */
    private static final double SCAN_MARGIN = 3.0D;
    /** Candidate boxes kept from one tick's scan for the next tick's rays; more than this counts as on target. */
    static final int MAX_BOXES = 32;
    /** A shift key pressed or let go moves the eye within so many ticks. */
    private static final int POSE_TICKS = 2;

    // The scan at the end of the previous tick: eyes, look and every candidate box (grown), for the next tick's rays.
    private final Vec3 look = new Vec3();
    private final Aabb grown = new Aabb();
    private final Aabb[] boxes = new Aabb[MAX_BOXES];
    /** Per scanned box: grown by nothing but the release's border, so the item pick's hit point is exact there. */
    private final boolean[] boxExact = new boolean[MAX_BOXES];
    /** Per scanned box: the only place that player may have. */
    private final boolean[] boxSure = new boolean[MAX_BOXES];
    /** Per scanned box: whose it is. */
    private final int[] boxOf = new int[MAX_BOXES];
    /** Who the last {@link #at} met for sure, or {@link #SEVERAL}. */
    private int met = SEVERAL;
    private int boxCount;
    private boolean boxOverflow;
    private final double[] eyes = new double[3];
    private int eyeCount;
    /** Which of {@link #eyes} it is, or -1. */
    private int eye;
    private AimTick scan;
    private double nearest;

    // The client's release: 1.8.9's pick by default.
    private boolean modern;
    private double border = Aabb.COLLISION_BORDER;
    private int formula = LookVector.FORMULA_LEGACY;
    /** How far the client may be from where it said it is: it leaves out a small move, and may skip a tick. */
    private double unsaid;
    private double sneakEye;
    private boolean swimEye;
    private boolean itemPick;
    /** How far the client may hit a player: {@link #NEAR}, more in creative, or what a modern server tells it. */
    private double near = NEAR;
    /** No other reach is on its way to it. */
    private boolean nearSure = true;
    /** A modern server's scale of the player, times its eye heights; NaN while it is on its way. */
    private double eyeScale = 1.0D;

    Crosshair() {
        for (int i = 0; i < MAX_BOXES; i++) {
            boxes[i] = new Aabb();
        }
    }

    /**
     * The release's pick ({@link Protocols}): border, look formula, eye heights, and the move the client leaves out.
     * O(1), read every tick, as a proxy may name the version late.
     */
    void version(PlayerContext player) {
        int protocol = player.protocol();
        modern = Protocols.newerThan18(protocol);
        border = Protocols.pickBorder(protocol);
        formula = Protocols.lookFormula(protocol);
        sneakEye = Protocols.sneakEyeHeight(protocol);
        swimEye = Protocols.swims(protocol);
        near = player.gameMode().possibly(GameModeTracker.CREATIVE) ? AttackResult.CREATIVE_REACH : NEAR;
        unsaid = player.skipsTicks() || !player.self().positionExact() ? Protocols.movementThreshold(protocol) : 0.0D;
        itemPick = Protocols.picksWithItemRange(protocol);
        ModernSelf self = player.modernSelf();
        if (self != null) {
            // Its own items have no attack range (ViaVersion gives 1.8's one).
            itemPick = false;
            boolean told = protocol >= Protocols.V1_20_5;
            near = told ? self.entityRange(-1L) : near;
            nearSure = told ? self.attribute(ConnectionEvents.ATTRIBUTE_ENTITY_RANGE).sure() : near == NEAR;
            eyeScale = self.eyeScale(player.self().sneaking(), player.latency());
        }
    }

    /** The height of its eyes is known. */
    boolean knowsEyes() {
        return eyeScale == eyeScale;
    }

    /** A player was within reach of an eye at the end of the scanned tick, wherever it looked. */
    boolean nearSomebody() {
        return nearSomebody(0D);
    }

    /** ... or no farther than {@code more} beyond it. */
    boolean nearSomebody(double more) {
        return nearest <= near + more;
    }

    /** So many players around that not all of their places were kept. */
    boolean overflowed() {
        return boxOverflow;
    }

    /** The look of the scanned tick itself. */
    float scannedYaw() {
        return scan.yaw;
    }

    /** Whether this look may have met a player, by any eye and any place, with either pick of the release. */
    boolean on(float yaw, float pitch) {
        return on(yaw, pitch, false);
    }

    /** With the 1.21.11+ item pick, if the client has one. */
    boolean onWithItem(float yaw, float pitch) {
        return itemPick && on(yaw, pitch, true);
    }

    /**
     * True if this look from a scanned eye enters a scanned box within {@link #near}. {@code item}: if the 1.21.11+
     * item pick sends an attack on one, its hit point within {@link ItemPick#LIMIT}; on a box that stands
     * for several positions, the box's nearest point.
     */
    private boolean on(float yaw, float pitch, boolean item) {
        LookVector.variant(formula, 0, yaw, pitch, look);
        for (int i = 0; i < boxCount; i++) {
            Aabb box = boxes[i];
            for (int e = 0; e < eyeCount; e++) {
                double d = item
                        ? ItemPick.hitDistance(scan.x, eyes[e], scan.z, look.x, look.y, look.z, box, grown)
                        : Intersections.rayEntryDistance(scan.x, eyes[e], scan.z, look.x, look.y, look.z, box);
                if (item && d != Intersections.MISS && !boxExact[i]) {
                    d = Intersections.pointDistance(scan.x, eyes[e], scan.z, box);
                }
                if (d <= (item ? ItemPick.LIMIT : near)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Whether this look met a player: {@link #ON} and {@link #OFF} for sure, from the eye of the client's own pose. */
    int at(float yaw, float pitch) {
        met = SEVERAL;
        if (eye < 0 || boxOverflow || !nearSure) {
            return UNSURE;
        }
        LookVector.variant(formula, 0, yaw, pitch, look);
        int at = OFF;
        for (int i = 0; i < boxCount; i++) {
            if (meets(boxes[i], near)) {
                met = at == OFF || met == boxOf[i] ? boxOf[i] : SEVERAL;
                boolean sure = boxSure[i]
                        && (unsaid == 0.0D || meets(grown.copyFrom(boxes[i]).expand(-2.0D * unsaid), near - unsaid));
                at = sure || at == ON ? ON : UNSURE;
            }
        }
        return at;
    }

    /** The only player the last {@link #at} met, or {@link #SEVERAL}. */
    int met() {
        return met;
    }

    /**
     * Whether the look of the last {@link #at} would have met that player had it stood so far from where it did, and
     * been larger and nearer by {@code more}.
     */
    boolean wouldMeet(int who, double dx, double dz, double more) {
        for (int i = 0; i < boxCount; i++) {
            if (boxOf[i] == who) {
                Aabb b = boxes[i];
                grown.set(b.minX + dx, b.minY, b.minZ + dz, b.maxX + dx, b.maxY, b.maxZ + dz).expand(more);
                return meets(grown, near + more);
            }
        }
        return false;
    }

    private boolean meets(Aabb box, double reach) {
        return Intersections.rayEntryDistance(scan.x, eyes[eye], scan.z, look.x, look.y, look.z, box) <= reach;
    }

    /** Grows every scanned box, until the next {@link #scan}. */
    void grow(double by) {
        for (int i = 0; i < boxCount; i++) {
            boxes[i].expand(by);
        }
    }

    void scan(AimTick t) {
        scan = t;
        eyeCount = 2;
        SelfState self = t.player.self();
        if (modern) {
            // The pose follows a tick late and a 1.14+ ceiling may keep a player crouched: every height is possible.
            double feet = self.y();
            eyes[0] = feet + (double) 1.62F * eyeScale;
            eyes[1] = feet + sneakEye * eyeScale;
            if (swimEye) {
                eyes[eyeCount++] = feet + (double) 0.4F * eyeScale;
            }
            eye = self.sneakChangedWithin(POSE_TICKS) ? -1 : self.sneaking() ? 1 : 0;
        } else {
            // The reported pose's eye, and the other sneak state's while the eye height is uncertain.
            eyes[0] = self.eyeY();
            eyes[1] = self.otherEyeY();
            eyeCount = eyes[1] == eyes[0] ? 1 : 2;
            eye = eyeCount == 1 ? 0 : -1;
        }
        nearest = Double.POSITIVE_INFINITY;
        boxCount = 0;
        boxOverflow = false;
        t.player.entities().forEach(this);
    }

    /** Scans one tracked player during {@link #scan}; no allocation. */
    @Override
    public void accept(TrackedPlayer target) {
        if (!target.spawnedOnClient(scan.player.latency().ackedSequence()) || target.degraded()) {
            return;
        }
        double range = near + SCAN_MARGIN;
        for (int b = 0; b < target.branchCount(); b++) {
            double dx = target.branchX(b) - scan.x;
            double dz = target.branchZ(b) - scan.z;
            if (dx * dx + dz * dz > range * range) {
                continue;
            }
            boolean full = boxCount == MAX_BOXES;
            Aabb box = target.branchBox(b, full ? grown : boxes[boxCount])
                    .expand(border + unsaid + target.branchRadius(b));
            for (int e = 0; e < eyeCount; e++) {
                nearest = Math.min(nearest, Intersections.pointDistance(scan.x, eyes[e], scan.z, box));
            }
            if (full) {
                boxOverflow = true;
            } else {
                boxOf[boxCount] = target.entityId();
                boxSure[boxCount] = target.branchCount() == 1 && target.branchRadius(b) <= TrackedPlayer.MERGE_DISTANCE;
                boxExact[boxCount++] = unsaid == 0.0D && target.branchRadius(b) == 0.0D;
            }
        }
    }
}
