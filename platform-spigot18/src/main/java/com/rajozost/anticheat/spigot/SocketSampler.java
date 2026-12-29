package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.latency.KernelRto;
import com.rajozost.anticheat.core.util.Stamps;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Reads what the kernel knows about the players' sockets ({@link TcpTable}, {@link SocketLoss}) and reports it to each
 * connection ({@code ConnectionEvents.socketSample}): once a second, every time an answer is {@value #LATE_MS} ms late
 * and for as long as it is, and once more after it came. A new connection's first {@value #FIRST} samples come sooner: they
 * tell how soon its other end acknowledges ({@code SocketAcks.relayed}). Its own thread, asleep most of the time.
 *
 * <p>One read of the table serves every player. The kernel's work for it grows with the machine, so the thread rests
 * {@value #REST} times as long as it worked on the last read ({@link WorkTime}): at most 4 % of one core, however long a
 * read takes. Time in which a busy machine ran others does not count: the thread would rest for a quarter of a second, in
 * which a lost packet looks like one the client holds.
 */
final class SocketSampler implements Runnable {

    /** Behind the fastest answer of the last half minute; most frames of a normal client are shorter. */
    static final int LATE_MS = 20;
    private static final long MS = 1_000_000L;
    private static final long PASS_NANOS = 10L * MS;
    private static final long IDLE_NANOS = 250L * MS;
    private static final long TABLE_EVERY_NANOS = 20L * MS;
    private static final long LOSS_EVERY_NANOS = 50L * MS;
    private static final long CALM_EVERY_NANOS = 1_000L * MS;
    private static final int FIRST = 100;
    private static final long FIRST_EVERY_NANOS = 100L * MS;
    /** An answer later than this is looked for once a second only: that connection is dead, or as good as. */
    private static final long GIVE_UP_NANOS = 10_000L * MS;
    private static final int REST = 25;
    /** Looks that failed one after the other before it says so: one may be a player that left in the middle of it. */
    static final int MAX_FAILURES = 20;
    /** Then it looks again this often. */
    private static final long RETRY_NANOS = 5_000L * MS;
    private static final String RTO_MIN_FILE = "/proc/sys/net/ipv4/tcp_rto_min_us";

    private final SessionRegistry sessions;
    private final Logger log;
    private final TcpTable table;
    /** Null if the kernel does not count. */
    private SocketLoss loss;
    private final long rtoMinNanos;
    private boolean rttKnown = true;
    private volatile boolean stopped;
    private Thread thread;

    private final List<PlayerSocket> asked = new ArrayList<>();
    private final List<PlayerSocket> answered = new ArrayList<>();
    private final List<TcpTable.Row> rows = new ArrayList<>();
    private final WorkTime work = new WorkTime();
    private long nextTable = System.nanoTime();
    private long nextLoss = nextTable;

    SocketSampler(SessionRegistry sessions, Logger log, TcpTable table, SocketLoss loss, long rtoMinNanos) {
        this.sessions = sessions;
        this.log = log;
        this.table = table;
        this.loss = loss;
        this.rtoMinNanos = rtoMinNanos;
    }

    /** Opens the kernel's files; fails if there is no connection table to read. */
    static SocketSampler open(SessionRegistry sessions, Logger log) throws IOException {
        TcpTable table = new TcpTable(TcpTable.FILES);
        SocketLoss loss = null;
        try {
            loss = new SocketLoss(SocketLoss.FILE);
        } catch (IOException e) {
            log.info("The kernel does not count waiting segments (" + e.getMessage() + "): late answers are not proven");
        }
        long rtoMin = KernelRto.DEFAULT_RTO_MIN_NANOS;
        try {
            rtoMin = KernelRto.rtoMinNanos(readOnce(RTO_MIN_FILE));
        } catch (IOException e) {
            // Before Linux 6.11: the built-in 200 ms.
        }
        log.info("The players' TCP connections are read from " + TcpTable.FILES[0] + " (RTO minus " + rtoMin / MS
                + " ms)");
        return new SocketSampler(sessions, log, table, loss, rtoMin);
    }

    /**
     * A kernel setting. The kernel gives it in one read and nothing to the next one, and {@code Files.readAllBytes} asks
     * for one byte first: it got the "2" of "200000".
     */
    static String readOnce(String file) throws IOException {
        byte[] text = new byte[64];
        try (InputStream in = new FileInputStream(file)) {
            int n = in.read(text);
            return new String(text, 0, Math.max(0, n), StandardCharsets.US_ASCII);
        }
    }

    void start() {
        thread = new Thread(this, "Cryon sockets");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        stopped = true;
        if (thread != null) {
            LockSupport.unpark(thread);
        }
    }

    @Override
    public void run() {
        try {
            look(this::pass);
        } finally {
            close();
        }
    }

    interface Look {
        /** False if there is no connection. */
        boolean pass() throws IOException;
    }

    /** Until {@link #stop}. A look that fails is no reason to end it for every player: the next one may work. */
    void look(Look look) {
        int failures = 0;
        boolean told = false;
        while (!stopped) {
            long wait;
            try {
                wait = look.pass() ? PASS_NANOS : IDLE_NANOS;
                if (failures >= MAX_FAILURES) {
                    log.info("The kernel's TCP data can be read again");
                }
                failures = 0;
            } catch (IOException | RuntimeException e) {
                if (!told) {
                    log.log(Level.INFO, "A look at the kernel's TCP data failed, it is tried again", e);
                    told = true;
                }
                if (++failures == MAX_FAILURES) {
                    log.warning("The kernel's TCP data cannot be read (" + e + "): BacktrackH, BlinkG/H and PingSpoofC/D"
                            + " do not judge until it can");
                }
                wait = failures < MAX_FAILURES ? IDLE_NANOS : RETRY_NANOS;
            }
            LockSupport.parkNanos(wait);
        }
    }

    /** One look at every connection; false if there is none. */
    private boolean pass() throws IOException {
        long now = System.nanoTime();
        if (loss != null && now - nextLoss >= 0L) {
            work.start();
            readLoss();
            // At most 1 % of a core.
            nextLoss = now + Math.max(LOSS_EVERY_NANOS, 100L * work.nanos());
        }
        boolean any = false;
        asked.clear();
        answered.clear();
        for (Session session : sessions.all()) {
            PlayerSocket socket = session.socket;
            if (socket == null || !socket.counted()) {
                continue;
            }
            any = true;
            boolean late = late(socket, now);
            if (socket.late && !late) {
                answered.add(socket);
            }
            if (late || socket.sampledNanos == Stamps.NEVER || now - socket.sampledNanos
                    >= (socket.samples < FIRST ? FIRST_EVERY_NANOS : CALM_EVERY_NANOS)) {
                asked.add(socket);
            }
        }
        if (!answered.isEmpty()) {
            reportAnswered();
        }
        if (!asked.isEmpty() && now - nextTable >= 0L) {
            work.start();
            sample();
            // Half a pass early: a pass is a little over its time, and the third one is late by almost all of it.
            nextTable = now + Math.max(TABLE_EVERY_NANOS - PASS_NANOS / 2L, REST * work.nanos());
        }
        return any;
    }

    private static boolean late(PlayerSocket socket, long now) {
        long due = socket.latency().answerDueNanos();
        return due != Stamps.NEVER && now - due >= LATE_MS * MS && now - due < GIVE_UP_NANOS;
    }

    /** Reads the table for {@link #asked}. */
    private void sample() throws IOException {
        rows.clear();
        for (PlayerSocket socket : asked) {
            socket.beforeRead();
            rows.add(socket.row);
        }
        table.read(rows);
        // After the table, before the count of lost packets: what both say holds at this time.
        long read = System.nanoTime();
        readLoss();
        for (PlayerSocket socket : asked) {
            TcpTable.Row row = socket.row;
            socket.afterRead();
            long acknowledged = row.queuedBytes < 0L ? -1L : Math.max(0L, socket.sentBytes - row.queuedBytes);
            socket.late |= late(socket, read);
            socket.sampledNanos = read;
            socket.samples++;
            socket.report(read, acknowledged, inOrderSince(), rttMicros(row),
                    (int) Math.min(Integer.MAX_VALUE, row.queuedBytes));
        }
        asked.clear();
    }

    /** The late answers came: whether they waited behind a lost packet. */
    private void reportAnswered() {
        long read = System.nanoTime();
        readLoss();
        for (PlayerSocket socket : answered) {
            socket.late = false;
            socket.report(read, -1L, inOrderSince(), -1, -1);
        }
    }

    private void readLoss() {
        if (loss == null) {
            return;
        }
        try {
            loss.read();
        } catch (IOException e) {
            log.warning("The kernel's count of lost packets cannot be read (" + e + ")");
            closeLoss();
        }
    }

    private long inOrderSince() {
        return loss == null ? Long.MAX_VALUE : loss.inOrderSince();
    }

    private int rttMicros(TcpTable.Row row) {
        if (!rttKnown || row.rtoTicks < 0L) {
            return -1;
        }
        long upper = KernelRto.srttUpperNanos(row.rtoTicks, rtoMinNanos);
        if (upper == KernelRto.LOWER_MIN) {
            rttKnown = false;
            log.warning("PingSpoofC: a client socket has an RTO below " + rtoMinNanos / MS + " ms (an rto_min route"
                    + " option?): the round trip cannot be bounded, PingSpoofC is not judged until restart");
            return -1;
        }
        return (int) Math.min(Integer.MAX_VALUE, upper / 1_000L);
    }

    private void closeLoss() {
        try {
            loss.close();
        } catch (IOException e) {
            // Nothing more is read from it.
        }
        loss = null;
    }

    private void close() {
        // The server may hold on to a plugin that was reloaded: its last players must not stay with it.
        asked.clear();
        answered.clear();
        rows.clear();
        try {
            table.close();
        } catch (IOException e) {
            // Nothing more is read from it.
        }
        if (loss != null) {
            closeLoss();
        }
    }
}
