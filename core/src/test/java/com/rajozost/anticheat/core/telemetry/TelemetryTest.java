package com.rajozost.anticheat.core.telemetry;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TelemetryTest {

    @Test
    void tailKeepsTheLargestAndCountsAll() {
        TailSample s = new TailSample(3);
        for (double v : new double[]{5, 1, 9, 3, 7, 2, Double.NaN, Double.POSITIVE_INFINITY}) {
            s.offer(v);
        }
        assertArrayEquals(new double[]{5, 7, 9}, s.values(), 0.0D);
        assertEquals(6L, s.offered());
        assertEquals(9.0D, s.max(), 0.0D);
        TailSample o = new TailSample(3);
        o.offer(8);
        o.offer(4);
        s.merge(o);
        assertArrayEquals(new double[]{7, 8, 9}, s.values(), 0.0D);
        assertEquals(8L, s.offered());
    }

    @Test
    void sessionCountsFailedFlaggedAndUnflaggedMagnitude() {
        String[] ids = new String[70];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = "C" + i;
        }
        TelemetrySession a = new TelemetrySession(ids.length, 0L);
        a.failure(2, false, 0.10D);
        a.failure(2, false, 0.30D);
        a.failure(65, false, 1.5D);
        a.failure(65, true, 2.0D);
        TelemetrySession b = new TelemetrySession(ids.length, 0L);
        b.failure(2, false, 0.20D);
        TelemetrySession c = new TelemetrySession(ids.length, 0L);
        TelemetryDay day = new TelemetryDay("2026-12-16");
        assertEquals(1.5D, a.takeMinutes(90_000L), 1e-9);
        assertEquals(0.0D, a.takeMinutes(90_000L), 1e-9);
        a.endInto(day, ids);
        b.endInto(day, ids);
        c.endInto(day, ids);
        assertEquals(3L, day.sessions);
        TelemetryDay.CheckStats two = day.checks().get("C2");
        assertEquals(2L, two.failedSessions);
        assertEquals(0L, two.flaggedSessions);
        assertArrayEquals(new double[]{0.20D, 0.30D}, two.unflagged.values(), 0.0D);
        TelemetryDay.CheckStats high = day.checks().get("C65");
        assertEquals(1L, high.flaggedSessions);
        assertEquals(0, high.unflagged.size());
        assertEquals(2, day.checks().size());
    }

    @Test
    void dayFileRoundTripsAndMerges() {
        TelemetryDay d = new TelemetryDay("2026-12-16");
        d.server = "main";
        d.build = "0.1.0-build9-abc";
        d.sessions = 40;
        d.minutes = 1234.5D;
        TelemetryDay.CheckStats c = d.check("ReachA");
        c.failures = 12;
        c.flags = 3;
        c.failedSessions = 5;
        c.flaggedSessions = 1;
        c.unflagged.offer(0.0123D);
        c.unflagged.offer(0.2D);
        d.metric("reach.ray", "ReachA", "blocks", 3.0D).sessions.offer(2.95D);
        d.metric("reach.ray", "ReachA", "blocks", 3.0D).sessions.offer(2.71D);
        d.metric("cps.1s", "AutoClickerA", "clicks", Double.NaN).sessions.offer(14D);

        TelemetryDay back = TelemetryDay.parse(d.write());
        assertEquals(d.write(), back.write());
        assertEquals("main", back.server);
        assertEquals(3.0D / 1234.5D * 1000.0D, back.flagsPerThousandMinutes("ReachA"), 1e-9);
        assertEquals(1.0D / 40.0D, back.flaggedShare("ReachA"), 1e-12);
        assertTrue(Double.isNaN(back.metrics().get("cps.1s").limit));

        back.merge(TelemetryDay.parse(d.write()));
        assertEquals(80L, back.sessions);
        assertEquals(24L, back.checks().get("ReachA").failures);
        assertEquals(4L, back.metrics().get("reach.ray").sessions.offered());
        assertEquals(2.95D, back.metrics().get("reach.ray").sessions.max(), 0.0D);
    }

    @Test
    void damagedAndUnknownLinesAreSkipped() {
        TelemetryDay d = TelemetryDay.parse(TelemetryDay.HEADER + "\nday\t2026-12-01\nsessions\tx\nfuture\t1\n"
                + "check\tReachA\t1\t0\t1\t0\t1\t0.5\nminutes\t60\r\n");
        assertEquals("2026-12-01", d.day);
        assertEquals(0L, d.sessions);
        assertEquals(60.0D, d.minutes, 0.0D);
        assertEquals(0.5D, d.checks().get("ReachA").unflagged.max(), 0.0D);
    }
}
