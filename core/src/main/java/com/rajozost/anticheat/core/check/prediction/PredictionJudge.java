package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.MoveOwner;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.movement.InputRule;
import com.rajozost.anticheat.core.movement.MovementPredictor;

/** PredictionA's verdict on each tick just played, and what it says of a failure. Main thread. */
final class PredictionJudge {

    /** Buffer added per failure: 1 plus up to 1 more at this many blocks. */
    static final double FULL_WEIGHT_AT = 0.1D;

    private final PredictionState state;
    private final SetbackTarget setback;
    private final RuleJudge rules;
    private final TickQueue ring;
    private final VelocityQueue velocities;
    final SubCheck predictionA;
    final KnockbackMisses knockbacks = new KnockbackMisses();
    /** The check that names a move PredictionA also fails (Phase); null: none. */
    MoveOwner moveOwner;
    long judged;
    double maxOffset;
    double maxPassed;

    PredictionJudge(PredictionState state, SubCheck predictionA, SetbackTarget setback, RuleJudge rules, TickQueue ring,
            VelocityQueue velocities) {
        this.state = state;
        this.predictionA = predictionA;
        this.setback = setback;
        this.rules = rules;
        this.ring = ring;
        this.velocities = velocities;
    }

    /**
     * PredictionA on the tick just played; {@code rule}: the input rule it broke, or null. Flight is predicted
     * ({@code ClientFlight}), so it judges while the player may fly.
     */
    void judge(CheckSettings s, InputRule rule) {
        MovementPredictor predictor = state.predictor;
        double excess = predictor.offset() - predictor.tolerance();
        if (rule != null && !(predictor.judged() && excess > 0.0D)) {
            judged += predictor.judged() ? 1 : 0;
            rules.fail(s, rule);
            return;
        }
        if (!predictor.judged()) {
            return;
        }
        judged++;
        if (excess <= 0.0D) {
            maxPassed = Math.max(maxPassed, predictor.offset());
            predictionA.pass(s);
            if (velocities.takenAt == ring.read - 1) {
                knockbacks.taken(s);
            }
        } else if (excess > s.margin) {
            fail(s, excess);
        }
    }

    /** How a failed tick that a share of the knockback explains took it ({@link MovementPredictor#knockbackFound}). */
    private static String knockbackShare(MovementPredictor p) {
        String what = p.knockbackExplosion() ? "explosion push" : "knockback";
        return p.knockbackIgnored() ? "; ignored the " + what
                : String.format("; took %.0f%% horizontal / %.0f%% vertical %s%s", p.knockbackH() * 100.0D,
                        p.knockbackV() * 100.0D, what,
                        p.knockbackTick() > 0 ? ", cut " + p.knockbackTick() + " ticks after" : "");
    }

    private void fail(CheckSettings s, double excess) {
        MovementPredictor predictor = state.predictor;
        ClientTick t = state.tick;
        setback.hold(false);
        maxOffset = Math.max(maxOffset, predictor.offset());
        double weight = 1.0D + Math.min(1.0D, excess / FULL_WEIGHT_AT);
        if (t.exact && moveOwner != null && moveOwner.owns(t.x, t.y, t.z)) {
            predictionA.failQuietly(s, weight);
            return;
        }
        String detail = String.format("%s, off %.5f (tolerance %.5f): sent %.4f %.4f %.4f, predicted %.4f %.4f %.4f "
                        + "(keys %d/%d%s%s%s)", t.exact ? predictor.missKind(t) : "Movement", predictor.offset(),
                                predictor.tolerance(), t.x, t.y, t.z,
                predictor.predictedX(), predictor.predictedY(), predictor.predictedZ(), predictor.forward(),
                predictor.strafe(), predictor.jumped() ? ", jump" : "", predictor.usedVelocity() ? ", velocity" : "",
                predictor.groundMismatch() ? ", ground differs" : "");
        if (predictor.knockbackFound()) {
            detail += knockbackShare(predictor);
        }
        if (predictor.knockbackFound() || predictor.usedVelocity()) {
            predictionA.atLeast(knockbacks.rule);
            weight = knockbacks.miss(s, weight, excess, predictor.knockbackFound() && !predictor.knockbackIgnored(),
                    velocities.takenAt);
        }
        predictionA.failWeighted(state.uuid, state.name, state.pingNanos, s, state.sink, weight, excess, detail);
    }
}
