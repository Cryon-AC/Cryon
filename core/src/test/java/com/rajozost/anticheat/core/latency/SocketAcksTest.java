package com.rajozost.anticheat.core.latency;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.util.Stamps;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SocketAcksTest {

    private static final long MS = 1_000_000L;

    private final LatencyTracker latency = new LatencyTracker();
    private final SocketAcks acks = new SocketAcks();

    private void sent(int count) {
        for (int i = 1; i <= count; i++) {
            latency.onTransactionSent((short) -i, i * 50 * MS);
        }
    }

    private void sample(long readMs, long writtenMs) {
        acks.onSample(latency, readMs * MS, ConnectionEvents.PEER_PLAYER, writtenMs * MS, 0L, -1, -1);
    }

    @Test
    void theEarliestSampleThatCoversATransactionCounts() {
        sent(6); // written at 50, 100, ... 300
        sample(310, 100); // 1 and 2
        sample(330, 149); // nothing new
        sample(350, 200); // 3 and 4
        assertEquals(310 * MS, acks.receivedNanos(1));
        assertEquals(310 * MS, acks.receivedNanos(2));
        assertEquals(350 * MS, acks.receivedNanos(3));
        assertEquals(350 * MS, acks.receivedNanos(4));
        assertEquals(Stamps.NEVER, acks.receivedNanos(5));
    }

    /** What had not come when a sample was read did not come before it, whenever a later sample saw it. */
    @Test
    void acknowledgedByIsTheNewestThatMayHaveCome() {
        assertEquals(Long.MAX_VALUE, acks.acknowledgedBy(0L), "no sample");
        sent(6); // written at 50, 100, ... 300
        sample(310, 100); // 1 and 2
        sample(330, 149); // nothing new
        sample(350, 200); // 3 and 4
        assertEquals(2, acks.acknowledgedBy(300 * MS));
        assertEquals(2, acks.acknowledgedBy(320 * MS));
        assertEquals(4, acks.acknowledgedBy(340 * MS), "may have come between the last two samples");
        assertEquals(4, acks.acknowledgedBy(350 * MS));
        assertEquals(4, acks.acknowledgedBy(400 * MS), "samples may come 50 ms apart");
        assertEquals(Long.MAX_VALUE, acks.acknowledgedBy(401 * MS), "no sample since");
        // A sample that only tells of lost packets says nothing of acknowledgements.
        acks.onSample(latency, 400 * MS, ConnectionEvents.PEER_PLAYER, Stamps.NEVER, 0L, -1, -1);
        assertEquals(Long.MAX_VALUE, acks.acknowledgedBy(401 * MS));
        acks.onSample(latency, 420 * MS, ConnectionEvents.PEER_PROXY, 300 * MS, 0L, -1, -1);
        assertEquals(Long.MAX_VALUE, acks.acknowledgedBy(300 * MS), "a proxy's acknowledgements are not the player's");
    }

    /** A dead line acknowledges nothing. A client that is silent acknowledges what it gets, and an idle server proves nothing. */
    @Test
    void aDeadLineAcknowledgesNothing() {
        assertFalse(acks.silent(100 * MS, 400 * MS), "no sample");
        sent(16); // written at 50, 100, ... 800
        queued(110, 50);
        queued(300, 90);
        assertFalse(acks.silent(100 * MS, 400 * MS), "not known until then yet");
        queued(410, 90);
        assertTrue(acks.silent(100 * MS, 400 * MS), "only what was written before");
        queued(600, 550);
        assertTrue(acks.silent(100 * MS, 400 * MS), "the line came back after it");
        assertFalse(acks.silent(100 * MS, 450 * MS), "it may have come right after the sample at 410");
        queued(650, 640);
        queued(780, 740);
        assertFalse(acks.silent(600 * MS, 770 * MS), "acknowledged as it came");
        sample(790, 740);
        assertFalse(acks.silent(100 * MS, 400 * MS), "nothing was on its way at some time since");
    }

    private void queued(long readMs, long writtenMs) {
        acks.onSample(latency, readMs * MS, ConnectionEvents.PEER_PLAYER, writtenMs * MS, 0L, -1, 100);
    }

    /** A 1.7 client's socket gathers small packets for a round trip: that much later its ticks may come. */
    @Test
    void aLegacyClientsMarginHoldsItsRoundTrip() {
        for (int i = 1; i <= 60; i++) {
            long at = i * 50 * MS;
            acks.onAnswer(at - MS, 40 * MS);
            acks.onTick(at, true, true);
        }
        assertFalse(acks.seesHolds(), "no sample");
        sent(3);
        sample(200, 50);
        assertFalse(acks.seesHolds(), "round trip not known");
        acks.onSample(latency, 220 * MS, ConnectionEvents.PEER_PLAYER, 100 * MS, 0L, 30_000, -1);
        assertTrue(acks.seesHolds());
        long legacy = acks.marginNanos();
        acks.onTick(61 * 50 * MS, true, false);
        assertEquals(legacy - 70 * MS, acks.marginNanos());
    }

    /** The kernel's bound against the game's fastest answer: of 60 ms, or 45 to a keep-alive, which waits for no frame. */
    @Test
    void anotherMachineAnswersSoonerThanTheGame() {
        assertFalse(acks.relayed());
        assertFalse(acks.direct(), "no sample");
        for (int i = 1; i <= 3; i++) {
            latency.onTransactionSent((short) -i, i * 50 * MS);
            latency.onTransactionAck((short) -i, (i * 50 + 60) * MS);
        }
        bound(300, 60);
        assertFalse(acks.direct(), "not known so soon");
        bound(5_300, 60);
        assertTrue(acks.direct());
        bound(6_300, 50);
        assertEquals(10 * MS, acks.behindNanos());
        assertFalse(acks.direct());
        acks.onNetworkAnswer(45 * MS);
        bound(7_300, 70);
        assertTrue(acks.direct(), "the lowest bound and the fastest answer count");
        bound(8_300, 40);
        assertTrue(acks.relayed());
    }

    /**
     * The other end never becomes another machine: a client that answers later from now on holds the answers back, whether
     * from later on or from its first tick in the world on. It held none at login, before it had one.
     */
    @Test
    void aLineThatWasThePlayersStaysThePlayers() {
        acks.onNetworkAnswer(45 * MS);
        for (int second = 0; second <= 120; second++) {
            acks.onNetworkAnswer(145 * MS);
            bound(second * 1_000 + 300, 50);
            assertEquals(second >= 5, acks.direct(), second + " s");
            assertFalse(acks.relayed(), second + " s");
        }
    }

    /** The kernel's bound is up to 10 ms too high; a transaction seen acknowledged 41 ms after it was written says more. */
    @Test
    void aMachineCloseByIsFoundByHowSoonItAcknowledges() {
        sent(2);
        acks.onNetworkAnswer(48 * MS);
        bound(90, 50);
        assertFalse(acks.relayed());
        sample(91, 50);
        assertEquals(5 * MS, acks.behindNanos());
        acks.onTick(100 * MS, true, true);
        assertFalse(acks.relayed(), "a 1.7 client's answers wait in its own socket");
        acks.onTick(150 * MS, true, false);
        acks.onNetworkAnswer(43 * MS);
        assertFalse(acks.relayed(), "answered as soon as the machine acknowledges");
    }

    private void bound(long readMs, int boundMs) {
        acks.onSample(latency, readMs * MS, ConnectionEvents.PEER_PLAYER, Stamps.NEVER, 0L, boundMs * 1_000, -1);
    }

    @Test
    void samplesOfTheKindThatProveNothing() {
        sent(3);
        assertEquals(Stamps.NEVER, acks.receivedNanos(1), "no sample");
        acks.onSample(latency, 200 * MS, ConnectionEvents.PEER_PROXY, 150 * MS, 0L, 9_000, -1);
        acks.onSample(latency, 210 * MS, ConnectionEvents.PEER_UNKNOWN, 150 * MS, 0L, 9_000, -1);
        acks.onSample(latency, 220 * MS, ConnectionEvents.PEER_PLAYER, Stamps.NEVER, 0L, 9_000, -1);
        assertEquals(Stamps.NEVER, acks.receivedNanos(1));
        assertEquals(9_000_000L, acks.rttNanos());
        latency.onTransactionAck((short) -1, 230 * MS);
        sample(240, 50);
        assertEquals(Stamps.NEVER, acks.receivedNanos(1), "answered before it was read");
    }

    @Test
    void oldSamplesAreForgottenAndNeverMadeEarlier() {
        sent(100);
        for (int i = 1; i <= 100; i++) {
            sample(10_000 + i, i * 50);
        }
        assertEquals(10_100 * MS, acks.receivedNanos(100));
        assertEquals(10_069 * MS, acks.receivedNanos(69));
        assertEquals(10_069 * MS, acks.receivedNanos(3), "later than it was, never earlier");
    }

    @Test
    void orderIsKnownOnlyFromTheLastLossToTheLastSample() {
        assertFalse(acks.inOrder(0L, 0L));
        acks.onSample(latency, 500 * MS, ConnectionEvents.PEER_PLAYER, Stamps.NEVER, 200 * MS, -1, -1);
        assertTrue(acks.inOrder(200 * MS, 500 * MS));
        assertFalse(acks.inOrder(199 * MS, 400 * MS), "a segment waited meanwhile");
        assertFalse(acks.inOrder(300 * MS, 501 * MS), "not read since");
        acks.onSample(latency, 600 * MS, ConnectionEvents.PEER_PLAYER, Stamps.NEVER, Long.MAX_VALUE, -1, -1);
        assertFalse(acks.inOrder(-5L, 500 * MS), "the kernel does not count them");
    }

    @Test
    void theNextAnswerIsDueAfterTheFloor() {
        assertEquals(Stamps.NEVER, latency.answerDueNanos());
        latency.onTransactionSent((short) -1, 0L);
        latency.onTransactionSent((short) -2, 50 * MS);
        assertEquals(0L, latency.answerDueNanos(), "no answer yet, no floor");
        latency.onTransactionAck((short) -1, 30 * MS);
        assertEquals(80 * MS, latency.answerDueNanos());
        latency.onTransactionAck((short) -2, 95 * MS);
        assertEquals(Stamps.NEVER, latency.answerDueNanos());
        latency.onTransactionSent((short) -3, 100 * MS);
        assertEquals(130 * MS, latency.answerDueNanos());
    }
}
