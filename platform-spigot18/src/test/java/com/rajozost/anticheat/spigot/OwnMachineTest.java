package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.util.Stamps;
import org.junit.jupiter.api.Test;

class OwnMachineTest {

    private static final long MS = 1_000_000L;
    private static final long SECOND = 1_000L * MS;

    /** A minute of samples, two a second. {@code kernelMs}: the kernel's bound; {@code gameMs}: the game's fastest answer. */
    private static OwnMachine after(int kernelMs, long gameMs) {
        OwnMachine machine = new OwnMachine();
        for (long t = 0; t <= 60 * SECOND; t += SECOND / 2) {
            machine.onSample(t, Stamps.NEVER, kernelMs * 1_000, gameMs * MS);
        }
        return machine;
    }

    @Test
    void aGameThatAnswersAsSoonAsTheKernelIsOnTheMachineThatAcknowledges() {
        assertTrue(after(40, 35).shown());
        assertTrue(after(40, 40).shown());
    }

    @Test
    void aGameBehindAProxyIsFurtherAway() {
        assertFalse(after(40, 41).shown());
        assertFalse(after(20, 60).shown());
    }

    @Test
    void aMachineNextDoorMayBeAProxyWithThePlayerCloseBehindIt() {
        assertFalse(after(10, 9).shown());
        assertFalse(after(14, 12).shown());
    }

    @Test
    void theFirstSamplesShowNothing() {
        OwnMachine machine = new OwnMachine();
        machine.onSample(0L, Stamps.NEVER, 200_000, 60 * MS);
        machine.onSample(5 * SECOND, Stamps.NEVER, 200_000, 60 * MS);
        assertFalse(machine.shown());
        // The bound of a new connection is too long; the later one shows the proxy.
        machine.onSample(11 * SECOND, Stamps.NEVER, 20_000, 60 * MS);
        assertFalse(machine.shown());
    }

    @Test
    void anAcknowledgementSeenEarlyShowsAProxyAsWell() {
        OwnMachine machine = new OwnMachine();
        for (long t = SECOND; t <= 60 * SECOND; t += SECOND) {
            machine.onSample(t, t - 20 * MS, 70_000, 60 * MS);
        }
        assertFalse(machine.shown());
    }

    @Test
    void nothingIsShownWithoutTheKernelOrTheGame() {
        assertFalse(after(-1, 35).shown());
        OwnMachine machine = new OwnMachine();
        machine.onSample(0L, Stamps.NEVER, 40_000, Long.MAX_VALUE);
        machine.onSample(20 * SECOND, Stamps.NEVER, 40_000, Long.MAX_VALUE);
        assertFalse(machine.shown());
    }
}
