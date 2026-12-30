package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.version.Protocols;

/** GroundSpoofA/B and the fall damage a tick owes, from the predicted on-ground. */
final class GroundTicks {

    private final PredictionState state;

    /** Buffer added per GroundSpoofB failure: the second one within the decay confirms. */
    static final double GROUND_WEIGHT = 2.0D;
    /**
     * Buffer added per GroundSpoofA failure: the threshold, so one confirms. A NoFall that claims the ground once per
     * fall spaces its failures by the falls, and at one fall over 3 blocks in 40 s the decay emptied a weight of 2
     * before the next one; the rule is exact (a 1.8.9 client never differs), so one failure is proof.
     */
    static final double GROUND_WEIGHT_A = 2.5D;
    long judged;
    final SubCheck groundA = new SubCheck(CheckType.GROUNDSPOOF_A);
    final SubCheck groundB = new SubCheck(CheckType.GROUNDSPOOF_B);
    /** Fall distance as the server counts it, from the prediction's on-ground (the truth). */
    private double trueFall;
    /** Fall distance as the server counts it from the client's on-ground. */
    private double serverFall;
    /** Fall damage the server dealt during this fall (at the client's on-ground claims). */
    private int serverDealt;
    /** GroundSpoofA failed during this fall: the landing owes the damage the claims hid. */
    private boolean spoofedFall;
    private double fallY = Double.NaN;
    volatile PredictionChecks.FallDebt fallDebt;

    private static final int SLIME_BLOCK = 165;
    long owedDamage;

    GroundTicks(PredictionState state) {
        this.state = state;
    }

    void tick(PredictionWorld world, CheckSettings a, CheckSettings b) {
        ClientTick t = state.tick;
        fallTick(world, t);
        if (!t.exact && t.onGround && state.predictor.judged()
                && state.predictor.offset() > state.predictor.tolerance()
                && !state.predictor.predictedOnGround()) {
            // On-ground with the position left out, in a fall that moved beyond the 0.03 (PredictionA's miss): the
            // server cleared its fall distance there, so the fall is owed at the landing as after a GroundSpoofA.
            spoofedFall = true;
        }
        if (!state.predictor.judged() || !state.predictor.strict() || !t.exact
                || state.predictor.offset() > state.predictor.tolerance()) {
            return;
        }
        judged++;
        boolean claimed = t.onGround;
        CheckSettings s = claimed ? a : b;
        int verdict = s.enabled ? PredictionChecks.groundSpoof(state.predictor, t, s.margin)
                : PredictionChecks.GROUND_OK;
        if (verdict == PredictionChecks.GROUND_OK) {
            groundA.pass(a);
            groundB.pass(b);
            return;
        }
        double fall = trueFall;
        boolean typeA = verdict == PredictionChecks.GROUND_CLAIMED;
        if (typeA) {
            spoofedFall = true;
        }
        double gap = state.predictor.groundOffset() == Double.MAX_VALUE ? -1.0D : state.predictor.groundOffset();
        String detail = String.format("reported %s at %.4f %.4f %.4f, the 1.8.9 move there ends %s (motionY %.4f, "
                        + "fallen %.2f)%s", claimed ? "on ground" : "in the air", t.x, t.y, t.z,
                claimed ? "in the air" : "on the ground", state.predictor.predictedMotionY(), fall,
                gap < 0.0D ? "; no input ends there with the reported ground"
                        : String.format("; closest input with the reported ground ends %.5f away", gap));
        (typeA ? groundA : groundB).failWeighted(state.uuid, state.name, state.pingNanos, s, state.sink,
                typeA ? GROUND_WEIGHT_A : GROUND_WEIGHT, gap < 0.0D ? 1.0D : gap, detail);
    }

    private void resetFall() {
        trueFall = 0.0D;
        serverFall = 0.0D;
        serverDealt = 0;
        spoofedFall = false;
        fallY = Double.NaN;
    }

    /**
     * Follows the fall twice: as the server counts it (the client's on-ground: a claim deals {@link
     * PredictionChecks#fallDamage} and clears it, a move down adds) and as it really is (the prediction's on-ground).
     * At the predicted landing of a fall with a GroundSpoofA failure, the difference is owed ({@link FallDebt}). Slime
     * without sneaking cancels it as in 1.8.9 {@code BlockSlime.onFallenUpon}; water, lava, cobweb and ladders clear
     * the fall on both sides.
     */
    private void fallTick(PredictionWorld world, ClientTick t) {
        boolean landingCounts = Protocols.landingCounts(state.serverProtocol);
        if (t.unknown || t.pending || t.reset || !state.predictor.followed() || state.mayFly) {
            // Flying: the client is let fly only while the server lets it (EntityPlayer.fall deals nothing while
            // capabilities.allowFlying), so a fall is only counted from where the flight ended.
            resetFall();
            if (landingCounts && t.exact) {
                fallY = t.y; // where a teleport put it: the server counts from there
            }
            return;
        }
        double y = t.exact ? t.y : state.predictor.predictedY();
        double down = Double.isNaN(fallY) ? 0.0D : Math.max(0.0D, fallY - y);
        fallY = y;
        if (landingCounts || !t.onGround) {
            serverFall = fallen(serverFall, down);
        }
        if (t.onGround) {
            serverDealt += fallDamage(serverFall, t.jumpBoost);
            serverFall = 0.0D;
        }
        if (state.predictor.predictedFallReset()) {
            trueFall = 0.0D;
            serverFall = 0.0D;
            serverDealt = 0;
            spoofedFall = false;
            return;
        }
        if (landingCounts || !state.predictor.predictedOnGround()) {
            trueFall = fallen(trueFall, down);
        }
        if (!state.predictor.predictedOnGround()) {
            return;
        }
        if (spoofedFall) {
            int owed = fallDamage(trueFall, t.jumpBoost) - serverDealt;
            double x = t.exact ? t.x : state.predictor.predictedX();
            double z = t.exact ? t.z : state.predictor.predictedZ();
            int under = world.state((int) Math.floor(x), (int) Math.floor(y - 0.2D), (int) Math.floor(z));
            if ((under >>> 4) == SLIME_BLOCK && !t.sneaking) {
                owed = 0;
            }
            PredictionChecks.FallDebt debt = fallDebt;
            if (owed > 0) {
                owedDamage += owed;
                if (debt != null) {
                    debt.owe(owed, (float) trueFall, t.jumpBoost);
                }
            }
        }
        trueFall = 0.0D;
        serverDealt = 0;
        spoofedFall = false;
    }

    /** One tick more of a fall, in the server's own type: a double from 1.21.5 on. */
    private double fallen(double distance, double down) {
        return Protocols.landingCounts(state.serverProtocol) ? distance + down
                : (float) distance + (float) down;
    }

    /**
     * 1.8.9 {@code EntityLivingBase.fall}: {@code ceil(distance - 3 - jump boost level)}; from 1.21.5 on rounded down,
     * but for a millionth ({@code LivingEntity.calculateFallPower}).
     */
    private int fallDamage(double distance, int jumpBoost) {
        double over = Protocols.landingCounts(state.serverProtocol) ? Math.floor(distance + 1.0E-6D - 3.0D - jumpBoost)
                : Math.ceil((float) distance - 3.0F - (float) jumpBoost);
        return Math.max(0, (int) over);
    }
}
