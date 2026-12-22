package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.Arrays;
import java.util.Locale;

/** AimN: repeated low-entropy acceleration across combat turns, compared with the same player's calm turns.
 * Two-dimensional whole-count changes avoid depending on sensitivity or frozen pitch as a verdict. Each observation
 * is a pair of consecutive eligible moving ticks; the bounded histograms are evaluated only at window boundaries.
 */
final class AimStatisticsCheck {
    static final int FIGHT_SAMPLES = 256;
    static final int CALM_SAMPLES = 128;
    static final int MIN_CALM = 64;
    private static final int FIGHT_TICKS = 15;
    private static final int CALM_TICKS = 40;
    private static final double MAX_ENTROPY = 1.90D;
    private static final double MIN_CORRELATION = 0.30D;

    private final SubCheck check = new SubCheck(CheckType.AIM_N);
    private Window calm = new Window();
    private Window baseline = new Window();
    private final Window fight = new Window();
    private long tick, packets;
    private long lastAttack = Long.MIN_VALUE / 2, lastAttackPacket = Long.MIN_VALUE / 2;
    private long judged;
    private boolean previous, previousPair, previousFight;
    private double yaw, pitch, step, dy, dp;

    /**
     * {@code gap}: the most ticks beyond one since the last call ({@link PlayerContext#tickGap}). The fight window counts
     * the most ticks and the calm window the fewest (one per call); a pair needs two calls one tick apart.
     */
    void onTick(PlayerContext player, CheckSettings settings, boolean attacked, boolean unknown,
                boolean forced, int gap, double mouseStep, ViolationSink sink) {
        tick += 1L + gap;
        packets++;
        if (attacked) {
            lastAttack = tick;
            lastAttackPacket = packets;
        }
        double y = player.self().yaw(), p = player.self().pitch();
        boolean usable = settings.enabled && mouseStep > 0 && player.self().hasLook() && !unknown && !forced
                && !player.selfPossiblyRiding() && Math.abs(p) < 89.5D && Double.isFinite(y);
        if (step > 0 && Math.abs(mouseStep - step) > MouseStep.PITCH_TOLERANCE) {
            calm.clear(); baseline.clear(); fight.clear(); previousPair = false; previous = false;
        }
        boolean inFight = tick - lastAttack < FIGHT_TICKS;
        boolean inCalm = packets - lastAttackPacket > CALM_TICKS;
        boolean pair = false;
        double ny = 0, np = 0;
        if (usable && previous && (inFight || inCalm) && Math.abs(pitch) < 89.5D) {
            double rawY = Math.IEEEremainder(y - yaw, 360.0D), rawP = p - pitch;
            ny = Math.rint(rawY / mouseStep); np = Math.rint(rawP / mouseStep);
            // Do not turn fractional mouse counts (camera smoothing, zoom or a different step) into evidence.
            double yawTolerance = Math.max(MouseStep.PITCH_TOLERANCE, 64.0D * Math.ulp((float) y));
            pair = Math.abs(ny) < 10_000 && Math.abs(np) < 10_000
                    && Math.abs(rawY - ny * mouseStep) <= Math.min(mouseStep * .15D, yawTolerance + Math.abs(rawY) * .001D)
                    && Math.abs(rawP - np * mouseStep) <= Math.min(mouseStep * .15D, MouseStep.PITCH_TOLERANCE + Math.abs(rawP) * .001D);
            if (pair && previousPair && gap == 0 && inFight == previousFight) {
                Window w = inFight ? fight : calm;
                w.add(ny, np, dy, dp);
                if (calm.count == CALM_SAMPLES) {
                    Window swap = baseline; baseline = calm; calm = swap; calm.clear();
                }
                if (fight.count == FIGHT_SAMPLES) {
                    Window reference = calm.count >= MIN_CALM ? calm : baseline;
                    if (reference.count >= MIN_CALM) judge(player, settings, reference, sink);
                    fight.clear();
                }
            }
        }
        previous = usable; previousPair = pair; previousFight = inFight;
        yaw = y; pitch = p; step = mouseStep; dy = ny; dp = np;
    }

    private void judge(PlayerContext player, CheckSettings s, Window reference, ViolationSink sink) {
        // Both axes must actually move in the sample. Lack of pitch variation is not AimN evidence.
        if (!fight.bothAxes() || !reference.bothAxes()) return;
        judged++;
        double entropy = fight.entropy(), calmEntropy = reference.entropy();
        double excess = calmEntropy - entropy - s.margin;
        double correlation = fight.correlation();
        if (entropy < MAX_ENTROPY && excess > 0 && correlation > MIN_CORRELATION) {
            check.failWeighted(player, s, sink, 2.0D, excess, String.format(Locale.ROOT,
                    "combat acceleration entropy %.2f (calm %.2f), count entropy %.2f (calm %.2f), speed autocorrelation %.2f",
                    entropy, calmEntropy, fight.countEntropy(), reference.countEntropy(), correlation));
        } else check.pass(s);
    }

    SubCheck check() { return check; }
    long judged() { return judged; }

    static final class Window {
        final int[] histogram = new int[16];
        // Largest absolute whole step on either axis: 1..31, then an overflow bin.
        final int[] counts = new int[32];
        int count, yawMoves, pitchMoves;
        double sx, sy, xx, yy, xy;

        void add(double y, double p, double py, double pp) {
            double speed = Math.sqrt(y * y + p * p), old = Math.sqrt(py * py + pp * pp);
            if (speed < 1 || old < 1) return;
            double deltaY = y - py, deltaP = p - pp;
            double a = Math.sqrt(deltaY * deltaY + deltaP * deltaP) / (speed + old);
            histogram[Math.min(histogram.length - 1, (int) (a * histogram.length))]++;
            counts[Math.min(counts.length - 1, (int) Math.max(Math.abs(y), Math.abs(p)) - 1)]++;
            count++;
            if (y != 0) yawMoves++;
            if (p != 0) pitchMoves++;
            sx += speed; sy += old; xx += speed * speed; yy += old * old; xy += speed * old;
        }

        boolean bothAxes() { return yawMoves >= count / 20 && pitchMoves >= count / 20; }

        double entropy() { return entropy(histogram); }
        double countEntropy() { return entropy(counts); }

        private double entropy(int[] bins) {
            double e = 0;
            for (int c : bins) if (c > 0) { double p = c / (double) count; e -= p * Math.log(p); }
            return e;
        }

        double correlation() {
            double vx = xx - sx * sx / count, vy = yy - sy * sy / count;
            // Avoid a spurious correlation from cancellation in a constant-speed window.
            return vx > xx * 1e-12D && vy > yy * 1e-12D
                    ? (xy - sx * sy / count) / Math.sqrt(vx * vy) : 0;
        }

        void clear() {
            Arrays.fill(histogram, 0);
            Arrays.fill(counts, 0);
            count = yawMoves = pitchMoves = 0;
            sx = sy = xx = yy = xy = 0;
        }
    }
}
