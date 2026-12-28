package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.spigot.WatchOnly.Act;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class WatchReportTest {

    private static final UUID ANNA = new UUID(1, 1);
    private static final UUID BO = new UUID(2, 2);

    private final WatchReport report = new WatchReport();

    @Test
    void countsWhatItWouldHaveDone() {
        assertEquals("", report.totals());
        report.restart(1000L);
        report.count(Act.HIT, ANNA, "Anna", 1000L);
        report.count(Act.HIT, ANNA, "Anna", 1001L);
        report.count(Act.HIT, BO, "Bo", 1002L);
        report.count(Act.BAN, BO, "Bo", 1003L);
        assertEquals("1 ban, 3 refused hits", report.totals());
        assertEquals(2, report.players());
        List<WatchReport.Row> top = report.top(10);
        assertEquals("Bo", top.get(0).name, "a ban comes before many hits");
        assertEquals("1 ban, 1 refused hit", top.get(0).toString());
        assertEquals(1, report.top(1).size());
    }

    /** The check asks again every tick, since nothing stops the player. */
    @Test
    void setbacksCloseTogetherAreOne() {
        for (long t = 0; t < 3000; t += 50) {
            report.count(Act.SETBACK, ANNA, "Anna", 10_000L + t);
        }
        assertEquals(3, report.total(Act.SETBACK));
        report.count(Act.SETBACK, BO, "Bo", 10_010L);
        assertEquals(4, report.total(Act.SETBACK));
        report.count(Act.SETBACK, BO, "Bo", 5000L);
        assertEquals(5, report.total(Act.SETBACK), "the clock was set back");
    }

    /** Nobody is gone after the first one, so the points add up to the next. */
    @Test
    void aPlayerIsBannedOnce() {
        assertFalse(report.banned(ANNA));
        report.count(Act.BAN, ANNA, "Anna", 1L);
        report.count(Act.BAN, ANNA, "Anna", 9999L);
        report.count(Act.BAN, BO, "Bo", 9999L);
        assertTrue(report.banned(ANNA));
        assertEquals("2 bans", report.totals());
        report.restart(1L);
        assertFalse(report.banned(ANNA));
    }

    /** A connection that never became a player, and more players than there are rows. */
    @Test
    void countsWithoutARow() {
        report.count(Act.PACKET, null, null, 0L);
        for (int i = 0; i < WatchReport.MAX_PLAYERS + 5; i++) {
            report.count(Act.HIT, new UUID(3, i), "P" + i, 0L);
        }
        assertEquals(1, report.total(Act.PACKET));
        assertEquals(WatchReport.MAX_PLAYERS, report.players());
        assertEquals(WatchReport.MAX_PLAYERS + 5, report.total(Act.HIT));
    }

    @Test
    void survivesARestart() {
        report.restart(1234L);
        assertTrue(report.changed());
        report.count(Act.SETBACK, ANNA, "Anna", 1L);
        report.count(Act.KICK, BO, "Bo", 1L);
        List<String> lines = report.save();
        assertFalse(report.changed());

        WatchReport next = new WatchReport();
        next.load(lines);
        assertTrue(next.running());
        assertFalse(next.changed());
        assertEquals(1234L, next.since());
        assertEquals("1 kick, 1 setback", next.totals());
        assertEquals("Bo", next.top(1).get(0).name);
        next.end();
        assertFalse(next.running());

        WatchReport ended = new WatchReport();
        ended.load(next.save());
        assertFalse(ended.running(), "turned off before the restart");
        assertEquals("1 kick, 1 setback", ended.totals(), "still to be read");
        ended.restart(5000L);
        assertTrue(ended.running());
        assertEquals("", ended.totals());
    }

    @Test
    void aSpoiledFileLosesOnlyTheSpoiledLines() {
        List<String> lines = new ArrayList<>(Arrays.asList("since\t77", "total\tHIT=2\tNEW_KIND=4", "rubbish", "",
                ANNA + "\tAnna\tHIT=2", BO + "\tBo\tHIT=x"));
        report.load(lines);
        assertEquals(77L, report.since());
        assertEquals("2 refused hits", report.totals());
        assertEquals(1, report.players());
        new WatchReport().load(new ArrayList<>());
    }

    @Test
    void allowsEverythingUntilItIsOn() {
        AtomicBoolean on = new AtomicBoolean();
        WatchOnly watch = new WatchOnly(on::get);
        for (Act act : Act.values()) {
            assertTrue(watch.allows(act, ANNA, "Anna"));
        }
        assertEquals("", watch.wouldHaveDone());
        on.set(true);
        for (Act act : Act.values()) {
            assertFalse(watch.allows(act, ANNA, "Anna"));
        }
        assertEquals("1 ban, 1 kick, 1 setback, 1 refused hit, 1 dropped extra move, 1 time fall damage given back, "
                + "1 dropped crash packet", watch.wouldHaveDone());
    }

    /** A config.yml that does not parse: whether its owner had asked for watch-only. */
    @Test
    void readsTheSwitchFromABrokenFile() {
        assertTrue(ConfigFile.watches("a: b\nwatch-only: true\n  x: [\n"));
        assertTrue(ConfigFile.watches("watch-only: ture"));
        assertTrue(ConfigFile.watches("watch-only:\t'on'"));
        assertFalse(ConfigFile.watches("watch-only: false\n\t- x"));
        assertFalse(ConfigFile.watches("# watch-only: true\n"));
        assertFalse(ConfigFile.watches("mitigation:\n  watch-only: true\n"));
    }
}
