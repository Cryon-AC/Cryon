package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.vehicle.VehicleChecks;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModernGatesTest {

    private static final int SERVER = Protocols.V1_21_11;

    @Test
    void clientsFrom114AreFollowed() {
        for (int client : new int[] {Protocols.V1_14, Protocols.V1_15, Protocols.V1_16_4, Protocols.V1_17, SERVER}) {
            moves(true, new ModernGates(client, SERVER, true, true, false));
        }
        moves(false, new ModernGates(Protocols.V1_14 - 1, SERVER, true, true, false));
    }

    /** ViaBackwards on a proxy answers the transactions of a client before 1.17 itself. */
    @Test
    void nobodyKnowsWhatAClientHasThatAProxyAnswersFor() {
        ModernGates old = new ModernGates(Protocols.V1_16_4, SERVER, true, true, true);
        assertFalse(old.answers());
        moves(false, old);
        ModernGates newer = new ModernGates(Protocols.V1_17, SERVER, true, true, true);
        assertTrue(newer.answers());
        moves(true, newer);
    }

    private static void moves(boolean judged, ModernGates gates) {
        assertEquals(judged, gates.judges(PredictionChecks.class));
        assertEquals(judged, gates.judges(VehicleChecks.class));
        assertEquals(judged, gates.judges(CombatChecks.class));
        assertTrue(gates.judges(PhaseChecks.class));
    }
}
