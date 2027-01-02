package com.rajozost.anticheat.core.sim;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;

/** The items AutoTotemB, CrystalAuraB and AnchorAuraB write into a hand ({@code lookalike-items.txt}), by the server's protocol. */
public final class LookalikeItems {

    /** One totem for the off hand. */
    public static final String TOTEM = "totem";
    /** Ten end crystals for the first slot of the hotbar. */
    public static final String CRYSTALS = "crystals";
    /** Ten glowstone for the same slot. */
    public static final String GLOWSTONE = "glowstone";
    /** Before each: the same of a kit, with a name and more of their own. */
    public static final String KIT = "kit_";

    private static final int REAL = 2;
    private static final int LOOKALIKE = 4;

    private LookalikeItems() {
    }

    /** Per protocol: two real ones, then two look-alikes, each a packet's body in hex. */
    private static Map<Integer, String[]> read(String item) {
        Map<Integer, String[]> packets = new TreeMap<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                LookalikeItems.class.getResourceAsStream("/lookalike-items.txt"), StandardCharsets.UTF_8))) {
            for (String line = in.readLine(); line != null; line = in.readLine()) {
                String[] row = line.split(" ");
                if (row[0].equals(item)) {
                    packets.put(Integer.parseInt(row[1]), row);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return packets;
    }

    public static Iterable<Integer> protocols(String item) {
        return read(item).keySet();
    }

    /** {@code look}: 0 or 1. Null for a protocol without one. */
    public static byte[] packet(String item, int protocol, boolean lookalike, int look) {
        String[] row = read(item).get(protocol);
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
