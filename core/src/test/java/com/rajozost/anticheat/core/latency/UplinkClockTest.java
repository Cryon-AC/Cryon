package com.rajozost.anticheat.core.latency;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UplinkClockTest {

    private static final long MS = 1_000_000L;
    private static final long FLOOR = 100 * MS;

    /** Ticks every 50 ms from 0 to {@code untilMs}, each with an answer to a transaction written a floor earlier. */
    private static void calm(UplinkClock clock, long untilMs) {
        for (long t = 0; t <= untilMs; t += 50) {
            clock.onAnswer(t * MS, t * MS - FLOOR, FLOOR);
            clock.onTick(t * MS + 2 * MS);
        }
    }

    @Test
    void calmPacketsKeepTheirArrival() {
        UplinkClock clock = new UplinkClock();
        calm(clock, 1000);
        assertEquals(1030 * MS, clock.onPacketInTick(1030 * MS));
    }

    /**
     * An uplink stall: ticks 1-8 after the one at 1002 ms (with an answer each) were sent on schedule and all arrive at
     * 1500 ms. A hit in the 5th tick was sent at about 1250 ms: dated 1252 (the tick clock), not 1500.
     */
    @Test
    void hitInAnUplinkBurstIsDatedByTheTickClock() {
        UplinkClock clock = new UplinkClock();
        calm(clock, 1000);
        long burst = 1500 * MS;
        for (int k = 1; k <= 4; k++) {
            // The answer sent in tick k: a transaction that reached the client by then (written a floor earlier).
            clock.onAnswer(burst, (1000 + 50 * k) * MS - FLOOR, FLOOR);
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
        UplinkClock clock = new UplinkClock();
        calm(clock, 1000);
        long burst = 1500 * MS;
        for (long w = 1050; w <= 1450; w += 50) {
            clock.onAnswer(burst, w * MS - FLOOR + 50 * MS, FLOOR);
        }
        clock.onTick(burst);
        assertEquals(burst, clock.onPacketInTick(burst));
    }

    /**
     * At a 20 ms floor a retransmission explains at most 440 ms of silence: a client silent for 650 ms (a Blink that
     * holds everything) keeps the arrival of every packet after it, however many ticks it sends.
     */
    @Test
    void silenceNoRetransmissionExplainsEarnsNoCredit() {
        UplinkClock clock = new UplinkClock();
        long floor = 20 * MS;
        for (long t = 0; t <= 1000; t += 50) {
            clock.onAnswer(t * MS, t * MS - floor, floor);
            clock.onTick(t * MS + 2 * MS);
        }
        long burst = 1652 * MS;
        for (int k = 1; k <= 12; k++) {
            clock.onAnswer(burst, (1000 + 50 * k) * MS - floor, floor);
            clock.onTick(burst);
        }
        assertEquals(burst, clock.onPacketInTick(burst));
    }

    /** A slow client (ticks 60 ms apart) never runs ahead of the tick clock: every packet keeps its arrival. */
    @Test
    void slowTicksEarnNoCredit() {
        UplinkClock clock = new UplinkClock();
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
        UplinkClock clock = new UplinkClock();
        calm(clock, 1000);
        clock.onPacket(1300 * MS);
        long burst = 1500 * MS;
        clock.onTick(burst);
        assertEquals(1350 * MS, clock.onPacketInTick(burst));
    }
}
