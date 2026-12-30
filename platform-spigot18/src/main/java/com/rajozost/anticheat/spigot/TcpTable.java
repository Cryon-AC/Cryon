package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.util.LongIntMap;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Locale;

/**
 * The Linux kernel's TCP connections ({@code /proc/net/tcp} and {@code tcp6}): one read gives every {@link Row} asked for.
 * One thread. No allocation per read; the kernel walks its whole connection table for it, which takes 0.5 ms on a small
 * machine and more on a large one, so the caller must keep count of the time.
 */
final class TcpTable implements Closeable {

    static final String[] FILES = {"/proc/net/tcp", "/proc/net/tcp6"};
    /** Columns, split on spaces. */
    private static final int LOCAL = 1;
    private static final int REMOTE = 2;
    private static final int STATE = 3;
    private static final int QUEUES = 4;
    private static final int RTO = 12;
    private static final int WINDOW = 15;
    private static final int ESTABLISHED = 1;
    private static final long HASH_SEED = 0xCBF29CE484222325L;
    private static final long HASH_PRIME = 0x100000001B3L;

    /**
     * One connection, by the addresses and ports of both ends, and what the last read said about it. The other end alone
     * is not enough: one computer may use the same port for connections to two servers on this machine.
     */
    static final class Row {
        private final long[] keys;
        /** Bytes written to the socket that the other end has not acknowledged, or -1 if the last read did not find it. */
        long queuedBytes = -1L;
        /** The retransmission timeout in {@code latency.KernelRto}'s ticks, or -1. */
        long rtoTicks = -1L;
        /** Segments the kernel lets be on their way at a time (the congestion window), or -1. */
        long window = -1L;

        Row(InetSocketAddress own, InetSocketAddress peer) {
            String[] locals = columns(own);
            String[] remotes = columns(peer);
            // Both ends are of one kind; if not, no line of the kernel's has them and the row is never found.
            keys = new long[Math.min(locals.length, remotes.length)];
            for (int i = 0; i < keys.length; i++) {
                keys[i] = hash(hash(HASH_SEED, locals[i]), remotes[i]);
            }
        }

        private static long hash(long hash, String column) {
            for (int c = 0; c < column.length(); c++) {
                hash = (hash ^ column.charAt(c)) * HASH_PRIME;
            }
            return hash;
        }
    }

    private final RandomAccessFile[] files;
    private final byte[] buffer = new byte[1 << 16];
    private final LongIntMap wanted = new LongIntMap();
    private List<Row> rows;
    // The line being read.
    private int column;
    private boolean inColumn;
    /** Of the local and the remote address. */
    private long ends;
    private long state;
    private long queued;
    private boolean queuedRead;
    private long rto;
    private long window;

    /** Opens {@code names}; one that does not exist is left out, but the first must. */
    TcpTable(String... names) throws IOException {
        int n = 1;
        while (n < names.length && new File(names[n]).canRead()) {
            n++;
        }
        files = new RandomAccessFile[n];
        for (int i = 0; i < n; i++) {
            files[i] = new RandomAccessFile(names[i], "r");
        }
    }

    /** Reads the tables once and fills in {@code asked}. */
    void read(List<Row> asked) throws IOException {
        rows = asked;
        wanted.clear();
        for (int i = 0; i < asked.size(); i++) {
            Row row = asked.get(i);
            row.queuedBytes = -1L;
            row.rtoTicks = -1L;
            row.window = -1L;
            for (long key : row.keys) {
                wanted.put(key, i, -1);
            }
        }
        for (RandomAccessFile file : files) {
            file.seek(0L);
            newLine();
            int n;
            while ((n = file.read(buffer)) > 0) {
                for (int i = 0; i < n; i++) {
                    next(buffer[i]);
                }
            }
        }
        rows = null;
    }

    private void newLine() {
        column = -1;
        inColumn = false;
        ends = HASH_SEED;
        state = 0L;
        queued = 0L;
        queuedRead = false;
        rto = -1L;
        window = -1L;
    }

    private void next(byte c) {
        if (c == '\n') {
            endLine();
            newLine();
            return;
        }
        if (c == ' ') {
            inColumn = false;
            return;
        }
        if (!inColumn) {
            inColumn = true;
            column++;
        }
        if (column == LOCAL || column == REMOTE) {
            ends = (ends ^ c) * HASH_PRIME;
        } else if (column == STATE) {
            state = state << 4 | hex(c);
        } else if (column == QUEUES) {
            queuedRead |= c == ':';
            queued = queuedRead ? queued : queued << 4 | hex(c);
        } else if (column == RTO) {
            rto = decimal(rto, c);
        } else if (column == WINDOW) {
            window = decimal(window, c);
        }
    }

    private static long decimal(long before, byte c) {
        return c >= '0' && c <= '9' ? Math.max(0L, before) * 10L + (c - '0') : before;
    }

    private void endLine() {
        if (column < QUEUES || state != ESTABLISHED) {
            return;
        }
        int i = wanted.get(ends, -1);
        if (i >= 0) {
            Row row = rows.get(i);
            row.queuedBytes = queued;
            row.rtoTicks = rto;
            row.window = window;
        }
    }

    private static int hex(byte c) {
        return c <= '9' ? c - '0' : (c & 0xDF) - 'A' + 10;
    }

    /** The address column for {@code peer}, or for this end: IPv4 and IPv4 on an IPv6 listener, or IPv6. */
    static String[] columns(InetSocketAddress peer) {
        byte[] b = peer.getAddress().getAddress();
        String port = String.format(Locale.ROOT, ":%04X", peer.getPort());
        if (peer.getAddress() instanceof Inet4Address) {
            String word = word(b, 0);
            return new String[]{word + port, "0000000000000000FFFF0000" + word + port};
        }
        StringBuilder address = new StringBuilder(40);
        for (int i = 0; i < 16; i += 4) {
            address.append(word(b, i));
        }
        return new String[]{address + port};
    }

    /** One 32-bit word as the kernel prints it: host order, little-endian on x86 and ARM. */
    private static String word(byte[] b, int at) {
        return String.format(Locale.ROOT, "%02X%02X%02X%02X", b[at + 3] & 0xFF, b[at + 2] & 0xFF, b[at + 1] & 0xFF,
                b[at] & 0xFF);
    }

    @Override
    public void close() throws IOException {
        for (RandomAccessFile file : files) {
            file.close();
        }
    }
}
