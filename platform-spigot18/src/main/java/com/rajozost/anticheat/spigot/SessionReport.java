package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.latency.LatencyTracker;

/** What a modern server's engine is judged by: did the client answer every ping and teleport, and nothing else? */
final class SessionReport {

    private SessionReport() {
    }

    static String of(Session session) {
        PlayerContext player = session.context();
        LatencyTracker latency = player.latency();
        CombatChecks combat = session.check(CombatChecks.class);
        PredictionChecks prediction = session.check(PredictionChecks.class);
        return "Session of " + player.name() + " closed: client protocol " + player.protocol() + ", "
                + latency.ackedSequence() + " of " + latency.sentSequence() + " pings answered, median "
                + latency.medianRttNanos() / 1000 + " us, " + latency.anomalyCount() + " anomalies, "
                + player.packetAnswers() + " teleports and rotations answered, " + player.unansweredTeleports()
                + " not, " + player.unknownTeleportConfirms() + " unknown, "
                + (combat == null ? 0 : combat.evaluatedAttacks()) + " hits judged, "
                + (prediction == null ? 0 : prediction.judged()) + " of " + player.self().tick() + " moves judged";
    }
}
