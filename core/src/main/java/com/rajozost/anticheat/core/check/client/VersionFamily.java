package com.rajozost.anticheat.core.check.client;

import com.rajozost.anticheat.core.version.Protocols;

/** ClientF's version families: what a Forge version and a protocol number belong to. 0 = unknown (not judged). */
final class VersionFamily {

    static final int V1_7 = 1;
    static final int V1_8 = 2;
    static final int NEWER = 3;

    private VersionFamily() {
    }

    /**
     * The version family a Forge version belongs to (FML 1.7-1.12 send {@code Forge <version>} in the mod list):
     * 10.12/10.13 = 1.7.2-1.7.10, 11.14/11.15 = 1.8-1.8.9, 12-14 = 1.9-1.12. 0 for anything else.
     */
    static int ofForge(String version) {
        int dot = version.indexOf('.');
        if (dot <= 0) {
            return 0;
        }
        int dot2 = version.indexOf('.', dot + 1);
        int major;
        int minor;
        try {
            major = Integer.parseInt(version.substring(0, dot));
            minor = Integer.parseInt(version.substring(dot + 1, dot2 < 0 ? version.length() : dot2));
        } catch (NumberFormatException e) {
            return 0;
        }
        if (major == 10 && (minor == 12 || minor == 13)) {
            return V1_7;
        }
        if (major == 11 && (minor == 14 || minor == 15)) {
            return V1_8;
        }
        if (major >= 12 && major <= 14) {
            return NEWER;
        }
        return 0;
    }

    /** The family of a protocol number: 4/5 = 1.7, 47 = 1.8, above 47 = 1.9+ (0 otherwise). */
    static int ofProtocol(int protocol) {
        if (protocol == 4 || protocol == 5) {
            return V1_7;
        }
        if (protocol == Protocols.V1_8) {
            return V1_8;
        }
        return protocol > Protocols.V1_8 ? NEWER : 0;
    }

    static String name(int family) {
        return family == V1_7 ? "1.7" : family == V1_8 ? "1.8" : "1.9-1.12";
    }
}
