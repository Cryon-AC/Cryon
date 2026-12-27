package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.movement.MoveFixTracker;
import com.rajozost.anticheat.core.movement.MovementPredictor;

/** KillAuraH, Movement fix: a walk whose keys turn with rotations the camera does not show. Main thread. */
final class MoveFixCheck {

    private final PredictionState state;
    final MoveFixTracker tracker = new MoveFixTracker();
    final SubCheck rule = new SubCheck(CheckType.KILLAURA_H);

    MoveFixCheck(PredictionState state) {
        this.state = state;
    }

    /** On the tick just played: keys turned against the sent yaw's every turn ({@link MoveFixTracker}). */
    void tick(CheckSettings s) {
        ClientTick t = state.tick;
        MovementPredictor predictor = state.predictor;
        if (t.reset) {
            tracker.reset();
        }
        int keys = t.unknown || t.pending || state.mayFly || !t.exact || !state.fight ? -1 : predictor.certainKeys();
        int r = tracker.tick(t.yaw, keys, predictor.forward(), predictor.strafe());
        if (r == MoveFixTracker.OTHER) {
            rule.pass(s);
            return;
        }
        if (r != MoveFixTracker.FAIL) {
            return;
        }
        rule.failWeighted(state.uuid, state.name, state.pingNanos, s, state.sink, 1.0D, tracker.lastWindow(),
                String.format("%d of the last %d key changes turned the keys back by the sent yaw's turn (Movement fix: "
                        + "the walk follows a camera the rotations do not show)", tracker.lastWindow(),
                        MoveFixTracker.WINDOW));
    }
}
