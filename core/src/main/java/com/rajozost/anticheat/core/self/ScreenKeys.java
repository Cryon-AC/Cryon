package com.rajozost.anticheat.core.self;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * Keys a vanilla 1.21.9-26.1 client can hold behind a screen. {@code KeyboardHandler.keyPress} lets a press through to a
 * screen's player if it is the debug modifier key ({@code key == options.keyDebugModifier.key}), and then presses every
 * binding on that key ({@code KeyMapping.set}): with the modifier on W a player walks in the inventory. 26.2 presses the
 * modifier alone. It is one key of the keyboard, so more than one held key is still impossible, until the client says that
 * its bindings share it. Network thread.
 */
public final class ScreenKeys {

    private static final int UNKNOWN = -1;

    /** The {@link InputKeys} on the client's debug modifier key, once it has said so. */
    private int shared = UNKNOWN;
    /** The first key seen behind a screen. */
    private int seen;
    private boolean several;
    private boolean asked;

    /** The {@link InputKeys} a tick ended with behind a screen. */
    public void held(int keys) {
        if (keys == 0) {
            return;
        }
        if (seen == 0) {
            seen = keys;
        }
        several |= keys != seen || Integer.bitCount(keys) > 1;
    }

    /** Whether the debug modifier key may hold {@code keys} behind a screen of this client. */
    public boolean mayHold(int keys, int protocol) {
        if (keys == 0 || !Protocols.debugKeyMoves(protocol)) {
            return false;
        }
        if (shared != UNKNOWN) {
            return (keys & ~shared) == 0;
        }
        return !several && Integer.bitCount(keys) == 1 && (seen == 0 || seen == keys);
    }

    /** The client surely has a key it moves with on its debug modifier key. */
    public boolean known() {
        return shared > 0;
    }

    /** Only the client can tell whether it held a key by that rule. */
    public boolean unexplained(int protocol) {
        return seen != 0 && shared == UNKNOWN && !asked && Protocols.debugKeyMoves(protocol);
    }

    public void asked() {
        asked = true;
    }

    /** The client's answer: the {@link InputKeys} on the same key as the debug modifier. */
    public void shared(int keys) {
        shared = keys;
    }
}
