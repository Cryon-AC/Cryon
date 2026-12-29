package com.rajozost.anticheat.core.sim;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;

/** The packets AutoTotemB writes into an off hand ({@code lookalike-totems.txt}), by the server's protocol. */
public final class LookalikeTotems {

    private static final int REAL = 1;
    private static final int LOOKALIKE = 3;

    private LookalikeTotems() {
    }

    /** Per protocol: two totems, then two look-alikes, each a packet's body in hex. */
    private static Map<Integer, String[]> read() {
        Map<Integer, String[]> packets = new TreeMap<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                LookalikeTotems.class.getResourceAsStream("/lookalike-totems.txt"), StandardCharsets.UTF_8))) {
            for (String line = in.readLine(); line != null; line = in.readLine()) {
                if (!line.startsWith("#")) {
                    String[] row = line.split(" ");
                    packets.put(Integer.parseInt(row[0]), row);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return packets;
    }

    public static Iterable<Integer> protocols() {
        return read().keySet();
    }

    /** {@code look}: 0 or 1. Null for a protocol without one. */
    public static byte[] packet(int protocol, boolean lookalike, int look) {
        String[] row = read().get(protocol);
        if (row == null) {
            return null;
        }
        String hex = row[(lookalike ? LOOKALIKE : REAL) + look];
        byte[] bytes = new byte[hex.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return bytes;
    }
}
