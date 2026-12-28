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
        UplinkClock clock = new UplinkClock(new SocketAcks());
        calm(clock, 1000);
        assertEquals(1030 * MS, clock.onPacketInTick(1030 * MS));
    }

    /**
     * An uplink stall: ticks 1-8 after the one at 1002 ms (with an answer each) were sent on schedule and all arrive at
     * 1500 ms. A hit in the 5th tick was sent at about 1250 ms: dated 1252 (the tick clock), not 1500.
     */
    @Test
    void hitInAnUplinkBurstIsDatedByTheTickClock() {
        UplinkClock clock = new UplinkClock(new SocketAcks());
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
        UplinkClock clock = new UplinkClock(new SocketAcks());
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
     * At a 20 ms floor two retransmission timeouts are 440 ms. A lost retransmission makes it three (660 ms, #132):
     * credited once in 30 s, so a client that falls silent that long again and again (a Blink that holds everything)
     * keeps the arrival of every packet after it, however many ticks it sends. Longer silences never earn credit.
     */
    @Test
    void longSilencesEarnCreditOnce() {
        UplinkClock clock = new UplinkClock(new SocketAcks());
        assertTrue(hitAfterSilence(clock, 0, 400) > 0);
        assertTrue(hitAfterSilence(clock, 1_450, 400) > 0, "short silences are always dated");
        assertTrue(hitAfterSilence(clock, 2_900, 600) > 0, "the first lost retransmission");
        long from = 4_550;
        for (; from < 60_000; from += 1_650) {
            assertEquals(0, hitAfterSilence(clock, from, 600), "a long silence again after " + from + " ms");
        }
        for (; from < 95_000; from += 1_450) {
            assertTrue(hitAfterSilence(clock, from, 400) > 0);
        }
        assertTrue(hitAfterSilence(clock, from, 600) > 0, "30 s without one");
        assertEquals(0, hitAfterSilence(new UplinkClock(new SocketAcks()), 0, 700), "beyond three timeouts");
    }

    /** The tick itself is dated as a hit in it is, one tick after the one before. */
    @Test
    void ticksInABurstAreDated() {
        UplinkClock clock = new UplinkClock(new SocketAcks());
        calm(clock, 1000);
        long burst = 1500 * MS;
        assertEquals(1052 * MS, clock.onTick(burst));
        assertEquals(1102 * MS, clock.onTick(burst));
        assertEquals(1560 * MS, clock.onTick(1560 * MS), "after the burst");
    }

    /** A slow client (ticks 60 ms apart) never runs ahead of the tick clock: every packet keeps its arrival. */
    @Test
    void slowTicksEarnNoCredit() {
        UplinkClock clock = new UplinkClock(new SocketAcks());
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
        UplinkClock clock = new UplinkClock(new SocketAcks());
        calm(clock, 1000);
        clock.onPacket(1300 * MS);
        long burst = 1500 * MS;
        clock.onTick(burst);
        assertEquals(1350 * MS, clock.onPacketInTick(burst));
    }

    /** A loss that the kernel saw may take longer than three timeouts, but no more often than one that it did not see. */
    @Test
    void aLossTheKernelSawEarnsCreditOnce() {
        SocketAcks socket = new SocketAcks();
        UplinkClock clock = new UplinkClock(socket);
        sawLoss(socket, 1_500);
        assertTrue(hitAfterSilence(clock, 0, 1_000) > 0);
        sawLoss(socket, 3_600);
        assertEquals(0, hitAfterSilence(clock, 2_100, 1_000), "again within 30 s");
        clock = new UplinkClock(socket);
        assertEquals(0, hitAfterSilence(clock, 4_000, 1_000), "none lost in this silence");
        sawLoss(socket, 12_000);
        assertEquals(0, hitAfterSilence(new UplinkClock(socket), 10_000, 1_600), "longer than a line");
    }

    private static void sawLoss(SocketAcks socket, long atMs) {
        socket.onSample(new LatencyTracker(), atMs * MS, ConnectionEvents.PEER_PLAYER, 0L, atMs * MS, -1, -1);
    }

    /** Two segments were lost: what waited behind the second one comes in a burst of its own, sent just as long ago. */
    @Test
    void aSecondBurstOfOneLossIsDatedLikeTheFirst() {
        SocketAcks socket = new SocketAcks();
        UplinkClock clock = new UplinkClock(socket);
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
        UplinkClock clock = new UplinkClock(socket);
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
}
