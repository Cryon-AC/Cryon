package com.rajozost.anticheat.spigot;

import java.nio.charset.StandardCharsets;

/**
 * ViaVersion's player details ({@code vv:proxy_details}), the JSON object ViaVersion on a proxy sends the backend after
 * the join: {@code {"specVersion":1,"platformName":"Velocity",...,"version":769,"versionName":"1.21.4",...}}. Only
 * the two fields read here; a flat object of at most 1 KB, anything else is not ViaVersion's.
 */
final class ViaDetails {

    private ViaDetails() {
    }

    /** The {@code version} number in ViaVersion's player details, or -1. */
    static int version(byte[] data) {
        String v = field(data, "version");
        if (v == null || v.isEmpty() || v.length() > 9) {
            return -1;
        }
        for (int i = 0; i < v.length(); i++) {
            if (v.charAt(i) < '0' || v.charAt(i) > '9') {
                return -1;
            }
        }
        return Integer.parseInt(v);
    }

    /** The {@code versionName} in ViaVersion's player details (printable, at most 32 characters), or null. */
    static String name(byte[] data) {
        String v = field(data, "versionName");
        if (v == null || v.isEmpty() || v.length() > 32) {
            return null;
        }
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c < 0x20 || c > 0x7E) {
                return null;
            }
        }
        return v;
    }

    /**
     * The raw value of a top-level key in a flat JSON object: a string's characters (escapes kept as written) or a
     * number's/literal's text. Null if absent or not a flat object of at most 1 KB.
     */
    static String field(byte[] data, String key) {
        if (data == null || data.length < 2 || data.length > 1024) {
            return null;
        }
        String s = new String(data, StandardCharsets.UTF_8);
        int i = skip(s, 0);
        if (i >= s.length() || s.charAt(i) != '{') {
            return null;
        }
        i = skip(s, i + 1);
        while (i < s.length() && s.charAt(i) == '"') {
            int keyEnd = stringEnd(s, i);
            if (keyEnd < 0) {
                return null;
            }
            String k = s.substring(i + 1, keyEnd);
            i = skip(s, keyEnd + 1);
            if (i >= s.length() || s.charAt(i) != ':') {
                return null;
            }
            i = skip(s, i + 1);
            if (i >= s.length()) {
                return null;
            }
            String value;
            if (s.charAt(i) == '"') {
                int end = stringEnd(s, i);
                if (end < 0) {
                    return null;
                }
                value = s.substring(i + 1, end);
                i = end + 1;
            } else {
                int start = i;
                while (i < s.length() && s.charAt(i) != ',' && s.charAt(i) != '}'
                        && !Character.isWhitespace(s.charAt(i))) {
                    if (s.charAt(i) == '{' || s.charAt(i) == '[') {
                        return null;
                    }
                    i++;
                }
                value = s.substring(start, i);
            }
            if (k.equals(key)) {
                return value;
            }
            i = skip(s, i);
            if (i < s.length() && s.charAt(i) == ',') {
                i = skip(s, i + 1);
            }
        }
        return null;
    }

    private static int skip(String s, int i) {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        return i;
    }

    /** Index of the closing quote of the string opening at {@code start}, or -1. */
    private static int stringEnd(String s, int start) {
        for (int i = start + 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '"') {
                return i;
            }
        }
        return -1;
    }
}
