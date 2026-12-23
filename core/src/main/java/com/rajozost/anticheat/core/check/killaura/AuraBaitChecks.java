package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * <b>KillAuraK</b>, the bait: while the player fights, the server shows only this player a fake player for a few ticks
 * {@link #BAIT_DISTANCE} blocks straight behind them (the platform spawns and removes it). The 1.8.9 client attacks
 * only what its crosshair is on ({@code objectMouseOver} from the eye along the look), so a hand must first turn the
 * view onto an entity it cannot see and does not know about. A 360-degree aura picks targets from the world's entity
 * list and turns its packets onto whichever is closest.
 *
 * <p>Every client tick from the spawn until the attack records the angle between the look and the direction from the
 * eye to the bait; the look at the spawn counts as the tick before the first. An attack on the bait fails
 * <ul>
 *   <li><i>behind</i> (+1): the angle was at least {@link #HIDDEN_ANGLE} degrees on every tick and at least
 *       {@link #LAST_ANGLE} on the last tick before the attack. The click comes from a frame at most one tick after
 *       that tick, so a hand would have to flick that far in under 50 ms onto something it never saw (auras without
 *       rotations, or that attack before sending the turn);</li>
 *   <li><i>snap</i> (+{@link #SNAP_WEIGHT}): at least {@link #HIDDEN_ANGLE} degrees on every tick but the last, under it
 *       on the last: the view found the bait in its first tick in view and the click came in the next tick, under
 *       100 ms after a player it never saw appeared (auras that send the turn first). Half weight: a hand that flicks
 *       around while clicking can land on it by chance.</li>
 * </ul>
 * Threshold 2.5 (three behind, or five snaps); a bait not hit takes {@code decay} off. Baits attacked after a tick
 * with them in view are ignored.
 *
 * <p>1.9+ clients: the same rules over every eye height their release and pose allow. A tick they send no flying packet
 * for did not turn, so the last reported look still stands (behind); a snap counts only where no such tick can lie
 * between the turn and the click ({@link PlayerContext#tickGapAt}), or the view had the bait for longer.
 *
 * <p>O(1) per tick while a bait is shown; nothing otherwise. Allocates only when it reports.
 */
public final class AuraBaitChecks extends CheckFamily implements PlayerContext.TickListener {

    /** Blocks behind the player's feet, along the look's horizontal direction. */
    public static final double BAIT_DISTANCE = 2.2D;
    /** Ticks the bait is shown. */
    public static final int BAIT_TICKS = 3;
    static final double HIDDEN_ANGLE = 90.0D;
    static final double LAST_ANGLE = 120.0D;
    static final double SNAP_WEIGHT = 0.5D;
    /** Attacks on the bait this long after it was removed still count (the removal travels with the ping). */
    static final long LATE_NANOS = 2_000_000_000L;
    /** Half the 1.8 player's height: the angle is measured to the middle of its box. */
    private static final double BAIT_MID = 0.9D;

    private final Vec3 look = new Vec3();

    private int baitId = Integer.MIN_VALUE;
    private double baitX;
    private double baitY;
    private double baitZ;
    private boolean shown;
    private long removedAt = Long.MIN_VALUE;
    /** Smallest angle on the ticks before the last, starting with the look at the spawn. */
    private double minBefore;
    /** The angle on the last tick: the smallest and the largest over the eye heights the client may have. */
    private double lastAngle;
    private double lastLargest;
    private final double[] eyeHeights = new double[AttackGeometry.MAX_EYES];
    private boolean unknownView;
    private boolean judgedThisBait;

    private final SubCheck k = sub(CheckType.KILLAURA_K);
    private long behindFailures;
    private long snapFailures;
    private long baits;
    private long hits;
    /** Who forced the current bait (a staff probe), told its result once in Danish; null for the check's own. */
    private Consumer<String> report;

    public AuraBaitChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.KILLAURA_K);
    }

    /**
     * The platform wrote the bait's spawn to this player (the player's event loop, like every call here). The look
     * the server last had counts as the tick before the first one: the bait was placed behind it.
     */
    public void baitShown(PlayerContext player, long nanos, int entityId, double x, double y, double z) {
        baitShown(player, nanos, entityId, x, y, z, null);
    }

    /**
     * As above, for a bait a staff member forced: {@code report} gets the result once on this event loop, whether
     * or not KillAuraK is enabled: the hit and its angles, or (through {@link #expireForced}) that it was not hit.
     */
    public void baitShown(PlayerContext player, long nanos, int entityId, double x, double y, double z,
                          Consumer<String> report) {
        tell("replaced by a new bait before it was hit");
        this.report = report;
        if (baits > 0 && !judgedThisBait) {
            // The previous bait was never hit: the buffer loses decay.
            k.pass(settings(CheckType.KILLAURA_K));
        }
        baitId = entityId;
        baitX = x;
        baitY = y;
        baitZ = z;
        shown = true;
        removedAt = Long.MIN_VALUE;
        lastAngle = Double.NaN;
        SelfState self = player.self();
        unknownView = !self.hasPosition() || !self.hasLook();
        minBefore = unknownView ? 0.0D : angle(player);
        judgedThisBait = false;
        baits++;
    }

    /** The platform wrote the bait's removal. */
    public void baitRemoved(long nanos) {
        shown = false;
        removedAt = nanos;
    }

    /** True for the bait's entity id while attacks on it are still judged. */
    public boolean isBait(int entityId, long nanos) {
        return entityId == baitId && live(nanos);
    }

    /** Shown, or removed less than {@link #LATE_NANOS} ago (the client may not have read the removal yet). */
    private boolean live(long nanos) {
        return shown || removedAt != Long.MIN_VALUE && nanos - removedAt <= LATE_NANOS;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (judgedThisBait || !live(nanos)) {
            return;
        }
        SelfState self = player.self();
        if (!self.hasPosition() || !self.hasLook()) {
            unknownView = true; // never judged
            return;
        }
        if (!Double.isNaN(lastAngle)) {
            minBefore = Math.min(minBefore, lastAngle);
        }
        lastAngle = angle(player);
    }

    /**
     * Degrees between the look and the direction from the eye to the bait's middle: the smallest over the eye heights
     * the client may have, the largest in {@link #lastLargest}.
     */
    private double angle(PlayerContext player) {
        SelfState self = player.self();
        LookVector.vanilla(self.yaw(), self.pitch(), look);
        double dx = baitX - self.x();
        double dz = baitZ - self.z();
        double smallest = 180.0D;
        double largest = 0.0D;
        for (int e = player.eyeHeights(eyeHeights) - 1; e >= 0; e--) {
            double dy = baitY + BAIT_MID - self.y() - eyeHeights[e];
            double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            double cos = len < 1.0E-6D ? 1.0D : (look.x * dx + look.y * dy + look.z * dz) / len;
            double angle = Math.toDegrees(Math.acos(Math.max(-1.0D, Math.min(1.0D, cos))));
            smallest = Math.min(smallest, angle);
            largest = Math.max(largest, angle);
        }
        lastLargest = largest;
        return smallest;
    }

    /** A forced bait for {@code entityId} that is still not hit: tell who forced it. */
    public void expireForced(int entityId) {
        if (entityId == baitId && !judgedThisBait) {
            tell("NOT hit (the bait stood 3 ticks behind the player's back)");
        }
    }

    private void tell(String result) {
        Consumer<String> r = report;
        report = null;
        if (r != null) {
            r.accept(result);
        }
    }

    /** The player attacked the bait ({@link #isBait} was true). One judgement per bait. */
    public void baitAttacked(PlayerContext player, long nanos) {
        hits++;
        if (judgedThisBait) {
            return;
        }
        judgedThisBait = true;
        if (Double.isNaN(lastAngle) && !unknownView) {
            // No flying packet since the spawn: an aura that hits in its first tick with the bait, on a ping under 50 ms
            // (or a 1.9+ client that stood still). The look the bait was placed behind is still that of its last tick.
            lastAngle = minBefore;
        }
        // The turn onto the bait was the tick right before the click, whatever the client's eye height.
        boolean snap = lastLargest < HIDDEN_ANGLE && player.tickGapAt(nanos) == 0;
        if (report != null) {
            if (unknownView || Double.isNaN(lastAngle)) {
                tell("HIT, but the aim was unknown (not judged)");
            } else if (minBefore >= HIDDEN_ANGLE && lastAngle >= LAST_ANGLE) {
                tell(String.format("HIT from behind: %.0f degrees off the aim in the tick before the hit, never in view", lastAngle));
            } else if (minBefore >= HIDDEN_ANGLE && snap) {
                tell(String.format("HIT with a snap: %.0f degrees away before, %.0f on it, hit in the next tick", minBefore,
                        lastAngle));
            } else {
                tell(String.format("HIT, but not judged: smallest angle before %.0f degrees, last %.0f (it may have"
                        + " been in view)", minBefore, lastAngle));
            }
        }
        CheckSettings s = settings(CheckType.KILLAURA_K);
        boolean behind = lastAngle >= LAST_ANGLE;
        if (!s.enabled || unknownView || Double.isNaN(lastAngle) || minBefore < HIDDEN_ANGLE || !behind && !snap) {
            return;
        }
        String detail;
        if (behind) {
            behindFailures++;
            detail = String.format("attacked a bait shown only to it, %.0f degrees behind its view and never in view,"
                    + " %d of %d baits hit", lastAngle, k.failures() + 1, baits);
        } else {
            snapFailures++;
            detail = String.format("turned onto a bait shown only to it in its first tick in view (%.0f degrees off"
                    + " before, %.0f on it) and hit it in the next, %d of %d baits hit",
                    minBefore, lastAngle, k.failures() + 1, baits);
        }
        k.failWeighted(player, s, sink, behind ? 1.0D : SNAP_WEIGHT, behind ? lastAngle : HIDDEN_ANGLE - lastAngle,
                detail);
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.KILLAURA_K;
    }

    public long baits() {
        return baits;
    }

    public long hits() {
        return hits;
    }

    public long failures() {
        return k.failures();
    }

    /** Failures with the bait behind the view on the tick before the hit. */
    public long behindFailures() {
        return behindFailures;
    }

    /** Failures that turned onto the bait in one tick and hit it in the next. */
    public long snapFailures() {
        return snapFailures;
    }

    public int violations() {
        return k.violations();
    }

    public double buffer() {
        return k.buffer();
    }
}
