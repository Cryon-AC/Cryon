package com.rajozost.anticheat.spigot;

import java.net.InetAddress;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/** Server-list pings, written by status connections and consumed once by the joining player. */
final class StatusPingSamples {

    static final int WINDOW_SECONDS = 120;
    private static final long WINDOW_NANOS = WINDOW_SECONDS * 1_000_000_000L;
    private static final int MAX_ADDRESSES = 4_096;
    static final int MAX_CANDIDATES = 32;

    static final class Sample {
        final long rtt;
        final long measured;

        Sample(long rtt, long measured) {
            this.rtt = rtt;
            this.measured = measured;
        }
    }

    private final Map<InetAddress, Window> samples = new LinkedHashMap<InetAddress, Window>(64, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<InetAddress, Window> eldest) {
            return size() > MAX_ADDRESSES;
        }
    };

    synchronized void record(InetAddress address, long rtt, long now) {
        samples.computeIfAbsent(address, key -> new Window()).record(rtt, now);
    }

    synchronized Sample take(InetAddress address, long now) {
        Window window = samples.remove(address);
        return window == null ? null : window.fastest(now);
    }

    synchronized void expire(long now) {
        for (Iterator<Window> it = samples.values().iterator(); it.hasNext(); ) {
            if (now - it.next().lastMeasured > WINDOW_NANOS) {
                it.remove();
            }
        }
    }

    private static final class Window {
        private final long[] rtts = new long[MAX_CANDIDATES];
        private final long[] times = new long[MAX_CANDIDATES];
        private int size;
        private long lastMeasured;

        void record(long rtt, long now) {
            // Different status connections can enter in either order. A newer, no slower sample outlives
            // the older one and replaces it. A slower one may still win after the minimum expires.
            if (size == 0 || now - lastMeasured > 0) {
                lastMeasured = now;
            }
            int slowest = 0;
            for (int i = 0; i < size; ) {
                long age = now - times[i];
                if (age <= 0 && rtts[i] <= rtt) {
                    return;
                }
                if (age > WINDOW_NANOS || age >= 0 && rtt <= rtts[i]) {
                    rtts[i] = rtts[--size];
                    times[i] = times[size];
                    continue;
                }
                if (rtts[i] > rtts[slowest]) {
                    slowest = i;
                }
                i++;
            }
            // Bound even a long run of strictly increasing pings. Dropping the slowest fallback
            // can only raise a future reference, never lower it.
            int slot = size == MAX_CANDIDATES ? slowest : size++;
            rtts[slot] = rtt;
            times[slot] = now;
        }

        Sample fastest(long now) {
            int best = -1;
            for (int i = 0; i < size; i++) {
                long age = now - times[i];
                if (age >= 0 && age <= WINDOW_NANOS && (best < 0 || rtts[i] < rtts[best])) {
                    best = i;
                }
            }
            return best < 0 ? null : new Sample(rtts[best], times[best]);
        }
    }
}
