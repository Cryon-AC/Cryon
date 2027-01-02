package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class JoinPingsTest {

    private final List<Long> written = new ArrayList<>();
    private final List<Long> handed = new ArrayList<>();
    private final JoinPings<String> pings = new JoinPings<>((c, id) -> written.add(id), (c, rtt) -> handed.add(rtt));

    private long last() {
        return written.get(written.size() - 1);
    }

    @Test
    void theNextIsWrittenOnceTheLastIsAnswered() {
        pings.begin("a", 0);
        assertEquals(1, written.size());
        pings.own("a");
        assertTrue(pings.take("a", last(), 30));
        assertTrue(pings.take("a", last(), 50));
        assertTrue(pings.take("a", last(), 75));
        assertTrue(pings.take("a", last(), 100));
        assertEquals(JoinPings.PINGS, written.size());
        assertEquals(Arrays.asList(30L, 20L, 25L, 25L), handed);
        assertFalse(pings.take("a", last(), 120), "answered twice");
    }

    @Test
    void beforeTheAddressIsJudgedTheFastestIsKept() {
        pings.begin("a", 0);
        pings.take("a", last(), 30);
        pings.take("a", last(), 50);
        assertEquals(Collections.emptyList(), handed);
        pings.own("a");
        pings.own("a");
        assertEquals(Collections.singletonList(20L), handed);
        pings.take("a", last(), 60);
        assertEquals(Arrays.asList(20L, 10L), handed);
    }

    @Test
    void aClosedConnectionIsDroppedAtOnce() {
        pings.begin("a", 0);
        pings.begin("b", 0);
        assertEquals(2, pings.size());
        pings.gone("a");
        assertEquals(1, pings.size(), "the closed connection is gone before the 30 s expire");
        assertFalse(pings.take("a", last(), 10), "a dropped join answers nothing");
        assertTrue(pings.take("b", last(), 30), "the other connection is untouched");
    }

    @Test
    void otherKeepAlivesAreNotTaken() {
        assertFalse(pings.take("a", JoinPings.ID_BASE, 10), "no join");
        pings.begin("a", 0);
        assertFalse(pings.take("a", 7L, 10));
        assertFalse(pings.take("b", last(), 10));
        pings.expire(JoinPings.KEEP_NANOS + 1);
        assertEquals(0, pings.size());
        assertFalse(pings.take("a", last(), 10));
    }
}
