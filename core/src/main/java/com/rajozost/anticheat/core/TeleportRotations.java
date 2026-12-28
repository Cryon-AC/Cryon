package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.version.Protocols;

/** The rotations the pending teleports of {@link TeleportQueue} set, as the client answers with them. */
final class TeleportRotations {

    /** The most distinct ones of one entry: a teleport repeated to the same place, each in another rotation. */
    private static final int MOST = 4;
    static final int RELATIVE = PlayerContext.RELATIVE_YAW | PlayerContext.RELATIVE_PITCH;

    // -1 when there are more, or when the repeats' relative flags differ.
    private final int[] counts;
    private final int[] flags;
    private final float[] yaws;
    private final float[] pitches;

    TeleportRotations(int capacity) {
        counts = new int[capacity];
        flags = new int[capacity];
        yaws = new float[capacity * MOST];
        pitches = new float[capacity * MOST];
    }

    /** A new entry without a rotation yet. */
    void start(int entry, int relativeFlags) {
        counts[entry] = 0;
        flags[entry] = relativeFlags & RELATIVE;
    }

    /** A new entry whose answer is not judged by its rotation. */
    void unknown(int entry) {
        counts[entry] = -1;
        flags[entry] = 0;
    }

    /**
     * Records the rotation the client will answer this S08 with: 1.8.9's {@code Entity.setPositionAndRotation} stores
     * {@code yaw % 360} and {@code pitch % 360} and the C06 sends those; 1.7.10's C06 sends the S08's own values
     * (absolute axes; a relative axis adds the client's own rotation, which the server cannot know to the bit).
     */
    void add(int protocol, int entry, float yaw, float pitch, int relativeFlags) {
        int n = counts[entry];
        if (n < 0) {
            return;
        }
        if ((relativeFlags & RELATIVE) != flags[entry]) {
            counts[entry] = -1;
            return;
        }
        // Per release (Protocols.teleportYaw/teleportPitch): 1.8.9 % 360, 1.9-1.19.2 also clamps the pitch, 1.19.3+
        // keeps the values as sent, 1.21.2+ clamps the pitch again; 1.7.10 answers with the S08's own.
        float y = Protocols.teleportYaw(protocol, yaw);
        float p = Protocols.teleportPitch(protocol, pitch);
        int base = entry * MOST;
        for (int i = 0; i < n; i++) {
            if (yaws[base + i] == y && pitches[base + i] == p) {
                return;
            }
        }
        if (n == MOST) {
            counts[entry] = -1;
            return;
        }
        yaws[base + n] = y;
        pitches[base + n] = p;
        counts[entry] = n + 1;
    }

    void removeFirst(int count) {
        System.arraycopy(counts, 1, counts, 0, count - 1);
        System.arraycopy(flags, 1, flags, 0, count - 1);
        System.arraycopy(yaws, MOST, yaws, 0, (count - 1) * MOST);
        System.arraycopy(pitches, MOST, pitches, 0, (count - 1) * MOST);
    }

    /** Whether the first pending teleport's answer can be told by its rotation. */
    boolean judged() {
        return counts[0] > 0 && flags[0] != RELATIVE;
    }

    /** True if the first pending teleport cannot be judged by rotation, or this rotation is one it set. */
    boolean matches(float yaw, float pitch) {
        boolean matched = !judged();
        for (int i = 0; i < counts[0] && !matched; i++) {
            matched = ((flags[0] & PlayerContext.RELATIVE_YAW) != 0 || yaws[i] == yaw)
                    && ((flags[0] & PlayerContext.RELATIVE_PITCH) != 0 || pitches[i] == pitch);
        }
        return matched;
    }

    /** The first pending teleport's axes that keep the client's own rotation. */
    int flags() {
        return flags[0];
    }

    /** The first rotation the first pending teleport set, NaN if not known. */
    float yaw() {
        return counts[0] > 0 ? yaws[0] : Float.NaN;
    }

    float pitch() {
        return counts[0] > 0 ? pitches[0] : Float.NaN;
    }
}
