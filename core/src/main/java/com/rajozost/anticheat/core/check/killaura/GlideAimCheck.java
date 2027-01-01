package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

/**
 * AimR: a look that is on another player again in the very next tick, whatever way the two flew. On elytra both move
 * blocks in a tick, and a hand needs some ticks to see that the other player turned away. Only ticks count in which
 *
 * <ul>
 *   <li>the other player went far from where it was seen a tick before ({@link #MOVED}),</li>
 *   <li>and is off both a look that stays where it is and one that goes on turning as it did ({@link #STILL}): a hand
 *       that waits for it to cross, or follows it round in a steady turn, says nothing.</li>
 * </ul>
 *
 * <p>Who follows it: the player nearest to the look a tick before, so whom it follows does not depend on where it went.
 * Where a module aims: at the body, or up to {@value #LEADS} half ticks ahead of it, from where the player was when its
 * tick began or where it ended, exactly or not ({@link #HIT}). Each is one kind of {@link Evidence}.
 *
 * <p>On the network thread, only while the client surely glides. No allocation unless it reports.
 */
final class GlideAimCheck {

    /** Half ticks of the other player's flight that a module may aim ahead. */
    private static final int LEADS = 11;
    private static final double AHEAD = 0.5D;
    private static final int SIGHTS = 2 * LEADS;
    /** Blocks from the middle line of the body that still count as on it: for exact aim, and for one with noise. */
    private static final double[] HIT = {0.2D, 0.35D};
    private static final int KINDS = SIGHTS * HIT.length;
    /** In such a hit's width: how far the other player went, and how far a look that does nothing new is from it. */
    private static final double MOVED = 3D;
    private static final double STILL = 2D;
    /** Nearer than this every look is on the body; farther away nobody fights. */
    private static final double NEAREST = 1.5D;
    private static final double FARTHEST = 64D;
    /** Share of these ticks a hand is on the other player: far more than the best simulated one, and a module's. */
    private static final double HAND = 0.4D;
    private static final double MODULE = 0.8D;
    private static final double MET = Math.log(MODULE / HAND);
    private static final double MISSED = Math.log((1D - MODULE) / (1D - HAND));
    /** Looks needed to know how it was turning. */
    private static final int LOOKS = 2;
    /** Ticks between two reports. */
    private static final int PAUSE = 100;

    /** A player the look may follow. */
    private static final class Followed {
        private int id = -1;
        /** Known for so many ticks in a row: 2 and more tell how it moves. */
        private int ticks;
        private double x;
        private double y;
        private double z;
        private double moveX;
        private double moveY;
        private double moveZ;
        /** Half the height of its body. */
        private double half;

        private void forget() {
            id = -1;
            ticks = 0;
        }

        private void at(TrackedPlayer p) {
            ticks = p.entityId() == id ? ticks + 1 : 1;
            id = p.entityId();
            double middle = p.branchY(0) + p.height() / 2D;
            moveX = p.branchX(0) - x;
            moveY = middle - y;
            moveZ = p.branchZ(0) - z;
            x += moveX;
            y += moveY;
            z += moveZ;
            half = p.height() / 2D;
        }
    }

    private final SubCheck check;
    private final Evidence evidence = new Evidence(KINDS);
    private final int[] met = new int[KINDS];
    private final int[] all = new int[KINDS];
    private final Followed followed = new Followed();
    /** From the eye to where each kind had the other player a tick ago, and whether that is known. */
    private final Vec3[] sights = new Vec3[SIGHTS];
    private boolean sighted;

    /** The look of this tick, of the one before, and where it would be had it gone on turning. */
    private Vec3 look = new Vec3();
    private Vec3 lookBefore = new Vec3();
    private final Vec3 goesOn = new Vec3();
    private int looks;
    private final Vec3 eye = new Vec3();
    private final Vec3 eyeBefore = new Vec3();
    private final Vec3 sight = new Vec3();

    private TrackedPlayer nearest;
    private double nearestCosine;
    private final java.util.function.Consumer<TrackedPlayer> nearer = this::nearer;
    private long reported = Long.MIN_VALUE / 2;
    private double most;

    GlideAimCheck(SubCheck check) {
        this.check = check;
        for (int i = 0; i < SIGHTS; i++) {
            sights[i] = new Vec3();
        }
    }

    void onTick(AimTick t) {
        ModernSelf self = t.player.modernSelf();
        double height = self == null || !t.usable || t.gap != 0 || !check.settings().enabled ? Double.NaN
                : self.glidingEye();
        if (height != height) {
            looks = 0;
            sighted = false;
            followed.forget();
            return;
        }
        turn(t);
        eyeBefore.set(eye.x, eye.y, eye.z);
        eye.set(t.x, t.player.self().y() + height, t.z);
        if (followed.ticks >= 2 && looks > LOOKS) {
            judge(t);
        } else {
            sighted = false;
        }
        follow(t.player);
    }

    /** The new look, and where the turn before would have taken it. */
    private void turn(AimTick t) {
        goesOn.set(2D * look.x - lookBefore.x, 2D * look.y - lookBefore.y, 2D * look.z - lookBefore.z);
        double length = goesOn.length();
        goesOn.set(goesOn.x / length, goesOn.y / length, goesOn.z / length);
        Vec3 oldest = lookBefore;
        lookBefore = look;
        look = LookVector.variant(Protocols.lookFormula(t.player.protocol()), 0, t.yaw, t.pitch, oldest);
        looks++;
    }

    // ---- who it follows --------------------------------------------------------------------------------------------

    private void follow(PlayerContext player) {
        nearest = null;
        nearestCosine = 0D;
        player.entities().forEach(nearer);
        if (nearest == null) {
            followed.forget();
            sighted = false;
            return;
        }
        sighted &= nearest.entityId() == followed.id;
        followed.at(nearest);
        nearest = null;
    }

    private void nearer(TrackedPlayer p) {
        if (p.branchCount() != 1 || p.degraded() || p.maxRadius() > HIT[0] / 2D) {
            return;
        }
        double x = p.branchX(0) - eye.x;
        double y = p.branchY(0) + p.height() / 2D - eye.y;
        double z = p.branchZ(0) - eye.z;
        double length = Math.sqrt(x * x + y * y + z * z);
        double cosine = (x * look.x + y * look.y + z * look.z) / length;
        if (length <= FARTHEST && cosine > nearestCosine) {
            nearest = p;
            nearestCosine = cosine;
        }
    }

    // ---- judgement -------------------------------------------------------------------------------------------------

    private void judge(AimTick t) {
        boolean counted = false;
        for (int i = 0; i < SIGHTS; i++) {
            Vec3 from = i < LEADS ? eyeBefore : eye;
            double ahead = i % LEADS * AHEAD;
            sight.set(followed.x + followed.moveX * ahead - from.x, followed.y + followed.moveY * ahead - from.y,
                    followed.z + followed.moveZ * ahead - from.z);
            Vec3 old = sights[i];
            double distance = sight.length();
            if (sighted && distance >= NEAREST && distance <= FARTHEST) {
                counted |= judge(i, old);
            }
            old.set(sight.x / distance, sight.y / distance, sight.z / distance);
        }
        sighted = true;
        if (counted) {
            check.judged++;
            most = Math.max(most, evidence.value());
            if (t.clock - reported >= PAUSE) {
                settle(t);
            }
        }
    }

    /** Whether the way to the other player from an eye, {@code old} a tick ago, says something about a hand. */
    private boolean judge(int from, Vec3 old) {
        double half = followed.half;
        double moved = beside(old, 0D) / MOVED;
        if (moved < HIT[0]) {
            return false;
        }
        double news = Math.min(moved, Math.min(beside(lookBefore, half), beside(goesOn, half)) / STILL);
        double off = news < HIT[0] ? 0D : beside(look, half);
        for (int i = 0; i < HIT.length && news >= HIT[i]; i++) {
            add(from + i * SIGHTS, off <= HIT[i]);
        }
        return news >= HIT[0];
    }

    private void add(int kind, boolean on) {
        all[kind]++;
        met[kind] += on ? 1 : 0;
        if (!evidence.add(kind, on ? MET : MISSED)) {
            all[kind] = 0;
            met[kind] = 0;
        }
    }

    /**
     * How far {@link #sight} is beside the line of a look (length 1), when it may be up to {@code half} higher or lower;
     * endless behind it.
     */
    private double beside(Vec3 line, double half) {
        double along = sight.x * line.x + sight.y * line.y + sight.z * line.z;
        double x = sight.x - along * line.x;
        double y = sight.y - along * line.y;
        double z = sight.z - along * line.z;
        // What one block up adds beside the line: (-line.x * line.y, flat, -line.z * line.y), whose square is flat.
        double flat = 1D - line.y * line.y;
        double up = half == 0D || flat < 1.0E-6D ? 0D : Math.max(-half, Math.min(half, -y / flat));
        x -= up * line.x * line.y;
        y += up * flat;
        z -= up * line.z * line.y;
        return along + up * line.y <= 0D ? Double.POSITIVE_INFINITY : Math.sqrt(x * x + y * y + z * z);
    }

    private void settle(AimTick t) {
        int says = evidence.settle();
        if (says < 0) {
            check.pass();
        } else if (says > 0) {
            reported = t.clock;
            int kind = evidence.strongest();
            check.failWeighted(t.player, evidence.value(), 2D, String.format("on the other player again in the next "
                    + "tick %d of %d times in elytra flight, %.1f ticks ahead of it", met[kind], all[kind],
                    kind % LEADS * AHEAD));
        }
    }

    /** The most that ever spoke against the hand, in the units of {@link Evidence} (research). */
    double most() {
        return most;
    }
}
