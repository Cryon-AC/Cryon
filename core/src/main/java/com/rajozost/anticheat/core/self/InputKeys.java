package com.rajozost.anticheat.core.self;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * The keys of a 1.21.2+ client's {@code PLAYER_INPUT} packet ({@code ConnectionEvents.clientInput}), one bit each in
 * the packet's order. The client sends it in {@code LocalPlayer.tick} after the tick's movement and before its
 * movement packet, only when the keys differ from the last ones sent, so the keys hold for every tick until the next
 * one. A respawn that keeps the player's data keeps them (ViaVersion sets that on every 1.8 respawn, and the new player
 * starts from the old one's last sent keys); one that does not (a death on a modern server) and a new connection start
 * with none.
 */
public final class InputKeys {

    public static final int FORWARD = 1;
    public static final int BACKWARD = 1 << 1;
    public static final int LEFT = 1 << 2;
    public static final int RIGHT = 1 << 3;
    public static final int JUMP = 1 << 4;
    public static final int SHIFT = 1 << 5;
    /** The sprint key as the client reads it ({@code keySprint.isDown()}: with toggle sprint, the toggled state). */
    public static final int SPRINT = 1 << 6;
    /** Every key bit. */
    public static final int ALL = 0x7F;
    /**
     * Not a packet: the stream reports the client's keys from here on and the key bits are the ones held (none at the
     * start of a connection, the current ones at the start of a trace).
     */
    public static final int STATE = 1 << 8;

    private InputKeys() {
    }

    /**
     * The keys a client of this 1.21.2+ protocol cannot hold in a tick with any screen open: the movement keys, and
     * from 1.21.9 sneak and sprint, which toggled stay down behind a screen before that.
     */
    public static int screenReleases(int protocol) {
        return FORWARD | BACKWARD | LEFT | RIGHT | (protocol >= Protocols.V1_21_9 ? SHIFT | SPRINT : 0);
    }

    /** The forward impulse of {@code KeyboardInput.calculateImpulse}: 1 forward, -1 backward, 0 both or neither. */
    public static int forward(int keys) {
        return impulse(keys & FORWARD, keys & BACKWARD);
    }

    /** The sideways impulse of {@code KeyboardInput.calculateImpulse}: 1 left, -1 right, 0 both or neither. */
    public static int strafe(int keys) {
        return impulse(keys & LEFT, keys & RIGHT);
    }

    private static final String[] NAMES = {"forward", "backward", "left", "right", "jump", "shift", "sprint"};

    /** The keys as words ({@code "forward+jump"}, {@code "none"}), for alert details (allocates). */
    public static String names(int keys) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < NAMES.length; i++) {
            if ((keys & (1 << i)) != 0) {
                if (b.length() > 0) {
                    b.append('+');
                }
                b.append(NAMES[i]);
            }
        }
        return b.length() == 0 ? "none" : b.toString();
    }

    private static int impulse(int positive, int negative) {
        if ((positive != 0) == (negative != 0)) {
            return 0;
        }
        return positive != 0 ? 1 : -1;
    }
}
