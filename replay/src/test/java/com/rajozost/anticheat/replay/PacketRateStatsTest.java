package com.rajozost.anticheat.replay;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.util.ArrayDeque;
import java.util.TreeMap;

/**
 * Opt-in research tool for the Crasher checks: per trace under -Dpacketrate=<dir>, the most client packets in any
 * 1 s and 50 ms window, the most window clicks in one tick and in 1 s, and every window click mode/button pair seen.
 * Output in -Dpacketrate.out=<file>.
 */
class PacketRateStatsTest {

    @Test
    @EnabledIfSystemProperty(named = "packetrate", matches = ".+")
    void stats() throws Exception {
        TreeMap<String, Integer> shapes = new TreeMap<>();
        try (PrintWriter out = new PrintWriter(System.getProperty("packetrate.out", "packetrate.tsv"), "UTF-8")) {
            out.println("file\tmax_1s\tmax_50ms\tclicks_tick\tclicks_1s\tminSlot\tmaxSlot");
            walk(new File(System.getProperty("packetrate")), out, shapes);
            out.println("# mode/button -> count: " + shapes);
        }
    }

    private static void walk(File dir, PrintWriter out, TreeMap<String, Integer> shapes) throws Exception {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        java.util.Arrays.sort(list);
        for (File f : list) {
            if (f.isDirectory()) {
                walk(f, out, shapes);
            } else if (f.getName().endsWith(".actrace")) {
                Counter c = new Counter(shapes);
                try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                    new TraceReader(in).replay(c);
                } catch (java.io.EOFException e) {
                    // cut off
                }
                out.printf("%s\t%d\t%d\t%d\t%d\t%d\t%d%n", f.getPath(), c.max1s, c.max50, c.clicksTickMax, c.clicks1sMax,
                        c.minSlot, c.maxSlot);
            }
        }
    }

    private static final class Counter extends NoOpConnectionEvents {
        final TreeMap<String, Integer> shapes;
        final ArrayDeque<Long> window = new ArrayDeque<>();
        final ArrayDeque<Long> clicks = new ArrayDeque<>();
        int max1s;
        int max50;
        int clicksTick;
        int clicksTickMax;
        int clicks1sMax;
        int minSlot = Integer.MAX_VALUE;
        int maxSlot = Integer.MIN_VALUE;

        Counter(TreeMap<String, Integer> shapes) {
            this.shapes = shapes;
        }

        void packet(long nanos) {
            window.addLast(nanos);
            while (nanos - window.peekFirst() > 1_000_000_000L) {
                window.pollFirst();
            }
            max1s = Math.max(max1s, window.size());
            int n = 0;
            java.util.Iterator<Long> it = window.descendingIterator();
            while (it.hasNext() && nanos - it.next() <= 50_000_000L) {
                n++;
            }
            max50 = Math.max(max50, n);
        }

        @Override
        public void clientFlying(long nanos, boolean hasPos, double x, double y, double z, boolean hasLook, float yaw,
                                 float pitch, boolean onGround) {
            packet(nanos);
            clicksTick = 0;
        }

        @Override
        public void clientAttack(long nanos, int entityId) {
            packet(nanos);
        }

        @Override
        public void clientSwing(long nanos) {
            packet(nanos);
        }

        @Override
        public void clientDigging(long nanos, int action) {
            packet(nanos);
        }

        @Override
        public void clientBlockPlace(long nanos, int face) {
            packet(nanos);
        }

        @Override
        public void clientEntityAction(long nanos, int action) {
            packet(nanos);
        }

        @Override
        public void clientTransaction(long nanos, int windowId, short actionId, boolean accepted) {
            packet(nanos);
        }

        @Override
        public void clientKeepAlive(long nanos, long id) {
            packet(nanos);
        }

        @Override
        public void clientHeldItemChange(long nanos, int slot) {
            packet(nanos);
        }

        @Override
        public void clientWindowClick(long nanos, int windowId, int slot, int button, int mode) {
            packet(nanos);
            shapes.merge(mode + "/" + button + (slot == -999 ? "@out" : slot < 0 ? "@" + slot : ""), 1, Integer::sum);
            minSlot = Math.min(minSlot, slot);
            maxSlot = Math.max(maxSlot, slot);
            clicksTickMax = Math.max(clicksTickMax, ++clicksTick);
            clicks.addLast(nanos);
            while (nanos - clicks.peekFirst() > 1_000_000_000L) {
                clicks.pollFirst();
            }
            clicks1sMax = Math.max(clicks1sMax, clicks.size());
        }

        @Override
        public void clientCloseWindow(long nanos, int windowId) {
            packet(nanos);
        }

        @Override
        public void clientStatus(long nanos, int action) {
            packet(nanos);
        }
    }
}
