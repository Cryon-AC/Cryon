package com.rajozost.anticheat.core.perf;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Live cost of the anti-cheat on the running server ({@code /ac perf}). Always on: one {@code System.nanoTime} pair
 * per packet and per main-thread drain, added to striped counters (no allocation, no lock). The per-check breakdown
 * ({@code /ac perf detail}) times every listener call and is only on for a limited time.
 *
 * <p>Static: one set per plugin load (a reload makes a new class loader and new counters). Any thread.
 */
public final class Perf {

    /** Where time is spent. */
    public enum Section {
        /** Client packets, on the connections' network threads (Netty). */
        INBOUND("packets in (network threads)"),
        /** Server packets, on the connections' network threads. */
        OUTBOUND("packets out (network threads)"),
        /** The main-thread work per server tick (prediction, walls, motion checks, setbacks). */
        MAIN("main thread pr. server-tick");

        public final String label;

        Section(String label) {
            this.label = label;
        }
    }

    private static final Section[] SECTIONS = Section.values();
    private static final LongAdder[] COUNT = adders();
    private static final LongAdder[] NANOS = adders();
    private static final AtomicLong[] MAX = new AtomicLong[SECTIONS.length];
    /** Heap bytes allocated, where measured ({@link Section#MAIN} only: see {@link #threadAllocatedBytes}). */
    private static final LongAdder[] ALLOC = adders();
    private static final long[] COUNT_AT_RESET = new long[SECTIONS.length];
    private static final long[] NANOS_AT_RESET = new long[SECTIONS.length];
    private static final long[] ALLOC_AT_RESET = new long[SECTIONS.length];
    private static long gcCountAtReset = gcCount();
    private static long gcMillisAtReset = gcMillis();
    private static volatile long resetAt = System.nanoTime();
    /** Per listener class: calls and nanoseconds; null while the breakdown is off. */
    private static volatile ConcurrentHashMap<Class<?>, LongAdder[]> detail;
    private static volatile long detailUntil;
    /** The last breakdown started (kept after it ends, for {@link #detailResult}). */
    private static volatile ConcurrentHashMap<Class<?>, LongAdder[]> lastDetail;

    static {
        for (int i = 0; i < MAX.length; i++) {
            MAX[i] = new AtomicLong();
        }
    }

    private Perf() {
    }

    private static LongAdder[] adders() {
        LongAdder[] a = new LongAdder[Section.values().length];
        for (int i = 0; i < a.length; i++) {
            a[i] = new LongAdder();
        }
        return a;
    }

    /** One packet or main-thread tick took {@code nanos}. */
    public static void record(Section section, long nanos) {
        int i = section.ordinal();
        COUNT[i].increment();
        NANOS[i].add(nanos);
        AtomicLong max = MAX[i];
        long m = max.get();
        while (nanos > m && !max.compareAndSet(m, nanos)) {
            m = max.get();
        }
    }

    /** Heap bytes {@code section} allocated in one measured call (from two {@link #threadAllocatedBytes} reads). */
    public static void recordAlloc(Section section, long bytes) {
        if (bytes > 0L) {
            ALLOC[section.ordinal()].add(bytes);
        }
    }

    private static final java.lang.management.ThreadMXBean THREADS =
            java.lang.management.ManagementFactory.getThreadMXBean();
    private static final boolean ALLOC_SUPPORTED = allocSupported();

    private static boolean allocSupported() {
        try {
            if (THREADS instanceof com.sun.management.ThreadMXBean) {
                com.sun.management.ThreadMXBean t = (com.sun.management.ThreadMXBean) THREADS;
                if (t.isThreadAllocatedMemorySupported()) {
                    if (!t.isThreadAllocatedMemoryEnabled()) {
                        t.setThreadAllocatedMemoryEnabled(true);
                    }
                    return true;
                }
            }
        } catch (Throwable ignored) {
            // Not HotSpot, or not allowed: allocation is then not reported.
        }
        return false;
    }

    /**
     * Heap bytes the current thread has allocated so far, or -1 where the JVM cannot tell. A lookup of the thread
     * by id (O(threads) on Java 8): meant for the main thread's once-per-tick work, not for every packet.
     */
    public static long threadAllocatedBytes() {
        if (!ALLOC_SUPPORTED) {
            return -1L;
        }
        return ((com.sun.management.ThreadMXBean) THREADS).getThreadAllocatedBytes(Thread.currentThread().getId());
    }

    private static long gcCount() {
        long n = 0L;
        for (java.lang.management.GarbageCollectorMXBean gc
                : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
            n += Math.max(0L, gc.getCollectionCount());
        }
        return n;
    }

    private static long gcMillis() {
        long n = 0L;
        for (java.lang.management.GarbageCollectorMXBean gc
                : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
            n += Math.max(0L, gc.getCollectionTime());
        }
        return n;
    }

    /** Garbage collections of the whole JVM since the last {@link #reset}: {count, milliseconds}. */
    public static synchronized long[] gcSinceReset() {
        return new long[] {gcCount() - gcCountAtReset, gcMillis() - gcMillisAtReset};
    }

    /** Starts the window {@link #snapshot} reports over. */
    public static synchronized void reset() {
        for (int i = 0; i < SECTIONS.length; i++) {
            COUNT_AT_RESET[i] = COUNT[i].sum();
            NANOS_AT_RESET[i] = NANOS[i].sum();
            ALLOC_AT_RESET[i] = ALLOC[i].sum();
            MAX[i].set(0L);
        }
        gcCountAtReset = gcCount();
        gcMillisAtReset = gcMillis();
        resetAt = System.nanoTime();
    }

    /** One section over the window since the last {@link #reset}. */
    public static final class Line {
        public final Section section;
        public final long count;
        public final long nanos;
        public final long maxNanos;
        public final double seconds;
        /** Heap bytes allocated in the window; 0 where not measured. */
        public final long allocBytes;

        Line(Section section, long count, long nanos, long maxNanos, double seconds, long allocBytes) {
            this.section = section;
            this.count = count;
            this.nanos = nanos;
            this.maxNanos = maxNanos;
            this.seconds = seconds;
            this.allocBytes = allocBytes;
        }

        /** Average heap bytes allocated per call (packet or tick). */
        public double averageAllocBytes() {
            return count == 0 ? 0.0D : (double) allocBytes / count;
        }

        public double perSecond() {
            return seconds <= 0.0D ? 0.0D : count / seconds;
        }

        public double averageMicros() {
            return count == 0 ? 0.0D : nanos / 1000.0D / count;
        }

        /** Share of one CPU core this section used over the window. */
        public double cpuShare() {
            return seconds <= 0.0D ? 0.0D : nanos / 1.0E9D / seconds;
        }
    }

    public static synchronized List<Line> snapshot() {
        double seconds = (System.nanoTime() - resetAt) / 1.0E9D;
        List<Line> out = new ArrayList<>(SECTIONS.length);
        for (int i = 0; i < SECTIONS.length; i++) {
            out.add(new Line(SECTIONS[i], COUNT[i].sum() - COUNT_AT_RESET[i], NANOS[i].sum() - NANOS_AT_RESET[i],
                    MAX[i].get(), seconds, ALLOC[i].sum() - ALLOC_AT_RESET[i]));
        }
        return out;
    }

    // ---- per-check breakdown (/ac perf detail) ------------------------------------------------------------------

    /** The breakdown map while it runs, else null. Hot paths read this once per dispatch. */
    public static ConcurrentHashMap<Class<?>, LongAdder[]> detail() {
        ConcurrentHashMap<Class<?>, LongAdder[]> d = detail;
        if (d != null && System.nanoTime() - detailUntil > 0L) {
            // Ended: back to the one volatile read per dispatch.
            detail = null;
            return null;
        }
        return d;
    }

    /** Adds one timed call of {@code type} to the running breakdown {@code d} (from {@link #detail()}). */
    public static void detail(ConcurrentHashMap<Class<?>, LongAdder[]> d, Class<?> type, long nanos) {
        LongAdder[] a = d.get(type);
        if (a == null) {
            a = d.computeIfAbsent(type, k -> new LongAdder[] {new LongAdder(), new LongAdder()});
        }
        a[0].increment();
        a[1].add(nanos);
    }

    /** Starts a breakdown for {@code seconds}; the previous one is dropped. */
    public static void startDetail(int seconds) {
        ConcurrentHashMap<Class<?>, LongAdder[]> d = new ConcurrentHashMap<>();
        detailUntil = System.nanoTime() + seconds * 1_000_000_000L;
        lastDetail = d;
        detail = d;
    }

    /** True while a breakdown runs. */
    public static boolean detailRunning() {
        return detail() != null;
    }

    /** One listener class in the breakdown. */
    public static final class Entry {
        public final String name;
        public final long calls;
        public final long nanos;

        Entry(String name, long calls, long nanos) {
            this.name = name;
            this.calls = calls;
            this.nanos = nanos;
        }
    }

    /** The last breakdown, most time first (lambdas and inner classes are named after their outer class). */
    public static List<Entry> detailResult() {
        ConcurrentHashMap<Class<?>, LongAdder[]> d = lastDetail;
        if (d == null) {
            return Collections.emptyList();
        }
        Map<String, long[]> merged = new java.util.HashMap<>();
        for (Map.Entry<Class<?>, LongAdder[]> e : d.entrySet()) {
            long[] sum = merged.computeIfAbsent(name(e.getKey()), k -> new long[2]);
            sum[0] += e.getValue()[0].sum();
            sum[1] += e.getValue()[1].sum();
        }
        List<Entry> out = new ArrayList<>(merged.size());
        for (Map.Entry<String, long[]> e : merged.entrySet()) {
            out.add(new Entry(e.getKey(), e.getValue()[0], e.getValue()[1]));
        }
        out.sort((a, b) -> Long.compare(b.nanos, a.nanos));
        return out;
    }

    static String name(Class<?> type) {
        String n = type.getName();
        n = n.substring(n.lastIndexOf('.') + 1);
        int cut = n.indexOf('$');
        return cut > 0 ? n.substring(0, cut) : n;
    }
}
