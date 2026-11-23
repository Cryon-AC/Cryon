package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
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
 * eye to the bait. An attack on the bait fails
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
 * <p>O(1) per tick while a bait is shown; nothing otherwise. Allocates only when it reports.
 */
public final class AuraBaitChecks implements PlayerContext.TickListener {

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

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final Vec3 look = new Vec3();

    private int baitId = Integer.MIN_VALUE;
    private double baitX;
    private double baitY;
    private double baitZ;
    private boolean shown;
    private long removedAt = Long.MIN_VALUE;
    /** Smallest angle on the ticks before the last, starting with the look at the spawn. */
    private double minBefore;
    private double lastAngle;
    private boolean unknownView;
    private boolean judgedThisBait;

    private double buffer;
    private int violations;
    private long failures;
    private long behindFailures;
    private long snapFailures;
    private long baits;
    private long hits;
    /** Who forced the current bait (a staff probe), told its result once in Danish; null for the check's own. */
    private Consumer<String> report;

    public AuraBaitChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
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
        tell("erstattet af et nyt lokkemad, før det blev ramt");
        this.report = report;
        if (baits > 0 && !judgedThisBait) {
            // The previous bait was never hit: the buffer loses decay.
            buffer = Math.max(0.0D, buffer - config.get().get(CheckType.KILLAURA_K).decay);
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
        minBefore = unknownView ? 0.0D : angle(self);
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
        lastAngle = angle(self);
    }

    /** Degrees between the look and the direction from the eye to the bait's middle. */
    private double angle(SelfState self) {
        double eye = self.y() + (self.sneaking() ? SelfState.EYE_HEIGHT_SNEAKING : SelfState.EYE_HEIGHT);
        double dx = baitX - self.x();
        double dy = baitY + BAIT_MID - eye;
        double dz = baitZ - self.z();
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1.0E-6D) {
            return 0.0D;
        }
        LookVector.vanilla(self.yaw(), self.pitch(), look);
        double cos = (look.x * dx + look.y * dy + look.z * dz) / len;
        return Math.toDegrees(Math.acos(Math.max(-1.0D, Math.min(1.0D, cos))));
    }

    /** A forced bait for {@code entityId} that is still not hit: tell who forced it. */
    public void expireForced(int entityId) {
        if (entityId == baitId && !judgedThisBait) {
            tell("IKKE ramt (lokkemaddet stod 3 ticks bag ryggen)");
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
        if (report != null) {
            if (unknownView || Double.isNaN(lastAngle)) {
                tell("RAMT, men sigtet var ukendt (ikke dømt)");
            } else if (minBefore >= HIDDEN_ANGLE && lastAngle >= LAST_ANGLE) {
                tell(String.format("RAMT bagfra: %.0f grader fra sigtet i tikket før slaget, aldrig i syne", lastAngle));
            } else if (minBefore >= HIDDEN_ANGLE && lastAngle < HIDDEN_ANGLE) {
                tell(String.format("RAMT med snap: %.0f grader væk før, %.0f på den, slag i næste tick", minBefore,
                        lastAngle));
            } else {
                tell(String.format("RAMT, men ikke dømt: mindste vinkel før %.0f grader, sidste %.0f (den kan have"
                        + " været i syne)", minBefore, lastAngle));
            }
        }
        CheckSettings s = config.get().get(CheckType.KILLAURA_K);
        if (!s.enabled || unknownView || Double.isNaN(lastAngle) || minBefore < HIDDEN_ANGLE
                || lastAngle >= HIDDEN_ANGLE && lastAngle < LAST_ANGLE) {
            return;
        }
        boolean behind = lastAngle >= LAST_ANGLE;
        String detail;
        if (behind) {
            behindFailures++;
            detail = String.format("attacked a bait shown only to it, %.0f degrees behind its view and never in view,"
                    + " %d of %d baits hit", lastAngle, failures + 1, baits);
        } else {
            snapFailures++;
            detail = String.format("turned onto a bait shown only to it in its first tick in view (%.0f degrees off"
                    + " before, %.0f on it) and hit it in the next, %d of %d baits hit",
                    minBefore, lastAngle, failures + 1, baits);
        }
        failures++;
        buffer = Math.min(2.0D * s.threshold, buffer + (behind ? 1.0D : SNAP_WEIGHT));
        boolean confirmed = buffer >= s.threshold;
        if (confirmed) {
            violations++;
        }
        sink.onViolation(new Violation(CheckType.KILLAURA_K, player.uuid(), player.name(), (int) failures, confirmed,
                buffer, behind ? lastAngle : HIDDEN_ANGLE - lastAngle, detail, player.latency().medianRttNanos()));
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
        return failures;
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
        return violations;
    }

    public double buffer() {
        return buffer;
    }
}
