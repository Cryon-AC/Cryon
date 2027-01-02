package com.rajozost.anticheat.core.shield;

import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;

/**
 * Made-up names that sort as the real ones do, for the tab list, which sorts a team by the names in the profiles. A name
 * is {@value #MARK}, {@value #LENGTH} letters and digits, and the setting's fake name. The code tells no more of the real
 * name than the order of the list does: it lies somewhere between the two next to it. Owned by the viewer's network
 * thread.
 */
final class AliasCodes {

    /** The client leaves names that begin with it out of a sidebar, and it sorts before every player name. */
    static final char MARK = '#';
    static final int LENGTH = 6;
    private static final int MAX_NAME = 16;
    /** In the order the client compares them in. */
    private static final String DIGITS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    private static final long END = 2_176_782_336L; // 36^6

    private final TreeMap<String, Long> codes = new TreeMap<>();
    private final SplittableRandom random;

    AliasCodes(long seed) {
        random = new SplittableRandom(seed);
    }

    /** The name for {@code real}, the same until it is {@link #free freed}. */
    String take(String real, String fakeName) {
        Long code = codes.get(real);
        if (code == null) {
            Map.Entry<String, Long> before = codes.lowerEntry(real);
            Map.Entry<String, Long> after = codes.higherEntry(real);
            code = between(before == null ? 0 : before.getValue(), after == null ? END : after.getValue());
            codes.put(real, code);
        }
        return name(code, fakeName);
    }

    void free(String real) {
        codes.remove(real);
    }

    private long between(long low, long high) {
        long room = high - low;
        long quarter = room / 4;
        // Around the middle: room on both sides for those still to come.
        long code = low + Math.max(1, quarter + (room > 4 ? random.nextLong(room - 2 * quarter) : 0));
        // Players who came in the order of their names can use up the room between two. Unique counts more than the order.
        boolean fits = room > 1;
        while (!fits || codes.containsValue(code)) {
            code = random.nextLong(1, END);
            fits = true;
        }
        return code;
    }

    private static String name(long code, String fakeName) {
        char[] name = new char[Math.min(MAX_NAME, 1 + LENGTH + fakeName.length())];
        name[0] = MARK;
        for (int i = LENGTH; i > 0; i--) {
            name[i] = DIGITS.charAt((int) (code % DIGITS.length()));
            code /= DIGITS.length();
        }
        fakeName.getChars(0, name.length - 1 - LENGTH, name, 1 + LENGTH);
        return new String(name);
    }
}
