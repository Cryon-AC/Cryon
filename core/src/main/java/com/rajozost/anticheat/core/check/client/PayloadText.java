package com.rajozost.anticheat.core.check.client;

import java.nio.charset.StandardCharsets;

/** The text a plugin message holds in the 1.8 wire format, and what of it an alert may show. */
final class PayloadText {

    static final int MAX_NAME = 64;

    private PayloadText() {
    }

    /** A {@code PacketBuffer.readStringFromBuffer} string (VarInt byte length, UTF-8) at {@code pos[0]}, or null. */
    static String readString(byte[] data, int[] pos, int maxBytes) {
        if (data == null) {
            return null;
        }
        int len = readVarInt(data, pos);
        if (len < 0 || len > maxBytes || pos[0] + len > data.length) {
            return null;
        }
        String s = new String(data, pos[0], len, StandardCharsets.UTF_8);
        pos[0] += len;
        return s;
    }

    static String readString(byte[] data, int at, int maxBytes) {
        return readString(data, new int[]{at}, maxBytes);
    }

    /** VarInt at {@code pos[0]}, or -1 when it is cut off or longer than 5 bytes. */
    static int readVarInt(byte[] data, int[] pos) {
        int value = 0;
        for (int i = 0; i < 5; i++) {
            if (pos[0] >= data.length) {
                return -1;
            }
            byte b = data[pos[0]++];
            value |= (b & 0x7F) << (7 * i);
            if ((b & 0x80) == 0) {
                return value;
            }
        }
        return -1;
    }

    static boolean printable(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F || c == '§') {
                return false;
            }
        }
        return true;
    }

    /**
     * Control and color characters as '?', so a brand cannot color or break an alert line; unreadable bytes (null) as
     * "?".
     */
    static String clean(String s) {
        if (s == null) {
            return "?";
        }
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            b.append(c < 0x20 || c == 0x7F || c == '§' ? '?' : c);
        }
        return b.toString();
    }

    static String cut(String s) {
        return s.length() <= MAX_NAME ? s : s.substring(0, MAX_NAME) + "...";
    }

    /** A 1.8.9 language code: 2-3 letters, '_', 2-3 letters ({@code en_US}, {@code fil_PH}, {@code qya_AA}). */
    static boolean languageCode(String s) {
        if (s == null) {
            return false;
        }
        int us = s.indexOf('_');
        if (us < 2 || us > 3 || s.length() - us - 1 < 2 || s.length() - us - 1 > 3) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (i != us && !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z')) {
                return false;
            }
        }
        return true;
    }
}
