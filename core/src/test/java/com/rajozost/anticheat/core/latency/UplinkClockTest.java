package com.rajozost.anticheat.core.latency;

import com.rajozost.anticheat.core.ConnectionEvents;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UplinkClockTest {

    private static final long MS = 1_000_000L;
    private static final long FLOOR = 100 * MS;

    /** Ticks every 50 ms from 0 to {@code untilMs}, each with an answer to a transaction written a floor earlier. */
    private static void calm(UplinkClock clock, long untilMs) {
        for (long t = 0; t <= untilMs; t += 50) {
            clock.onAnswer(t * MS, t * MS - FLOOR, FLOOR, FLOOR);
            clock.onTick(t * MS + 2 * MS);
        }
    }

    @Test
    void calmPacketsKeepTheirArrival() {
        UplinkClock clock = new UplinkClock(new LatencyTracker(), new SocketAcks());
        calm(clock, 1000);
        assertEquals(1030 * MS, clock.onPacketInTick(1030 * MS));
    }

    /**
     * An uplink stall: ticks 1-8 after the one at 1002 ms (with an answer each) were sent on schedule and all arrive at
     * 1500 ms. A hit in the 5th tick was sent at about 1250 ms: dated 1252 (the tick clock), not 1500.
     */
    @Test
    void hitInAnUplinkBurstIsDatedByTheTickClock() {
        UplinkClock clock = new UplinkClock(new LatencyTracker(), new SocketAcks());
        calm(clock, 1000);
        long burst = 1500 * MS;
        for (int k = 1; k <= 4; k++) {
            // The answer sent in tick k: a transaction that reached the client by then (written a floor earlier).
            clock.onAnswer(burst, (1000 + 50 * k) * MS - FLOOR, FLOOR, FLOOR);
            clock.onTick(burst);
        }
        assertEquals(1252 * MS, clock.onPacketInTick(burst));
    }

    /**
     * A frame hitch: the client froze for 500 ms, then handled everything that had reached it (its answers come first)
     * and caught its ticks up. Its hit was aimed with that fresh view, sent when it arrived: no credit.
     */
    @Test
    void hitAfterAFrameHitchKeepsItsArrival() {
        UplinkClock clock = new UplinkClock(new LatencyTracker(), new SocketAcks());
        calm(clock, 1000);
        long burst = 1500 * MS;
        for (long w = 1050; w <= 1450; w += 50) {
            clock.onAnswer(burst, w * MS - FLOOR + 50 * MS, FLOOR, FLOOR);
        }
        clock.onTick(burst);
        assertEquals(burst, clock.onPacketInTick(burst));
    }

    /** A 20 ms line whose client falls silent {@code silentMs} after {@code from} ms, then sends its ticks at once. */
    private static long hitAfterSilence(UplinkClock clock, long from, long silentMs) {
        long floor = 20 * MS;
        for (long t = from; t <= from + 1000; t += 50) {
            clock.onAnswer(t * MS, t * MS - floor, floor, floor);
            clock.onTick(t * MS + 2 * MS);
        }
        long burst = (from + 1002 + silentMs) * MS;
        for (long t = 50; t + 100 <= silentMs; t += 50) {
            clock.onAnswer(burst, (from + 1000 + t) * MS - floor, floor, floor);
            clock.onTick(burst);
        }
        return burst - clock.onPacketInTick(burst);
    }

    /**
     * At a 20 ms floor two retransmission timeouts are 440 ms. A lost retransmission makes it three (660 ms, #132): credited
     * twice in 30 s, so a client that falls silent that long again and again (a Blink that holds everything) keeps the
     * arrival of all but two, however many ticks it sends. Longer silences never earn credit.
     */
    @Test
    void longSilencesEarnCreditTwice() {
        UplinkClock clock = new UplinkClock(new LatencyTracker(), new SocketAcks());
        assertTrue(hitAfterSilence(clock, 0, 400) > 0);
        assertTrue(hitAfterSilence(clock, 1_450, 400) > 0, "short silences are always dated");
        assertTrue(hitAfterSilence(clock, 2_900, 600) > 0, "the first lost retransmission");
        assertTrue(hitAfterSilence(clock, 4_550, 600) > 0, "the second one");
        long from = 6_200;
        for (; from < 32_000; from += 1_650) {
            assertEquals(0, hitAfterSilence(clock, from, 600), "a long silence again after " + from + " ms");
        }
        for (; from < 60_000; from += 1_450) {
            assertTrue(hitAfterSilence(clock, from, 400) > 0);
        }
        assertTrue(hitAfterSilence(clock, from, 600) > 0, "30 s after the last two");
        assertEquals(0, hitAfterSilence(new UplinkClock(new LatencyTracker(), new SocketAcks()), 0, 700), "beyond three timeouts");
    }

    /** The kernel's round trip counts too, but not what a line that stands still makes of it for a moment. */
    @Test
    void aLineThatVariesWaitsLonger() {
        SocketAcks socket = new SocketAcks();
        for (long t = 0; t <= 10_000; t += 1_000) {
            roundTrip(socket, t, 120);
        }
        assertTrue(hitAfterSilence(new UplinkClock(new LatencyTracker(), socket), 10_000, 900) > 0, "three timeouts of 320 ms");
        roundTrip(socket, 12_000, 20);
        roundTrip(socket, 13_000, 900);
        assertEquals(0, hitAfterSilence(new UplinkClock(new LatencyTracker(), socket), 13_000, 900));
    }

    private static void roundTrip(SocketAcks socket, long atMs, int ms) {
        socket.onSample(new LatencyTracker(), atMs * MS, ConnectionEvents.PEER_PLAYER, 0L, 0L, ms * 1_000, -1);
    }

    /** The tick itself is dated as a hit in it is, one tick after the one before. */
    @Test
    void ticksInABurstAreDated() {
        UplinkClock clock = new UplinkClock(new LatencyTracker(), new SocketAcks());
        calm(clock, 1000);
        long burst = 1500 * MS;
        assertEquals(1052 * MS, clock.onTick(burst));
        assertEquals(1102 * MS, clock.onTick(burst));
        assertEquals(1560 * MS, clock.onTick(1560 * MS), "after the burst");
    }

    /** A slow client (ticks 60 ms apart) never runs ahead of the tick clock: every packet keeps its arrival. */
    @Test
    void slowTicksEarnNoCredit() {
        UplinkClock clock = new UplinkClock(new LatencyTracker(), new SocketAcks());
        for (long t = 0; t < 30_000; t += 60) {
            clock.onTick(t * MS);
        }
        assertEquals(30_010 * MS, clock.onPacketInTick(30_010 * MS));
    }

    /**
     * A keep-alive answered in the middle of a silence (a client hitch: its network thread still runs) shows the
     * uplink was not stalled before it: the burst after it is dated from it at the earliest.
     */
    @Test
    void packetInTheSilenceBoundsTheBurst() {
        UplinkClock clock = new UplinkClock(new LatencyTracker(), new SocketAcks());
        calm(clock, 1000);
        clock.onAnswer(1300 * MS, 1300 * MS - FLOOR, FLOOR, FLOOR);
        long burst = 1500 * MS;
        clock.onTick(burst);
        assertEquals(1350 * MS, clock.onPacketInTick(burst));
    }

    /** A loss that the kernel saw may take longer than three timeouts, but no more often than one that it did not see. */
    @Test
    void aLossTheKernelSawEarnsCreditTwice() {
        SocketAcks socket = new SocketAcks();
        UplinkClock clock = new UplinkClock(new LatencyTracker(), socket);
        sawLoss(socket, 1_500);
        assertTrue(hitAfterSilence(clock, 0, 1_000) > 0);
        sawLoss(socket, 3_600);
        assertTrue(hitAfterSilence(clock, 2_100, 1_000) > 0);
        sawLoss(socket, 5_700);
        assertEquals(0, hitAfterSilence(clock, 4_200, 1_000), "a third within 30 s");
        clock = new UplinkClock(new LatencyTracker(), socket);
        assertEquals(0, hitAfterSilence(clock, 6_300, 1_000), "none lost in this silence");
        sawLoss(socket, 12_000);
        assertEquals(0, hitAfterSilence(new UplinkClock(new LatencyTracker(), socket), 10_000, 1_600), "longer than a line");
    }

    private static void sawLoss(SocketAcks socket, long atMs) {
        socket.onSample(new LatencyTracker(), atMs * MS, ConnectionEvents.PEER_PLAYER, 0L, atMs * MS, -1, -1);
    }

    /** Two segments were lost: what waited behind the second one comes in a burst of its own, sent just as long ago. */
    @Test
    void aSecondBurstOfOneLossIsDatedLikeTheFirst() {
        SocketAcks socket = new SocketAcks();
        UplinkClock clock = new UplinkClock(new LatencyTracker(), socket);
        calm(clock, 1000);
        sawLoss(socket, 1_500);
        assertEquals(1052 * MS, clock.onTick(1_950 * MS));
        assertEquals(1102 * MS, clock.onTick(2_050 * MS), "sent right after the tick before it");
        assertEquals(1152 * MS, clock.onPacketInTick(2_050 * MS));
        assertEquals(2_100 * MS, clock.onTick(2_100 * MS), "on its own");
        assertEquals(2_200 * MS, clock.onPacketInTick(2_200 * MS) + 50 * MS, "the line had let everything through");
    }

    /** Of several lost segments the next one comes a round trip after the first: the burst pauses, but goes on. */
    @Test
    void aBurstThatPausesForARoundTripGoesOn() {
        SocketAcks socket = new SocketAcks();
        UplinkClock clock = new UplinkClock(new LatencyTracker(), socket);
        long floor = 60 * MS;
        for (long t = 0; t <= 1_000; t += 50) {
            clock.onAnswer(t * MS, t * MS - floor, floor, floor);
            clock.onTick(t * MS + 2 * MS);
        }
        sawLoss(socket, 1_500);
        assertEquals(1_052 * MS, clock.onTick(1_950 * MS));
        assertEquals(1_102 * MS, clock.onTick(2_015 * MS), "sent right after the tick before it");
        assertEquals(1_152 * MS, clock.onPacketInTick(2_015 * MS));
        assertEquals(2_065 * MS, clock.onTick(2_065 * MS), "sooner than a round trip: on its own");
        assertEquals(2_130 * MS, clock.onTick(2_130 * MS), "the line had let everything through");
    }

    /**
     * Two segments lost right after one another, neither long: the second silence starts where the first burst ended, but
     * what it kept back was sent before that one came.
     */
    @Test
    void aSecondShortSilenceOfOneLossIsPartOfTheFirst() {
        UplinkClock clock = new UplinkClock(new LatencyTracker(), new SocketAcks());
        calm(clock, 1000);
        assertEquals(1_052 * MS, clock.onTick(1_350 * MS));
        assertEquals(1_102 * MS, clock.onTick(1_550 * MS), "sent right after the tick before it");
        assertEquals(1_152 * MS, clock.onPacketInTick(1_550 * MS));
        assertEquals(1_152 * MS, clock.onTick(1_800 * MS), "up to three timeouts");
        assertEquals(1_830 * MS, clock.onTick(1_830 * MS), "on its own");
    }

    /** Silences that follow one another without end are no loss: from then on each counts alone. */
    @Test
    void silencesWithoutEndAreNoLoss() {
        UplinkClock clock = new UplinkClock(new LatencyTracker(), new SocketAcks());
        calm(clock, 1000);
        long at = 1_200;
        for (; at <= 2_400; at += 200) {
            clock.onTick(at * MS);
        }
        for (; at <= 20_000; at += 200) {
            long credit = at * MS - clock.onTick(at * MS);
            assertTrue(credit <= 200 * MS, "at " + at + " ms: " + credit / MS + " ms");
        }
    }

    /** A line that was dead is a loss, also one that no segment waited behind. */
    @Test
    void aDeadLineIsALoss() {
        LatencyTracker latency = new LatencyTracker();
        SocketAcks socket = new SocketAcks();
        dead(latency, socket, 1_002);
        assertTrue(hitAfterSilence(new UplinkClock(new LatencyTracker(), socket), 0, 1_000) > 0);
        assertEquals(0, hitAfterSilence(new UplinkClock(new LatencyTracker(), socket), 4_000, 1_000), "it had come back by then");
    }

    /** From {@code since} for 900 ms nothing that is written is acknowledged. */
    private static void dead(LatencyTracker latency, SocketAcks socket, long since) {
        latency.onTransactionSent((short) -1, (since - 10) * MS);
        for (long t = 0; t <= 900; t += 50) {
            socket.onSample(latency, (since + t) * MS, ConnectionEvents.PEER_PLAYER, (since - 10) * MS, 0L, -1, 100);
        }
    }

    /** What was lost comes a segment a round trip at first: a silence in the middle of that is part of the loss. */
    @Test
    void whatTricklesInAfterALossIsPartOfIt() {
        UplinkClock clock = new UplinkClock(new LatencyTracker(), new SocketAcks());
        long floor = 60 * MS;
        for (long t = 0; t <= 1_000; t += 50) {
            clock.onAnswer(t * MS, t * MS - floor, floor, floor);
            clock.onTick(t * MS + 2 * MS);
        }
        assertEquals(1_052 * MS, clock.onTick(1_400 * MS));
        assertEquals(1_102 * MS, clock.onTick(1_470 * MS), "a round trip later");
        assertEquals(1_152 * MS, clock.onTick(1_650 * MS));
        assertEquals(1_202 * MS, clock.onPacketInTick(1_650 * MS));
    }

    /** A server that stands still reads nothing: what a client sent meanwhile comes at once, as it does after a loss. */
    @Test
    void theServersOwnPauseIsNoSilence() {
        LatencyTracker latency = new LatencyTracker();
        written(latency, 0, 1_000);
        written(latency, 1_800, 1_800);
        assertTrue(hitAfterSilence(new UplinkClock(latency, new SocketAcks()), 0, 800) > 0);
        written(latency, 1_850, 5_000);
        written(latency, 5_200, 5_800);
        assertEquals(0, hitAfterSilence(new UplinkClock(latency, new SocketAcks()), 4_000, 830), "150 ms of it only");
    }

    /** It reads what waited of one player after the other, and of one in several parts. */
    @Test
    void afterItsPauseTheServerCatchesUp() {
        LatencyTracker latency = new LatencyTracker();
        written(latency, 0, 1_000);
        UplinkClock clock = new UplinkClock(latency, new SocketAcks());
        calm(clock, 1_000);
        assertEquals(1_052 * MS, clock.onTick(1_800 * MS));
        written(latency, 1_810, 1_810);
        assertEquals(1_102 * MS, clock.onTick(1_830 * MS), "30 ms after the first ones");
        clock.onTick(1_920 * MS);
        assertEquals(2_010 * MS, clock.onTick(2_010 * MS), "on its own again");
    }

    /** The server writes an own transaction every tick from {@code from} to {@code to} ms. */
    private static void written(LatencyTracker latency, long from, long to) {
        for (long t = from; t <= to; t += 50) {
            latency.onTransactionSent((short) (-1 - t / 50), t * MS);
        }
    }
}
