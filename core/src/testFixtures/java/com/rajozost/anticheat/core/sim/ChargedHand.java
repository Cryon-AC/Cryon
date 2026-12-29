package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.Random;

/**
 * When a hand clicks in a fight with weapons that charge ({@link ChargedFightSimulation}). It knows its own look at once
 * and everything else {@link Skill#seesAfterMs} late, and for each hit it does one of three things:
 * <ul>
 *   <li>It foresees when the other player is in reach and under the crosshair, by how both moved last, and presses for
 *       that moment. It misjudges the distance and its own finger by a little each time.</li>
 *   <li>It waits until it sees that it can hit, then presses.</li>
 *   <li>It hits to the rhythm of the charge when the other player is about near enough.</li>
 * </ul>
 */
public final class ChargedHand {

    public static final class Skill {
        /** What it sees is so old, ms; what it foresees reaches from there to the click. */
        public double seesAfterMs = 110D;
        /** Off by, one standard deviation: its finger, ms; the distance, blocks; the end of the charge, ms. */
        public double fingerMs = 18D;
        public double distance = 0.15D;
        public double chargeMs = 30D;
        /** Presses for so many blocks inside the reach, to be sure. */
        public double margin = 0.1D;
        /** Waits after the charge has ended, ms, to be sure. */
        public double chargeMargin = 20D;
        /** Reaction to seeing the crosshair on the other player, ms, and its spread. */
        public double reactionMs = 210D;
        public double reactionSpread = 35D;
        /** Shares of hits it reacts to or takes by the rhythm; it foresees the rest. */
        public double reacts = 0.2D;
        public double rhythm = 0.15D;

        /** Any player, from slow to better than anyone. */
        public static Skill random(Random r) {
            Skill s = new Skill();
            s.seesAfterMs = 80D + 100D * r.nextDouble();
            s.fingerMs = 10D + 25D * r.nextDouble();
            s.distance = 0.03D + 0.35D * r.nextDouble();
            s.chargeMs = 10D + 60D * r.nextDouble();
            s.margin = 0.4D * r.nextDouble();
            s.chargeMargin = 60D * r.nextDouble();
            s.reactionMs = 170D + 100D * r.nextDouble();
            s.reactionSpread = 20D + 40D * r.nextDouble();
            double foresees = r.nextDouble();
            s.reacts = (1D - foresees) * r.nextDouble();
            s.rhythm = (1D - foresees) - s.reacts;
            return s;
        }
    }

    private static final int FRAMES = 512;
    private static final int SEEN = 6;

    private final Skill s;
    private final Random r;
    private final double[] times = new double[FRAMES];
    private final double[][] seen = new double[FRAMES][SEEN];
    private int frames;
    private double pressAt = Double.NaN;

    // The hit it is waiting for: what it does, and by how much it is off.
    private static final int FORESEES = 0;
    private static final int REACTS = 1;
    private static final int RHYTHM = 2;
    private int does = FORESEES;
    private double off;
    private double chargeOff;
    private double late;

    private final double[] a = new double[SEEN];
    private final double[] b = new double[SEEN];
    private final Aabb box = new Aabb();
    private final Vec3 look = new Vec3();

    ChargedHand(Skill skill, Random r) {
        this.s = skill;
        this.r = r;
        next();
    }

    private void next() {
        double p = r.nextDouble();
        does = p < s.reacts ? REACTS : p < s.reacts + s.rhythm ? RHYTHM : FORESEES;
        off = s.distance * r.nextGaussian() - s.margin;
        chargeOff = s.chargeMs * r.nextGaussian() + s.chargeMargin;
        late = does == REACTS ? Math.max(130D, s.reactionMs + s.reactionSpread * r.nextGaussian())
                : s.seesAfterMs + 2D * s.fingerMs;
    }

    /** Clicks since the last tick, as the tick at {@code now} takes them. */
    int pressed(double now) {
        if (!(pressAt <= now)) {
            return 0;
        }
        pressAt = Double.NaN;
        next();
        return 1;
    }

    void frame(double now, double ex, double ey, double ez, double tx, double ty, double tz, float yaw, float pitch,
               double sinceClick, double charge, boolean ground, double vy, boolean dives) {
        int i = frames++ % FRAMES;
        times[i] = now;
        double[] f = seen[i];
        f[0] = ex;
        f[1] = ey;
        f[2] = ez;
        f[3] = tx;
        f[4] = ty;
        f[5] = tz;
        if (pressAt == pressAt || frames < 60) {
            return;
        }
        double finger = 2D * s.fingerMs;
        double from = does == REACTS ? late : late - finger;
        boolean diving = dives && vy < -0.5D && sinceClick > 500D;
        if (!diving && sinceClick + finger < charge + chargeOff || dives && !diving) {
            return;
        }
        LookVector.variant(LookVector.FORMULA_MODERN, 0, yaw, pitch, look);
        at(now - from, a);
        if (does != REACTS) {
            at(now - from - 50D, b);
            for (int k = 0; k < SEEN; k++) {
                a[k] += (a[k] - b[k]) * late / 50D;
            }
        }
        double reach = ChargedFightSimulation.REACH + (does == FORESEES ? off : does == RHYTHM ? 0.8D : 0D);
        double wide = does == RHYTHM ? 0.8D : 0.3D;
        box.set(a[3] - wide, a[4], a[5] - wide, a[3] + wide, a[4] + 1.8D, a[5] + wide);
        if (Intersections.rayEntryDistance(a[0], a[1], a[2], look.x, look.y, look.z, box) <= reach) {
            pressAt = now + (does == REACTS ? 0D : Math.max(0D, finger + s.fingerMs * r.nextGaussian()));
        }
    }

    /** What the frames showed at {@code time}. */
    private void at(double time, double[] to) {
        int newest = frames - 1;
        int oldest = Math.max(0, frames - FRAMES);
        int i = newest;
        while (i > oldest && times[i % FRAMES] > time) {
            i--;
        }
        double[] f = seen[i % FRAMES];
        double[] g = seen[Math.min(newest, i + 1) % FRAMES];
        double span = times[Math.min(newest, i + 1) % FRAMES] - times[i % FRAMES];
        double part = span > 0D ? Math.max(0D, Math.min(1D, (time - times[i % FRAMES]) / span)) : 0D;
        for (int k = 0; k < SEEN; k++) {
            to[k] = f[k] + (g[k] - f[k]) * part;
        }
    }
}
