package com.rajozost.anticheat.core.version;

import java.util.Arrays;

/**
 * Minecraft protocol numbers of the releases a client can join with (through ViaVersion/ViaRewind on the 1.8.8
 * server), and their names. Facts of the protocol, one number per range of releases that share it.
 */
public final class Protocols {

    /** Not known (PacketEvents' {@code UNKNOWN}, or nothing reported). */
    public static final int UNKNOWN = -1;
    public static final int V1_7_2 = 4;
    public static final int V1_7_6 = 5;
    public static final int V1_8 = 47;
    public static final int V1_9 = 107;
    public static final int V1_13 = 393;
    public static final int V1_14 = 477;
    public static final int V1_17 = 755;
    public static final int V1_21_2 = 768;

    private static final int[] NUMBERS = {
            4, 5, 47, 107, 108, 109, 110, 210, 315, 316, 335, 338, 340, 393, 401, 404, 477, 480, 485, 490, 498, 573,
            575, 578, 735, 736, 751, 753, 754, 755, 756, 757, 758, 759, 760, 761, 762, 763, 764, 765, 766, 767, 768,
            769, 770, 771, 772, 773, 774, 775, 776, 777, 778, 779};
    private static final String[] NAMES = {
            "1.7.2-1.7.5", "1.7.6-1.7.10", "1.8.x", "1.9", "1.9.1", "1.9.2", "1.9.3-1.9.4", "1.10.x", "1.11",
            "1.11.1-1.11.2", "1.12", "1.12.1", "1.12.2", "1.13", "1.13.1", "1.13.2", "1.14", "1.14.1", "1.14.2",
            "1.14.3", "1.14.4", "1.15", "1.15.1", "1.15.2", "1.16", "1.16.1", "1.16.2", "1.16.3", "1.16.4-1.16.5",
            "1.17", "1.17.1", "1.18-1.18.1", "1.18.2", "1.19", "1.19.1-1.19.2", "1.19.3", "1.19.4", "1.20-1.20.1",
            "1.20.2", "1.20.3-1.20.4", "1.20.5-1.20.6", "1.21-1.21.1", "1.21.2-1.21.3", "1.21.4", "1.21.5",
            "1.21.6", "1.21.7-1.21.8", "1.21.9-1.21.10", "1.21.11", "26.1-26.1.2", "26.2", "26.3", "26.4",
            "26.4.1"};

    private Protocols() {
    }

    /** The releases that use {@code protocol} ("1.21.4"), or {@code "protocol <n>"} for a number not listed. */
    public static String name(int protocol) {
        int i = Arrays.binarySearch(NUMBERS, protocol);
        return i >= 0 ? NAMES[i] : protocol == UNKNOWN ? "an unknown version" : "protocol " + protocol;
    }

    /** True for a protocol number of a release (listed here). */
    public static boolean known(int protocol) {
        return Arrays.binarySearch(NUMBERS, protocol) >= 0;
    }

    /** 1.7.2-1.7.10 (ViaRewind). */
    public static boolean legacy(int protocol) {
        return protocol == V1_7_2 || protocol == V1_7_6;
    }

    /** 1.9 or newer (ViaVersion), including numbers newer than any listed. */
    public static boolean newerThan18(int protocol) {
        return protocol > V1_8;
    }
}
