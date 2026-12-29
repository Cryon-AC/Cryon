package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.movement.InputRule;
import com.rajozost.anticheat.core.movement.MovementPredictor;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * A tick that landed by an input the client's own code does not allow ({@link InputRule}): which rule, and its failure.
 */
final class RuleJudge {

    private final PredictionState state;
    private final SubCheck predictionA;
    private final SetbackTarget setback;

    /** Per {@link InputRule}: ticks held to it by where they ended, and breaks of it (main thread). */
    final long[] judged = new long[InputRule.values().length];
    final long[] broken = new long[InputRule.values().length];
    final JumpRun jumps = new JumpRun();

    /** The rules judged by where a tick ends ({@link InputRule#byPlace}). */
    private static final InputRule[] PLACE_RULES = {InputRule.ITEM, InputRule.WINDOW, InputRule.SNEAK,
            InputRule.FORWARD, InputRule.HIT, InputRule.STOP, InputRule.KEYS};

    boolean hungry;
    /** The sneak and sprint the client sent with the last drained tick ({@link #sneakStops}). */
    private boolean lastTickSneaking;
    private boolean lastTickSprinting;
    boolean blindStart;
    boolean keylessStart;
    /**
     * Ticks since the pose may have slowed the keys, under a low ceiling as well, which no packet tells ({@link
     * SprintKeys#tick}: up to 1.21.4 the forward key counts as let go then).
     */
    private int sinceSlow;

    RuleJudge(PredictionState state, SubCheck predictionA, SetbackTarget setback) {
        this.state = state;
        this.predictionA = predictionA;
        this.setback = setback;
    }

    /**
     * 1.8.9 to 1.13.2: a sneaking tick's input is scaled by 0.3, so it does not sprint. 1.14+: the slowdown and the
     * sprint rules follow the crouching pose, which is the shift key the client sent with the tick before (it reads the
     * key before this tick's input, {@code LocalPlayer.aiStep}). So only a tick right after one that sent the sneak (no
     * idle tick between) is crouched for certain. 1.21.4 stops the sprint then ({@code shouldStopSprinting}); the other
     * releases keep a running sprint and only never start one crouched ({@code canStartSprinting}, {@code
     * forwardImpulse >= 0.8} after the 0.3).
     */
    boolean sneakStops() {
        ClientTick t = state.tick;
        boolean sneakBefore = lastTickSneaking;
        boolean sprintBefore = lastTickSprinting;
        lastTickSneaking = !t.unknown && t.sneaking;
        lastTickSprinting = !t.unknown && t.sprinting;
        return !Protocols.sneakSlowsByPose(t.protocol)
                || t.ghosts == 0 && sneakBefore && (Protocols.sneakStopsSprint(t.protocol) || !sprintBefore);
    }

    /**
     * The rule of the client's own input ({@link InputRule}) the drained tick broke, null if none: by where it ended
     * ({@link MovementPredictor#broken}), by a jump run no hand makes, or by the packets. {@code
     * EntityPlayerSP.onLivingUpdate} stops the sprint before the move (and never starts it) at 6 food or less, and
     * sends the stop before the tick's flying packet; it never starts one while the player has Blindness. Hungry: the
     * client answered a transaction written after an S06 with 6 or less, and no S06 with more is in flight.
     */
    InputRule brokenRule() {
        ClientTick t = state.tick;
        boolean jump = jumps.tick(t, state.predictor);
        sinceSlow = t.unknown || state.predictor.maybeSlowed() ? 0 : sinceSlow + 1;
        if (t.unknown) {
            return null;
        }
        for (InputRule rule : PLACE_RULES) {
            if (state.predictor.heldTo(rule)) {
                judged[rule.ordinal()]++;
            }
        }
        if (hungry && t.sprinting && !t.pending) {
            return InputRule.HUNGER;
        }
        if (blindStart) {
            return InputRule.BLIND;
        }
        if (keylessStart && (t.protocol >= Protocols.V1_21_5 || sinceSlow > SprintKeys.WINDOW + 1)) {
            return InputRule.START;
        }
        return state.predictor.broken() != null ? state.predictor.broken() : jump ? InputRule.JUMP : null;
    }

    /**
     * PredictionA for a tick some input explains, but none the client allows in it: as a miss by how far the closest
     * allowed input ends from it. The rules the packets decide add 1.
     */
    void fail(CheckSettings s, InputRule rule) {
        ClientTick t = state.tick;
        double by = rule == state.predictor.broken() ? state.predictor.brokenBy() : 1.0D;
        if (rule.byPlace() && by - state.predictor.tolerance() <= s.margin) {
            return;
        }
        broken[rule.ordinal()]++;
        boolean back = rule.setsBack;
        if (back) {
            setback.hold(true);
        }
        String detail;
        switch (rule) {
            case WALL:
                detail = String.format("still sprinting at %.4f %.4f %.4f after a wall took %.4f of the last move (any "
                        + "wall hit stops the sprint)", t.x, t.y, t.z, by);
                break;
            case HUNGER:
                detail = String.format("sprinting with food %d or less", GivenState.SPRINT_FOOD);
                break;
            case BLIND:
                detail = "started sprinting with Blindness";
                break;
            case START:
                detail = "started sprinting without the sprint key or a double tap of the forward key";
                break;
            case JUMP:
                detail = jumps.detail();
                break;
            default:
                detail = (rule == InputRule.KEYS ? "reported keys " + ClientTick.forward(t.keys) + "/"
                        + ClientTick.strafe(t.keys) + ", moved by " : "") + String.format("keys %d/%d%s at %.4f %.4f %.4f; the closest move %s ends %.5f away (tolerance "
                                + "%.5f)", state.predictor.forward(), state.predictor.strafe(),
                        state.predictor.jumped() ? " and a jump" : "", t.x, t.y, t.z, rule.allowed, by,
                        state.predictor.tolerance());
                break;
        }
        predictionA.failWeighted(state.uuid, state.name, state.pingNanos, s, state.sink,
                rule.byPlace() ? 1.0D + Math.min(1.0D, by / PredictionJudge.FULL_WEIGHT_AT) : 1.0D, by, rule.cheat
                        + ": " + detail,
                back);
    }
}
