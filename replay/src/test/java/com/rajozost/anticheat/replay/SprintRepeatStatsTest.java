package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;

/**
 * Opt-in research tool for WTapB: per trace under -Dsprintrepeat=<dir>, sprint actions, how many repeated the previous
 * one (START after START, STOP after STOP) within one player entity, and respawns. Output in -Dsprintrepeat.out=<file>.
 */
class SprintRepeatStatsTest {

    @Test
    @EnabledIfSystemProperty(named = "sprintrepeat", matches = ".+")
    void stats() throws Exception {
        try (PrintWriter out = new PrintWriter(System.getProperty("sprintrepeat.out", "sprintrepeat.tsv"), "UTF-8")) {
            out.println("file\tactions\trepeatStart\trepeatStop\trespawns\trepeatNearRespawn");
            walk(new File(System.getProperty("sprintrepeat")), out);
        }
    }

    private static void walk(File dir, PrintWriter out) throws Exception {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        java.util.Arrays.sort(list);
        for (File f : list) {
            if (f.isDirectory()) {
                walk(f, out);
            } else if (f.getName().endsWith(".actrace")) {
                Counter c = new Counter();
                try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                    new TraceReader(in).replay(c);
                } catch (java.io.EOFException e) {
                    // cut off
                }
                out.printf("%s\t%d\t%d\t%d\t%d\t%d%n", f.getPath(), c.actions, c.repeatStart, c.repeatStop, c.respawns,
                        c.nearRespawn);
            }
        }
    }

    private static final class Counter extends NoOpConnectionEvents {
        int last = -1;
        int actions;
        int repeatStart;
        int repeatStop;
        int respawns;
        int nearRespawn;
        boolean afterRespawn;

        @Override
        public void serverRespawn(long nanos) {
            respawns++;
            afterRespawn = true;
        }

        @Override
        public void serverJoinGame(long nanos, int selfEntityId) {
            last = -1;
        }

        @Override
        public void clientEntityAction(long nanos, int action) {
            if (action != ConnectionEvents.ACTION_START_SPRINTING && action != ConnectionEvents.ACTION_STOP_SPRINTING) {
                return;
            }
            actions++;
            if (action == last) {
                if (afterRespawn) {
                    nearRespawn++;
                } else if (action == ConnectionEvents.ACTION_START_SPRINTING) {
                    repeatStart++;
                } else {
                    repeatStop++;
                }
            }
            afterRespawn = false;
            last = action;
        }
    }
}
