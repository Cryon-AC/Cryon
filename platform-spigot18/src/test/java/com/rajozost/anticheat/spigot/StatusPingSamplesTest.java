package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;

import org.junit.jupiter.api.Test;

class StatusPingSamplesTest {
    private static final long SECOND = 1_000_000_000L;
    private static final long MS = 1_000_000L;
    private final InetAddress address = InetAddress.getLoopbackAddress();
    private final StatusPingSamples samples = new StatusPingSamples();

    /** A launcher that writes its request and its ping together: a reference of 0.1 ms would call every ping held. */
    @Test
    void aPingThatDidNotWaitForTheResponseIsNoRoundTrip() {
        assertFalse(StatusPingProbe.roundTrip(MS / 10, false));
        assertTrue(StatusPingProbe.roundTrip(MS / 10, true), "a test server's own network");
        assertTrue(StatusPingProbe.roundTrip(3 * MS, false));
    }

    @Test
    void slowerPingDoesNotRefreshTheMinimum() {
        samples.record(address, 20 * MS, 0);
        samples.record(address, 100 * MS, 90 * SECOND);
        assertSample(120 * SECOND, 20 * MS, 0);
    }

    @Test
    void nextBestWinsAsSoonAsMinimumExpires() {
        samples.record(address, 20 * MS, 0);
        samples.record(address, 100 * MS, 90 * SECOND);
        samples.record(address, 110 * MS, 100 * SECOND);
        samples.expire(150 * SECOND);
        assertSample(150 * SECOND, 100 * MS, 90 * SECOND);
    }

    @Test
    void fasterPingUsesItsOwnTimestamp() {
        samples.record(address, 100 * MS, 0);
        samples.record(address, 20 * MS, 90 * SECOND);
        assertSample(150 * SECOND, 20 * MS, 90 * SECOND);
    }

    @Test
    void equalPingIsANewMeasurementEvenWhenConnectionsFinishOutOfOrder() {
        samples.record(address, 20 * MS, 90 * SECOND);
        samples.record(address, 20 * MS, 0);
        assertSample(150 * SECOND, 20 * MS, 90 * SECOND);
    }

    @Test
    void joinChecksExpiryWithoutWaitingForCleanup() {
        samples.record(address, 20 * MS, 0);
        assertNull(samples.take(address, 120 * SECOND + 1));
    }

    @Test
    void reconnectNeedsANewMeasurement() {
        samples.record(address, 20 * MS, 0);
        samples.record(address, 40 * MS, SECOND);
        assertSample(2 * SECOND, 20 * MS, 0);
        assertNull(samples.take(address, 3 * SECOND));
        samples.record(address, 80 * MS, 4 * SECOND);
        assertSample(5 * SECOND, 80 * MS, 4 * SECOND);
    }

    @Test
    void increasingBurstPreservesMinimumUntilItsRealExpiry() {
        for (int i = 0; i < StatusPingSamples.MAX_CANDIDATES * 2; i++) {
            samples.record(address, (i + 1) * MS, i * MS);
        }
        assertSample(SECOND, MS, 0);
    }

    private void assertSample(long now, long rtt, long measured) {
        StatusPingSamples.Sample sample = samples.take(address, now);
        assertEquals(rtt, sample.rtt);
        assertEquals(measured, sample.measured);
    }
}
