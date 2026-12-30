package com.rajozost.anticheat.spigot;

import java.io.Closeable;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/**
 * Whether the packets of the players' connections come in the order they were written: the kernel counts every segment it
 * has to keep because one before it is missing ({@code TCPOFOQueue} in {@code /proc/net/netstat}, one count for all
 * connections of the server). While the count stands still, nothing a client sent is waiting behind a lost packet. One
 * thread, no allocation per read, about 15 us.
 */
final class SocketLoss implements Closeable {

    static final String FILE = "/proc/net/netstat";
    private static final byte[] LINE = "TcpExt:".getBytes(StandardCharsets.US_ASCII);
    private static final String COUNT = "TCPOFOQueue";

    private final RandomAccessFile file;
    private final byte[] buffer = new byte[1 << 15];
    /** How much of {@link #buffer} the last read filled; the rest is from an earlier one. */
    private int size;
    /** Which number of the values line it is, from 0. */
    private final int column;
    private long last = -1L;
    private long inOrderSince = Long.MAX_VALUE;

    SocketLoss(String name) throws IOException {
        file = new RandomAccessFile(name, "r");
        int c = -1;
        int at;
        try {
            fill();
            at = find(1);
        } catch (IOException e) {
            file.close();
            throw e;
        }
        if (at >= 0) {
            String header = new String(buffer, at, lineEnd(at) - at, StandardCharsets.US_ASCII);
            String[] names = header.trim().split(" ");
            for (int i = 0; i < names.length; i++) {
                c = names[i].equals(COUNT) ? i : c;
            }
        }
        if (c < 0) {
            file.close();
            throw new IOException("no " + COUNT + " in " + name);
        }
        column = c;
    }

    /** Reads the count. Then {@link #inOrderSince} holds for everything that had arrived when this was called. */
    void read() throws IOException {
        fill();
        int at = find(2);
        long count = at < 0 ? -1L : number(at);
        if (count < 0) {
            throw new IOException("no value of " + COUNT);
        }
        if (count != last) {
            last = count;
            inOrderSince = System.nanoTime();
        }
    }

    /** No segment has had to wait since then ({@code System.nanoTime()}); {@link Long#MAX_VALUE} before the first read. */
    long inOrderSince() {
        return inOrderSince;
    }

    private void fill() throws IOException {
        size = 0;
        file.seek(0L);
        int n;
        while (size < buffer.length && (n = file.read(buffer, size, buffer.length - size)) > 0) {
            size += n;
        }
    }

    /** Where the text after the {@code nth} line title {@link #LINE} starts, or -1. */
    private int find(int nth) {
        int seen = 0;
        for (int at = 0; at + LINE.length < size; at = lineEnd(at) + 1) {
            int i = 0;
            while (i < LINE.length && buffer[at + i] == LINE[i]) {
                i++;
            }
            if (i == LINE.length && ++seen == nth) {
                return at + LINE.length;
            }
        }
        return -1;
    }

    private int lineEnd(int at) {
        int end = at;
        while (end < size && buffer[end] != '\n') {
            end++;
        }
        return end;
    }

    /** The number in {@link #column} of the line whose text starts at {@code at}, or -1 if it is not there in full. */
    private long number(int at) {
        int i = at;
        for (int c = 0; c <= column; c++) {
            while (i < size && buffer[i] == ' ') {
                i++;
            }
            if (c == column) {
                break;
            }
            while (i < size && buffer[i] != ' ' && buffer[i] != '\n') {
                i++;
            }
        }
        long value = 0L;
        int start = i;
        for (; i < size && buffer[i] >= '0' && buffer[i] <= '9'; i++) {
            value = value * 10L + (buffer[i] - '0');
        }
        return i == start || i == size ? -1L : value;
    }

    @Override
    public void close() throws IOException {
        file.close();
    }
}
